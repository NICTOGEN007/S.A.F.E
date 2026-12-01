package com.studyplanner.app.ai.local

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderParserTest {
    // Wednesday 11 November 2026, 14:00.
    private val now = LocalDateTime.of(2026, 11, 11, 14, 0)
    private val today = now.toLocalDate()
    private fun parse(s: String, at: LocalDateTime = now) = ReminderParser.parse(s, at)
    private fun day(offset: Long) = today.plusDays(offset).toEpochDay()
    private fun min(h: Int, m: Int = 0) = h * 60 + m

    @Test fun todayIsAWednesday() = assertEquals(DayOfWeek.WEDNESDAY, today.dayOfWeek)

    @Test fun pmTimeAndTomorrow() {
        val r = parse("Remind me to call mum at 6pm tomorrow")!!
        assertEquals("Call mum", r.title)
        assertEquals(min(18), r.minuteOfDay)
        assertEquals(day(1), r.dateEpochDay)
        assertEquals(0, r.daysMask)
    }

    @Test fun spacedAndDottedMeridiem() {
        assertEquals(min(18), parse("remind me to stretch at 6 pm")!!.minuteOfDay)
        assertEquals(min(18, 30), parse("remind me to stretch at 6:30 p.m. tomorrow")!!.minuteOfDay)
        assertEquals(min(7, 5), parse("remind me to wake up at 7:05am tomorrow")!!.minuteOfDay)
    }

    @Test fun twentyFourHourClock() {
        val r = parse("remind me to submit the report at 18:30")!!
        assertEquals("Submit the report", r.title)
        assertEquals(min(18, 30), r.minuteOfDay)
        assertEquals(day(0), r.dateEpochDay) // 18:30 is still ahead of 14:00
    }

    @Test fun noonAndMidnight() {
        assertEquals(min(12), parse("remind me to eat at noon tomorrow")!!.minuteOfDay)
        assertEquals(0, parse("remind me to sleep at midnight tomorrow")!!.minuteOfDay)
    }

    @Test fun twelveAmAndPm() {
        assertEquals(0, parse("remind me to x at 12am tomorrow")!!.minuteOfDay)
        assertEquals(min(12), parse("remind me to x at 12pm tomorrow")!!.minuteOfDay)
    }

    @Test fun bareHourIsGuessedAndAnEveningWordSettlesIt() {
        assertEquals(min(18), parse("remind me to call mum at 6 tomorrow")!!.minuteOfDay)
        assertEquals(min(8), parse("remind me to run at 8 tomorrow")!!.minuteOfDay)
        assertEquals(min(9), parse("remind me to read at 9 in the morning tomorrow")!!.minuteOfDay)
        assertEquals(min(21), parse("remind me to read at 9 tonight")!!.minuteOfDay)
    }

    @Test fun passedTimeWithNoDayMeansTomorrow() {
        val r = parse("remind me to water the plants at 9am")!!
        assertEquals(min(9), r.minuteOfDay)
        assertEquals(day(1), r.dateEpochDay)
    }

    @Test fun timeStillAheadMeansToday() {
        assertEquals(day(0), parse("remind me to water the plants at 9pm")!!.dateEpochDay)
    }

    @Test fun todayAndTonightAndDayAfterTomorrow() {
        assertEquals(day(0), parse("remind me to pay rent today at 5pm")!!.dateEpochDay)
        val tonight = parse("remind me to lock up tonight")!!
        assertEquals(day(0), tonight.dateEpochDay)
        assertEquals(min(20), tonight.minuteOfDay)
        assertEquals(day(2), parse("remind me to renew the pass the day after tomorrow at 10am")!!.dateEpochDay)
    }

    @Test fun inAnHourAndInMinutes() {
        val h = parse("remind me to take the pizza out in 2 hours")!!
        assertEquals("Take the pizza out", h.title)
        assertEquals(min(16), h.minuteOfDay)
        assertEquals(day(0), h.dateEpochDay)
        assertEquals(min(14, 45), parse("remind me to call back in 45 minutes")!!.minuteOfDay)
        assertEquals(min(14, 30), parse("remind me to stretch in half an hour")!!.minuteOfDay)
        assertEquals(min(15), parse("remind me to stand up in an hour")!!.minuteOfDay)
    }

    @Test fun inHoursCrossesMidnight() {
        val r = parse("remind me to check the oven in 3 hours", LocalDateTime.of(2026, 11, 11, 22, 0))!!
        assertEquals(min(1), r.minuteOfDay)
        assertEquals(day(1), r.dateEpochDay)
    }

    @Test fun weekdayNames() {
        // Today is Wednesday: Friday is two days on; Monday is five.
        assertEquals(day(2), parse("remind me to hand in the essay on Friday at 9am")!!.dateEpochDay)
        assertEquals(day(5), parse("remind me to book the dentist next Monday")!!.dateEpochDay)
        assertEquals(day(5), parse("remind me to book the dentist on mon")!!.dateEpochDay)
    }

    @Test fun sameWeekdayLaterTodayIsToday() {
        assertEquals(day(0), parse("remind me to go to the gym on Wednesday at 6pm")!!.dateEpochDay)
    }

    @Test fun sameWeekdayAlreadyPassedIsNextWeek() {
        assertEquals(day(7), parse("remind me to go to the gym on Wednesday at 9am")!!.dateEpochDay)
        assertEquals(day(7), parse("remind me about the quiz next Wednesday at 6pm")!!.dateEpochDay)
    }

    @Test fun everyWeekdayRepeats() {
        val r = parse("remind me to take my vitamins every Monday at 8am")!!
        assertEquals("Take my vitamins", r.title)
        assertEquals(1, r.daysMask) // Monday = bit 0
        assertEquals(0L, r.dateEpochDay)
        assertEquals(min(8), r.minuteOfDay)
        assertTrue(r.repeating)
    }

    @Test fun everyListOfDays() {
        val r = parse("remind me to practise piano every Monday and Thursday at 5pm")!!
        assertEquals("Practise piano", r.title)
        assertEquals(0b0001001, r.daysMask)
        assertEquals(min(17), r.minuteOfDay)
    }

    @Test fun everyDayWeekdaysAndWeekends() {
        assertEquals(0b1111111, parse("remind me to floss every day at 9pm")!!.daysMask)
        assertEquals(0b1111111, parse("remind me daily to floss at 9pm")!!.daysMask)
        assertEquals(0b0011111, parse("remind me to check email on weekdays at 9am")!!.daysMask)
        assertEquals(0b1100000, parse("remind me to call gran every weekend at 11am")!!.daysMask)
    }

    @Test fun everyMorningHasAnHour() {
        val r = parse("remind me to stretch every morning")!!
        assertEquals(0b1111111, r.daysMask)
        assertEquals(min(9), r.minuteOfDay)
    }

    @Test fun datesWithAMonth() {
        assertEquals(LocalDate.of(2026, 12, 25).toEpochDay(), parse("remind me to buy gifts on 25 December")!!.dateEpochDay)
        assertEquals(LocalDate.of(2026, 12, 25).toEpochDay(), parse("remind me to buy gifts on December 25th at 10am")!!.dateEpochDay)
        // A date already gone this year means next year.
        assertEquals(LocalDate.of(2027, 3, 2).toEpochDay(), parse("remind me to renew the pass on 2 March")!!.dateEpochDay)
        assertEquals(LocalDate.of(2026, 11, 30).toEpochDay(), parse("remind me to pay the bill on 2026-11-30")!!.dateEpochDay)
    }

    @Test fun noTimeAtAllDefaultsToNineAndTheNextOne() {
        val r = parse("remind me to buy milk")!!
        assertEquals("Buy milk", r.title)
        assertEquals(min(9), r.minuteOfDay)
        assertEquals(day(1), r.dateEpochDay) // 9:00 has passed at 14:00
    }

    @Test fun otherWaysOfAsking() {
        assertEquals("Call mum", parse("Can you please remind me to call mum at 6pm")!!.title)
        assertEquals("Call mum", parse("set a reminder to call mum at 6pm")!!.title)
        assertEquals("Buy milk", parse("Reminder: buy milk tomorrow at 8am")!!.title)
        assertEquals("I should call mum", parse("remind me that I should call mum")!!.title)
    }

    @Test fun titleKeepsTheCaseYouTyped() {
        assertEquals("Email Dr Patel", parse("remind me to email Dr Patel at 3pm")!!.title)
    }

    @Test fun notARequestIsNull() {
        assertNull(parse("what is the capital of France"))
        assertNull(parse("call mum at 6pm"))
        assertNull(parse(""))
    }

    @Test fun nothingToRemindAboutIsNull() {
        assertNull(parse("remind me"))
        assertNull(parse("remind me at 6pm tomorrow"))
        assertNull(parse("remind me to"))
        assertNull(parse("remind me every day at 9am"))
    }

    @Test fun impossibleTimesAreNull() {
        assertNull(parse("remind me to call mum at 13pm"))
        assertNull(parse("remind me to call mum at 6:75pm"))
        assertNull(parse("remind me to call mum at 0pm"))
        assertNull(parse("remind me to call mum on 31 February"))
        assertNull(parse("remind me to call mum in 0 minutes"))
    }

    @Test fun absurdlyLongTitleIsNull() {
        assertNull(parse("remind me to " + "blah ".repeat(60)))
    }

    @Test fun looksLikeReminderSeesTheAsk() {
        assertTrue(ReminderParser.looksLikeReminder("remind me to x"))
        assertTrue(ReminderParser.looksLikeReminder("Could you set a reminder for Friday"))
        assertTrue(ReminderParser.looksLikeReminder("please remind me"))
        assertFalse(ReminderParser.looksLikeReminder("what reminders do I have"))
        assertFalse(ReminderParser.looksLikeReminder("tell me a joke"))
    }

    @Test fun describeReadsNaturally() {
        assertEquals("Call mum, tomorrow 6:00 PM", ParsedReminder("Call mum", min(18), day(1), 0).describe(today))
        assertEquals("Call mum, today 12:05 AM", ParsedReminder("Call mum", 5, day(0), 0).describe(today))
        assertEquals("Vitamins, every weekday 8:00 AM", ParsedReminder("Vitamins", min(8), 0, 0b0011111).describe(today))
        assertEquals("Piano, every Mon, Thu 5:00 PM", ParsedReminder("Piano", min(17), 0, 0b0001001).describe(today))
        assertNotNull(ParsedReminder("x", 0, day(30), 0).describe(today))
    }

    // --- times and dates as they are said ---

    @Test fun spokenAndDottedTimesInASentence() {
        assertEquals(min(10, 30), parse("remind me to call mum at half past 10 tomorrow")!!.minuteOfDay)
        assertEquals("Call mum", parse("remind me to call mum at half past 10 tomorrow")!!.title)
        assertEquals(min(18, 45), parse("remind me to leave at quarter to 7 pm")!!.minuteOfDay)
        assertEquals(min(20, 55), parse("remind me to stretch at 8.55pm")!!.minuteOfDay)
        assertEquals(min(20, 35), parse("remind me to stretch at 20.35")!!.minuteOfDay)
        assertEquals(min(19), parse("remind me to read at 7 in the evening tomorrow")!!.minuteOfDay)
        assertEquals("Read", parse("remind me to read at 7 in the evening tomorrow")!!.title)
    }

    @Test fun aRangeOfPagesIsNotAClockTime() {
        val r = parse("remind me to read pages 10 to 12 tomorrow")!!
        assertEquals("Read pages 10 to 12", r.title)
        assertEquals(min(9), r.minuteOfDay)
    }

    @Test fun numericDatesInASentence() {
        val r = parse("remind me to pay the fees on 20/11 at 9am")!!
        assertEquals("Pay the fees", r.title)
        assertEquals(day(9), r.dateEpochDay)
        assertEquals(java.time.LocalDate.of(2027, 4, 20).toEpochDay(), parse("remind me to file the form on 20/4 at 9am")!!.dateEpochDay)
    }

    @Test fun phraseHelpersAgreeWithTheSentenceParser() {
        assertEquals(parse("remind me to x at 6:30 p.m. tomorrow")!!.minuteOfDay, ReminderParser.parseTimePhrase("6:30 p.m."))
        assertEquals(day(1), ReminderParser.resolveDate("tomorrow", 0, now)!!.toEpochDay())
    }

    // --- the model's JSON answer, which is never trusted ---

    @Test fun jsonFromTheModelIsReadAndChecked() {
        val r = ReminderJson.parse("""{"title": "call mum", "date": "2026-11-12", "time": "18:00", "repeat": []}""", now)!!
        assertEquals("Call mum", r.title)
        assertEquals(min(18), r.minuteOfDay)
        assertEquals(day(1), r.dateEpochDay)
    }

    @Test fun jsonInsideFencesAndChatterStillParses() {
        val reply = "Sure! ```json\n{\"title\":\"Take vitamins\",\"date\":null,\"time\":\"8:00\",\"repeat\":[\"mon\",\"Wednesday\"]}\n```"
        val r = ReminderJson.parse(reply, now)!!
        assertEquals(0b0000101, r.daysMask)
        assertEquals(min(8), r.minuteOfDay)
    }

    @Test fun jsonWithNoDateUsesTheNextTime() {
        assertEquals(day(0), ReminderJson.parse("""{"title":"x","date":null,"time":"20:00","repeat":[]}""", now)!!.dateEpochDay)
        assertEquals(day(1), ReminderJson.parse("""{"title":"x","date":null,"time":"09:00","repeat":[]}""", now)!!.dateEpochDay)
    }

    @Test fun badJsonIsNull() {
        assertNull(ReminderJson.parse("no json here", now))
        assertNull(ReminderJson.parse("""{"title": "", "date": null, "time": "09:00"}""", now))
        assertNull(ReminderJson.parse("""{"title": "x", "date": "yesterday", "time": "09:00"}""", now))
        assertNull(ReminderJson.parse("""{"title": "x", "date": "2020-01-01", "time": "09:00"}""", now)) // long past
        assertNull(ReminderJson.parse("""{"title": "x", "date": "2031-01-01", "time": "09:00"}""", now)) // years away
        assertNull(ReminderJson.parse("""{"title": "!!!", "date": null, "time": "09:00"}""", now))
        assertNull(ReminderJson.parse("""{"title": "${"x".repeat(200)}", "time": "09:00"}""", now))
    }
}
