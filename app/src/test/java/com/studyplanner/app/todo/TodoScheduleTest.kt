package com.studyplanner.app.todo

import com.studyplanner.app.data.TodoTask
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class TodoScheduleTest {
    private val zone = ZoneId.of("Europe/London")

    private fun millis(date: String, hour: Int, minute: Int = 0) =
        LocalDateTime.of(LocalDate.parse(date), java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    // 2026-10-26 is a Monday.
    private val monWedFri = 0b0010101
    private fun weekly(minute: Int, mask: Int = monWedFri, doneOn: Long = -1) =
        TodoTask(id = 1, title = "t", minuteOfDay = minute, daysMask = mask, doneOn = doneOn)

    private fun once(date: String, minute: Int, doneOn: Long = -1) =
        TodoTask(id = 2, title = "t", minuteOfDay = minute, dateEpochDay = LocalDate.parse(date).toEpochDay(), doneOn = doneOn)

    @Test fun weeklyLaterTodayFiresToday() {
        val next = TodoSchedule.nextAfter(weekly(9 * 60), millis("2026-10-26", 8), zone)
        assertEquals(millis("2026-10-26", 9), next)
    }

    @Test fun weeklyAfterTodaysTimeRollsToNextMarkedDay() {
        val next = TodoSchedule.nextAfter(weekly(9 * 60), millis("2026-10-26", 9, 30), zone)
        assertEquals(millis("2026-10-28", 9), next) // Wednesday
    }

    @Test fun weeklyWithOneDayComesRoundNextWeek() {
        val monOnly = weekly(9 * 60, mask = 0b0000001)
        assertEquals(millis("2026-11-02", 9), TodoSchedule.nextAfter(monOnly, millis("2026-10-26", 10), zone))
    }

    @Test fun tickedOffWeeklySkipsOnlyThatDay() {
        val doneToday = weekly(9 * 60, doneOn = LocalDate.parse("2026-10-26").toEpochDay())
        assertEquals(millis("2026-10-28", 9), TodoSchedule.nextAfter(doneToday, millis("2026-10-26", 8), zone))
    }

    @Test fun oneTimeFiresOnceThenNever() {
        val t = once("2026-10-30", 18 * 60 + 30)
        assertEquals(millis("2026-10-30", 18, 30), TodoSchedule.nextAfter(t, millis("2026-10-26", 8), zone))
        assertNull(TodoSchedule.nextAfter(t, millis("2026-10-30", 19), zone))
    }

    @Test fun doneOneTimeNeverFires() {
        val t = once("2026-10-30", 9 * 60, doneOn = 1)
        assertNull(TodoSchedule.nextAfter(t, millis("2026-10-26", 8), zone))
    }

    @Test fun latestAtOrBeforeFindsTheOccurrenceJustPassed() {
        val t = weekly(9 * 60)
        assertEquals(millis("2026-10-26", 9), TodoSchedule.latestAtOrBefore(t, millis("2026-10-26", 9), zone))
        assertEquals(millis("2026-10-26", 9), TodoSchedule.latestAtOrBefore(t, millis("2026-10-27", 12), zone)) // Tue: Monday's
        assertNull(TodoSchedule.latestAtOrBefore(once("2026-10-30", 9 * 60), millis("2026-10-26", 8), zone))
    }

    @Test fun isDoneForIsPerDayForWeekly() {
        val t = weekly(9 * 60, doneOn = LocalDate.parse("2026-10-26").toEpochDay())
        assertTrue(TodoSchedule.isDoneFor(t, millis("2026-10-26", 9), zone))
        assertFalse(TodoSchedule.isDoneFor(t, millis("2026-10-28", 9), zone))
    }

    @Test fun vibrationIsFiveBuzzes() {
        val buzzes = TodoAlarmReceiver.VIBRATION_PATTERN.filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals(5, buzzes.size)
    }
}
