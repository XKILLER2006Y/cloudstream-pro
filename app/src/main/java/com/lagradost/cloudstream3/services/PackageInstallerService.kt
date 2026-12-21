package com.lagradost.cloudstream3.services

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
import android.os.Build.VERSION.SDK_INT
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.settings.ApkUpdater
import com.lagradost.cloudstream3.utils.ApkInstaller
import com.lagradost.cloudstream3.utils.ApkVerification
import com.lagradost.cloudstream3.utils.AppContextUtils.createNotificationChannel
import com.lagradost.cloudstream3.utils.AppFileLocations
import com.lagradost.cloudstream3.utils.UpdateVerification
import com.lagradost.cloudstream4.viewmodels.DigestPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.roundToInt

class PackageInstallerService : Service() {
    private var installer: ApkInstaller? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val baseNotification by lazy {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent =
            PendingIntentCompat.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT, false)

        NotificationCompat.Builder(this, UPDATE_CHANNEL_ID)
            .setAutoCancel(false)
            .setColorized(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            // If low priority then the notification might not show :(
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(ContextCompat.getColor(this, R.color.colorPrimary))
            .setContentTitle(getString(R.string.update_notification_downloading))
            .setContentIntent(pendingIntent)
            .setSmallIcon(R.drawable.rdload)
    }

