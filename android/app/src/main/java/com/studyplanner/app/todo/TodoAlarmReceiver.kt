package com.studyplanner.app.todo

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.PowerManager
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.studyplanner.app.MainActivity
import com.studyplanner.app.R
import com.studyplanner.app.StudyPlannerApp
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.TodoTask
import com.studyplanner.app.recording.EventLog
import com.studyplanner.app.ui.clockText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A task's time has come: buzz the phone five times, then stay quiet. No sound is ever played; the
 * reminder notification only says which task it was (its channel vibrates as a backup).
 */
class TodoAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        val wakeLock = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "studyplanner:todo-buzz")
        runCatching { wakeLock.acquire(15_000) }
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val now = System.currentTimeMillis()
                val floor = maxOf(TodoAlarms.lastFired(app, now), now - TodoAlarms.STALE_AFTER_MS)
                val due = AppDatabase.get(app).todoDao().alarmTasks().mapNotNull { task ->
                    val occ = TodoSchedule.latestAtOrBefore(task, now + TodoAlarms.EARLY_SLACK_MS)
                    if (occ != null && occ > floor && !TodoSchedule.isDoneFor(task, occ)) task to occ else null
                }
                if (due.isNotEmpty()) {
                    TodoAlarms.markFired(app, due.maxOf { it.second })
                    EventLog.add(app, "Task alarm: ${due.size} due")
                    buzz(app)
                    due.forEach { (task, occ) -> notify(app, task, occ) }
                    // Keep the process awake until the buzzing has played out.
                    delay(VIBRATION_PATTERN.sum() + 500)
                }
                TodoAlarms.rescheduleAll(app)
            } finally {
                runCatching { if (wakeLock.isHeld) wakeLock.release() }
                pending.finish()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun buzz(context: Context) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        // Alarm usage so it still buzzes with the ringer on silent or vibrate.
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (!vibrator.hasVibrator()) {
            EventLog.add(context, "Task alarm: this phone reports no vibrator")
            return
        }
        runCatching { vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, -1), attrs) }
            .onFailure { EventLog.add(context, "Task alarm: vibrate failed (${it.javaClass.simpleName})") }
    }

    private fun notify(context: Context, task: TodoTask, occurrence: Long) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        // The lock screen only says "Reminder"; the task's own words show once the phone is unlocked.
        val generic = NotificationCompat.Builder(context, StudyPlannerApp.TODO_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.todo_public_title))
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .build()
        val n = NotificationCompat.Builder(context, StudyPlannerApp.TODO_CHANNEL_ID)
            .setContentTitle(task.title)
            .setContentText(clockText(occurrence))
            .setSmallIcon(R.drawable.ic_stat_timetable)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(generic)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_BASE + task.id.toInt(), n) }
    }

    companion object {
        const val ACTION_FIRE = "com.studyplanner.app.TODO_FIRE"
        private const val NOTIFICATION_BASE = 20_000

        /** Wait, then buzz, five times over: [delay, on, off, on, off, ...]. */
        val VIBRATION_PATTERN = longArrayOf(0, 450, 350, 450, 350, 450, 350, 450, 350, 450)
    }
}
