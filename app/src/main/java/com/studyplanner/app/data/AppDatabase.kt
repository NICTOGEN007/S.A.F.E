package com.studyplanner.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [Recording::class, ScheduleSlot::class, SkipDate::class, VaultItem::class],
    version = 2,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun vaultDao(): VaultDao

    companion object {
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
                        // Pre-release: no real data to preserve across schema changes yet.
                        .fallbackToDestructiveMigration(true)
                        .build()
                }
            }
    }
}
