package com.lagradost.cloudstream3.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCachePolicyTest {

    @Test
    fun expiredEntriesArePruned() {
        val entries = listOf(
            "home_cache/a_1_null" to 1_000L,
            "home_cache/b_1_null" to 2_000L,
            "home_cache/c_1_null" to 3_000L,
        )
        val prune = HomeCachePolicy.keysToPrune(entries, nowSeconds = 4_000L, ttlSeconds = 1_500L)
        assertEquals(setOf("home_cache/a_1_null", "home_cache/b_1_null"), prune.toSet())
    }

    @Test
    fun ttlZeroOrNegativePrunesEverything() {
        val entries = listOf("home_cache/a_1_null" to 999L)
        assertEquals(
            listOf("home_cache/a_1_null"),
            HomeCachePolicy.keysToPrune(entries, nowSeconds = 1_000L, ttlSeconds = 0L),
        )
        assertEquals(
            listOf("home_cache/a_1_null"),
            HomeCachePolicy.keysToPrune(entries, nowSeconds = 1_000L, ttlSeconds = -5L),
        )
    }

    @Test
    fun liveEntriesBeyondLimitDropOldestFirst() {
        val entries = listOf(
            "home_cache/newest" to 900L,
            "home_cache/oldest" to 100L,
            "home_cache/middle" to 500L,
        )
        val prune = HomeCachePolicy.keysToPrune(
            entries = entries,
            nowSeconds = 1_000L,
            ttlSeconds = 10_000L,
            maxEntries = 2,
        )
        assertEquals(listOf("home_cache/oldest"), prune)
    }

    @Test
    fun withinLimitAndFreshEntriesAreKept() {
        val entries = listOf(
            "home_cache/a" to 900L,
            "home_cache/b" to 800L,
        )
        assertTrue(HomeCachePolicy.keysToPrune(entries, 1_000L, 10_000L, maxEntries = 2).isEmpty())
    }

    @Test
    fun emptyCacheIsNoOp() {
        assertTrue(HomeCachePolicy.keysToPrune(emptyList(), 1_000L, 60L).isEmpty())
        assertFalse(HomeCachePolicy.MAX_DISK_ENTRIES <= 0)
    }
}
