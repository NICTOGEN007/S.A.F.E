package com.studyplanner.app.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.studyplanner.app.data.AppDatabase

/**
 * Keeps exactly one exact alarm armed: the next moment the recording state can
 * change (a class start/end, or the next hourly cut while in class). When it
 * fires, [AlarmReceiver] asks the service to reconcile and this re-arms the
 * following wake — so the timetable rolls forward on its own.
 */
object AlarmScheduler {

    private const val REQUEST_CODE = 4200
    private const val TAG = "AlarmScheduler"

    /** Computes the next wake from the real timetable and arms it. */
    suspend fun rescheduleAll(context: Context) {
        val dao = AppDatabase.get(context).scheduleDao()
        val slots = dao.enabledSlots()
        val skip = dao.skipDates().map { it.epochDay }.toSet()
        val next = RecordingPlan.nextWake(slots, skip, System.currentTimeMillis())
        if (next == null) cancel(context) else scheduleAt(context, next)
    }

    fun scheduleAt(context: Context, triggerAt: Long) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context)
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        } catch (e: SecurityException) {
            // Exact-alarm permission revoked; fall back to an inexact alarm.
            Log.w(TAG, "Exact alarm denied, using inexact", e)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_WAKE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
