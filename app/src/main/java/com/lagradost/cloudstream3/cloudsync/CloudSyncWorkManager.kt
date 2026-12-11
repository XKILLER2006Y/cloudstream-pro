package com.lagradost.cloudstream3.cloudsync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

const val CLOUD_SYNC_WORK_NAME = "work_cloud_sync"

class CloudSyncWorkManager(
    context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        return when (val result = CloudSyncManager.sync(applicationContext)) {
            is CloudSyncResult.Success -> Result.success()
            CloudSyncResult.Disabled -> Result.success()
            CloudSyncResult.AuthorizationRequired -> Result.failure()
            is CloudSyncResult.Unavailable -> {
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        }
    }
}

object CloudSyncScheduler {
    /** 0 or a negative interval cancels the periodic sync. */
    fun schedule(context: Context?, intervalHours: Long) {
        val appContext = context?.applicationContext ?: return
        val workManager = WorkManager.getInstance(appContext)

        if (intervalHours <= 0L) {
            workManager.cancelUniqueWork(CLOUD_SYNC_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequest.Builder(
            CloudSyncWorkManager::class.java,
            intervalHours,
            TimeUnit.HOURS,
        )
            .addTag(CLOUD_SYNC_WORK_NAME)
            .setConstraints(constraints)
            .build()

        workManager.enqueueUniquePeriodicWork(
            CLOUD_SYNC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    fun ensureScheduled(context: Context?) {
        val appContext = context?.applicationContext ?: return
        if (!CloudSyncSettings.isEnabled(appContext)) {
            WorkManager.getInstance(appContext).cancelUniqueWork(CLOUD_SYNC_WORK_NAME)
            return
        }
        schedule(appContext, CloudSyncSettings.intervalHours(appContext).toLong())
    }
}
