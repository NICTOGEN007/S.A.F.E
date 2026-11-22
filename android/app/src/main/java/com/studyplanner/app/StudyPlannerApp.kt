package com.studyplanner.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.crypto.MasterKeys
import com.studyplanner.app.data.SelfDestruct
import com.studyplanner.app.news.NewsWorker
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.recording.CleanupWorker
import com.studyplanner.app.todo.TodoAlarmReceiver
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.security.IntruderStore
import com.studyplanner.app.vault.VideoBuffer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class StudyPlannerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        MasterKeys.init()
        Vault.init(this)
        // A wipe that was cut short (process killed mid-way) is finished before anything else runs.
        if (SelfDestruct.isPending(this)) appScope.launch { SelfDestruct.execute(this@StudyPlannerApp); SelfDestruct.closeApp(this@StudyPlannerApp) }
        EventLog.logLastExit(this)
        EventLog.add(this, "App process started")
        // The wake word was removed in 0.3.1; drop what it left behind (its encrypted settings and AccessKey).
        File(filesDir, "wake.cfg").delete()
        File(filesDir, "wake.ppn").delete()
        createNotificationChannels()
        IntruderStore.load(this)
        // A recording decrypted to play (or downloaded to decrypt) is deleted when playback stops; one left behind by a
        // process that was killed mid-playback is deleted here.
        cacheDir.listFiles { f -> f.name.startsWith("play_") || f.name.startsWith("dl_") }?.forEach { it.delete() }
        // Android 10 only: a vault video cut off by a crash is encrypted into the vault now (see VideoBuffer).
        if (Vault.isSetup && !SelfDestruct.isPending(this)) appScope.launch { VideoBuffer.recoverLeftovers(this@StudyPlannerApp) }
        CleanupWorker.schedule(this)
        UploadWorker.schedulePeriodic(this)
        NewsWorker.schedule(this)
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Importance can't be lowered on an existing channel, so the quieter one has a new id.
        manager.deleteNotificationChannel("timetable")
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.recording_channel_name),
                // MIN keeps the mandatory service notification silent, collapsed and out of the status bar.
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = getString(R.string.recording_channel_desc)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ALERTS_CHANNEL_ID,
                getString(R.string.alerts_channel_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = getString(R.string.alerts_channel_desc) },
        )
        // Task alarms buzz the phone directly, and this channel buzzes too as a backup for phones that
        // block background vibration. No sound. A new id because a channel's vibration can't be changed.
        manager.deleteNotificationChannel("todo_reminders")
        manager.createNotificationChannel(
            NotificationChannel(
                TODO_CHANNEL_ID,
                getString(R.string.todo_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.todo_channel_desc)
                enableVibration(true)
                vibrationPattern = TodoAlarmReceiver.VIBRATION_PATTERN
                setSound(null, null)
                setShowBadge(false)
            },
        )
    }

    companion object {
        const val CHANNEL_ID = "timetable_quiet"
        const val ALERTS_CHANNEL_ID = "timetable_alerts"
        const val TODO_CHANNEL_ID = "todo_reminders_v2"

        /** Process-wide scope for work that must outlive a screen or service (e.g. encrypting a clip). */
        val appScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO +
                // Background work must never take the app down — least of all mid-wipe, when files vanish under it.
                CoroutineExceptionHandler { _, e -> Log.e("AppScope", "Background task failed", e) },
        )
    }
}
