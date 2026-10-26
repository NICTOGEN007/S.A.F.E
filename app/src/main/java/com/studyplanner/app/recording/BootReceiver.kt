package com.studyplanner.app.recording

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp

/**
 * After a reboot (or an app update) the microphone foreground service cannot be
 * started from the background, so we can't silently resume recording. Instead we
 * post a reminder asking the user to open the app once, which re-arms everything.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(context, StudyPlannerApp.CHANNEL_ID)
                .setContentTitle(context.getString(R.string.reopen_title))
                .setContentText(context.getString(R.string.reopen_text))
                .setSmallIcon(R.drawable.ic_stat_timetable)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(REOPEN_ID, notification)
        }
    }

    companion object {
        private const val REOPEN_ID = 1002
    }
}
