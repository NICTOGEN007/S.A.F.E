package com.studyplanner.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One recorded audio file.
 *
 * [startedAt] is epoch millis. [keepForever] exempts the recording from the
 * 30-day cleanup. [uploaded]/[cloudId] track cloud sync (wired up later).
 */
@Entity(tableName = "recordings")
data class Recording(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val filePath: String,
    val startedAt: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val keepForever: Boolean = false,
    val uploaded: Boolean = false,
    val cloudId: String? = null,
)

/**
 * A recurring class slot in the timetable.
 *
 * [daysMask] is a bitmask over [java.time.DayOfWeek]: bit (value-1) set means
 * the slot runs that day (Mon=bit0 .. Sun=bit6). [startMinute]/[endMinute] are
 * minutes from midnight, local time.
 */
@Entity(tableName = "schedule_slots")
data class ScheduleSlot(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val daysMask: Int,
    val startMinute: Int,
    val endMinute: Int,
    val enabled: Boolean = true,
)

/** A date on which all recording is skipped (holiday, exam day, etc.). */
@Entity(tableName = "skip_dates")
data class SkipDate(
    @PrimaryKey val epochDay: Long,
)

/**
 * A file kept in the encrypted vault (images you can view in-app, plus any other
 * file you only store and export). [encPath] points to the encrypted copy;
 * [isImage] decides whether the app offers an in-app preview.
 */
@Entity(tableName = "vault_items")
data class VaultItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val mimeType: String,
    val isImage: Boolean,
    val encPath: String,
    val sizeBytes: Long,
    val addedAt: Long,
)

/**
 * A to-do with an optional alarm. [daysMask] uses the same bits as [ScheduleSlot] (Mon=bit0 .. Sun=bit6);
 * 0 means a one-time task on [dateEpochDay]. A repeating task fires at [minuteOfDay] on each marked weekday.
 *
 * [doneOn] is the epoch day it was ticked off, or -1. A one-time task stays done; a repeating one is
 * done only for that day, so it un-ticks itself the next time it comes round.
 */
@Entity(tableName = "todo_tasks")
data class TodoTask(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val minuteOfDay: Int,
    val daysMask: Int = 0,
    val dateEpochDay: Long = 0,
    val alarm: Boolean = true,
    val doneOn: Long = -1,
) {
    val repeating: Boolean get() = daysMask != 0
}

/**
 * One line of the Ask conversation, kept in the real profile's database only (so a wipe takes it too).
 * [fromUser] is true for what you said or typed, false for the assistant's answers and announcements.
 * [onDevice] marks an answer written by the model on this phone rather than by your PC.
 */
@Entity(tableName = "chat_messages")
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fromUser: Boolean,
    val text: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val onDevice: Boolean = false,
)

/**
 * A headline kept for the News tab. The table is replaced wholesale on each refresh, so it only ever holds
 * the latest ranked stories: [rank] is the position within its [topic], [inBrief] marks the daily brief.
 */
@Entity(tableName = "news_items")
data class NewsItem(
    @PrimaryKey val id: String,
    val topic: String,
    val title: String,
    val source: String,
    val link: String,
    val publishedAt: Long,
    val score: Double,
    /** How many different outlets reported it. */
    val coverage: Int,
    val inBrief: Boolean,
    val rank: Int,
    /** The feed's own one-paragraph description, as plain text. Only the on-phone summary reads it. */
    @ColumnInfo(defaultValue = "") val snippet: String = "",
)
