package com.studyplanner.app.recording

import com.studyplanner.app.data.ScheduleSlot
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Helpers for turning a [ScheduleSlot] into concrete alarm instants. */
object TimeUtil {

    fun dayEnabled(slot: ScheduleSlot, date: LocalDate): Boolean {
        val bit = date.dayOfWeek.value - 1 // Mon=0 .. Sun=6
        return (slot.daysMask shr bit) and 1 == 1
    }

    /**
     * Next epoch-milli instant at [minuteOfDay] on a day this slot runs, strictly
     * after [afterMillis], skipping any date in [skipEpochDays]. Searches up to two
     * weeks ahead; returns null if the slot never runs.
     */
    fun nextOccurrence(
        slot: ScheduleSlot,
        minuteOfDay: Int,
        afterMillis: Long,
        skipEpochDays: Set<Long>,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        if (slot.daysMask == 0) return null
        val after = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(afterMillis), zone,
        )
        var date = after.toLocalDate()
        repeat(15) {
            if (dayEnabled(slot, date) && date.toEpochDay() !in skipEpochDays) {
                val candidate = LocalDateTime.of(date, LocalTime.of(minuteOfDay / 60, minuteOfDay % 60))
                val millis = candidate.atZone(zone).toInstant().toEpochMilli()
                if (millis > afterMillis) return millis
            }
            date = date.plusDays(1)
        }
        return null
    }
}
