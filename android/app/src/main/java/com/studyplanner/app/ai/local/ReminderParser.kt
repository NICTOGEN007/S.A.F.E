package com.studyplanner.app.ai.local

import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * A reminder worked out from a sentence, in the same terms as a to-do ([com.studyplanner.app.data.TodoTask]):
 * [daysMask] has Mon=bit0 .. Sun=bit6 and is 0 for a one-time reminder, which is on [dateEpochDay]; a repeating one
 * keeps [dateEpochDay] at 0.
 */
data class ParsedReminder(val title: String, val minuteOfDay: Int, val dateEpochDay: Long, val daysMask: Int) {
    val repeating: Boolean get() = daysMask != 0

    /** "Call mum, tomorrow 6:00 PM" for the confirmation card. */
    fun describe(today: LocalDate = LocalDate.now()): String {
        val time = "%d:%02d %s".format(
            when { minuteOfDay / 60 == 0 -> 12; minuteOfDay / 60 > 12 -> minuteOfDay / 60 - 12; else -> minuteOfDay / 60 },
            minuteOfDay % 60,
            if (minuteOfDay < 12 * 60) "AM" else "PM",
        )
        val day = if (repeating) {
            val on = DayOfWeek.entries.filter { (daysMask shr (it.value - 1)) and 1 == 1 }
            when {
                on.size == 7 -> "every day"
                on == DayOfWeek.entries.take(5) -> "every weekday"
                on == DayOfWeek.entries.drop(5) -> "every weekend"
                else -> "every " + on.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
            }
        } else {
            val date = LocalDate.ofEpochDay(dateEpochDay)
            when (date) {
                today -> "today"
                today.plusDays(1) -> "tomorrow"
                else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.ENGLISH))
            }
        }
        return "$title, $day $time"
    }
}

/**
 * Turns "remind me to call mum at 6pm tomorrow" into a [ParsedReminder] with no model at all: instant, and the same
 * answer every time. Handles clock times (6pm, 6:30 pm, 18:30, noon), "in 2 hours", today / tonight / tomorrow,
 * weekdays ("on Friday", "next Monday"), dates ("25 December", "Dec 25") and repeats ("every Monday and Thursday",
 * "every day", "weekdays"). Anything it can't read gives null, and the caller can ask the model for JSON instead.
 *
 * "At 6" with no am/pm is a guess: 1 to 6 means the evening, 7 to 11 the morning. The confirmation card shows the
 * result and offers Edit, so a wrong guess costs one tap.
 */
object ReminderParser {

    private const val DEFAULT_MINUTE = 9 * 60
    private const val MAX_TITLE = 120

    private val TRIGGER = Regex(
        """^\s*(?:(?:hey|ok|okay|please)[,\s]+)*(?:(?:can|could|would|will) you\s+)?(?:please\s+)?""" +
            """(?:remind me|set (?:me )?(?:a |an )?reminder|add (?:a |an )?reminder|create (?:a |an )?reminder|make (?:a |an )?reminder|""" +
            """reminder|don'?t let me forget)\b[\s,:;-]*""",
        RegexOption.IGNORE_CASE,
    )

    /** True when the sentence is asking for a reminder at all, whether or not its time can be read. */
    fun looksLikeReminder(text: String): Boolean = TRIGGER.containsMatchIn(text)

