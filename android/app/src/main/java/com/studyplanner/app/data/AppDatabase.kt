package com.studyplanner.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [Recording::class, ScheduleSlot::class, SkipDate::class, VaultItem::class, TodoTask::class, ChatMessage::class],
    version = 4,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun vaultDao(): VaultDao
    abstract fun todoDao(): TodoDao
    abstract fun chatDao(): ChatDao

    companion object {
        /** Adds the to-do table and nothing else, so existing recordings and timetable survive. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `todo_tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`title` TEXT NOT NULL, `minuteOfDay` INTEGER NOT NULL, `daysMask` INTEGER NOT NULL, " +
                        "`dateEpochDay` INTEGER NOT NULL, `alarm` INTEGER NOT NULL, `doneOn` INTEGER NOT NULL)",
                )
            }
        }

        /** Adds the Ask conversation table and nothing else. */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `chat_messages` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`fromUser` INTEGER NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
                )
            }
        }

        private val instances = mutableMapOf<String, AppDatabase>()

        /** The real database, used by the recorder and the real profile. */
        fun get(context: Context): AppDatabase = get(context, Profile.REAL)

        fun get(context: Context, profile: Profile): AppDatabase =
            synchronized(instances) {
                instances.getOrPut(profile.dbName) {
                    Room.databaseBuilder(
                        context.applicationContext,
                        AppDatabase::class.java,
                        profile.dbName,
                    )
                        .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                        // Pre-release: no real data to preserve across schema changes yet.
                        .fallbackToDestructiveMigration(true)
                        .build()
                }
            }
    }
}
