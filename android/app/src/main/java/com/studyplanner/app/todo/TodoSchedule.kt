package com.studyplanner.app.todo

import com.studyplanner.app.data.TodoTask
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Pure maths for when a task's alarm falls. Times are epoch millis in [zone]. */
object TodoSchedule {

    private fun LocalDate.hasDay(mask: Int) = (mask shr (dayOfWeek.value - 1)) and 1 == 1

    private fun at(date: LocalDate, minuteOfDay: Int, zone: ZoneId): Long =
        date.atTime(LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)).atZone(zone).toInstant().toEpochMilli()

    /** The task's occurrence on [date], or null if it doesn't fall on that day. */
    fun occurrenceOn(task: TodoTask, date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val runs = if (task.repeating) date.hasDay(task.daysMask) else date.toEpochDay() == task.dateEpochDay
        return if (runs) at(date, task.minuteOfDay, zone) else null
    }

    /** Whether the occurrence at [occurrence] has already been ticked off. */
    fun isDoneFor(task: TodoTask, occurrence: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        if (task.repeating) task.doneOn == dayOf(occurrence, zone).toEpochDay() else task.doneOn >= 0

    /** First undone occurrence strictly after [after], or null (a finished or past one-time task). */
    fun nextAfter(task: TodoTask, after: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val first = dayOf(after, zone)
        // A week plus one day covers every weekday, including today's slot having already passed.
        for (i in 0L..(if (task.repeating) 7L else 0L)) {
            val date = if (task.repeating) first.plusDays(i) else LocalDate.ofEpochDay(task.dateEpochDay)
            val occ = occurrenceOn(task, date, zone) ?: continue
            if (occ > after && !isDoneFor(task, occ, zone)) return occ
        }
        return null
    }

    /** Most recent occurrence at or before [at] (done or not), or null. */
    fun latestAtOrBefore(task: TodoTask, at: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val last = dayOf(at, zone)
        for (i in 0L..(if (task.repeating) 7L else 0L)) {
            val date = if (task.repeating) last.minusDays(i) else LocalDate.ofEpochDay(task.dateEpochDay)
            val occ = occurrenceOn(task, date, zone) ?: continue
            if (occ <= at) return occ
        }
        return null
    }

    private fun dayOf(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}
