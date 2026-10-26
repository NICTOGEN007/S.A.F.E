package com.studyplanner.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.studyplanner.app.crypto.MasterKeys
import com.studyplanner.app.crypto.Vault
import com.studyplanner.app.cloud.LockdownCheckWorker
import com.studyplanner.app.cloud.UploadWorker
import com.studyplanner.app.recording.CleanupWorker

class StudyPlannerApp : Application() {

    override fun onCreate() {
        super.onCreate()
        MasterKeys.init()
        Vault.init(this)
        createNotificationChannel()
        CleanupWorker.schedule(this)
        UploadWorker.schedulePeriodic(this)
        LockdownCheckWorker.schedule(this)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.recording_channel_name),
            // LOW keeps the persistent notification quiet and collapsed.
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.recording_channel_desc)
            setShowBadge(false)
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "timetable"
    }
}
