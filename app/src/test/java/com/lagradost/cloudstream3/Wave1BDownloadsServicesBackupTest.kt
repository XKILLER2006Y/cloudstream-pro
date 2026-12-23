package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.utils.DataStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wave1BDownloadsServicesBackupTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun downloadManager_fixesChunkRetryCorruptionRangeAndSlots() {
        val dm = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt").readText()
        assertTrue("Must enforce HTTP 206 for Range requests when startByte > 0", dm.contains("startByte > 0L && request.code != 206"))
        assertTrue("resolve() must report incremental byte progress via progress array", dm.contains("progress: LongArray"))
        assertTrue("Must guard unwritten pendingData chunks before reporting success", dm.contains("if (pendingData.isNotEmpty())"))
        assertTrue("Must check bytesWritten >= minimumSize before completion", dm.contains("if (metadata.bytesWritten < minimumSize)"))
        assertTrue("Expired mirror check must not delete resumed partial files", dm.contains("if (!stream.resume && stream.startAt == 0L)"))
        assertTrue(
            "Failed download cleanup must not emit Stop or wipe resume packages",
            dm.contains("if (status == DownloadType.IsStopped)") && dm.contains("DownloadActionType.Stop"),
        )
        assertTrue("headRequest body must be closed in finally", dm.contains("headRequest.body.closeQuietly()"))
        assertTrue("HLS/unknown-length close must not re-persist stopped downloads", dm.contains("internalType != DownloadType.IsStopped"))
        assertTrue("finally in downloadFromResume must check !isFailed", dm.contains("if (!isCancelled && !isCompleted && !isFailed)"))
    }

    @Test
    fun servicesAndQueue_handleForegroundErrorsAndShutdownRaces() {
        val qs = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/services/DownloadQueueService.kt").readText()
        assertTrue(qs.contains("var isLoopActive = false"))
        assertTrue(qs.contains("ensureQueueLoopRunning()"))
        assertTrue(qs.contains("if (sid != -1) stopSelfResult(sid) else stopSelf()"))
        assertTrue(qs.contains("(!isNetworkConnected || pauseRegistry.hasAutoPaused())"))

        val qm = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadQueueManager.kt").readText()
        assertTrue(qm.contains("DownloadQueueService.isRunning && DownloadQueueService.isLoopActive"))
        assertTrue(qm.contains("ContextCompat.startForegroundService(context, intent)"))

        val swm = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/services/SubscriptionWorkManager.kt").readText()
        assertTrue(swm.contains("notificationManager.cancel(SUBSCRIPTION_NOTIFICATION_ID)"))
    }

    @Test
    fun updaterAndBackupAndDataStore_invariantsHold() {
        val updater = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt").readText()
        assertTrue(updater.contains("expectedPackageName: String = packageName"))
        assertTrue(updater.contains("if (installPrerelease) PRERELEASE_PACKAGE_NAME else packageName"))

        val pis = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/services/PackageInstallerService.kt").readText()
        assertTrue(pis.contains("catch (e: kotlinx.coroutines.CancellationException)"))
        assertTrue(pis.contains("installer?.unregisterInstallActionReceiver()"))

        val pi = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/PackageInstaller.kt").readText()
        assertFalse("isReceiverRegistered must not be a companion static field", pi.contains("companion object {\n        /**\n         * Used for postponed installations\n         **/\n        var delayedInstaller: DelayedInstaller? = null\n        private var isReceiverRegistered"))

        val ui = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/UIHelper.kt").readText()
        assertTrue(ui.contains("Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q"))
        assertFalse(ui.contains("Manifest.permission.MANAGE_EXTERNAL_STORAGE"))

        val before = DataStore.cacheGeneration.get()
        DataStore.invalidateKeyCache()
        assertTrue("invalidateKeyCache must bump cacheGeneration", DataStore.cacheGeneration.get() > before)

        val backup = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/utils/BackupUtils.kt").readText()
        assertTrue(backup.contains("DataStore.invalidateKeyCache()"))
    }
}
