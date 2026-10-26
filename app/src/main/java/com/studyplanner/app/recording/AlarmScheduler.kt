package com.studyplanner.app.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.data.ScheduleSlot

/**
 * Schedules exact alarms at the start and end of every enabled class slot.
 * On each fire the receiver reschedules, so the timetable rolls forward
 * week over week without a persistent in-memory timer.
 */
object AlarmScheduler {

    suspend fun rescheduleAll(context: Context) {
        val db = AppDatabase.get(context)
        val slots = db.scheduleDao().enabledSlots()
        val skip = db.scheduleDao().skipDates().map { it.epochDay }.toSet()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = System.currentTimeMillis()

        for (slot in slots) {
            scheduleEdge(context, am, slot, isStart = true, now = now, skip = skip)
            scheduleEdge(context, am, slot, isStart = false, now = now, skip = skip)
        }
    }

    private fun scheduleEdge(
        context: Context,
        am: AlarmManager,
        slot: ScheduleSlot,
        isStart: Boolean,
        now: Long,
        skip: Set<Long>,
    ) {
        val minute = if (isStart) slot.startMinute else slot.endMinute
        val triggerAt = TimeUtil.nextOccurrence(slot, minute, now, skip) ?: return
        val pi = pendingIntent(context, slot, isStart)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (e: SecurityException) {
            // Exact-alarm permission revoked; fall back to an inexact alarm.
            Log.w(TAG, "Exact alarm denied, using inexact", e)
            am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    private fun pendingIntent(context: Context, slot: ScheduleSlot, isStart: Boolean): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = if (isStart) AlarmReceiver.ACTION_SLOT_START else AlarmReceiver.ACTION_SLOT_END
            putExtra(AlarmReceiver.EXTRA_SLOT_ID, slot.id)
            putExtra(AlarmReceiver.EXTRA_LABEL, slot.label)
        }
        // Unique request code per (slot, edge) so the two alarms don't collide.
        val requestCode = (slot.id.toInt() shl 1) or (if (isStart) 0 else 1)
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private const val TAG = "AlarmScheduler"
}
