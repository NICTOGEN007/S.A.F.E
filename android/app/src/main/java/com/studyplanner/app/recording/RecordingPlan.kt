package com.studyplanner.app.recording

import com.studyplanner.app.data.ScheduleSlot
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Pure scheduling logic: given the timetable, what should be recording at a
 * moment, and when must the app next wake to re-check. Recordings are cut at
 * every clock hour, so inside a class the next wake is the next hour boundary
 * (or the class end, whichever comes first).
 */
object RecordingPlan {

    /** The class window containing a moment. */
    data class Active(val slot: ScheduleSlot, val windowStart: Long, val windowEnd: Long)

    fun activeAt(
        slots: List<ScheduleSlot>,
        skipEpochDays: Set<Long>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Active? {
        val date = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (date.toEpochDay() in skipEpochDays) return null
        return slots
            .filter { it.enabled && TimeUtil.dayEnabled(it, date) }
            .sortedBy { it.startMinute }
            .firstNotNullOfOrNull { slot ->
                val start = date.atTime(minuteToTime(slot.startMinute)).atZone(zone).toInstant().toEpochMilli()
                val end = date.atTime(minuteToTime(slot.endMinute)).atZone(zone).toInstant().toEpochMilli()
                if (now in start until end) Active(slot, start, end) else null
            }
    }

    /**
     * True if the timetable has any class that can ever record: switched on and set for at least one weekday. With
     * none, the recording service has nothing to wait for and doesn't run. Skipped dates don't count against a class,
     * since a long holiday ends and the class comes back.
     */
    fun hasAnyClass(slots: List<ScheduleSlot>): Boolean = slots.any { it.enabled && it.daysMask != 0 }

    /** Start of the clock hour containing [now]. */
    fun hourStart(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
            .truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()

    /** Start of the next clock hour after [now]. */
    fun nextHour(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone)
            .truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()

    /**
     * The earliest moment after [now] at which the recording state can change:
     * any class start or end, or — while inside a class — the next hour cut.
     */
    fun nextWake(
        slots: List<ScheduleSlot>,
        skipEpochDays: Set<Long>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        val candidates = mutableListOf<Long>()
        for (slot in slots.filter { it.enabled }) {
            TimeUtil.nextOccurrence(slot, slot.startMinute, now, skipEpochDays, zone)?.let(candidates::add)
            TimeUtil.nextOccurrence(slot, slot.endMinute, now, skipEpochDays, zone)?.let(candidates::add)
        }
        activeAt(slots, skipEpochDays, now, zone)?.let { active ->
            candidates += minOf(active.windowEnd, nextHour(now, zone))
        }
        return candidates.minOrNull()
    }

    const val RETRY_MS = 15_000L
    const val IDLE_TICK_MS = 60_000L
    const val MIN_TICK_MS = 1_000L

    /**
     * How long the service's safety net sleeps before looking at the timetable again: until [nextWake] (so a class
     * starts on time even if its alarm doesn't), but never more than a minute (a clock change can move things);
     * and a short [RETRY_MS] while a class is due but nothing is recording ([retrySoon]).
     */
    fun checkDelay(retrySoon: Boolean, nextWake: Long?, now: Long): Long {
        if (retrySoon) return RETRY_MS
        val due = nextWake ?: return IDLE_TICK_MS
        return (due - now).coerceIn(MIN_TICK_MS, IDLE_TICK_MS)
    }

    /** The next class start after [now], for showing "Next class" in the UI. */
    fun nextStart(
        slots: List<ScheduleSlot>,
        skipEpochDays: Set<Long>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Pair<ScheduleSlot, Long>? =
        slots.filter { it.enabled }
            .mapNotNull { s -> TimeUtil.nextOccurrence(s, s.startMinute, now, skipEpochDays, zone)?.let { s to it } }
            .minByOrNull { it.second }

    private fun minuteToTime(minute: Int): LocalTime =
        if (minute >= 24 * 60) LocalTime.MAX else LocalTime.of(minute / 60, minute % 60)
}
