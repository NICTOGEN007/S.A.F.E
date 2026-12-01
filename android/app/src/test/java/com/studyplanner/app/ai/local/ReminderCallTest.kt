package com.studyplanner.app.ai.local

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clock for every test: Friday 27 November 2026, 10:00. */
private val NOW = LocalDateTime.of(2026, 11, 27, 10, 0)
private val TODAY = NOW.toLocalDate()

private fun call(vararg args: Pair<String, Any?>, name: String = "create_reminder") = FunctionCall(name, mapOf(*args))

class ResolveDateTest {
    private fun resolve(text: String, minuteOfDay: Int = 18 * 60) = ReminderParser.resolveDate(text, minuteOfDay, NOW)

    @Test fun today() = assertEquals(TODAY, resolve("today"))
    @Test fun tomorrow() = assertEquals(TODAY.plusDays(1), resolve("tomorrow"))
    @Test fun dayAfterTomorrow() = assertEquals(TODAY.plusDays(2), resolve("day after tomorrow"))
    @Test fun isoDate() = assertEquals(LocalDate.of(2026, 12, 25), resolve("2026-12-25"))

    @Test fun aWeekdayNameIsTheNextOne() {
        assertEquals(LocalDate.of(2026, 11, 30), resolve("monday"))
        assertEquals(LocalDate.of(2026, 12, 3), resolve("thursday"))
        assertEquals(LocalDate.of(2026, 11, 28), resolve("Saturday"))
        assertEquals(LocalDate.of(2026, 11, 29), resolve(" sun "))
    }

    @Test fun todayCountsForItsOwnWeekdayOnlyIfTheTimeHasNotPassed() {
        assertEquals(TODAY, resolve("friday", minuteOfDay = 18 * 60))
        assertEquals(TODAY.plusDays(7), resolve("friday", minuteOfDay = 9 * 60))
        assertEquals(TODAY.plusDays(7), resolve("next friday", minuteOfDay = 18 * 60))
    }

    @Test fun caseAndSpacingAreForgiven() {
        assertEquals(TODAY.plusDays(1), resolve("  Tomorrow. "))
        assertEquals(LocalDate.of(2026, 11, 30), resolve("MON"))
    }

    @Test fun unreadableDatesGiveNull() {
        assertNull(resolve(""))
        assertNull(resolve("soon"))
        assertNull(resolve("2026-13-40"))
        assertNull(resolve("next month"))
        assertNull(resolve("31/2"))
        assertNull(resolve("yesterday"))
    }

    @Test fun dayAndMonthAsTheyAreSaid() {
        assertEquals(LocalDate.of(2027, 4, 20), resolve("20/4")) // already passed this year: the next one
        assertEquals(LocalDate.of(2026, 12, 25), resolve("dec 25"))
        assertEquals(LocalDate.of(2027, 3, 3), resolve("march 3rd"))
        assertEquals(LocalDate.of(2027, 5, 4), resolve("4th of may"))
        assertEquals(LocalDate.of(2026, 12, 26), resolve("26/12/2026"))
        assertEquals(LocalDate.of(2026, 12, 15), resolve("the 15th"))
    }
}

/** The phrase fixture shared with the Python normalizer (`training/functiongemma/phrases.py`): the two must agree. */
class PhraseFixtureTest {
    private val fixture = JSONObject(javaClass.getResource("/ai/phrases.json")!!.readText())
    private val now = LocalDateTime.parse(fixture.getString("dateNow"))
    private val defaultMinute = fixture.getInt("defaultMinute")

    @Test fun nowIsTheFixedFriday() = assertEquals(NOW.withSecond(0), now)

