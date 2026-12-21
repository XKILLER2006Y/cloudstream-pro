package com.lagradost.cloudstream3

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AniTrackerCacheTest {

    private fun result(id: Int): AniSearch = AniSearch(
        data = AniSearch.Data(
            page = AniSearch.Data.Page(
                media = arrayListOf(AniSearch.Data.Page.Media(id = id)),
            ),
        ),
    )

    @Test
    fun evictsOldestEntryAfterMaxSizePlusOne() {
        val cache = AniTrackerCache(now = { 0L })
        repeat(AniTrackerCache.DEFAULT_MAX_SIZE) { index ->
            cache.put("title-$index", result(index))
        }
        assertEquals(AniTrackerCache.DEFAULT_MAX_SIZE, cache.size)

        cache.put("overflow", result(999))

        assertEquals(AniTrackerCache.DEFAULT_MAX_SIZE, cache.size)
        assertNull(cache.get("title-0"))
        assertNotNull(cache.get("title-1"))
        assertEquals(999, cache.get("overflow")?.data?.page?.media?.firstOrNull()?.id)
    }

    @Test
    fun recentlyReadEntrySurvivesEviction() {
        val cache = AniTrackerCache(maxSize = 3, ttlMs = null, now = { 0L })
        cache.put("a", result(1))
        cache.put("b", result(2))
        cache.put("c", result(3))

        assertNotNull(cache.get("a"))
        cache.put("d", result(4))

        assertEquals(3, cache.size)
        assertNull(cache.get("b"))
        assertNotNull(cache.get("a"))
        assertNotNull(cache.get("c"))
        assertNotNull(cache.get("d"))
    }

    @Test
    fun expiredEntryIsDroppedAndReplaced() {
        var now = 1_000L
        val cache = AniTrackerCache(maxSize = 4, ttlMs = 100L, now = { now })
        cache.put("a", result(1))
        assertEquals(1, cache.get("a")?.data?.page?.media?.firstOrNull()?.id)

        now = 1_100L
        assertNull(cache.get("a"))
        assertEquals(0, cache.size)

        cache.put("a", result(2))
        assertEquals(2, cache.get("a")?.data?.page?.media?.firstOrNull()?.id)
    }

    @Test
    fun clearingDropsAllEntries() {
        val cache = AniTrackerCache(now = { 0L })
        cache.put("a", result(1))
        cache.put("b", result(2))

        cache.clear()

        assertEquals(0, cache.size)
        assertNull(cache.get("a"))
        assertNull(cache.get("b"))
    }
}
