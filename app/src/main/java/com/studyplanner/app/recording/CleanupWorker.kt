package com.studyplanner.app.recording

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.studyplanner.app.cloud.CloudBackend
import com.studyplanner.app.cloud.CloudConfigStore
import com.studyplanner.app.data.AppDatabase
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Deletes recordings older than [RETENTION_DAYS] that the user hasn't pinned
 * with the Keep star. Runs about once a day via WorkManager, and once at app
 * start so expired clips clear promptly.
 *
 * (When cloud sync lands, this will also remove the cloud copy. For now it only
 * touches local storage.)
 */
class CleanupWorker(context: Context, params: androidx.work.WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val cutoff = System.currentTimeMillis() - RETENTION_DAYS * DAY_MS
        val dao = AppDatabase.get(applicationContext).recordingDao()
        val backend = CloudBackend.from(CloudConfigStore.load(applicationContext))
        val expired = dao.expired(cutoff)
        for (rec in expired) {
            runCatching { File(rec.filePath).delete() }
            rec.cloudId?.let { id -> runCatching { backend?.delete(id) } }
            dao.delete(rec)
        }
        if (expired.isNotEmpty()) Log.i(TAG, "Deleted ${expired.size} expired recording(s)")
        return Result.success()
    }

    companion object {
        private const val TAG = "CleanupWorker"
        const val RETENTION_DAYS = 30
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val UNIQUE_NAME = "recording_cleanup"

        /** Registers the daily cleanup; safe to call on every app start. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CleanupWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
