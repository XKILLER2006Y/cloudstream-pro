package com.lagradost.cloudstream3.services

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.os.Build.VERSION.SDK_INT
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.*
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.AppContextUtils.createNotificationChannel
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiDubstatusSettings
import com.lagradost.cloudstream3.utils.Coroutines.ioWork
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllSubscriptions
import com.lagradost.cloudstream3.utils.DataStoreHelper.getDub
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.getImageBitmapFromUrl
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

const val SUBSCRIPTION_CHANNEL_ID = "cloudstream3.subscriptions"
const val SUBSCRIPTION_WORK_NAME = "work_subscription"
const val SUBSCRIPTION_CHANNEL_NAME = "Subscriptions"
const val SUBSCRIPTION_CHANNEL_DESCRIPTION = "Notifications for new episodes on subscribed shows"
const val SUBSCRIPTION_NOTIFICATION_ID = 938712897 // Random unique

class SubscriptionWorkManager(val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {
    companion object {
        private const val TAG = "SubscriptionWorkManager"

        fun enqueuePeriodicWork(context: Context?) {
            if (context == null) return

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val periodicSyncDataWork =
                PeriodicWorkRequest.Builder(SubscriptionWorkManager::class.java, 6, TimeUnit.HOURS)
                    .addTag(SUBSCRIPTION_WORK_NAME)
                    .setConstraints(constraints)
                    .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                SUBSCRIPTION_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                periodicSyncDataWork
            )

            // Uncomment below for testing

//            val oneTimeSyncDataWork =
//                OneTimeWorkRequest.Builder(SubscriptionWorkManager::class.java)
//                    .addTag(SUBSCRIPTION_WORK_NAME)
//                    .setConstraints(constraints)
//                    .build()
//
//            WorkManager.getInstance(context).enqueue(oneTimeSyncDataWork)
        }
    }

    private fun buildProgressNotification(max: Int, progress: Int, indeterminate: Boolean) =
        NotificationCompat.Builder(context, SUBSCRIPTION_CHANNEL_ID)
            .setAutoCancel(false)
            .setColorized(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(ContextCompat.getColor(context, R.color.colorPrimary))
            .setContentTitle(context.getString(R.string.subscription_in_progress_notification))
            .setSmallIcon(com.google.android.gms.cast.framework.R.drawable.quantum_ic_refresh_white_24)
            .setProgress(max, progress, indeterminate)
            .build()

    private fun buildUpdateNotification(
        title: String?,
        description: String,
        pendingIntent: PendingIntent?,
        poster: android.graphics.Bitmap?
    ) =
        NotificationCompat.Builder(context, SUBSCRIPTION_CHANNEL_ID)
            .setColorized(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(ContextCompat.getColor(context, R.color.colorPrimary))
            .setSmallIcon(R.drawable.ic_cloudstream_monochrome_big)
            .setContentTitle(title)
            .setContentText(description)
            .setContentIntent(pendingIntent)
            .setLargeIcon(poster)
            .build()

    private val notificationManager: NotificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun hasNotificationPermission(): Boolean {
        return SDK_INT < 33 || ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun updateProgress(max: Int, progress: Int, indeterminate: Boolean) {
        if (!hasNotificationPermission()) return
        notificationManager.notify(
            SUBSCRIPTION_NOTIFICATION_ID, buildProgressNotification(max, progress, indeterminate)
        )
    }

    override suspend fun doWork(): Result {
        try {
            // A bad plugin that crashes at startup must not be retried from the
            // background, where the user cannot reach the safe-mode dialog.
            if (SubscriptionWorkerPolicy.shouldSkipPluginWork(
                    lastError = MainActivity.lastError,
                    safeModeFilePresent = PluginManager.checkSafeModeFile(),
                )
            ) {
                Log.w(TAG, "Skipping subscription work: safe mode is active")
                return Result.success()
            }

            val subscriptions = getAllSubscriptions()
            if (subscriptions.isEmpty()) {
                return Result.success()
            }

            context.createNotificationChannel(
                SUBSCRIPTION_CHANNEL_ID,
                SUBSCRIPTION_CHANNEL_NAME,
                SUBSCRIPTION_CHANNEL_DESCRIPTION
            )

            val initialProgressNotification = buildProgressNotification(0, 0, true)
            val foregroundInfo = if (SDK_INT >= 29)
                ForegroundInfo(
                    SUBSCRIPTION_NOTIFICATION_ID,
                    initialProgressNotification,
                    FOREGROUND_SERVICE_TYPE_DATA_SYNC
                ) else ForegroundInfo(SUBSCRIPTION_NOTIFICATION_ID, initialProgressNotification)
            var isForegroundActive = false
            try {
                setForeground(foregroundInfo)
                isForegroundActive = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                logError(e)
            }

            try {
                val max = subscriptions.size
                val progress = AtomicInteger(0)

                if (isForegroundActive) {
                    updateProgress(max, progress.get(), true)
                }

                // We need all plugins loaded.
                PluginManager.___DO_NOT_CALL_FROM_A_PLUGIN_loadAllOnlinePlugins(context)
                PluginManager.___DO_NOT_CALL_FROM_A_PLUGIN_loadAllLocalPlugins(context, false)

                val semaphore = Semaphore(3)
                subscriptions.amap { savedData ->
                    semaphore.withPermit {
                        try {
                            val id = savedData.id ?: return@withPermit null
                            val api = getApiFromNameNull(savedData.apiName) ?: return@withPermit null

                            // Reasonable timeout to prevent having this worker run forever.
                            val response = withTimeoutOrNull(60_000) {
                                api.load(savedData.url) as? EpisodeResponse
                            } ?: return@withPermit null

                            val dubPreference =
                                getDub(id) ?: if (
                                    context.getApiDubstatusSettings().contains(DubStatus.Dubbed)
                                ) {
                                    DubStatus.Dubbed
                                } else {
                                    DubStatus.Subbed
                                }

                            val latestEpisodes = response.getLatestEpisodes()
                            val latestPreferredEpisode = latestEpisodes[dubPreference]

                            val (shouldUpdate, latestEpisode) = if (latestPreferredEpisode != null) {
                                val latestSeenEpisode =
                                    savedData.lastSeenEpisodeCount[dubPreference] ?: Int.MIN_VALUE
                                val shouldUpdate = latestPreferredEpisode > latestSeenEpisode
                                shouldUpdate to latestPreferredEpisode
                            } else {
                                val latestEpisode = latestEpisodes[DubStatus.None] ?: Int.MIN_VALUE
                                val latestSeenEpisode =
                                    savedData.lastSeenEpisodeCount[DubStatus.None] ?: Int.MIN_VALUE
                                val shouldUpdate = latestEpisode > latestSeenEpisode
                                shouldUpdate to latestEpisode
                            }

                            DataStoreHelper.updateSubscribedData(
                                id,
                                savedData,
                                response
                            )

                            if (shouldUpdate) {
                                val updateHeader = savedData.name
                                val updateDescription = txt(
                                    R.string.subscription_episode_released,
                                    latestEpisode,
                                    savedData.name
                                ).asString(context)

                                val intent = Intent(context, MainActivity::class.java).apply {
                                    data = savedData.url.toUri()
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                }.putExtra(MainActivity.API_NAME_EXTRA_KEY, api.name)

                                val pendingIntent =
                                    PendingIntentCompat.getActivity(
                                        context,
                                        id,
                                        intent,
                                        PendingIntent.FLAG_UPDATE_CURRENT,
                                        false
                                    )

                                val poster = ioWork {
                                    savedData.posterUrl?.let { url ->
                                        context.getImageBitmapFromUrl(
                                            url,
                                            savedData.posterHeaders
                                        )
                                    }
                                }

                                val updateNotification = buildUpdateNotification(
                                    updateHeader,
                                    updateDescription,
                                    pendingIntent,
                                    poster
                                )

                                if (hasNotificationPermission()) {
                                    notificationManager.notify(id, updateNotification)
                                }
                            }

                            val doneCount = progress.incrementAndGet()
                            if (isForegroundActive) {
                                updateProgress(max, doneCount, false)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            logError(t)
                        }
                    }
                }

                return Result.success()
            } finally {
                notificationManager.cancel(SUBSCRIPTION_NOTIFICATION_ID)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            // ye, while this is not correct, but because gods know why android just crashes
            // and this causes major battery usage as it retries it inf times. This is better, just
            // in case android decides to be android and fuck us
            return Result.success()
        }
    }
}