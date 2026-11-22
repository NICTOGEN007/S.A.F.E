package com.studyplanner.app.cloud

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.studyplanner.app.data.AppDatabase
import com.studyplanner.app.recording.RecordingFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Uploads any recordings not yet in the cloud. Files are already encrypted, so
 * the backend only ever handles ciphertext. Runs when a new recording is ready
 * and on a periodic retry; a run uploads everything still pending.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val config = CloudConfigStore.load(applicationContext)
        val backend = CloudBackend.from(config) ?: return@withContext Result.success()
        val dao = AppDatabase.get(applicationContext).recordingDao()
        val pending = dao.notUploaded()

        var anyFailed = false
        for (rec in pending) {
            val file = File(rec.filePath)
            if (!file.exists()) continue // nothing to upload (e.g. already cleaned up)
            try {
                // Mirror the on-disk layout: <date>/<time>.enc
                val cloudId = backend.upload(RecordingFiles.relativeName(applicationContext, file), file)
                dao.markUploaded(rec.id, cloudId)
            } catch (e: Exception) {
                Log.e(TAG, "Upload failed for ${file.name}", e)
                anyFailed = true
            }
        }
        if (anyFailed) Result.retry() else Result.success()
    }

    companion object {
        private const val TAG = "UploadWorker"
        private const val ONE_TIME = "upload_now"
        private const val PERIODIC = "upload_periodic"

        private fun constraints(context: Context, batteryNotLow: Boolean = false): Constraints {
            val allowMobile = CloudConfigStore.load(context).allowMobileData
            return Constraints.Builder()
                .setRequiredNetworkType(if (allowMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(batteryNotLow)
                .build()
        }

        /** Kick an upload now (e.g. right after a recording finishes). */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(constraints(context))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_TIME, ExistingWorkPolicy.REPLACE, request)
        }

        /**
         * Periodic safety net so nothing stays un-uploaded. Call at app start and when the cloud settings change.
         * With no cloud set up it is cancelled, so it doesn't wake the phone every few hours for nothing.
         */
        fun schedulePeriodic(context: Context) {
            if (CloudBackend.from(CloudConfigStore.load(context)) == null) {
                WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
                return
            }
            val request = PeriodicWorkRequestBuilder<UploadWorker>(6, TimeUnit.HOURS)
                // The catch-up run can wait out a low battery; a fresh recording is still sent straight away by [enqueue].
                .setConstraints(constraints(context, batteryNotLow = true))
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
