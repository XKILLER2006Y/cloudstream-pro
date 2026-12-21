package com.lagradost.cloudstream3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Wiring checks for Android-only and Gradle code that cannot run in a plain JVM
 * unit test. Behavioural tests for the extracted helpers live alongside them.
 */
class Batch3WiringRegressionTest {

    private fun read(relativePath: String): String {
        val file = listOf(File(relativePath), File("..", relativePath))
            .firstOrNull { it.exists() }
            ?: error("Missing project file: $relativePath")
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun installerReceiverUsesASignaturePermission() {
        val manifest = read("app/src/main/AndroidManifest.xml")
        assertTrue(
            manifest.contains(
                "android:name=\"\${applicationId}.permission.RECEIVE_INSTALL_STATUS\""
            )
        )
        assertTrue(manifest.contains("android:protectionLevel=\"signature\""))
        assertTrue(
            manifest.contains(
                "<uses-permission android:name=\"\${applicationId}.permission.RECEIVE_INSTALL_STATUS\" />"
            )
        )

        val installer = read("app/src/main/java/com/lagradost/cloudstream3/utils/PackageInstaller.kt")
        assertTrue(installer.contains(".permission.RECEIVE_INSTALL_STATUS"))

        val intentHelpers = read("app/src/main/java/com/lagradost/cloudstream3/utils/IntentHelpers.kt")
        assertTrue(intentHelpers.contains("requiredSenderPermission: String? = null"))
        assertTrue(
            intentHelpers.contains(
                "registerReceiver(receiver, actionFilter, requiredSenderPermission, null)"
            )
        )
    }

    @Test
    fun gitHashTaskUsesGitCommandAndHandlesPackedRefs() {
        val build = read("app/build.gradle.kts")
        assertTrue(build.contains("@get:Input\n    abstract val resolvedGitHash: Property<String>"))
        assertTrue(build.contains("providers.exec"))
        assertTrue(build.contains("commandLine(\"git\", \"rev-parse\", \"HEAD\")"))
        assertTrue(build.contains("packed-refs"))
    }

    @Test
    fun queueRegistersInstanceBeforeStartingAndCancellationIsRethrown() {
        val queue = read(
            "app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadQueueManager.kt"
        )
        val popStart = queue.indexOf("fun popQueue(")
        val registerIndex = queue.indexOf("DownloadQueueService.registerDownloadInstance(downloadInstance)")
        assertTrue(popStart >= 0 && registerIndex > popStart)
        assertFalse(
            "popQueue must not construct an instance after registering",
            queue.substring(popStart, registerIndex).contains("downloadInstance.startDownload()")
        )

        val service = read(
            "app/src/main/java/com/lagradost/cloudstream3/services/DownloadQueueService.kt"
        )
        val startIndex = service.indexOf("downloadInstance.startDownload()")
        assertTrue(startIndex >= 0)
        assertFalse(
            "The service must not register the instance after startDownload",
            service.substring(startIndex, minOf(service.length, startIndex + 260))
                .contains("_downloadInstances.update")
        )

        val downloadManager = read(
            "app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt"
        )
        assertTrue(
            Regex("catch \\(e: CancellationException\\)").findAll(downloadManager).count() >= 2
        )

        val testViewModel = read(
            "app/src/main/java/com/lagradost/cloudstream3/ui/settings/testing/TestViewModel2.kt"
        )
        assertTrue(testViewModel.contains("workerScope.launch"))
        assertTrue(testViewModel.contains("runCleanupSafely"))
    }
}
