package com.studyplanner.app.recording

import com.studyplanner.app.data.ScheduleSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class RecordingPlanTest {

    private val utc = ZoneId.of("UTC")
    private val weekdays = 0b0011111

    // 2026-10-26 is a Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0, second: Int = 0): Long =
        LocalDateTime.of(2026, 10, day, hour, minute, second).atZone(utc).toInstant().toEpochMilli()

    private fun slot(startH: Int, endH: Int, id: Long = 1, days: Int = weekdays, enabled: Boolean = true, endMin: Int = 0) =
        ScheduleSlot(id = id, label = "c$id", daysMask = days, startMinute = startH * 60, endMinute = endH * 60 + endMin, enabled = enabled)

    private fun active(slots: List<ScheduleSlot>, now: Long, skip: Set<Long> = emptySet()) =
        RecordingPlan.activeAt(slots, skip, now, utc)

    // --- activeAt ---

    @Test fun active_inside_the_window_only() {
        val s = listOf(slot(9, 17))
        assertNotNull(active(s, at(26, 12)))
        assertNull(active(s, at(26, 8, 59, 59)))
        assertNotNull(active(s, at(26, 9)))         // start is inclusive
        assertNull(active(s, at(26, 17)))           // end is exclusive
    }

    @Test fun saving_a_class_that_is_already_running_counts_as_active() {
        // The reported bug: you set 9–5 at 10:30 and nothing recorded until next time.
        val a = active(listOf(slot(9, 17)), at(26, 10, 30))!!
        assertEquals(at(26, 9), a.windowStart)
        assertEquals(at(26, 17), a.windowEnd)
    }

    @Test fun midnight_start_is_active_at_exactly_midnight_but_not_the_evening_before() {
        val s = listOf(slot(0, 12))
        assertNull(active(s, at(26, 23, 50)))        // Monday 11:50 PM: the Monday window is over
        assertNotNull(active(s, at(27, 0)))          // Tuesday 12:00 AM: it has begun
        assertNotNull(active(s, at(27, 0, 0, 1)))
    }

    @Test fun inactive_on_unselected_days_disabled_slots_and_skip_dates() {
        assertNull(active(listOf(slot(9, 17)), at(31, 12)))                         // Saturday
        assertNull(active(listOf(slot(9, 17, enabled = false)), at(26, 12)))
        val mondaySkipped = setOf(LocalDate.of(2026, 10, 26).toEpochDay())
        assertNull(active(listOf(slot(9, 17)), at(26, 12), mondaySkipped))
        assertNotNull(active(listOf(slot(9, 17)), at(27, 12), mondaySkipped))
    }

    // --- hour boundaries ---

    @Test fun hour_boundaries() {
        assertEquals(at(26, 10), RecordingPlan.hourStart(at(26, 10, 59, 59), utc))
        assertEquals(at(26, 11), RecordingPlan.nextHour(at(26, 10, 0), utc))
        assertEquals(at(26, 11), RecordingPlan.nextHour(at(26, 10, 59), utc))
    }

    // --- nextWake ---

    @Test fun inside_a_class_the_next_wake_is_the_next_hour() {
        assertEquals(at(26, 11), RecordingPlan.nextWake(listOf(slot(9, 17)), emptySet(), at(26, 10, 20), utc))
    }

    @Test fun inside_a_class_the_end_wins_if_it_comes_before_the_next_hour() {
        val s = listOf(slot(9, 16, endMin = 30)) // ends 16:30
        assertEquals(at(26, 16, 30), RecordingPlan.nextWake(s, emptySet(), at(26, 16, 10), utc))
    }

    @Test fun outside_a_class_the_next_wake_is_the_next_start() {
        assertEquals(at(27, 9), RecordingPlan.nextWake(listOf(slot(9, 17)), emptySet(), at(26, 18), utc))
    }

    @Test fun friday_evening_wakes_on_monday() {
        // 2026-10-30 is a Friday; the next class is Monday 2 November.
        val monday = LocalDateTime.of(2026, 11, 2, 9, 0).atZone(utc).toInstant().toEpochMilli()
        assertEquals(monday, RecordingPlan.nextWake(listOf(slot(9, 17)), emptySet(), at(30, 18), utc))
    }

    @Test fun skip_dates_are_stepped_over() {
        val tuesdaySkipped = setOf(LocalDate.of(2026, 10, 27).toEpochDay())
        assertEquals(at(28, 9), RecordingPlan.nextWake(listOf(slot(9, 17)), tuesdaySkipped, at(26, 18), utc))
    }

    @Test fun the_service_only_has_something_to_wait_for_with_a_class_that_can_run() {
        assertEquals(false, RecordingPlan.hasAnyClass(emptyList()))
        assertEquals(false, RecordingPlan.hasAnyClass(listOf(slot(9, 10, enabled = false))))
        assertEquals(false, RecordingPlan.hasAnyClass(listOf(slot(9, 10, days = 0)))) // no weekday ticked
        assertEquals(true, RecordingPlan.hasAnyClass(listOf(slot(9, 10, enabled = false), slot(11, 12, id = 2))))
    }

    @Test fun no_enabled_classes_means_no_wake() {
        assertNull(RecordingPlan.nextWake(listOf(slot(9, 17, enabled = false)), emptySet(), at(26, 10), utc))
        assertNull(RecordingPlan.nextWake(emptyList(), emptySet(), at(26, 10), utc))
    }

    @Test fun nextStart_picks_the_earliest_class() {
        val s = listOf(slot(14, 15, id = 2), slot(11, 12, id = 1))
        val (picked, whenMs) = RecordingPlan.nextStart(s, emptySet(), at(26, 8), utc)!!
        assertEquals(1L, picked.id)
        assertEquals(at(26, 11), whenMs)
    }

    // --- file layout ---

    @Test fun clip_start_is_recovered_from_its_path() {
        assertEquals(at(27, 9), RecordingFiles.startFromPath(File("/r/2026-10-27/090000.enc"), utc))
        assertEquals(at(27, 9, 5, 7), RecordingFiles.startFromPath(File("/r/2026-10-27/090507_2.aac"), utc))
        assertNull(RecordingFiles.startFromPath(File("/r/not-a-date/090000.aac"), utc))
    }

    // --- how long the service's safety net sleeps ---

    private val t0 = 1_800_000_000_000L
    private val sec = 1_000L

    @Test fun safetyNetSleepsUntilTheNextChangeButNeverMoreThanAMinute() {
        assertEquals(60 * sec, RecordingPlan.checkDelay(false, t0 + 40 * 60 * sec, t0))
        assertEquals(60 * sec, RecordingPlan.checkDelay(false, null, t0)) // nothing scheduled: just a slow look
        assertEquals(20 * sec, RecordingPlan.checkDelay(false, t0 + 20 * sec, t0))
    }

    @Test fun safetyNetLooksAtTheMomentAClassIsDueSoALateAlarmCostsNothing() {
        assertEquals(1 * sec, RecordingPlan.checkDelay(false, t0 + 200, t0)) // never a busy loop
        assertEquals(1 * sec, RecordingPlan.checkDelay(false, t0 - 5 * sec, t0)) // already past
    }

    @Test fun safetyNetRetriesQuicklyWhileAClassIsDueButNotRecording() {
        assertEquals(15 * sec, RecordingPlan.checkDelay(true, t0 + 40 * 60 * sec, t0))
        assertEquals(15 * sec, RecordingPlan.checkDelay(true, null, t0))
    }
}
