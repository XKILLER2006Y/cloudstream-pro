package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the Cast reliability fixes that cannot run on the JVM: the manager's stale-state gate,
 * shared connect/watchdog deadline, pending-request dispatch and caller error-toast behavior.
 */
class CastReliabilityRegressionTest {
    private fun readSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        val file = candidates.firstOrNull { it.exists() } ?: File(relativePath)
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun `connected check requires a real cast session instead of stale cast state`() {
        val source = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt")
        assertTrue(
            source.contains(
                "fun isAnyCastConnected(context: Context?): Boolean =\n" +
                    "        getCurrentCastSession(context) != null"
            )
        )
        assertFalse(source.contains("isConnectedToChromecast"))
    }

    @Test
    fun `result start cast does not overwrite a specific cast error toast`() {
        val source = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultViewModel2.kt")
        assertTrue(
            source.contains(
                "if (!started &&\n" +
                    "            com.lagradost.cloudstream3.cast.TvCastManager.state.value.errorMessage == null\n" +
                    "        ) {\n" +
                    "            showToast(R.string.cast_start_failed, Toast.LENGTH_SHORT)\n" +
                    "        }"
            )
        )
        // Play taps only reroute to Cast through the fixed session-backed check.
        assertTrue(
            source.contains("if (com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(ctx)) {\n" +
                "                        handleEpisodeClickEvent(\n" +
                "                            click.copy(action = ACTION_CHROME_CAST_EPISODE)")
        )
    }

    @Test
    fun `dispatch uses the shared connection deadline and aligns the watchdog`() {
        val source = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt")
        assertTrue(source.contains("CastConnectionPolicy.connectDeadlineMs(System.currentTimeMillis())"))
        assertTrue(source.contains("CastConnectionPolicy.queueDeadlineMs("))
        assertTrue(source.contains("CastConnectionPolicy.watchdogDelayMs(System.currentTimeMillis(), deadline)"))
        assertTrue(source.contains("if (pendingCastAction === action)"))
        assertTrue(source.contains("if (getCurrentCastSession(ctx) != null) {"))
        assertTrue(source.contains("val sessionAfterPark = getCurrentCastSession(ctx)"))
        assertFalse(source.contains("delay(7_000L)"))
        assertFalse(source.contains("within 7s"))
        assertFalse(source.contains("+ 8_000L"))
    }

    @Test
    fun `connect device retries stale selected routes and gates the picker callback`() {
        val manager = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt")
        val picker = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastPickerSheet.kt")

        assertTrue(manager.contains("fun connectDevice(context: Context, device: TvDevice): Boolean"))
        assertTrue(manager.contains("if (route.isSelected && isCastContextInitialized(appCtx))"))
        assertTrue(manager.contains("router.unselect(MediaRouter.UNSELECT_REASON_UNKNOWN)"))
        assertTrue(manager.contains("router.selectRoute(route)"))
        assertTrue(
            picker.contains(
                "if (TvCastManager.connectDevice(activity, device)) {\n" +
                    "                dialog.dismissSafe(activity)\n" +
                    "                onDeviceSelected?.invoke(device)\n" +
                    "            }"
            )
        )
    }

    @Test
    fun `cast entry points clear stale errors before dispatching or rejecting`() {
        val source = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt")
        val media = "_state.update { it.copy(errorMessage = null) }\n" +
            "        val ctx = activity?.applicationContext ?: appContext ?: return false"
        assertEquals(2, Regex(Regex.escape(media)).findAll(source).count())
    }

    @Test
    fun `watchdog lifecycle cleans up on start failure end and stop`() {
        val source = readSource("app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt")
        val start = source.substringAfter("fun onChromecastSessionStarted()")
            .substringBefore("fun reattachChromecastSession")
        assertTrue(start.contains("pendingCastWatchdogJob?.cancel()"))
        assertTrue(start.contains("pendingChromecastConnectUntilMs = 0L"))
        assertTrue(start.contains("pendingCastAction.also { pendingCastAction = null }"))

        val startFailed = source.substringAfter("fun onChromecastSessionStartFailed()")
            .substringBefore("fun onChromecastSessionEnded")
        assertTrue(startFailed.contains("pendingCastWatchdogJob?.cancel()"))
        assertTrue(startFailed.contains("pendingChromecastConnectUntilMs = 0L"))
        assertTrue(startFailed.contains("pendingCastAction != null"))

        val ended = source.substringAfter("fun onChromecastSessionEnded")
            .substringBefore("fun notifyChromecastStateChanged")
        assertTrue(ended.contains("pendingCastWatchdogJob?.cancel()"))
        assertTrue(ended.contains("pendingCastAction = null"))
    }
}
