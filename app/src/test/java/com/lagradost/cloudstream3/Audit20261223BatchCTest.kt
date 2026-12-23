package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.services.DownloadPauseRegistry
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadActionType
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadPauseCause
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.DownloadType
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager.downloadEvent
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
    fun pauseRegistryBlocksUserPauseUntilAutoResumeDispatchReleasesLock() {
        val registry = DownloadPauseRegistry()
        val id = 77
        assertTrue(registry.tryBeginNetworkPause(id, DownloadType.IsDownloading))
        registry.finishNetworkPauseDispatch(id)

        val resumeHoldingLock = CountDownLatch(1)
        val releaseResume = CountDownLatch(1)
        val resumeThread = Thread {
            registry.locked {
                assertTrue(registry.claimAutoResume(id, DownloadType.IsPaused))
                resumeHoldingLock.countDown()
                releaseResume.await(5, TimeUnit.SECONDS)
            }
        }
        resumeThread.start()
        assertTrue(resumeHoldingLock.await(5, TimeUnit.SECONDS))

        val userStarted = CountDownLatch(1)
        val userThread = Thread {
            userStarted.countDown()
            registry.markUserPaused(id)
        }
        userThread.start()
        assertTrue(userStarted.await(5, TimeUnit.SECONDS))
        releaseResume.countDown()
        resumeThread.join(5_000)
        userThread.join(5_000)

        assertTrue(registry.isUserPaused(id))
        assertFalse(registry.isAutoPaused(id))
        assertFalse(registry.claimAutoResume(id, DownloadType.IsPaused))
        assertFalse(
            registry.hasPendingNetworkResume(mapOf(id to DownloadType.IsPaused))
        )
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
                            when (step % 7) {
                                0 -> registry.tryBeginNetworkPause(id, DownloadType.IsDownloading)
                                1 -> registry.finishNetworkPauseDispatch(id)
                                2 -> registry.markUserPaused(id)
                                3 -> registry.markResumed(id)
                                4 -> registry.consumeNetworkPauseDispatch(id)
                                5 -> registry.restorePauseState(
                                    stored = mapOf(id to DownloadPauseCause.User),
                                    validIds = setOf(id),
                                ) {}
                                else -> {
                                    registry.hasPendingNetworkResume(
                                        mapOf(id to DownloadType.IsPaused)
                                    )
                                    registry.snapshotAutoPaused().forEach { snapshotId ->
                                        registry.claimAutoResume(snapshotId, DownloadType.IsPaused)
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
    fun networkPauseDispatchTagIsConsumedOnceSoManualPauseStillSticks() {
        val registry = DownloadPauseRegistry()
        val id = 12
        assertTrue(registry.tryBeginNetworkPause(id, DownloadType.IsDownloading))
        assertTrue(registry.consumeNetworkPauseDispatch(id))
        assertFalse(registry.consumeNetworkPauseDispatch(id))

        registry.markUserPaused(id)
        assertTrue(registry.isUserPaused(id))
        assertFalse(registry.isAutoPaused(id))
        assertFalse(registry.claimAutoResume(id, DownloadType.IsPaused))
        assertFalse(registry.hasPendingAutoPause())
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
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, path)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        throw IllegalStateException("Unable to resolve $path")
    }
}