    @Test fun everyTimePhraseReadsAsExpected() {
        val rows = fixture.getJSONArray("times")
        assertTrue(rows.length() > 50)
        val wrong = ArrayList<String>()
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            val got = ReminderParser.parseTimePhrase(o.getString("phrase"))?.let { "%02d:%02d".format(it / 60, it % 60) }
            val want = if (o.isNull("expect")) null else o.getString("expect")
            if (got != want) wrong += "'${o.getString("phrase")}' -> $got, want $want"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun everyDatePhraseReadsAsExpected() {
        val rows = fixture.getJSONArray("dates")
        assertTrue(rows.length() > 50)
        val wrong = ArrayList<String>()
        for (i in 0 until rows.length()) {
            val o = rows.getJSONObject(i)
            val got = ReminderParser.resolveDate(o.getString("phrase"), o.optInt("minute", defaultMinute), now)?.toString()
            val want = if (o.isNull("expect")) null else o.getString("expect")
            if (got != want) wrong += "'${o.getString("phrase")}' -> $got, want $want"
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }
}

class ReminderCallTest {

    private fun reminder(vararg args: Pair<String, Any?>) = ReminderCall.toReminder(call(*args), NOW)

    @Test fun aOneTimeReminderWithADateWord() {
        val r = reminder("title" to "call mum", "time" to "18:00", "date" to "tomorrow")!!
        assertEquals("Call mum", r.title)
        assertEquals(18 * 60, r.minuteOfDay)
        assertEquals(TODAY.plusDays(1).toEpochDay(), r.dateEpochDay)
        assertFalse(r.repeating)
    }

    @Test fun eachDateFormGivesItsDay() {
        fun day(date: String) = reminder("title" to "Gym", "time" to "18:00", "date" to date)!!.dateEpochDay
        assertEquals(TODAY.toEpochDay(), day("today"))
        assertEquals(TODAY.plusDays(1).toEpochDay(), day("tomorrow"))
        assertEquals(LocalDate.of(2026, 12, 2).toEpochDay(), day("wednesday"))
        assertEquals(LocalDate.of(2026, 12, 25).toEpochDay(), day("2026-12-25"))
    }

    @Test fun noDateMeansTheNextTimeThatClockTimeComes() {
        assertEquals(TODAY.toEpochDay(), reminder("title" to "Gym", "time" to "18:00")!!.dateEpochDay)
        assertEquals(TODAY.plusDays(1).toEpochDay(), reminder("title" to "Gym", "time" to "08:00")!!.dateEpochDay)
    }

    @Test fun repeatDaysMakeItRepeat() {
        val r = reminder("title" to "Vitamins", "time" to "07:30", "repeat_days" to listOf("mon", "thu"))!!
        assertTrue(r.repeating)
        assertEquals(0b0001001, r.daysMask)
        assertEquals(0L, r.dateEpochDay)
        assertEquals(7 * 60 + 30, r.minuteOfDay)
    }

    @Test fun repeatDaysMayBeLongNamesOrOneString() {
        assertEquals(0b0000011, reminder("title" to "A", "time" to "09:00", "repeat_days" to listOf("Monday", "tuesday"))!!.daysMask)
        assertEquals(0b0011111, reminder("title" to "A", "time" to "09:00", "repeat_days" to "weekdays")!!.daysMask)
        assertEquals(0b1111111, reminder("title" to "A", "time" to "09:00", "repeat_days" to "daily")!!.daysMask)
        assertEquals(0b1100000, reminder("title" to "A", "time" to "09:00", "repeat_days" to "sat, sun")!!.daysMask)
    }

    @Test fun anEmptyRepeatListIsOneTime() {
        assertFalse(reminder("title" to "A", "time" to "20:00", "repeat_days" to emptyList<String>())!!.repeating)
    }

    @Test fun missingTitleOrBlankTitleFails() {
        assertNull(reminder("time" to "18:00"))
        assertNull(reminder("title" to "  ", "time" to "18:00"))
        assertNull(reminder("title" to 5L, "time" to "18:00"))
        assertNull(reminder("title" to "!!!", "time" to "18:00"))
    }

    @Test fun aMissingTimeDefaultsToNineAndABadOneToo() {
        assertEquals(9 * 60, reminder("title" to "Gym", "date" to "tomorrow")!!.minuteOfDay)
        assertEquals(9 * 60, reminder("title" to "Gym", "time" to "25:99", "date" to "tomorrow")!!.minuteOfDay)
    }

    @Test fun anUnreadableOrPastDateFails() {
        assertNull(reminder("title" to "Gym", "time" to "18:00", "date" to "someday"))
        assertNull(reminder("title" to "Gym", "time" to "18:00", "date" to "2020-01-01"))
        assertNull(reminder("title" to "Gym", "time" to "18:00", "date" to "2031-01-01"))
    }

    @Test fun aBlankDateIsNoDate() {
        assertEquals(TODAY.toEpochDay(), reminder("title" to "Gym", "time" to "18:00", "date" to "")!!.dateEpochDay)
    }

    @Test fun otherFunctionsAreNotReminders() {
        assertNull(ReminderCall.toReminder(call("title" to "Gym", name = "create_note"), NOW))
        assertNull(ReminderCall.toReminder(null, NOW))
    }

    @Test fun aCallStraightFromTheModelsTextBecomesAReminder() {
        val text = "<start_function_call>call:create_reminder{title:<escape>Call mum<escape>,time:<escape>18:00<escape>,date:<escape>friday<escape>}<end_function_call>"
        val r = ReminderCall.toReminder(FunctionCallParser.parse(text), NOW)!!
        assertEquals("Call mum", r.title)
        assertEquals(TODAY.toEpochDay(), r.dateEpochDay)
    }

    @Test fun timeAndDateAsSaidAreNormalizedByTheApp() {
        val r = reminder("title" to "Call mum", "time" to "half past 10", "date" to "next monday")!!
        assertEquals(10 * 60 + 30, r.minuteOfDay)
        assertEquals(LocalDate.of(2026, 11, 30).toEpochDay(), r.dateEpochDay)
        assertEquals(20 * 60 + 55, reminder("title" to "A", "time" to "8.55pm", "date" to "tomorrow")!!.minuteOfDay)
        assertEquals(20 * 60 + 35, reminder("title" to "A", "time" to "20.35")!!.minuteOfDay)
        assertEquals(12 * 60, reminder("title" to "A", "time" to "noon")!!.minuteOfDay)
        assertEquals(18 * 60, reminder("title" to "A", "time" to "6 in the evening")!!.minuteOfDay)
    }

    @Test fun aDayAndMonthMeansItsNextComingRound() {
        val r = reminder("title" to "Tax forms", "time" to "9am", "date" to "20/4")!!
        assertEquals(LocalDate.of(2027, 4, 20).toEpochDay(), r.dateEpochDay)
        assertEquals(LocalDate.of(2026, 12, 3).toEpochDay(), reminder("title" to "A", "time" to "6pm", "date" to "3 dec")!!.dateEpochDay)
        assertEquals(LocalDate.of(2027, 3, 3).toEpochDay(), reminder("title" to "A", "time" to "6pm", "date" to "march 3rd")!!.dateEpochDay)
    }

    @Test fun noTimeAndNoDateIsNineOclockOnTheNextNine() {
        // 10:00 now, so 9:00 has passed today.
        val r = reminder("title" to "Buy milk")!!
        assertEquals(9 * 60, r.minuteOfDay)
        assertEquals(TODAY.plusDays(1).toEpochDay(), r.dateEpochDay)
    }

    @Test fun noTimeWithADateIsNineOnThatDay() {
        val r = reminder("title" to "Buy milk", "date" to "tomorrow")!!
        assertEquals(9 * 60, r.minuteOfDay)
        assertEquals(TODAY.plusDays(1).toEpochDay(), r.dateEpochDay)
    }

    @Test fun anUnreadableTimeIsNineButAnUnreadableDateRejectsTheReminder() {
        assertEquals(9 * 60, reminder("title" to "A", "time" to "whenever", "date" to "friday")!!.minuteOfDay)
        assertNull(reminder("title" to "A", "time" to "6pm", "date" to "the day after never"))
    }

    @Test fun repeatingReminderCanHaveNoTime() {
        val r = reminder("title" to "Drink water", "repeat_days" to listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun"))!!
        assertEquals(0b1111111, r.daysMask)
        assertEquals(9 * 60, r.minuteOfDay)
    }

    @Test fun theChatModelsJsonUnderstandsDateWordsToo() {
        val r = ReminderJson.parse("""{"title":"call mum","date":"tomorrow","time":"18:00","repeat":[]}""", NOW)!!
        assertEquals(TODAY.plusDays(1).toEpochDay(), r.dateEpochDay)
    }
}

class ActionDispatcherTest {
    @Test fun createReminderIsWired() {
        val out = ActionDispatcher.dispatch(call("title" to "Gym", "time" to "18:00", "date" to "today"), NOW)
        assertTrue(out is ActionOutcome.Reminder)
        assertEquals("Gym", (out as ActionOutcome.Reminder).reminder.title)
    }

    @Test fun aReminderCallWithBadArgumentsIsInvalid() {
        assertEquals(ActionOutcome.Invalid, ActionDispatcher.dispatch(call("time" to "18:00"), NOW))
    }

    @Test fun declaredButUnwiredAndUnknownFunctionsDoNothing() {
        for (name in listOf("create_note", "open_news", "refresh_news", "turn_on_flashlight", "turn_off_flashlight", "lock_app", "open_camera", "launch_rocket")) {
            val out = ActionDispatcher.dispatch(call("text" to "x", name = name), NOW)
            assertTrue(name, out is ActionOutcome.Unsupported)
            assertEquals(name, (out as ActionOutcome.Unsupported).name)
            assertEquals("I can't do that yet.", out.message)
        }
    }
}
