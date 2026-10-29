package com.studyplanner.app.todo

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.studyplanner.app.data.AppDatabase

/**
 * Keeps one exact alarm armed for the soonest task alarm. When it fires, [TodoAlarmReceiver]
 * buzzes and calls [rescheduleAll] again, so the list rolls forward on its own.
 */
object TodoAlarms {

    private const val REQUEST_CODE = 4300
    private const val TAG = "TodoAlarms"
    private const val PREFS = "todo_alarms"
    private const val KEY_LAST_FIRED = "last_fired"

    /** Alarms may be delivered a little early; anything this close counts as due. */
    const val EARLY_SLACK_MS = 2_000L

    /** Occurrences older than this are dropped rather than buzzed for (phone was off, etc.). */
    const val STALE_AFTER_MS = 5 * 60_000L

    /** Re-reads the tasks and arms (or cancels) the next alarm. Call after any change. */
    suspend fun rescheduleAll(context: Context) {
        val tasks = AppDatabase.get(context).todoDao().alarmTasks()
        val now = System.currentTimeMillis()
        val after = maxOf(now, lastFired(context, now))
        val next = tasks.mapNotNull { TodoSchedule.nextAfter(it, after) }.minOrNull()
        if (next == null) cancel(context) else scheduleAt(context, next)
    }

    /** The newest occurrence already buzzed for, so a slightly early alarm can't buzz twice. */
    fun lastFired(context: Context, now: Long = System.currentTimeMillis()): Long {
        val saved = prefs(context).getLong(KEY_LAST_FIRED, 0L)
        return if (saved > now + 60_000L) 0L else saved // ignore a value from a clock that was set back
    }

    fun markFired(context: Context, occurrence: Long) {
        prefs(context).edit().putLong(KEY_LAST_FIRED, occurrence).apply()
    }

    private fun scheduleAt(context: Context, triggerAt: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm denied, using inexact", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancel(context: Context) {
        (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pendingIntent(context))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, TodoAlarmReceiver::class.java).setAction(TodoAlarmReceiver.ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
