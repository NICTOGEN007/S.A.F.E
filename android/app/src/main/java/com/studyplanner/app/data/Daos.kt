package com.studyplanner.app.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<Recording>>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun get(id: Long): Recording?

    @Query("SELECT * FROM recordings WHERE filePath = :path LIMIT 1")
    suspend fun findByPath(path: String): Recording?

    @Insert
    suspend fun insert(recording: Recording): Long

    @Update
    suspend fun update(recording: Recording)

    @Delete
    suspend fun delete(recording: Recording)

    /** Recordings older than [cutoff] (epoch millis) that are not pinned. */
    @Query("SELECT * FROM recordings WHERE keepForever = 0 AND startedAt < :cutoff")
    suspend fun expired(cutoff: Long): List<Recording>

    @Query("SELECT * FROM recordings WHERE uploaded = 0")
    suspend fun notUploaded(): List<Recording>

    @Query("UPDATE recordings SET uploaded = 1, cloudId = :cloudId WHERE id = :id")
    suspend fun markUploaded(id: Long, cloudId: String)
}

@Dao
interface ScheduleDao {
    @Query("SELECT * FROM schedule_slots ORDER BY startMinute")
    fun observeSlots(): Flow<List<ScheduleSlot>>

    @Query("SELECT * FROM schedule_slots WHERE enabled = 1")
    suspend fun enabledSlots(): List<ScheduleSlot>

    @Query("SELECT COUNT(*) FROM schedule_slots")
    suspend fun slotCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSlot(slot: ScheduleSlot): Long

    @Delete
    suspend fun deleteSlot(slot: ScheduleSlot)

    @Query("SELECT * FROM skip_dates")
    suspend fun skipDates(): List<SkipDate>

    @Query("SELECT * FROM skip_dates ORDER BY epochDay")
    fun observeSkipDates(): Flow<List<SkipDate>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSkipDate(date: SkipDate)

    @Delete
    suspend fun removeSkipDate(date: SkipDate)
}

@Dao
interface VaultDao {
    @Query("SELECT * FROM vault_items ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<VaultItem>>

    @Insert
    suspend fun insert(item: VaultItem): Long

    @Update
    suspend fun update(item: VaultItem)

    @Delete
    suspend fun delete(item: VaultItem)
}

@Dao
interface TodoDao {
    @Query("SELECT * FROM todo_tasks")
    fun observeAll(): Flow<List<TodoTask>>

    @Query("SELECT * FROM todo_tasks WHERE alarm = 1")
    suspend fun alarmTasks(): List<TodoTask>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: TodoTask): Long

    @Delete
    suspend fun delete(task: TodoTask)
}

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages ORDER BY id")
    fun observeAll(): Flow<List<ChatMessage>>

    @Insert
    suspend fun insert(message: ChatMessage): Long

    /** The newest [n] lines, oldest first: the context an on-phone answer is given. */
    @Query("SELECT * FROM (SELECT * FROM chat_messages ORDER BY id DESC LIMIT :n) ORDER BY id")
    suspend fun recent(n: Int): List<ChatMessage>

    @Query("DELETE FROM chat_messages")
    suspend fun clear()

    /** Keeps the newest [keep] lines so the history can't grow without end. */
    @Query("DELETE FROM chat_messages WHERE id NOT IN (SELECT id FROM chat_messages ORDER BY id DESC LIMIT :keep)")
    suspend fun trim(keep: Int)
}

@Dao
abstract class NewsDao {
    @Query("SELECT * FROM news_items ORDER BY rank")
    abstract fun observeAll(): Flow<List<NewsItem>>

    @Query("DELETE FROM news_items")
    abstract suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertAll(items: List<NewsItem>)

    @Transaction
    open suspend fun replaceAll(items: List<NewsItem>) {
        clear()
        insertAll(items)
    }
}
