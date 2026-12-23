package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.services.DownloadPauseRegistry
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadActionType
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadPauseCause
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Audit20261223BatchCTest {

    private fun metadata(id: Int? = null): VideoDownloadManager.DownloadMetaData =
        VideoDownloadManager.DownloadMetaData(
            id = id,
            linkHash = 1,
            createNotificationCallback = {},
            isHLS = false,
        )

    @Test
    fun stoppedStateCannotBeOverwrittenByPendingDownloadingPausedFailedOrDone() {
        val metadata = metadata()
        assertTrue(metadata.markPending())
        assertTrue(metadata.beginDownloading())
        assertTrue(metadata.markPaused())
        assertFalse("Paused download must wait for an explicit resume", metadata.beginDownloading())
        assertFalse("Paused download must not complete", metadata.markDone())
        assertEquals(DownloadType.IsPaused, metadata.type)

        assertTrue(metadata.markStopped())
        assertEquals(DownloadType.IsStopped, metadata.type)
        assertFalse(metadata.markPending())
        assertFalse(metadata.beginDownloading())
        assertFalse(metadata.resume())
        assertFalse(metadata.markPaused())
        assertFalse(metadata.markFailed())
        assertFalse(metadata.markDone())
        assertEquals(DownloadType.IsStopped, metadata.type)
    }

    @Test
    fun stopListenerRunsOnceAcrossRepeatedStopAndTerminalAttempts() {
        val metadata = metadata()
        val calls = AtomicInteger()
        metadata.setOnStop { calls.incrementAndGet() }

        assertTrue(metadata.markStopped())
        assertFalse(metadata.markStopped())
        metadata.markPending()
        metadata.resume()
        metadata.markPaused()
        metadata.markFailed()
        metadata.markDone()

        assertEquals(DownloadType.IsStopped, metadata.type)
        assertEquals(1, calls.get())
    }

    @Test
    fun stopListenerRegisteredAfterTerminalStateStillCancelsLateWorker() {
        val metadata = metadata()
        assertTrue(metadata.markStopped())
        val calls = AtomicInteger()
        metadata.setOnStop { calls.incrementAndGet() }
        assertEquals(1, calls.get())
    }

    @Test
    fun downloadEventsUseStateMachineAndPauseCannotComplete() {
        val id = 0x5D2C03
        val metadata = metadata(id = id)
        val stopCalls = AtomicInteger()
        metadata.setOnStop { stopCalls.incrementAndGet() }
        try {
            downloadEvent.invoke(id to DownloadActionType.Pause)
            assertEquals(DownloadType.IsPaused, metadata.type)
            assertFalse(metadata.markDone())
            assertFalse(metadata.beginDownloading())

            downloadEvent.invoke(id to DownloadActionType.Resume)
            assertEquals(DownloadType.IsDownloading, metadata.type)
            assertTrue(metadata.beginDownloading())

            downloadEvent.invoke(id to DownloadActionType.Stop)
            assertEquals(DownloadType.IsStopped, metadata.type)
            assertEquals(1, stopCalls.get())

            downloadEvent.invoke(id to DownloadActionType.Stop)
            downloadEvent.invoke(id to DownloadActionType.Pause)
            downloadEvent.invoke(id to DownloadActionType.Resume)
            assertEquals(DownloadType.IsStopped, metadata.type)
            assertEquals(1, stopCalls.get())
        } finally {
            metadata.close()
        }
    }

    @Test
    fun concurrentStopTransitionsInvokeListenerExactlyOnce() {
        repeat(200) {
            val metadata = metadata()
            val calls = AtomicInteger()
            metadata.setOnStop { calls.incrementAndGet() }
            val threads = 8
            val start = CountDownLatch(1)
            val done = CountDownLatch(threads)
            val winners = AtomicInteger()
            repeat(threads) {
                Thread {
                    try {
                        start.await()
                        if (metadata.markStopped()) winners.incrementAndGet()
                    } finally {
                        done.countDown()
                    }
                }.start()
            }
            start.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(DownloadType.IsStopped, metadata.type)
            assertEquals(1, winners.get())
            assertEquals(1, calls.get())
            assertFalse(metadata.beginDownloading())
            assertFalse(metadata.markDone())
        }
    }

    @Test
    fun allDownloadPathsUseGuardedStartAndCompletionTransitions() {
        val source = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt"
        ).readText()
        assertTrue(
            "Direct, HLS and DASH paths must wait/guard start",
            source.windowed("awaitDownloadStart(metadata)".length).count {
                it == "awaitDownloadStart(metadata)"
            } >= 3
        )
        assertTrue(
            "Direct, HLS and DASH paths must atomically claim completion",
            source.windowed("awaitDownloadCompletion(metadata)".length).count {
                it == "awaitDownloadCompletion(metadata)"
            } >= 3
        )
        assertFalse(source.contains("metadata.type = DownloadType."))
        assertFalse(
            "DASH poll must not turn a user pause back into downloading",
            source.contains("if (metadata.type == DownloadType.IsPaused) {\n" +
                "                        metadata.resume()\n" +
                "                    }")
        )
    }

    @Test
    fun userPauseInvalidatesInFlightAutoResumeClaimAndReassertionToken() {
        val registry = DownloadPauseRegistry()
        val id = 77
        registry.markFailedOffline(id)
        val epoch = registry.beginAutoResumeDispatch(id, DownloadType.IsPaused)
        assertTrue("Auto-resume should be granted an epoch", epoch != null)
        assertTrue(registry.isInterventionCurrent(id, epoch!!))
        assertFalse(registry.hasPendingAutoPause())

        registry.markUserPaused(id)
        assertFalse(
            "User Pause must invalidate the in-flight auto-resume claim",
            registry.isInterventionCurrent(id, epoch),
        )
        assertTrue(registry.isUserPaused(id))
        assertFalse(registry.isAutoPaused(id))
        assertFalse(
            registry.hasPendingNetworkResume(mapOf(id to DownloadType.IsPaused))
        )

        val token = registry.beginUserPauseReassertion(id, epoch)
        assertTrue("User pause should be eligible for repair", token != null)
        assertTrue(registry.isUserPauseReassertionCurrent(id, token!!))
        assertTrue(
            registry.updateUserPauseStatusIfCurrent(id, token) { true } == true
        )

        registry.markResumed(id)
        assertFalse(
            "Manual Resume must invalidate a pending user-pause repair",
            registry.isUserPauseReassertionCurrent(id, token),
        )
        assertTrue(registry.updateUserPauseStatusIfCurrent(id, token) { true } == null)
        assertTrue(registry.beginUserPauseReassertion(id, epoch) == null)
        assertFalse(registry.isInterventionCurrent(id, epoch))
    }

    @Test
    fun automaticResumePreservesConcurrentUserPauseAndNewerClaimWins() {
        val registry = DownloadPauseRegistry()
        val id = 91
        registry.markFailedOffline(id)
        val first = registry.beginAutoResumeDispatch(id, DownloadType.IsPaused)!!
        val second = registry.beginAutoResumeDispatch(id, DownloadType.IsPaused)!!
        assertFalse(
            "A newer automatic claim must invalidate the older in-flight claim",
            registry.isInterventionCurrent(id, first),
        )
        assertTrue(registry.isInterventionCurrent(id, second))

        registry.markUserPaused(id)
        registry.markResumed(id, automatic = true)
        assertTrue(registry.isUserPaused(id))
        assertFalse(registry.isInterventionCurrent(id, second))

        // Manual resume is what clears the user-pause record and bumps the epoch.
        registry.markResumed(id)
        assertFalse(registry.isUserPaused(id))
        assertFalse(registry.isAutoPaused(id))
    }

    @Test
    fun pauseRegistryOperationsAreSafeUnderConcurrentMutationAndIteration() {
        val registry = DownloadPauseRegistry()
        val errors = CopyOnWriteArrayList<Throwable>()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 4).map { worker ->
                pool.submit {
                    try {
                        repeat(3000) { step ->
                            val id = (worker * 17 + step) % 64
                            when (step % 9) {
                                0 -> registry.tryBeginNetworkPause(id, DownloadType.IsDownloading)
                                1 -> registry.withNetworkPauseDispatch(id) {
                                    registry.consumeNetworkPauseDispatch(id)
                                }
                                2 -> registry.markUserPaused(id)
                                3 -> registry.markResumed(id, automatic = step % 2 == 0)
                                4 -> {
                                    val epoch = registry.beginAutoResumeDispatch(
                                        id,
                                        DownloadType.IsPaused,
                                    )
                                    if (epoch != null) {
                                        registry.isInterventionCurrent(id, epoch)
                                        registry.updateInterventionStatusIfCurrent(id, epoch) { true }
                                        registry.beginUserPauseReassertion(id, epoch)?.let { token ->
                                            registry.isUserPauseReassertionCurrent(id, token)
                                            registry.updateUserPauseStatusIfCurrent(id, token) { true }
                                        }
                                    }
                                }
                                5 -> registry.restorePauseState(
                                    stored = mapOf(id to DownloadPauseCause.User),
                                    validIds = setOf(id),
                                ) {}
                                6 -> registry.withAutoResumeDispatch(id) {
                                    registry.consumeAutoResumeDispatch(id)
                                    registry.consumeAutoResumeDispatch(id)
                                }
                                7 -> registry.beginLingeringAutoResumeDispatch(id)
                                else -> {
                                    registry.hasPendingNetworkResume(
                                        mapOf(id to DownloadType.IsPaused)
                                    )
                                    registry.snapshotAutoPaused().forEach { snapshotId ->
                                        registry.beginAutoResumeDispatch(
                                            snapshotId,
                                            DownloadType.IsPaused,
                                        )
                                    }
                                    registry.snapshotUserPaused().forEach { _ -> }
                                    registry.hasAutoPaused()
                                    registry.hasPendingAutoPause()
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    }
                }
            }
            tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("Concurrent pause registry access failed: $errors", errors.isEmpty())
    }

    @Test
    fun dispatchMarkersAreThreadLocalConsumedOnceAndCleanedUp() {
        val registry = DownloadPauseRegistry()
        val id = 12
        assertTrue(registry.tryBeginNetworkPause(id, DownloadType.IsDownloading))
        assertFalse("Only the dispatching thread may consume a marker", registry.consumeNetworkPauseDispatch(id))
        registry.withNetworkPauseDispatch(id) {
            assertFalse(registry.consumeAutoResumeDispatch(id))
            assertTrue(registry.consumeNetworkPauseDispatch(id))
            assertFalse(registry.consumeNetworkPauseDispatch(id))
        }
        assertFalse(registry.consumeNetworkPauseDispatch(id))

        registry.withAutoResumeDispatch(id) {
            assertTrue(registry.consumeAutoResumeDispatch(id))
            assertFalse(registry.consumeAutoResumeDispatch(id))
        }
        assertFalse(registry.consumeAutoResumeDispatch(id))

        // A throwing block still clears the marker.
        runCatching {
            registry.withNetworkPauseDispatch(id) { throw IllegalStateException("boom") }
        }
        assertFalse(registry.consumeNetworkPauseDispatch(id))

        registry.markUserPaused(id)
        assertTrue(registry.isUserPaused(id))
        assertFalse(registry.isAutoPaused(id))
        assertFalse(registry.beginAutoResumeDispatch(id, DownloadType.IsPaused) != null)
        assertFalse(registry.hasPendingAutoPause())
    }

    @Test
    fun serviceAutoResumeDispatchUsesEpochAndAutoResumeListenerTags() {
        val source = resolveProjectFile(
            "app/src/main/java/com/lagradost/cloudstream3/services/DownloadQueueService.kt"
        ).readText().replace("\r\n", "\n")
        val listener = source.substringAfter(
            "VideoDownloadManager.DownloadActionType.Resume -> {"
        )
        assertTrue(
            listener.contains("val automatic = pauseRegistry.consumeAutoResumeDispatch(event.first)")
        )
        assertTrue(
            listener.contains("pauseRegistry.markResumed(event.first, automatic = automatic)")
        )
        assertTrue(
            "Auto Resume dispatch must be tagged so the listener cannot clear a user pause",
            source.contains(
                "pauseRegistry.withAutoResumeDispatch(id) {\n" +
                    "            VideoDownloadManager.downloadEvent.invoke(\n" +
                    "                id to VideoDownloadManager.DownloadActionType.Resume\n" +
                    "            )\n" +
                    "        }"
            )
        )
        assertTrue(
            source.contains("pauseRegistry.updateInterventionStatusIfCurrent(id, epoch)")
        )
        assertTrue(
            source.contains("pauseRegistry.updateUserPauseStatusIfCurrent(id, userPauseEpoch)")
        )
        assertTrue(
            "Reassertion Pause dispatch must be tagged as an internal network-pause repair",
            source.contains(
                "pauseRegistry.withNetworkPauseDispatch(id) {\n" +
                    "            VideoDownloadManager.downloadEvent.invoke(\n" +
                    "                id to VideoDownloadManager.DownloadActionType.Pause\n" +
                    "            )\n" +
                    "        }"
            )
        )
    }

    @Test
    fun awaitStateChangeWakesOnResumeStopAndFailureWithoutPolling() = runBlocking {
        val resumed = metadata()
        assertTrue(resumed.markPaused())
        val awaitResume = async(Dispatchers.Default) { resumed.awaitStateChange() }
        delay(20)
        assertFalse(awaitResume.isCompleted)
        assertTrue(resumed.resume())
        assertEquals(
            DownloadType.IsDownloading,
            withTimeout(1_000) { awaitResume.await() },
        )

        val stopped = metadata()
        assertTrue(stopped.markPaused())
        val awaitStop = async(Dispatchers.Default) { stopped.awaitStateChange() }
        delay(20)
        assertFalse(awaitStop.isCompleted)
        assertTrue(stopped.markStopped())
        assertEquals(
            DownloadType.IsStopped,
            withTimeout(1_000) { awaitStop.await() },
        )

        val failed = metadata()
        assertTrue(failed.markPaused())
        val awaitFailed = async(Dispatchers.Default) { failed.awaitStateChange() }
        delay(20)
        assertFalse(awaitFailed.isCompleted)
        assertTrue(failed.markFailed())
        assertEquals(
            DownloadType.IsFailed,
            withTimeout(1_000) { awaitFailed.await() },
        )

        val alreadyDone = metadata()
        assertTrue(alreadyDone.markDone())
        assertEquals(
            DownloadType.IsDone,
            withTimeout(1_000) { alreadyDone.awaitStateChange() },
        )
    }

    @Test
    fun restorePauseStatePublishesUserPausedStatusUnderRegistryLock() {
        val registry = DownloadPauseRegistry()
        val applied = mutableListOf<Int>()
        val stale = registry.restorePauseState(
            stored = mapOf(1 to DownloadPauseCause.User, 2 to DownloadPauseCause.Auto, 3 to DownloadPauseCause.User),
            validIds = setOf(1, 2),
        ) { applied.add(it) }
        assertEquals(setOf(3), stale)
        assertEquals(listOf(1), applied)
        assertTrue(registry.isUserPaused(1))
        assertFalse(registry.isAutoPaused(1))
        assertTrue(registry.isAutoPaused(2))
        assertFalse(registry.isUserPaused(2))
    }

    private fun resolveProjectFile(path: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        throw IllegalStateException("Unable to resolve $path")
    }
}
