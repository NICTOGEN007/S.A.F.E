package com.studyplanner.app.recording

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.SettingsStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the recorder is doing right now, for the UI. */
data class RecorderStatus(
    val recording: Boolean = false,
    val label: String? = null,
    val since: Long? = null,
    /** Started by the user's button rather than the timetable: it runs until they stop it. */
    val manual: Boolean = false,
)

/**
 * Persistent foreground service (microphone type) that stays alive while the
 * timetable is armed. Android forbids *starting* a microphone foreground service
 * from the background, so this one is started from the open app and kept
 * running; alarms then only ask it to [reconcile].
 *
 * Reconciling compares "what should be recording now" (from the timetable)
 * with "what is recording", and fixes any difference: start a class that's
 * already in progress, stop one that ended, and cut a new clip at every clock
 * hour. Because it's idempotent it is safe to run on every trigger — arming,
 * editing the timetable, alarms, opening the app.
 */
class TimetableService : LifecycleService() {

    private lateinit var recorder: Recorder
    private lateinit var settings: SettingsStore
    private val lock = Mutex()
    private var inForeground = false

    /** The clip being captured: which class, which clock hour, manual or scheduled. */
    private data class Session(val slotId: Long?, val label: String, val hourStart: Long, val manual: Boolean)
    private var session: Session? = null

    /** After the user stops a scheduled clip, the timetable stays quiet until this time (the next clock hour). */
    private var holdUntil = 0L
    private var lastNoteAt = 0L

    /** When the recording state next changes (null: never), as of the last [reconcile]. Sets how long the safety net sleeps. */
    @Volatile private var nextWakeAt: Long? = null

    /** A class is due but nothing is recording (e.g. the microphone was refused): look again soon. */
    @Volatile private var retrySoon = false

