package com.studyplanner.app.recording

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Fires whenever the recording state may need to change. It only asks the
 * already-running [TimetableService] (which holds the microphone grant) to
 * reconcile — it never tries to start a microphone service itself, which
 * Android forbids from the background.
 *
 * If the service isn't running (killed by the system, or the phone rebooted and
 * the app hasn't been opened), it can't record, so it posts a tap-to-resume
 * notification for any class that should be recording right now.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        EventLog.add(app, "Alarm fired; service ${if (TimetableService.isRunning) "running" else "NOT running"}")
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Always ask the service, even if it isn't running: an exact alarm
                // briefly lets the app start a service from the background, and a
                // killed/swiped-away app is the usual reason a class goes unrecorded.
                // If the system refuses, fall back to the tap-to-resume nudge.
                val reached = runCatching {
                    app.startService(TimetableService.intent(app, TimetableService.ACTION_RECONCILE))
                }.onFailure { Log.e(TAG, "Could not reach service", it) }.isSuccess
                if (!reached) notifyIfMissing(app)
                AlarmScheduler.rescheduleAll(app)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun notifyIfMissing(context: Context) {
        if (!SettingsStore(context).armed.first()) return
        val dao = AppDatabase.get(context).scheduleDao()
        val active = RecordingPlan.activeAt(
            dao.enabledSlots(),
            dao.skipDates().map { it.epochDay }.toSet(),
            System.currentTimeMillis(),
        ) ?: return
        showResumeNotification(context, active.slot.label)
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        const val ACTION_WAKE = "com.studyplanner.app.WAKE"
        private const val RESUME_ID = 1003

        fun showResumeNotification(context: Context, label: String) {
            if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(context, StudyPlannerApp.ALERTS_CHANNEL_ID)
                .setContentTitle(context.getString(R.string.resume_title))
                .setContentText(context.getString(R.string.resume_text, label.ifBlank { "Class" }))
                .setSmallIcon(R.drawable.ic_stat_timetable)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(RESUME_ID, n) }
        }
    }
}
