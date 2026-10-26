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
import com.studyplanner.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * After a reboot (or an app update) the microphone foreground service cannot be
 * started from the background, so recording can't resume silently. If the
 * timetable is armed we post a reminder to open the app once, and re-arm the
 * wake alarm so a class that starts before then still gets a tap-to-resume nudge.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val app = context.applicationContext
        EventLog.add(app, "Phone restarted or app updated")
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (!SettingsStore(app).armed.first()) return@launch
                AlarmScheduler.rescheduleAll(app)
                showReopen(app)
            } finally {
                pending.finish()
            }
        }
    }

    private fun showReopen(context: Context) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, StudyPlannerApp.ALERTS_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.reopen_title))
            .setContentText(context.getString(R.string.reopen_text))
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(REOPEN_ID, notification) }
    }

    companion object {
        private const val REOPEN_ID = 1002
    }
}
