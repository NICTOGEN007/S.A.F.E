package com.studyplanner.app.focus

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * A safety net for the install watcher: if Android ever stops [FocusWatchService], this re-applies the lock and starts
 * it again. Every hour, batched by Android with other background work, a fraction of a second each time.
 */
class FocusWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        FocusEngine.apply(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "focus-safety-check"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<FocusWorker>(1, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
