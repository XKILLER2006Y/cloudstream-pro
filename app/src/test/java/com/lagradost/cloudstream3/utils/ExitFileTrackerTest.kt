package com.lagradost.cloudstream3.utils

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitFileTrackerTest {

    @Test
    fun failedDeletesStayPersistedAndSuccessfulOnesAreRemoved() {
        var stored: Set<String> = emptySet()
        val deletable = mutableSetOf("a")
        val tracker = ExitFileTracker(
            load = { stored },
            save = { stored = it },
            delete = { path -> path in deletable },
        )

        tracker.register("a")
        tracker.register("b")
        tracker.register("a")
        assertEquals(setOf("a", "b"), tracker.pending())

        assertEquals(setOf("b"), tracker.cleanupBestEffort())
        assertEquals(setOf("b"), tracker.pending())

        // Simulates process death: a fresh tracker reads the persisted remaining path.
        val restored = ExitFileTracker(
            load = { stored },
            save = { stored = it },
            delete = { path -> path in deletable },
        )
        assertEquals(setOf("b"), restored.pending())
        deletable += "b"
        assertTrue(restored.cleanupBestEffort().isEmpty())
        assertTrue(stored.isEmpty())
    }

    @Test
    fun deleteExceptionKeepsPathPersistedForRetry() {
        var stored: Set<String> = emptySet()
        var shouldThrow = true
        val tracker = ExitFileTracker(
            load = { stored },
            save = { stored = it },
            delete = {
                if (shouldThrow) throw IllegalStateException("busy")
                true
            },
        )
        tracker.register("locked")
        assertEquals(setOf("locked"), tracker.cleanupBestEffort())

        shouldThrow = false
        assertTrue(tracker.cleanupBestEffort().isEmpty())
    }

    @Test
    fun concurrentRegistrationsAreNotLostAndCleanupKeepsFailures() {
        val stored = AtomicReference<Set<String>>(emptySet())
        val tracker = ExitFileTracker(
            load = { stored.get() },
            save = { stored.set(it) },
            delete = { path -> path != "fail" },
        )

        val threads = 8
        val perThread = 25
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { thread ->
                pool.submit {
                    start.await()
                    for (index in 0 until perThread) {
                        tracker.register("p-$thread-$index")
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(threads * perThread, tracker.pending().size)
        tracker.register("fail")
        assertEquals(setOf("fail"), tracker.cleanupBestEffort())
        assertEquals(setOf("fail"), stored.get())
    }
}
