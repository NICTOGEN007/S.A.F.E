package com.studyplanner.app.cloud

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.studyplanner.app.crypto.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * While locked down, keeps the cloud request posted and watches for the laptop's
 * unlock ack. A no-op when not locked down, so it's cheap to run always.
 */
class LockdownCheckWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (Vault.isLockedDown) {
            RemoteUnlock.ensureRequestPosted(applicationContext)
            RemoteUnlock.poll(applicationContext)
        }
        Result.success()
    }

    companion object {
        private const val PERIODIC = "lockdown_check"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<LockdownCheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
