package com.lagradost.cloudstream3.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareCachePolicyTest {
    private fun entry(host: String, created: Long, lastUsed: Long) =
        CloudflareCachePolicy.HostEntry(host, created, lastUsed)

    @Test
    fun `cache bounds match the documented twin values`() {
        assertEquals(64, CloudflareCachePolicy.MAX_HOST_FLIGHTS)
        assertEquals(5 * 60_000L, CloudflareCachePolicy.FLIGHT_TTL_MS)
        assertEquals(CloudflareCachePolicy.MAX_HOST_FLIGHTS, CloudflareCachePolicy.MAX_HOST_ENTRIES)
        assertEquals(CloudflareCachePolicy.FLIGHT_TTL_MS, CloudflareCachePolicy.ENTRY_TTL_MS)
    }

    @Test
    fun `entry expiry uses the latest activity timestamp`() {
        assertEquals(50L, CloudflareCachePolicy.effectiveActivityMs(10L, 50L))
        assertEquals(10L, CloudflareCachePolicy.effectiveActivityMs(10L, 0L))

        val ttl = CloudflareCachePolicy.ENTRY_TTL_MS
        assertFalse(CloudflareCachePolicy.isExpired(0L, 0L, ttl - 1L))
        assertTrue(CloudflareCachePolicy.isExpired(0L, 0L, ttl))
        assertFalse(CloudflareCachePolicy.isExpired(0L, 50_000L, 50_000L + ttl - 1L))
        assertTrue(CloudflareCachePolicy.isExpired(0L, 50_000L, 50_000L + ttl))
        assertTrue(CloudflareCachePolicy.isExpired(0L, 0L, 10_000L, ttlMs = 10_000L))
    }

    @Test
    fun `eviction removes expired entries and least recently used overflow`() {
        val now = 1_000_000L
        val expired = entry("expired", created = now - 600_000L, lastUsed = now - 600_000L)
        val a = entry("a", created = 900_000L, lastUsed = 900_000L)
        val b = entry("b", created = 800_000L, lastUsed = 950_000L)
        val c = entry("c", created = 700_000L, lastUsed = 990_000L)
        val d = entry("d", created = 999_000L, lastUsed = 0L)

        assertEquals(
            listOf("expired", "a", "b"),
            CloudflareCachePolicy.evictionVictims(
                listOf(d, c, expired, b, a),
                nowMs = now,
                maxEntries = 2,
            ),
        )
        assertEquals(
            emptyList<String>(),
            CloudflareCachePolicy.evictionVictims(emptyList(), nowMs = now),
        )
        assertEquals(
            listOf("a"),
            CloudflareCachePolicy.evictionVictims(listOf(a), nowMs = now, maxEntries = 0),
        )
    }
}