    override fun onCreate() {
        this.createNotificationChannel(
            UPDATE_CHANNEL_ID,
            UPDATE_CHANNEL_NAME,
            UPDATE_CHANNEL_DESCRIPTION
        )
        try {
            if (SDK_INT >= 29)
                startForeground(UPDATE_NOTIFICATION_ID, baseNotification.build(), FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(UPDATE_NOTIFICATION_ID, baseNotification.build())
        } catch (e: Exception) {
            logError(e)
            stopSelf()
        }
    }

    private val updateLock = Mutex()

    private suspend fun downloadUpdate(
        url: String,
        expectedDigest: ByteArray,
        expectedPackageName: String,
    ): Boolean {
        try {
            val secureUrl = UpdateVerification.requireHttps(url)
            Log.d("PackageInstallerService", "Downloading update: $secureUrl")

            // Delete all old updates
            AppFileLocations.updatesDir(this).listFiles()?.forEach { stale ->
                stale.delete()
            }

            updateLock.withLock {
                updateNotificationProgress(
                    0f,
                    ApkInstaller.InstallProgressStatus.Downloading
                )

                val response = app.get(secureUrl)
                if (!response.isSuccessful) {
                    val code = response.code
                    response.okhttpResponse.close()
                    Log.e("PackageInstallerService", "Failed to download update: HTTP $code")
                    updateNotificationProgress(0f, ApkInstaller.InstallProgressStatus.Failed)
                    return false
                }

                val targetFile = File(
                    AppFileLocations.updatesDir(this),
                    "CloudStream-update.apk"
                )
                try {
                    val body = response.body
                    val totalSize = response.size ?: body.contentLength()
                    var lastNotifyTime = 0L
                    body.use { responseBody ->
                        responseBody.byteStream().use { inputStream ->
                            targetFile.outputStream().use { outputStream ->
                                ApkUpdater.transfer(
                                    writeStream = outputStream,
                                    readStream = inputStream,
                                    length = totalSize.takeIf { it > 0 },
                                    downloadProgress = { currentSize, total ->
                                        val size = total ?: totalSize
                                        if (size > 0L) {
                                            val now = android.os.SystemClock.elapsedRealtime()
                                            if (now - lastNotifyTime >= 250L || currentSize >= size) {
                                                lastNotifyTime = now
                                                val percentage =
                                                    (currentSize / size.toFloat()).coerceIn(0f, 1f)
                                                updateNotificationProgress(
                                                    percentage,
                                                    ApkInstaller.InstallProgressStatus.Downloading
                                                )
                                            }
                                        }
                                    },
                                    digest = DigestPair("sha256", expectedDigest),
                                )
                            }
                        }
                    }

                    // Package name and signer are checked before the bytes reach
                    // a PackageInstaller session.
                    ApkVerification.requireValidUpdate(this, targetFile, expectedPackageName)

                    var installSucceeded = false
                    installer?.unregisterInstallActionReceiver()
                    installer = ApkInstaller(this)
                    targetFile.inputStream().use { inputStream ->
                        installer?.installApk(this, inputStream, targetFile.length(), { _ -> }) { status ->
                            if (status == ApkInstaller.InstallProgressStatus.Installing) {
                                installSucceeded = true
                            }
                            updateNotificationProgress(0f, status)
                        }
                    }
                    return installSucceeded
                } finally {
                    targetFile.delete()
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
            updateNotificationProgress(0f, ApkInstaller.InstallProgressStatus.Failed)
            return false
        }
    }

    private fun updateNotificationProgress(
        percentage: Float,
        state: ApkInstaller.InstallProgressStatus
    ) {
//        Log.d(LOG_TAG, "Downloading app update progress $percentage | $state")
        val text = when (state) {
            ApkInstaller.InstallProgressStatus.Installing -> R.string.update_notification_installing
            ApkInstaller.InstallProgressStatus.Preparing, ApkInstaller.InstallProgressStatus.Downloading -> R.string.update_notification_downloading
            ApkInstaller.InstallProgressStatus.Failed -> R.string.update_notification_failed
        }

        val newNotification = NotificationCompat.Builder(this, UPDATE_CHANNEL_ID)
            .setAutoCancel(state == ApkInstaller.InstallProgressStatus.Failed)
            .setColorized(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setColor(ContextCompat.getColor(this, R.color.colorPrimary))
            .setContentTitle(getString(text))
            .setContentIntent(
                PendingIntentCompat.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    false
                )
            )
            .setSmallIcon(if (state == ApkInstaller.InstallProgressStatus.Failed) R.drawable.rderror else R.drawable.rdload)
            .apply {
                if (state != ApkInstaller.InstallProgressStatus.Failed) {
                    setProgress(
                        10000, (10000 * percentage).roundToInt(),
                        state != ApkInstaller.InstallProgressStatus.Downloading
                    )
                }
            }
            .build()

        val notificationManager =
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        // Persistent notification on failure
        val id =
            if (state == ApkInstaller.InstallProgressStatus.Failed) UPDATE_NOTIFICATION_ID + 1 else UPDATE_NOTIFICATION_ID
        notificationManager.notify(id, newNotification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL)
        val digest = intent?.getStringExtra(EXTRA_DIGEST)
        val expectedPackage = intent?.getStringExtra(EXTRA_PACKAGE)
        if (url.isNullOrBlank() || digest.isNullOrBlank() || expectedPackage.isNullOrBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val expectedDigest = try {
            UpdateVerification.parseSha256Hex(digest)
        } catch (t: Throwable) {
            Log.e("PackageInstallerService", "Rejecting update without a valid digest", t)
            stopSelf()
            return START_NOT_STICKY
        }
        // Release a stale session left by a previous process before opening a new one.
        ApkInstaller.releaseExpiredDelayedInstaller()
        downloadJob?.cancel()
        val job = serviceScope.launch {
            downloadUpdate(url, expectedDigest, expectedPackage)
            // Close the service after the update is done
            // If no sleep then the install prompt may not appear and the notification
            // will disappear instantly
            delay(10_000)
            stopSelfResult(startId)
        }
        downloadJob = job
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        serviceScope.cancel()
        installer?.unregisterInstallActionReceiver()
        installer = null
        // Delayed installs intentionally outlive the service (the user taps the
        // prompt later), but an expired session must not stay open forever.
        ApkInstaller.releaseExpiredDelayedInstaller(this)
        super.onDestroy()
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onTimeout(reason: Int) {
        downloadJob?.cancel()
        stopSelf()
        Log.e("PackageInstallerService", "Service stopped due to timeout: $reason")
    }

    companion object {
        private const val EXTRA_URL = "EXTRA_URL"
        private const val EXTRA_DIGEST = "EXTRA_DIGEST"
        private const val EXTRA_PACKAGE = "EXTRA_PACKAGE"

        const val UPDATE_CHANNEL_ID = "cloudstream3.updates"
        const val UPDATE_CHANNEL_NAME = "App Updates"
        const val UPDATE_CHANNEL_DESCRIPTION = "App updates notification channel"
        const val UPDATE_NOTIFICATION_ID = 68454136 // Random unique

        fun getIntent(
            context: Context,
            url: String,
            digest: String? = null,
            expectedPackageName: String? = null,
        ): Intent {
            return Intent(context, PackageInstallerService::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_DIGEST, digest)
                .putExtra(EXTRA_PACKAGE, expectedPackageName)
        }
    }
}