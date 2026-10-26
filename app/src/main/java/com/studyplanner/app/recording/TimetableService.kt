package com.studyplanner.app.recording

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.crypto.FileCrypto
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.Recording
import com.studyplanner.app.data.SettingsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Persistent foreground service (microphone type) that stays alive while the
 * timetable is armed. Because Android forbids *starting* a microphone foreground
 * service from the background, we keep this one running continuously after the
 * user opens the app, and the alarms below only toggle recording within it.
 */
class TimetableService : LifecycleService() {

    private lateinit var recorder: Recorder
    private lateinit var settings: SettingsStore
    private var activeLabel: String? = null

    override fun onCreate() {
        super.onCreate()
        recorder = Recorder(this)
        settings = SettingsStore(this)
        startInForeground()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START_RECORDING -> beginRecording(intent.getStringExtra(EXTRA_LABEL))
            ACTION_STOP_RECORDING -> finishRecording()
            ACTION_TEST -> runTest()
            ACTION_DISARM -> {
                finishRecording()
                stopSelf()
            }
            // ACTION_ARM (or a sticky restart with null intent) just keeps us alive.
        }
        // Re-arm alarms on every delivery so a restart re-establishes the schedule.
        if (intent?.action != ACTION_DISARM) {
            lifecycleScope.launch { AlarmScheduler.rescheduleAll(applicationContext) }
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val notification = buildNotification(getString(R.string.recording_notification_text))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } catch (e: Exception) {
                // Thrown if we were restarted from the background and can no longer
                // claim the microphone type. The app must be reopened once.
                Log.e(TAG, "Could not start microphone foreground service", e)
                stopSelf()
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun beginRecording(label: String?) {
        if (recorder.isRecording) return
        activeLabel = label
        lifecycleScope.launch {
            val bitrate = settings.bitrateOnce()
            val file = recorder.start(recordingsDir(), bitrate)
            if (file != null) {
                updateNotification(getString(R.string.recording_in_progress))
            }
        }
    }

    private fun finishRecording() {
        if (!recorder.isRecording) return
        val startedAt = recorder.startedAtMillis
        val label = activeLabel ?: "Recording"
        val file = recorder.stop()
        updateNotification(getString(R.string.recording_notification_text))
        activeLabel = null
        if (file == null) return
        lifecycleScope.launch(Dispatchers.IO) {
            val duration = System.currentTimeMillis() - startedAt
            // Encrypt the raw clip with the master public key (no unlock needed),
            // then delete the plaintext. Only the .enc file is kept.
            val encFile = File(recordingsDir(), file.nameWithoutExtension + ".enc")
            val stored = try {
                FileCrypto.encrypt(file, encFile, Vault.encryptor())
                file.delete()
                encFile
            } catch (e: Exception) {
                Log.e(TAG, "Encryption failed, keeping plaintext clip", e)
                encFile.delete()
                file
            }
            AppDatabase.get(applicationContext).recordingDao().insert(
                Recording(
                    title = "$label · ${friendlyDate(startedAt)}",
                    filePath = stored.absolutePath,
                    startedAt = startedAt,
                    durationMs = duration,
                    sizeBytes = stored.length(),
                ),
            )
            // Push the encrypted clip to the cloud (no-op if no backend configured).
            com.studyplanner.app.cloud.UploadWorker.enqueue(applicationContext)
        }
    }

    /** Records a short clip immediately so the user can verify capture on-device. */
    private fun runTest() {
        beginRecording("Test")
        lifecycleScope.launch {
            delay(10_000)
            finishRecording()
        }
    }

    private fun recordingsDir() = File(filesDir, "recordings")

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

    private fun updateNotification(text: String) {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        mgr.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun friendlyDate(millis: Long): String {
        val fmt = java.text.SimpleDateFormat("d MMM, h:mm a", java.util.Locale.getDefault())
        return fmt.format(java.util.Date(millis))
    }

    companion object {
        private const val TAG = "TimetableService"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_ARM = "com.studyplanner.app.ARM"
        const val ACTION_DISARM = "com.studyplanner.app.DISARM"
        const val ACTION_START_RECORDING = "com.studyplanner.app.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.studyplanner.app.STOP_RECORDING"
        const val ACTION_TEST = "com.studyplanner.app.TEST"
        const val EXTRA_LABEL = "label"

        fun arm(context: Context) =
            context.startForegroundService(intent(context, ACTION_ARM))

        fun disarm(context: Context) =
            context.startService(intent(context, ACTION_DISARM))

        fun test(context: Context) =
            context.startForegroundService(intent(context, ACTION_TEST))

        fun intent(context: Context, action: String) =
            Intent(context, TimetableService::class.java).setAction(action)
    }
}
