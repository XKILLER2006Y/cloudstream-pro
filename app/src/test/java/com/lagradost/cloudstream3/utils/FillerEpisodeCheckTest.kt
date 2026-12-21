package com.lagradost.cloudstream3.utils

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillerEpisodeCheckTest {

    @Test
    fun missingDatabaseStreamReturnsLoggedEmptyDatabase() {
        val database = FillerEpisodeCheck.parseDatabase(null)

        assertTrue(database.mal.isEmpty())
        assertTrue(database.anilist.isEmpty())
        assertTrue(database.imdb.isEmpty())
        assertTrue(database.name.isEmpty())
    }

    @Test
    fun validDatabaseStreamParsesMappingsAndFillerLists() {
        val json = """[{
            "mapping":{
                "type":"TV",
                "anidb_id":null,
                "anilist_id":1,
                "animecountdown_id":null,
                "animenewsnetwork_id":null,
                "anime-planet_id":null,
                "anisearch_id":null,
                "imdb_id":"tt1",
                "kitsu_id":null,
                "livechart_id":null,
                "mal_id":42,
                "simkl_id":null,
                "themoviedb_id":null,
                "tvdb_id":null,
                "season":null
            },
            "show":{
                "slug":"/shows/test",
                "title":"Test Show",
                "filler":[2,5],
                "mixedCanon":[],
                "mangaCanon":[],
                "animeCanon":[1]
            }
        }]"""

        val database = FillerEpisodeCheck.parseDatabase(
            ByteArrayInputStream(json.toByteArray())
        )

        val media = database.mal[42L]
        assertNotNull(media)
        assertEquals("Test Show", media!!.show.title)
        assertEquals(listOf(2, 5), media.show.filler)
        assertEquals(media, database.imdb["tt1"])
        assertEquals(media, database.anilist[1L])
        assertEquals(media, database.name["testshow"])
    }

    @Test
    fun malformedDatabaseStreamReturnsEmptyDatabaseInsteadOfThrowing() {
        val database = FillerEpisodeCheck.parseDatabase(
            ByteArrayInputStream("{not json".toByteArray())
        )
        assertTrue(database.mal.isEmpty())
        assertTrue(database.name.isEmpty())
    }

    @Test
    fun fillerCacheIsBoundedAndEvictsLeastRecentlyUsedEntry() {
        val cache = FillerEpisodeCheck.loadCache
        cache.clear()
        for (id in 1..FillerEpisodeCheck.LOAD_CACHE_LIMIT) {
            cache[id] = null
        }
        assertEquals(FillerEpisodeCheck.LOAD_CACHE_LIMIT, cache.size)

        // Accessing entry 1 makes entry 2 the least recently used.
        assertNull(cache[1])
        cache[FillerEpisodeCheck.LOAD_CACHE_LIMIT + 1] = null

        assertEquals(FillerEpisodeCheck.LOAD_CACHE_LIMIT, cache.size)
        assertTrue(cache.containsKey(1))
        assertFalse(cache.containsKey(2))
        assertTrue(cache.containsKey(FillerEpisodeCheck.LOAD_CACHE_LIMIT + 1))
        cache.clear()
    }
}