    private val DAY_NAMES = mapOf(
        "monday" to DayOfWeek.MONDAY, "mon" to DayOfWeek.MONDAY,
        "tuesday" to DayOfWeek.TUESDAY, "tue" to DayOfWeek.TUESDAY, "tues" to DayOfWeek.TUESDAY,
        "wednesday" to DayOfWeek.WEDNESDAY, "wed" to DayOfWeek.WEDNESDAY,
        "thursday" to DayOfWeek.THURSDAY, "thu" to DayOfWeek.THURSDAY, "thur" to DayOfWeek.THURSDAY, "thurs" to DayOfWeek.THURSDAY,
        "friday" to DayOfWeek.FRIDAY, "fri" to DayOfWeek.FRIDAY,
        "saturday" to DayOfWeek.SATURDAY, "sat" to DayOfWeek.SATURDAY,
        "sunday" to DayOfWeek.SUNDAY, "sun" to DayOfWeek.SUNDAY,
    )
    private val DAY = DAY_NAMES.keys.sortedByDescending { it.length }.joinToString("|")
    private val DAY_LIST = """(?:$DAY)(?:\s*(?:,|and|&)\s*(?:$DAY))*"""

    private val MONTHS = Month.entries.associateBy { it.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase() } +
        Month.entries.associateBy { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH).lowercase() } + mapOf("sept" to Month.SEPTEMBER)
    private val MONTH = MONTHS.keys.sortedByDescending { it.length }.joinToString("|")

    private val EVERY_DAY = Regex("""\b(?:every\s*day|everyday|daily|each\s+day)\b""", RegexOption.IGNORE_CASE)
    private val WEEKDAYS = Regex("""\b(?:every\s+weekday|weekdays|on\s+weekdays|each\s+weekday)\b""", RegexOption.IGNORE_CASE)
    private val WEEKENDS = Regex("""\b(?:every\s+weekend|weekends|on\s+weekends|each\s+weekend)\b""", RegexOption.IGNORE_CASE)
    private val EVERY_DOW = Regex("""\b(?:every|each|on)\s+($DAY_LIST)s?\b""", RegexOption.IGNORE_CASE)
    private val EVERY_PART = Regex("""\bevery\s+(morning|afternoon|evening|night)\b""", RegexOption.IGNORE_CASE)

    private val IN_AMOUNT = Regex(
        """\bin\s+(a|an|one|half an|half a|\d{1,3}(?:\.\d)?)\s*(minutes?|mins?|hours?|hrs?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val CLOCK = Regex("""\b(?:at\s+|@\s*)?(\d{1,2})(?:[:.](\d{2}))?(?:\s*o'?clock)?\s*([ap])\.?\s?m\b\.?""", RegexOption.IGNORE_CASE)
    private val CLOCK_24 = Regex("""\b(?:at\s+|@\s*)?([01]?\d|2[0-3]):([0-5]\d)\b""", RegexOption.IGNORE_CASE)
    /** "20.35": a dot between hour and minute is a clock only after "at", so "chapter 2.35" is left alone. */
    private val CLOCK_24_DOT = Regex("""(?:\bat\s+|@\s*)([01]?\d|2[0-3])\.([0-5]\d)\b(?!\.?\d)""", RegexOption.IGNORE_CASE)
    private val CLOCK_BARE = Regex("""\bat\s+(\d{1,2})(?!\s*[:\d])\b""", RegexOption.IGNORE_CASE)

    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
    )
    private val HOUR_WORD = NUMBER_WORDS.keys.joinToString("|")
    /** Matches "twenty five" too, only so [parseTimePhrase] can leave its "five" alone. */
    private val NUMBER_WORD = Regex("""\btwenty[\s-]five\b|\b($HOUR_WORD)\b""", RegexOption.IGNORE_CASE)

    /** "half past 10", "quarter to 7", "twenty five past six", and (with am/pm or a day-part) "10 to 7 pm". */
    private val SPOKEN = Regex(
        """\b(?:at\s+)?(half|quarter|five|ten|twenty[\s-]five|twenty|\d{1,2}(?:\s+minutes?)?)\s+(past|to)\s+(\d{1,2}|$HOUR_WORD)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val AMPM_AFTER = Regex("""^\s*(?:o'?clock\s*)?([ap])\.?\s?m\b\.?""", RegexOption.IGNORE_CASE)
    private val PERIOD_AFTER = Regex("""^\s*(?:o'?clock\s*)?(?:(?:in the|this|at)\s+(morning|afternoon|evening|night)|(tonight))\b""", RegexOption.IGNORE_CASE)
    private val EVENING_WORDS = Regex("""\b(?:tonight|evening|afternoon|night)\b""", RegexOption.IGNORE_CASE)
    private val MORNING_WORDS = Regex("""\bmorning\b""", RegexOption.IGNORE_CASE)
    private val NOON = Regex("""\b(?:at\s+)?(?:12\s+)?(noon|midday|midnight)\b""", RegexOption.IGNORE_CASE)
    private val PART_OF_DAY = Regex("""\b(?:in the|this)\s+(morning|afternoon|evening)\b|\b(tonight)\b""", RegexOption.IGNORE_CASE)

    private val DAY_AFTER = Regex("""\bthe day after tomorrow\b|\bday after tomorrow\b""", RegexOption.IGNORE_CASE)
    private val TOMORROW = Regex("""\b(?:tomorrow|tmrw|tomorow|tommorow|2morrow)\b""", RegexOption.IGNORE_CASE)
    private val TODAY = Regex("""\b(?:today|tonight|this evening|this afternoon|this morning)\b""", RegexOption.IGNORE_CASE)
    private val ISO_DATE = Regex("""\b(?:on\s+)?(\d{4})-(\d{2})-(\d{2})\b""")
    private val DAY_MONTH = Regex("""\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTH)\b\.?(?:\s*,?\s*(\d{4}))?""", RegexOption.IGNORE_CASE)
    private val MONTH_DAY = Regex("""\b(?:on\s+)?($MONTH)\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b(?:\s*,?\s*(\d{4}))?""", RegexOption.IGNORE_CASE)
    private val NEXT_DOW = Regex("""\b(?:(next|this|on|coming)\s+)?($DAY)\b""", RegexOption.IGNORE_CASE)
    /** "20/4", "20/4/2027", "20-04-27": day first, as written in India. A year, if there is one, is the last part. */
    private val NUMERIC_DATE = Regex("""\b(\d{1,2})[/-](\d{1,2})(?:[/-](\d{4}|\d{2}))?\b""")
    /** "the 15th": only a day of the month. Needs the ordinal ending so a bare number isn't taken for a date. */
    private val DAY_OF_MONTH = Regex("""\b(?:on\s+)?(?:the\s+)?(\d{1,2})(?:st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)

    private val LEADING_FILLER = Regex("""^(?:to|that|about|for|of|me to)\b[\s,:;-]*""", RegexOption.IGNORE_CASE)
    private val TRAILING_FILLER = Regex("""[\s,.:;!?-]*(?:\b(?:at|on|by|in|for|every|each|and|then|next|this|the|to)\b[\s,.:;!?-]*)*$""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("\\s+")

    /**
     * The reminder asked for in [text], or null if it isn't a reminder request or has no task in it.
     * [now] is the clock the words are read against.
     */
    fun parse(text: String, now: LocalDateTime = LocalDateTime.now()): ParsedReminder? {
        val trigger = TRIGGER.find(text) ?: return null
        var rest = text.substring(trigger.range.last + 1)
        val today = now.toLocalDate()

        // 1. Repeats. These take the weekday words with them so "every Monday" isn't read as a one-off Monday.
        var mask = 0
        var partTime: Int? = null
        EVERY_PART.find(rest)?.let { m -> mask = 0b1111111; partTime = partOfDay(m.groupValues[1]); rest = rest.remove(m) }
        EVERY_DAY.find(rest)?.let { m -> mask = 0b1111111; rest = rest.remove(m) }
        WEEKDAYS.find(rest)?.let { m -> mask = mask or 0b0011111; rest = rest.remove(m) }
        WEEKENDS.find(rest)?.let { m -> mask = mask or 0b1100000; rest = rest.remove(m) }
        // "on Friday" alone is one day, so a list of days only repeats when it follows "every"/"each" or has several.
        EVERY_DOW.find(rest)?.let { m ->
            val every = !m.value.startsWith("on", ignoreCase = true)
            val days = daysIn(m.groupValues[1])
            if (every || days.size > 1) { mask = mask or days.fold(0) { a, d -> a or (1 shl (d.value - 1)) }; rest = rest.remove(m) }
        }

        // 2. A time of day, or a wait ("in 2 hours").
        var minute: Int? = partTime
        var relative: LocalDateTime? = null
        val inM = IN_AMOUNT.find(rest)
        if (inM != null && mask == 0) {
            val n = when (val g = inM.groupValues[1].lowercase()) { "a", "an", "one" -> 1.0; "half an", "half a" -> 0.5; else -> g.toDouble() }
            val minutes = if (inM.groupValues[2].startsWith("h", ignoreCase = true)) n * 60 else n
            if (minutes < 1 || minutes > 7 * 24 * 60) return null
            relative = now.plusMinutes(minutes.toLong())
            rest = rest.remove(inM)
        }
        if (relative == null) {
            val clock = findClock(rest, phrase = false)
            if (clock != null) {
                minute = clock.minute ?: return null
                rest = rest.remove(clock.range)
            } else {
                PART_OF_DAY.find(rest)?.let { part ->
                    minute = partOfDay(part.groupValues[1].ifEmpty { part.groupValues[2] })
                    // The word stays for the date step ("tonight" means today), but "in the evening" is only a time.
                    if (!part.value.equals("tonight", ignoreCase = true)) rest = rest.remove(part)
                }
            }
        }

        // 3. A day. Skipped for repeats and for "in 2 hours", where the clock has already decided it.
        var date: LocalDate? = relative?.toLocalDate()
        if (mask == 0 && relative == null) {
            val iso = ISO_DATE.find(rest)
            val dayMonth = DAY_MONTH.find(rest)
            val monthDay = MONTH_DAY.find(rest)
            val numeric = NUMERIC_DATE.find(rest)
            val dayAfter = DAY_AFTER.find(rest)
            val tomorrow = TOMORROW.find(rest)
            val todayWord = TODAY.find(rest)
            val dow = NEXT_DOW.find(rest)
            when {
                iso != null -> {
                    date = runCatching { LocalDate.of(iso.groupValues[1].toInt(), iso.groupValues[2].toInt(), iso.groupValues[3].toInt()) }.getOrNull() ?: return null
                    rest = rest.remove(iso)
                }
                dayMonth != null -> {
                    date = dateOf(dayMonth.groupValues[1], dayMonth.groupValues[2], dayMonth.groupValues[3], today) ?: return null
                    rest = rest.remove(dayMonth)
                }
                monthDay != null -> {
                    date = dateOf(monthDay.groupValues[2], monthDay.groupValues[1], monthDay.groupValues[3], today) ?: return null
                    rest = rest.remove(monthDay)
                }
                numeric != null -> {
                    date = numericDate(numeric, today) ?: return null
                    rest = rest.remove(numeric)
                }
                dayAfter != null -> { date = today.plusDays(2); rest = rest.remove(dayAfter) }
                tomorrow != null -> { date = today.plusDays(1); rest = rest.remove(tomorrow) }
                todayWord != null -> { date = today; rest = rest.remove(todayWord) }
                dow != null -> {
                    val target = DAY_NAMES.getValue(dow.groupValues[2].lowercase())
                    val next = dow.groupValues[1].equals("next", ignoreCase = true)
                    date = nextWeekday(target, today, minute ?: DEFAULT_MINUTE, now, strictlyAfterToday = next)
                    rest = rest.remove(dow)
                }
            }
        }

        // 4. The task itself: whatever is left once the words about when are gone.
        var title = rest.replace(SPACES, " ").trim()
        // A leftover that is only a date's stray words ("on", "the") isn't a task.
        title = title.replace(LEADING_FILLER, "").replace(TRAILING_FILLER, "").replace(LEADING_FILLER, "").trim()
        if (title.isEmpty() || title.length > MAX_TITLE || title.none { it.isLetterOrDigit() }) return null
        title = title.replaceFirstChar { it.uppercase() }

        // 5. Put it together.
        if (relative != null) {
            return ParsedReminder(title, relative.hour * 60 + relative.minute, relative.toLocalDate().toEpochDay(), 0)
        }
        val at = minute ?: DEFAULT_MINUTE
        if (mask != 0) return ParsedReminder(title, at, 0, mask)
        // A time that already passed today, with no day named, means tomorrow ("remind me at 9am" said at 3pm).
        val day = date ?: if (at > now.hour * 60 + now.minute) today else today.plusDays(1)
        return ParsedReminder(title, at, day.toEpochDay(), 0)
    }

    private fun String.remove(m: MatchResult): String = remove(m.range)
    private fun String.remove(r: IntRange): String = substring(0, r.first) + " " + substring(r.last + 1)

    private fun partOfDay(word: String): Int = when (word.lowercase()) {
        "morning" -> 9 * 60
        "afternoon" -> 15 * 60
        "evening" -> 19 * 60
        else -> 20 * 60 // tonight, night
    }

    private fun daysIn(list: String): List<DayOfWeek> =
        Regex(DAY, RegexOption.IGNORE_CASE).findAll(list).map { DAY_NAMES.getValue(it.value.lowercase()) }.distinct().toList()

    // ---------------------------------------------------------------- clock times

    /** A clock time found in text: [minute] is null when it was written but isn't a real time ("13pm"). */
    private class Clock(val minute: Int?, val range: IntRange)

    /**
     * The first clock time in [rest]: "half past 10", "8.55pm", "6:30 p.m.", "18:30", "at 20.35", "noon", "at 6" (with
     * "in the evening" / "tonight" next to it, or elsewhere in the sentence, deciding am or pm; otherwise 1 to 6 is the
     * evening and 7 to 11 the morning). A day-part right after the time ("7 in the evening") is part of its range.
     * [phrase] is true when [rest] is only the time words, which lets "10 to 7" mean ten to seven.
     */
    private fun findClock(rest: String, phrase: Boolean): Clock? {
        spokenClock(rest, phrase)?.let { return it }
        CLOCK.find(rest)?.let { m ->
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            val minute = if (h in 1..12 && min in 0..59) (h % 12 + if (m.groupValues[3].equals("p", true)) 12 else 0) * 60 + min else null
            return Clock(minute, m.range)
        }
        (CLOCK_24.find(rest) ?: CLOCK_24_DOT.find(rest))?.let { m ->
            val h = m.groupValues[1].toInt()
            val (period, end) = periodAfter(rest, m.range.last + 1)
            val hour = if (period != null && h in 1..12) withPeriod(h, period) else h
            return Clock(hour * 60 + m.groupValues[2].toInt(), m.range.first until end)
        }
        NOON.find(rest)?.let { m ->
            return Clock(if (m.groupValues[1].equals("midnight", ignoreCase = true)) 0 else 12 * 60, m.range)
        }
        CLOCK_BARE.find(rest)?.let { m ->
            val h = m.groupValues[1].toInt()
            if (h > 23) return Clock(null, m.range)
            val (period, end) = periodAfter(rest, m.range.last + 1)
            return Clock(resolveHour(h, null, period, rest) * 60, m.range.first until end)
        }
        return null
    }

    private fun spokenClock(rest: String, phrase: Boolean): Clock? {
        val m = SPOKEN.find(rest) ?: return null
        val token = m.groupValues[1].lowercase()
        val past = m.groupValues[2].equals("past", ignoreCase = true)
        val digits = token.takeWhile { it.isDigit() }.toIntOrNull()
        val minutes = when {
            token == "half" -> 30
            token == "quarter" -> 15
            token == "five" -> 5
            token == "ten" -> 10
            token.startsWith("twenty") -> if (token.length > 6) 25 else 20
            else -> digits ?: return null
        }
        val hourWord = m.groupValues[3].lowercase()
        val h = hourWord.toIntOrNull() ?: NUMBER_WORDS.getValue(hourWord)
        var end = m.range.last + 1
        var ampm: String? = null
        var period: String? = null
        val after = rest.substring(end)
        val am = AMPM_AFTER.find(after)
        if (am != null) { ampm = am.groupValues[1].lowercase(); end += am.value.length }
        else PERIOD_AFTER.find(after)?.let { p -> period = p.groupValues[1].ifEmpty { p.groupValues[2] }.lowercase(); end += p.value.length }
        // "pages 10 to 12" is not a time: a number of minutes needs am/pm or a day-part to say it is one.
        if (digits != null && !phrase && ampm == null && period == null) return null
        val range = m.range.first until end
        if ((digits != null && digits !in 1..59) || (token == "half" && !past) || h > 23 || (ampm != null && h !in 1..12)) return Clock(null, range)
        val base = resolveHour(h, ampm, period, rest) * 60
        return Clock(Math.floorMod(base + if (past) minutes else -minutes, 24 * 60), range)
    }

    /** The day-part right at [from] ("in the evening", "at night", "tonight"), and where it ends; null, [from] if none. */
    private fun periodAfter(rest: String, from: Int): Pair<String?, Int> {
        val p = PERIOD_AFTER.find(rest.substring(from)) ?: return null to from
        return p.groupValues[1].ifEmpty { p.groupValues[2] }.lowercase() to from + p.value.length
    }

    /** [h] as said (0..23) to an hour 0..23. am/pm decides; else the day-part; else words in the sentence; else a guess. */
    private fun resolveHour(h: Int, ampm: String?, period: String?, rest: String): Int {
        if (ampm != null) return h % 12 + if (ampm == "p") 12 else 0
        if (h > 12 || h == 0) return h
        val per = period ?: when {
            EVENING_WORDS.containsMatchIn(rest) -> "evening"
            MORNING_WORDS.containsMatchIn(rest) -> "morning"
            else -> null
        }
        if (per != null) return withPeriod(h, per)
        return if (h == 12) 12 else if (h <= 6) h + 12 else h
    }

    /** 1..12 said with a day-part: "7 in the evening" is 19, "7 in the morning" 7, "2 at night" 2, "9 at night" 21. */
    private fun withPeriod(h: Int, period: String): Int = when {
        h > 12 || h == 0 -> h
        period == "morning" -> if (h == 12) 0 else h
        period == "night" -> if (h == 12) 0 else if (h <= 5) h else h + 12
        else -> if (h == 12) 12 else h + 12 // afternoon, evening, tonight
    }

    /**
     * A time of day as the person said it, the form a small model copies out of the sentence: "6pm", "6:30 p.m.",
     * "8.55pm", "18:00", "20.35", "noon", "midnight", "half past 10", "quarter to 7 pm", "six in the evening", "7 o'clock",
     * "in the evening". Returns the minute of the day, or null when it can't be read. A bare hour is guessed like
     * [parse] does (1 to 6 is the evening, 7 to 11 the morning).
     */
    fun parseTimePhrase(text: String): Int? {
        var t = text.trim().lowercase().replace(SPACES, " ")
        if (t.isEmpty()) return null
        t = NUMBER_WORD.replace(t) { m -> if (m.groupValues[1].isEmpty()) m.value else NUMBER_WORDS.getValue(m.groupValues[1]).toString() }
        val s = if (t.startsWith("at ") || t.startsWith("@")) t else "at $t"
        findClock(s, phrase = true)?.let { return it.minute }
        PART_OF_DAY.find(s)?.let { return partOfDay(it.groupValues[1].ifEmpty { it.groupValues[2] }) }
        return null
    }

    // ---------------------------------------------------------------- days

    /**
     * A day as a small model copies it from the sentence, read against [now]: "today", "tonight", "tomorrow" (and
     * "tmrw"), "day after tomorrow", a weekday ("friday", "fri", "this friday", "coming friday": the next one, where
     * today counts only if [minuteOfDay] hasn't passed yet; "next friday": strictly after today), "YYYY-MM-DD", "20/4"
     * or "20/4/2027" (day first), "march 3rd", "3 march 2027", "4th of may", "the 15th" (the next such day of the month).
     * A day and month with no year mean the next time that date comes round. Null if none of those or not a real date.
     * The same rules as [parse], so a spoken "on Friday" and a model's "friday" agree.
     */
    fun resolveDate(text: String, minuteOfDay: Int, now: LocalDateTime = LocalDateTime.now()): LocalDate? {
        var t = text.trim().lowercase().replace(SPACES, " ").removeSuffix(".").trim()
        t = t.replace(Regex("^(?:on|by|later)\\s+"), "").removeSuffix(" itself")
        if (t.isEmpty()) return null
        val today = now.toLocalDate()
        fun whole(r: Regex): MatchResult? = r.find(t)?.takeIf { it.range.first == 0 && it.range.last == t.length - 1 }
        ISO_DATE.let { r -> whole(r)?.let { m -> return runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull() } }
        whole(NUMERIC_DATE)?.let { return numericDate(it, today) }
        whole(DAY_MONTH)?.let { return dateOf(it.groupValues[1], it.groupValues[2], it.groupValues[3], today) }
        whole(MONTH_DAY)?.let { return dateOf(it.groupValues[2], it.groupValues[1], it.groupValues[3], today) }
        whole(DAY_OF_MONTH)?.let { return dayOfMonth(it.groupValues[1].toInt(), today) }
        return when {
            whole(DAY_AFTER) != null || t == "the day after tomorrow" -> today.plusDays(2)
            whole(TOMORROW) != null -> today.plusDays(1)
            whole(TODAY) != null -> today
            else -> whole(NEXT_DOW)?.let { m ->
                val target = DAY_NAMES.getValue(m.groupValues[2])
                nextWeekday(target, today, minuteOfDay, now, strictlyAfterToday = m.groupValues[1] == "next")
            }
        }
    }

    /** "20/4" or "20/4/2027": day first. No year means the next time that date comes round. */
    private fun numericDate(m: MatchResult, today: LocalDate): LocalDate? {
        val day = m.groupValues[1].toInt()
        val month = m.groupValues[2].toInt()
        val y = m.groupValues[3]
        return runCatching {
            if (y.isNotEmpty()) LocalDate.of(if (y.length == 2) 2000 + y.toInt() else y.toInt(), month, day)
            else LocalDate.of(today.year, month, day).let { if (it.isBefore(today)) it.plusYears(1) else it }
        }.getOrNull()
    }

    /** "the 15th": the next 15th of a month, today included. */
    private fun dayOfMonth(day: Int, today: LocalDate): LocalDate? {
        for (k in 0..12) {
            val first = today.withDayOfMonth(1).plusMonths(k.toLong())
            if (day in 1..first.lengthOfMonth()) first.withDayOfMonth(day).let { if (!it.isBefore(today)) return it }
        }
        return null
    }

    /** The next [target] day. Today counts only if its time hasn't passed, unless [strictlyAfterToday] ("next Monday"). */
    private fun nextWeekday(target: DayOfWeek, today: LocalDate, minute: Int, now: LocalDateTime, strictlyAfterToday: Boolean): LocalDate {
        var ahead = (target.value - today.dayOfWeek.value + 7) % 7
        if (ahead == 0 && (strictlyAfterToday || minute <= now.hour * 60 + now.minute)) ahead = 7
        return today.plusDays(ahead.toLong())
    }

    /** A day and month with no year means the next time that date comes round. */
    private fun dateOf(dayText: String, monthText: String, yearText: String, today: LocalDate): LocalDate? {
        val month = MONTHS[monthText.lowercase()] ?: return null
        val day = dayText.toIntOrNull() ?: return null
        val year = yearText.toIntOrNull()
        return runCatching {
            if (year != null) LocalDate.of(year, month, day)
            else LocalDate.of(today.year, month, day).let { if (it.isBefore(today)) it.plusYears(1) else it }
        }.getOrNull()
    }
}

/**
 * Reads the model's answer to [Prompts.reminder], and checks reminders from the action model too. Nothing the model
 * says is trusted: the title must be a short, real piece of text, the time must be a real time and the date a real
 * date that isn't long past.
 */
object ReminderJson {
    private val DOW = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    /** The reminder in a JSON reply (`{"title", "date", "time", "repeat"}`), or null if it doesn't pass the checks. */
    fun parse(reply: String, now: LocalDateTime = LocalDateTime.now()): ParsedReminder? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(reply.substring(start, end + 1)) }.getOrNull() ?: return null
        val repeat = ArrayList<String>()
        o.optJSONArray("repeat")?.let { a -> for (i in 0 until a.length()) repeat += a.optString(i) }
        return fromFields(
            title = o.optString("title", ""),
            date = if (!o.has("date") || o.isNull("date")) null else o.optString("date"),
            time = if (o.isNull("time")) null else o.optString("time"),
            repeat = repeat,
            now = now,
        )
    }

    /**
     * The checked reminder for these fields. The model copies [time] and [date] as the person said them, and the words
     * are read here: [time] is "6pm", "half past 10", "20.35", "noon" or "HH:MM" (see [ReminderParser.parseTimePhrase]);
     * missing or unreadable means 9:00. [date] is null when not given, otherwise "today", "tomorrow", a weekday,
     * "next monday", "20/4", "march 3rd", "the 15th" or "YYYY-MM-DD" (see [ReminderParser.resolveDate]); one that is
     * none of those fails the whole reminder. [repeat] holds weekday names (mon..sun, first three letters count); any
     * repeat makes it a repeating reminder and the date is ignored.
     */
    fun fromFields(title: String?, date: String?, time: String?, repeat: List<String>, now: LocalDateTime = LocalDateTime.now()): ParsedReminder? {
        val clean = (title ?: "").trim().replace(Regex("\\s+"), " ")
        if (clean.isEmpty() || clean.length > 120 || clean.none { it.isLetterOrDigit() }) return null
        val minute = time?.let { t -> LocalTimeText.parse(t)?.let { it.hour * 60 + it.minute } ?: ReminderParser.parseTimePhrase(t) } ?: (9 * 60)

        var mask = 0
        for (r in repeat) {
            val d = DOW.indexOf(r.trim().lowercase().take(3))
            if (d >= 0) mask = mask or (1 shl d)
        }
        val shown = clean.replaceFirstChar { it.uppercase() }
        if (mask != 0) return ParsedReminder(shown, minute, 0, mask)

        val today = now.toLocalDate()
        val day = if (date == null || date.isBlank()) null else ReminderParser.resolveDate(date, minute, now) ?: return null
        // A date already past is a mistake in the answer, not a wish to be reminded of yesterday.
        if (day != null && day.isBefore(today)) return null
        if (day != null && day.isAfter(today.plusYears(2))) return null
        val at = day ?: if (minute > now.hour * 60 + now.minute) today else today.plusDays(1)
        return ParsedReminder(shown, minute, at.toEpochDay(), 0)
    }
}

private object LocalTimeText {
    fun parse(s: String): LocalTime? = runCatching { LocalTime.parse(s.trim().padStart(5, '0')) }.getOrNull()
}
