package com.lagradost.cloudstream3.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DdosGuardFlightPolicyTest {
    private fun flight(host: String, created: Long, lastUsed: Long) =
        DdosGuardFlightPolicy.HostFlight(host, created, lastUsed)

    @Test
    fun `flight expiry uses the latest activity timestamp`() {
        assertEquals(50L, DdosGuardFlightPolicy.effectiveActivityMs(10L, 50L))
        assertEquals(10L, DdosGuardFlightPolicy.effectiveActivityMs(10L, 0L))

        val ttl = DdosGuardFlightPolicy.FLIGHT_TTL_MS
        assertFalse(DdosGuardFlightPolicy.isExpired(0L, 0L, ttl - 1L))
        assertTrue(DdosGuardFlightPolicy.isExpired(0L, 0L, ttl))
        assertFalse(DdosGuardFlightPolicy.isExpired(0L, 50_000L, 50_000L + ttl - 1L))
        assertTrue(DdosGuardFlightPolicy.isExpired(0L, 50_000L, 50_000L + ttl))
        assertTrue(DdosGuardFlightPolicy.isExpired(0L, 0L, 10_000L, ttlMs = 10_000L))
    }

    @Test
    fun `eviction removes expired entries and least recently used overflow`() {
        val now = 1_000_000L
        val expired = flight("expired", created = now - 600_000L, lastUsed = now - 600_000L)
        val a = flight("a", created = 900_000L, lastUsed = 900_000L)
        val b = flight("b", created = 800_000L, lastUsed = 950_000L)
        val c = flight("c", created = 700_000L, lastUsed = 990_000L)
        val d = flight("d", created = 999_000L, lastUsed = 0L)

        assertEquals(
            listOf("expired", "a", "b"),
            DdosGuardFlightPolicy.evictionVictims(
                listOf(d, c, expired, b, a),
                nowMs = now,
                maxEntries = 2,
            ),
        )
        assertEquals(
            emptyList<String>(),
            DdosGuardFlightPolicy.evictionVictims(emptyList(), nowMs = now),
        )
        assertEquals(
            listOf("a"),
            DdosGuardFlightPolicy.evictionVictims(listOf(a), nowMs = now, maxEntries = 0),
        )
        assertEquals(
            listOf("a", "b"),
            DdosGuardFlightPolicy.evictionVictims(listOf(a, b), nowMs = now, maxEntries = 0),
        )
    }
}
