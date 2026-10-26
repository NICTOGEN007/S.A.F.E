package com.studyplanner.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.studyplanner.app.cloud.LockdownCheckWorker
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.crypto.MasterKeys
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.recording.CleanupWorker
import com.studyplanner.app.recording.EventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class StudyPlannerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        MasterKeys.init()
        Vault.init(this)
        EventLog.logLastExit(this)
        EventLog.add(this, "App process started")
        createNotificationChannels()
        CleanupWorker.schedule(this)
        UploadWorker.schedulePeriodic(this)
        LockdownCheckWorker.schedule(this)
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.recording_channel_name),
                // LOW keeps the persistent notification quiet and collapsed.
                NotificationManager.IMPORTANCE_LOW,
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
    }

    companion object {
        const val CHANNEL_ID = "timetable"
        const val ALERTS_CHANNEL_ID = "timetable_alerts"

        /** Process-wide scope for work that must outlive a screen or service (e.g. encrypting a clip). */
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
