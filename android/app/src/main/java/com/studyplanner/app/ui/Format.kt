package com.studyplanner.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

val DAY_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private val CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
private val SKIP_DATE = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault())
private val DAY_TITLE = DateTimeFormatter.ofPattern("EEEE, d MMM", Locale.getDefault())
private val DAY_TITLE_YEAR = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.getDefault())

/** `9:05 AM`; the two easily-confused 12 o'clocks are spelled out. */
fun minuteToText(min: Int, spellOut: Boolean = false): String {
    val h = min / 60
    val m = min % 60
    val ampm = if (h < 12) "AM" else "PM"
    val h12 = when {
        h == 0 -> 12
        h > 12 -> h - 12
        else -> h
    }
    val base = "%d:%02d %s".format(h12, m, ampm)
    return when {
        !spellOut -> base
        min == 0 -> "$base (midnight)"
        min == 12 * 60 -> "$base (noon)"
        else -> base
    }
}

fun daysText(mask: Int): String {
    val on = DAY_LABELS.filterIndexed { i, _ -> (mask shr i) and 1 == 1 }
    return when {
        on.isEmpty() -> "No days"
        on.size == 7 -> "Every day"
        on == DAY_LABELS.take(5) -> "Weekdays"
        on == DAY_LABELS.drop(5) -> "Weekends"
        else -> on.joinToString(" ")
    }
}

fun clockText(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(CLOCK)

fun formatEpochDay(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).format(SKIP_DATE)

/** "Today", "Yesterday", otherwise e.g. "Monday, 27 Oct". */
fun dayTitle(day: LocalDate, today: LocalDate = LocalDate.now()): String = when {
    day == today -> "Today"
    day == today.minusDays(1) -> "Yesterday"
    day.year == today.year -> day.format(DAY_TITLE)
    else -> day.format(DAY_TITLE_YEAR)
}

/** Weekday and time of a future moment, e.g. "Today, 9:00 AM" or "Tue, 9:00 AM". */
fun whenText(millis: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = Instant.ofEpochMilli(millis).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = when (at.toLocalDate()) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> at.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
    }
    return "$day, ${at.format(CLOCK)}"
}

/** "1 h 5 min", "45 min": to the nearest minute, and never "0 min" for something that has any length. */
fun formatDuration(ms: Long): String {
    val totalMin = ((ms + 30_000) / 60_000).coerceAtLeast(0)
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 && m > 0 -> "${h} h ${m} min"
        h > 0 -> "${h} h"
        else -> "${maxOf(m, if (ms > 0) 1 else 0)} min"
    }
}

/** Playhead style: `4:07`, or `1:04:07` past an hour. */
fun formatClock(ms: Int): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val sec = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun formatSize(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 1024 -> "%.1f GB".format(mb / 1024)
        mb >= 1 -> "%.1f MB".format(mb)
        else -> "%.0f KB".format(bytes / 1024.0)
    }
}

/** "just now", "12 min ago", "3 h ago", "Yesterday", "4 days ago". */
fun agoText(then: Long, now: Long = System.currentTimeMillis()): String {
    val min = ((now - then) / 60_000).coerceAtLeast(0)
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min ago"
        min < 24 * 60 -> "${min / 60} h ago"
        min < 48 * 60 -> "Yesterday"
        else -> "${min / (24 * 60)} days ago"
    }
}