    /** The alarm last armed and when, so an unchanged one isn't pushed to the system again on every check. */
    private var armedFor = 0L
    private var armedAt = 0L

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        EventLog.add(this, "Service created")
        recorder = Recorder(this)
        settings = SettingsStore(this)
        startInForeground()
        // Safety net: don't rely on the alarm alone. While this service is alive it re-checks the
        // timetable (reconcile is idempotent) at every moment the recording state can change, so a class
        // never starts late because an alarm was delayed, dropped or threw. Between those moments it
        // looks once a minute, and every 15 seconds while a class is due but not recording.
        lifecycleScope.launch {
            while (true) {
                delay(nextCheckDelay())
                runCatching { reconcile() }
                    .onFailure { EventLog.add(applicationContext, "Reconcile failed: ${it.javaClass.simpleName}: ${it.message}") }
            }
        }
        // Finish any clip a previous crash left as plaintext.
        lifecycleScope.launch {
            lock.withLock { ClipFinalizer.recoverOrphans(applicationContext, recorder.currentFile) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val action = intent?.action
        EventLog.add(this, "Service command: ${action?.substringAfterLast('.') ?: "restarted by system"}")
        // Starts that came through startForegroundService() must re-assert foreground.
        if (action == ACTION_ARM || action == ACTION_TEST || action == ACTION_TOGGLE) startInForeground()

        when (action) {
            ACTION_DISARM -> lifecycleScope.launch {
                lock.withLock {
                    // A clip the user started by hand is theirs to stop.
                    if (session?.manual == false) stopClip()
                    AlarmScheduler.cancel(applicationContext)
                    armedFor = 0L
                    if (session == null) stopSelf()
                }
            }
            ACTION_TOGGLE -> lifecycleScope.launch { toggleManual() }
            ACTION_TEST -> lifecycleScope.launch { runTest() }
            else -> lifecycleScope.launch { reconcile() } // ARM, RECONCILE, sticky restart
        }
        return START_STICKY
    }

    override fun onDestroy() {
        EventLog.add(this, "Service stopped")
        if (recorder.isRecording) stopClip()
        isRunning = false
        _status.value = RecorderStatus()
        super.onDestroy()
    }

    // --- core ---

    private suspend fun reconcile() = lock.withLock {
        val ctx = applicationContext
        if (!settings.armed.first()) {
            if (session?.manual == false) stopClip()
            AlarmScheduler.cancel(ctx)
            armedFor = 0L
            nextWakeAt = null
            retrySoon = false
            if (session == null) stopSelf()
            return@withLock
        }
        val dao = AppDatabase.get(ctx).scheduleDao()
        val slots = dao.enabledSlots()
        // Armed but with no class that could ever record: nothing to wait for, so don't sit in the background.
        // Adding a class in the app starts the service again.
        if (!RecordingPlan.hasAnyClass(slots)) {
            if (session?.manual == false) stopClip()
            AlarmScheduler.cancel(ctx)
            armedFor = 0L
            nextWakeAt = null
            retrySoon = false
            if (session == null) {
                EventLog.add(ctx, "No classes in the timetable; service not needed")
                stopSelf()
            }
            return@withLock
        }
        val skip = dao.skipDates().map { it.epochDay }.toSet()
        val now = System.currentTimeMillis()
        val active = if (now < holdUntil) null else RecordingPlan.activeAt(slots, skip, now)
        val current = session
        if (active != null && current == null && now - lastNoteAt > 60_000) {
            lastNoteAt = now
            EventLog.add(ctx, "Class due; starting (foreground=$inForeground)")
        }

        when {
            current?.manual == true -> Unit // a manual or test clip is ended by the user / its own timer
            active == null -> if (current != null) stopClip()
            else -> {
                val hour = RecordingPlan.hourStart(now)
                // New class, or a new clock hour: close the clip and start the next.
                if (current != null && (current.slotId != active.slot.id || current.hourStart != hour)) stopClip()
                if (session == null) {
                    startClip(Session(active.slot.id, active.slot.label.ifBlank { "Class" }, hour, manual = false))
                }
            }
        }
        val next = RecordingPlan.nextWake(slots, skip, now)
        nextWakeAt = next
        retrySoon = active != null && session == null
        when {
            next == null -> { AlarmScheduler.cancel(ctx); armedFor = 0L }
            // Unchanged: leave it. It is still re-armed now and then in case the system dropped it.
            next == armedFor && now - armedAt < REARM_MS -> Unit
            else -> { AlarmScheduler.scheduleAt(ctx, next); armedFor = next; armedAt = now }
        }
    }

    private fun nextCheckDelay() = RecordingPlan.checkDelay(retrySoon, nextWakeAt, System.currentTimeMillis())

    /**
     * The one record button. Idle: start a clip now. Recording: stop and save it.
     * Stopping a scheduled clip also pauses the timetable until the next clock
     * hour, so it isn't restarted a moment later; the next hourly cut picks it up.
     */
    private suspend fun toggleManual() {
        lock.withLock {
            val current = session
            if (current != null) {
                if (!current.manual) holdUntil = RecordingPlan.nextHour(System.currentTimeMillis())
                stopClip()
            } else {
                val now = System.currentTimeMillis()
                startClip(Session(null, "Manual recording", RecordingPlan.hourStart(now), manual = true))
            }
        }
        reconcile()
    }

    /** Records a short clip immediately so the user can verify capture on-device. */
    private suspend fun runTest() {
        val test = Session(null, "Test", RecordingPlan.hourStart(System.currentTimeMillis()), manual = true)
        lock.withLock {
            if (session != null) return // already recording something
            startClip(test)
        }
        delay(10_000)
        // Only end our own clip — the user may have stopped it and started another by hand.
        lock.withLock { if (session === test) stopClip() }
        reconcile()
    }

    private suspend fun startClip(next: Session) {
        // A service started from an alarm (or restarted by the system) may have missed
        // foreground status earlier; try again now before giving up.
        if (!inForeground) startInForeground()
        if (!inForeground) {
            Log.w(TAG, "Not in foreground; can't use the microphone")
            EventLog.add(applicationContext, "Cannot record: service lost microphone rights — open the app once")
            AlarmReceiver.showResumeNotification(applicationContext, next.label)
            return
        }
        val bitrate = settings.bitrateOnce()
        val file = RecordingFiles.newCaptureFile(applicationContext, System.currentTimeMillis())
        if (recorder.start(file, bitrate)) {
            session = next
            EventLog.add(applicationContext, "Recording started (class ${next.slotId ?: "test"})")
            _status.value = RecorderStatus(true, next.label, recorder.startedAtMillis, next.manual)
        } else {
            Log.e(TAG, "Recorder failed to start for ${next.label}")
            EventLog.add(applicationContext, "Recorder failed to start")
        }
    }

    /** Stops the current clip and hands it off to be encrypted and stored. */
    private fun stopClip() {
        val current = session ?: return
        session = null
        val startedAt = recorder.startedAtMillis
        val file = recorder.stop()
        val endedAt = System.currentTimeMillis()
        _status.value = RecorderStatus()
        EventLog.add(applicationContext, "Recording stopped (${(endedAt - startedAt) / 1000}s)")
        if (file != null) {
            // Runs in the app scope so it completes even if the service stops.
            StudyPlannerApp.appScope.launch {
                ClipFinalizer.finalize(applicationContext, file, startedAt, endedAt, current.label)
            }
        }
    }

    // --- foreground / notification ---

    private fun startInForeground() {
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(getString(R.string.recording_notification_text)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
            inForeground = true
        } catch (e: Exception) {
            // Thrown if we were restarted from the background and can no longer
            // claim the microphone type. The app must be reopened once.
            Log.e(TAG, "Could not start microphone foreground service", e)
            EventLog.add(this, "Could not start as microphone service: ${e.javaClass.simpleName}")
            inForeground = false
        }
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, StudyPlannerApp.CHANNEL_ID)
            .setContentTitle(getString(R.string.recording_notification_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val TAG = "TimetableService"
        private const val NOTIFICATION_ID = 1001
        private const val REARM_MS = 5 * 60_000L

        const val ACTION_ARM = "com.studyplanner.app.ARM"
        const val ACTION_DISARM = "com.studyplanner.app.DISARM"
        const val ACTION_RECONCILE = "com.studyplanner.app.RECONCILE"
        const val ACTION_TEST = "com.studyplanner.app.TEST"
        const val ACTION_TOGGLE = "com.studyplanner.app.TOGGLE"

        @Volatile var isRunning = false
            private set

        private val _status = MutableStateFlow(RecorderStatus())
        val status: StateFlow<RecorderStatus> = _status.asStateFlow()

        /** Starts (or refreshes) the service and reconciles. Call from the foreground. */
        fun arm(context: Context) =
            context.startForegroundService(intent(context, ACTION_ARM))

        fun disarm(context: Context) {
            if (isRunning) context.startService(intent(context, ACTION_DISARM))
        }

        /** Asks a running service to look at the timetable again (it stops itself if there's nothing left to record). */
        fun reconcileIfRunning(context: Context) {
            if (isRunning) context.startService(intent(context, ACTION_RECONCILE))
        }

        /** Start a manual clip, or stop and save the one in progress. Call from the foreground. */
        fun toggle(context: Context) =
            context.startForegroundService(intent(context, ACTION_TOGGLE))

        fun test(context: Context) =
            context.startForegroundService(intent(context, ACTION_TEST))

        fun intent(context: Context, action: String) =
            Intent(context, TimetableService::class.java).setAction(action)
    }
}
