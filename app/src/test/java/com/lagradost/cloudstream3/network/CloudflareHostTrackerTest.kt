package com.lagradost.cloudstream3.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class CloudflareHostTrackerTest {
    private val ttl = CloudflareCachePolicy.ENTRY_TTL_MS

    @Test
    fun `saved cookies expire using latest activity`() {
        var now = 0L
        val saved = ConcurrentHashMap<String, Map<String, String>>()
        val tracker = CloudflareHostTracker(savedCookies = saved, nowMs = { now })

        tracker.putSavedCookies("a", mapOf("cf_clearance" to "one"))
        now = ttl - 1L
        assertEquals(mapOf("cf_clearance" to "one"), tracker.getSavedCookies("a"))

        now = ttl - 1L + ttl - 1L
        assertEquals(mapOf("cf_clearance" to "one"), tracker.getSavedCookies("a"))

        now = ttl - 1L + ttl
        assertNull(tracker.getSavedCookies("a"))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `saved cookies are capped at 64 and evict least recently used`() {
        var now = 1L
        val saved = ConcurrentHashMap<String, Map<String, String>>()
        val tracker = CloudflareHostTracker(savedCookies = saved, nowMs = { now })

        repeat(65) { index ->
            tracker.putSavedCookies("host$index", mapOf("cf_clearance" to "v$index"))
            now++
        }

        assertEquals(64, saved.size)
        assertNull(tracker.getSavedCookies("host0"))
        assertEquals(mapOf("cf_clearance" to "v64"), tracker.getSavedCookies("host64"))

        // Refresh host1 so host2 becomes the least recently used survivor.
        now = 500L
        assertEquals(mapOf("cf_clearance" to "v1"), tracker.getSavedCookies("host1"))
        now = 501L
        tracker.putSavedCookies("host65", mapOf("cf_clearance" to "v65"))

        assertEquals(64, saved.size)
        assertEquals(mapOf("cf_clearance" to "v1"), tracker.getSavedCookies("host1"))
        assertNull(tracker.getSavedCookies("host2"))
    }

    @Test
    fun `single flight runs one solver and shares its result with waiters`() = runBlocking {
        val tracker = CloudflareHostTracker(nowMs = { 100L })
        val solveCount = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Map<String, String>?>()
        val expected = mapOf("cf_clearance" to "solved")

        val owner = async(Dispatchers.Default) {
            tracker.resolve("host") {
                solveCount.incrementAndGet()
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()

        val waiter1 = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            tracker.resolve("host") { error("waiter must not solve") }
        }
        val waiter2 = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            tracker.resolve("host") { error("waiter must not solve") }
        }

        gate.complete(expected)

        assertEquals(expected, owner.await())
        assertEquals(expected, waiter1.await())
        assertEquals(expected, waiter2.await())
        assertEquals(1, solveCount.get())
        assertEquals(expected, tracker.getSavedCookies("host"))
        assertEquals(0, tracker.activeFlightCount())
    }

    @Test
    fun `owner cancellation completes waiters exceptionally and removes flight`() = runBlocking {
        val tracker = CloudflareHostTracker(nowMs = { 100L })
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Map<String, String>?>()

        val owner = launch(Dispatchers.Default) {
            tracker.resolve("host") {
                started.complete(Unit)
                gate.await()
            }
        }
        started.await()

        val waiter = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            try {
                tracker.resolve("host") { error("waiter must not solve") }
                "unexpected-result"
            } catch (_: kotlinx.coroutines.CancellationException) {
                "cancelled"
            }
        }

        owner.cancel()
        owner.join()

        assertEquals("cancelled", waiter.await())
        assertEquals(0, tracker.activeFlightCount())
        assertNull(tracker.getSavedCookies("host"))
    }

    @Test
    fun `force refresh drops cached cookies and replaces an in-flight solve`() = runBlocking {
        val tracker = CloudflareHostTracker(nowMs = { 100L })
        val firstStarted = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<Map<String, String>?>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Map<String, String>?>()

        val first = async(Dispatchers.Default) {
            tracker.resolve("host") {
                firstStarted.complete(Unit)
                firstGate.await()
            }
        }
        firstStarted.await()

        val second = async(Dispatchers.Default) {
            tracker.resolve("host", forceRefresh = true) {
                secondStarted.complete(Unit)
                secondGate.await()
            }
        }
        secondStarted.await()
        assertEquals(1, tracker.activeFlightCount())

        val fresh = mapOf("cf_clearance" to "fresh")
        secondGate.complete(fresh)
        assertEquals(fresh, second.await())
        assertEquals(fresh, tracker.getSavedCookies("host"))
        assertEquals(0, tracker.activeFlightCount())

        val stale = mapOf("cf_clearance" to "stale")
        firstGate.complete(stale)
        assertEquals(stale, first.await())
        // The replaced owner's finally must not remove the newer entry or overwrite its cookies.
        assertEquals(fresh, tracker.getSavedCookies("host"))
        assertEquals(0, tracker.activeFlightCount())
    }

    @Test
    fun `force refresh ignores cached cookies and invokes solver`() = runBlocking {
        val tracker = CloudflareHostTracker(nowMs = { 100L })
        tracker.putSavedCookies("host", mapOf("cf_clearance" to "old"))
        val calls = AtomicInteger(0)

        val result = tracker.resolve("host", forceRefresh = true) {
            calls.incrementAndGet()
            mapOf("cf_clearance" to "new")
        }

        assertEquals(mapOf("cf_clearance" to "new"), result)
        assertEquals(1, calls.get())
        assertEquals(mapOf("cf_clearance" to "new"), tracker.getSavedCookies("host"))
        assertFalse(tracker.getSavedCookies("host").isNullOrEmpty())
    }
}
