package com.lagradost.cloudstream3.ui.schedule

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WeeklyScheduleTest {

    private val today = LocalDate.of(2026, 12, 12)

    private fun entry(
        id: Int = 1,
        name: String = "Show",
        season: Int? = 1,
        episode: Int? = 1,
        episodeName: String? = null,
        date: LocalDate = today,
        poster: String? = null,
    ) = ScheduleEntry(
        tmdbId = id,
        showName = name,
        season = season,
        episode = episode,
        episodeName = episodeName,
        airDate = date,
        posterUrl = poster,
    )

    private val onAirJson =
        """{"page":1,"total_pages":1,"results":[{"id":11,"name":"Show A","poster_path":"/a.jpg"}]}"""

    private fun detailsJson(
        id: Int = 11,
        name: String = "Show A",
        airDate: String = "2026-12-13",
        season: Int = 2,
        episode: Int = 5,
    ) = """{"id":$id,"name":"$name","poster_path":"/a.jpg","next_episode_to_air":{"air_date":"$airDate","season_number":$season,"episode_number":$episode,"name":"Chapter Five"}}"""

    @Test
    fun parseAirDate_acceptsIsoAndRejectsEverythingElse() {
        assertEquals(LocalDate.of(2026, 12, 13), WeeklySchedule.parseAirDate("2026-12-13"))
        assertNull(WeeklySchedule.parseAirDate(null))
        assertNull(WeeklySchedule.parseAirDate(""))
        assertNull(WeeklySchedule.parseAirDate("null"))
        assertNull(WeeklySchedule.parseAirDate("12/13/2026"))
        assertNull(WeeklySchedule.parseAirDate("not-a-date"))
    }

    @Test
    fun buildWeek_producesSevenBucketsInDateOrder() {
        val days = WeeklySchedule.buildWeek(emptyList(), today)

        assertEquals(7, days.size)
        assertEquals(today, days.first().date)
        assertEquals(today.plusDays(6), days.last().date)
        assertTrue(days.all { it.entries.isEmpty() })
    }

    @Test
    fun buildWeek_filtersOutOfRangeAndSortsEachDay() {
        val days = WeeklySchedule.buildWeek(
            listOf(
                entry(id = 1, name = "zeta", date = today.plusDays(1)),
                entry(id = 2, name = "Alpha", date = today.plusDays(1)),
                entry(id = 3, name = "yesterday", date = today.minusDays(1)),
                entry(id = 4, name = "too late", date = today.plusDays(7)),
                entry(id = 5, name = "today", date = today),
            ),
            today,
        )

        assertEquals(listOf("today"), days[0].entries.map { it.showName })
        assertEquals(listOf("Alpha", "zeta"), days[1].entries.map { it.showName })
        assertTrue(days.drop(2).all { it.entries.isEmpty() })
    }

    @Test
    fun buildWeek_sortsEpisodesNumericallyWithinAShow() {
        val days = WeeklySchedule.buildWeek(
            listOf(
                entry(name = "Show", episode = 10, date = today),
                entry(name = "Show", episode = 2, date = today),
                entry(name = "Show", episode = 1, date = today),
            ),
            today,
        )

        assertEquals(listOf(1, 2, 10), days.first().entries.map { it.episode })
    }

    @Test
    fun buildWeek_clampsTheBucketCount() {
        assertEquals(1, WeeklySchedule.buildWeek(emptyList(), today, days = 0).size)
        assertEquals(31, WeeklySchedule.buildWeek(emptyList(), today, days = 99).size)
    }

    @Test
    fun dedupe_collapsesTheSameEpisodeAndKeepsDistinctOnes() {
        val entries = listOf(
            entry(id = 1, season = 1, episode = 1),
            entry(id = 1, season = 1, episode = 1, episodeName = "duplicate"),
            entry(id = 1, season = 1, episode = 2),
            entry(id = 2, season = 1, episode = 1),
        )

        val deduped = WeeklySchedule.dedupe(entries)
        assertEquals(3, deduped.size)
        assertNull(deduped.first().episodeName)
    }

    @Test
    fun dedupe_withoutEpisodeNumbersKeysOnShowAndDate() {
        val entries = listOf(
            entry(season = null, episode = null),
            entry(season = null, episode = null, name = "other title"),
        )

        assertEquals(1, WeeklySchedule.dedupe(entries).size)
    }

    @Test
    fun cachePolicy_freshWithinTtlAndStaleAfter() {
        val fetchedAt = 1_000_000L
        val ttl = 6_000L

        assertTrue(WeeklyScheduleCachePolicy.isFresh(fetchedAt, fetchedAt, ttl))
        assertTrue(WeeklyScheduleCachePolicy.isFresh(fetchedAt, fetchedAt + ttl, ttl))
        assertFalse(WeeklyScheduleCachePolicy.isFresh(fetchedAt, fetchedAt + ttl + 1, ttl))
        assertFalse(WeeklyScheduleCachePolicy.isFresh(null, fetchedAt, ttl))
        assertFalse(WeeklyScheduleCachePolicy.isFresh(0L, fetchedAt, ttl))
        assertFalse(WeeklyScheduleCachePolicy.isFresh(fetchedAt, fetchedAt - 1, ttl))
    }

    @Test
    fun parseOnAir_readsResultsAndPageCount() {
        val page = WeeklyScheduleParser.parseOnAir(onAirJson)

        assertNotNull(page)
        assertEquals(1, page!!.items.size)
        assertEquals(11, page.items.first().id)
        assertEquals(1, page.totalPages)
    }

    @Test
    fun parseOnAir_rejectsBrokenJson() {
        assertNull(WeeklyScheduleParser.parseOnAir("{not json"))
    }

    @Test
    fun parseDetails_mapsNextEpisode() {
        val details = WeeklyScheduleParser.parseDetails(detailsJson())

        assertNotNull(details)
        assertEquals("2026-12-13", details!!.nextEpisode?.airDate)
        assertEquals(2, details.nextEpisode?.seasonNumber)
        assertEquals(5, details.nextEpisode?.episodeNumber)
    }

    @Test
    fun toEntry_buildsWindowEntryWithPosterPrefix() {
        val details = WeeklyScheduleParser.parseDetails(detailsJson())

        val entry = WeeklyScheduleParser.toEntry(details, 11, "fallback", today)

        assertNotNull(entry)
        assertEquals(11, entry!!.tmdbId)
        assertEquals("Show A", entry.showName)
        assertEquals(2, entry.season)
        assertEquals(5, entry.episode)
        assertEquals("Chapter Five", entry.episodeName)
        assertEquals(LocalDate.of(2026, 12, 13), entry.airDate)
        assertEquals("https://image.tmdb.org/t/p/w342/a.jpg", entry.posterUrl)
    }

    @Test
    fun toEntry_dropsEpisodesOutsideTheWindow() {
        val past = WeeklyScheduleParser.parseDetails(detailsJson(airDate = "2026-12-11"))
        val future = WeeklyScheduleParser.parseDetails(detailsJson(airDate = "2026-12-19"))

        assertNull(WeeklyScheduleParser.toEntry(past, 11, null, today))
        assertNull(WeeklyScheduleParser.toEntry(future, 11, null, today))
    }

    @Test
    fun toEntry_requiresANextEpisode() {
        val noNext = WeeklyScheduleParser.parseDetails("""{"id":11,"name":"Show A"}""")

        assertNull(WeeklyScheduleParser.toEntry(noNext, 11, "Show A", today))
    }

    @Test
    fun toEntry_fallsBackToCandidateNameAndId() {
        val anonymous = WeeklyScheduleParser.parseDetails(
            """{"id":0,"name":"","poster_path":"https://cdn.example/p.jpg","next_episode_to_air":{"air_date":"2026-12-13","season_number":1,"episode_number":1}}"""
        )

        val entry = WeeklyScheduleParser.toEntry(anonymous, 42, "Candidate", today)

        assertNotNull(entry)
        assertEquals(42, entry!!.tmdbId)
        assertEquals("Candidate", entry.showName)
        assertEquals("https://cdn.example/p.jpg", entry.posterUrl)
    }

    // --- repository: cache contract with a fake transport ---

    private class Harness(
        val responses: MutableMap<String, String>,
        var now: Long = 1_000L,
        val cache: MutableMap<String, String> = mutableMapOf(),
        val calls: MutableList<String> = mutableListOf(),
        val failPaths: MutableSet<String> = mutableSetOf(),
    ) {
        fun repository() = WeeklyScheduleRepository(
            transport = { path, _ ->
                calls += path
                if (path in failPaths) error("network down for $path")
                responses[path] ?: error("no response for $path")
            },
            now = { now },
            today = { LocalDate.of(2026, 12, 12) },
            readCache = { cache[CACHE_JSON] },
            readCacheAt = { cache[CACHE_AT]?.toLongOrNull() },
            writeCache = { raw, at ->
                cache[CACHE_JSON] = raw
                cache[CACHE_AT] = at.toString()
            },
        )

        companion object {
            const val CACHE_JSON = WeeklyScheduleRepository.CACHE_KEY
            const val CACHE_AT = WeeklyScheduleRepository.CACHE_TIME_KEY
        }
    }

    private fun harness(): Harness {
        val h = Harness(mutableMapOf())
        h.responses["/tv/on_the_air"] = onAirJson
        h.responses["/tv/11"] = detailsJson()
        return h
    }

    @Test
    fun repository_fetchesAndCachesTheWeek() = runBlocking {
        val h = harness()

        val result = h.repository().load()

        assertNotNull(result)
        assertFalse(result!!.fromCache)
        assertFalse(result.stale)
        assertEquals(1, result.days[1].entries.size)
        assertEquals("Show A", result.days[1].entries.first().showName)
        assertEquals("1000", h.cache[Harness.CACHE_AT])
        assertTrue(h.cache[Harness.CACHE_JSON]!!.contains("Show A"))
    }

    @Test
    fun repository_usesFreshCacheWithoutHittingTheNetwork() = runBlocking {
        val h = harness()
        h.repository().load()
        h.calls.clear()
        h.now = 1_000L + 60L * 60L * 1000L

        val result = h.repository().load()

        assertNotNull(result)
        assertTrue(result!!.fromCache)
        assertFalse(result.stale)
        assertTrue(h.calls.isEmpty())
    }

    @Test
    fun repository_forceBypassesFreshCache() = runBlocking {
        val h = harness()
        h.repository().load()
        h.calls.clear()

        val result = h.repository().load(force = true)

        assertNotNull(result)
        assertFalse(result!!.fromCache)
        assertTrue(h.calls.contains("/tv/on_the_air"))
    }

    @Test
    fun repository_servesStaleCacheWhenRefreshFails() = runBlocking {
        val h = harness()
        h.repository().load()
        h.now = 1_000L + WeeklyScheduleCachePolicy.TTL_MS + 1
        h.failPaths += "/tv/on_the_air"

        val result = h.repository().load()

        assertNotNull(result)
        assertTrue(result!!.fromCache)
        assertTrue(result.stale)
        assertEquals("Show A", result.days[1].entries.first().showName)
    }

    @Test
    fun repository_returnsNullWhenFetchFailsWithoutCache() = runBlocking {
        val h = harness()
        h.failPaths += "/tv/on_the_air"

        assertNull(h.repository().load())
    }

    @Test
    fun repository_returnsEmptyWeekWhenNothingIsAiring() = runBlocking {
        val h = harness()
        h.responses["/tv/on_the_air"] = """{"page":1,"total_pages":1,"results":[]}"""

        val result = h.repository().load()

        assertNotNull(result)
        assertTrue(result!!.isEmpty)
        assertFalse(result.fromCache)
    }

    @Test
    fun repository_returnsNullWhenEveryDetailCallFails() = runBlocking {
        val h = harness()
        h.failPaths += "/tv/11"

        assertNull(h.repository().load())
    }

    @Test
    fun repository_returnsEmptyWeekWhenDetailsParseButNothingAirsInWindow() = runBlocking {
        val h = harness()
        // Valid TMDB detail responses whose next episode falls outside the seven-day window.
        h.responses["/tv/11"] = detailsJson(airDate = "2026-12-30")

        val result = h.repository().load()

        assertNotNull(result)
        assertTrue(result!!.isEmpty)
        assertFalse(result.fromCache)
        assertFalse(result.stale)
        assertFalse(h.cache.isEmpty())
        assertEquals("1000", h.cache[Harness.CACHE_AT])

        h.calls.clear()
        h.now = 1_000L + WeeklyScheduleCachePolicy.TTL_MS
        val cached = h.repository().load()

        assertNotNull(cached)
        assertTrue(cached!!.isEmpty)
        assertTrue(cached.fromCache)
        assertFalse(cached.stale)
        assertTrue(h.calls.isEmpty())
    }

    @Test
    fun repository_cachesValidEmptyWeekWhenNothingIsAiring() = runBlocking {
        val h = harness()
        h.responses["/tv/on_the_air"] = """{"page":1,"total_pages":1,"results":[]}"""

        val first = h.repository().load()

        assertNotNull(first)
        assertTrue(first!!.isEmpty)
        assertFalse(first.fromCache)
        assertFalse(h.cache.isEmpty())

        h.calls.clear()
        h.now = 1_000L + 60_000L
        val second = h.repository().load()

        assertNotNull(second)
        assertTrue(second!!.isEmpty)
        assertTrue(second.fromCache)
        assertFalse(second.stale)
        assertTrue(h.calls.isEmpty())
    }

    @Test
    fun repository_cachedEmptyWeekFallsBackAsStaleWhenRefreshFails() = runBlocking {
        val h = harness()
        h.responses["/tv/on_the_air"] = """{"page":1,"total_pages":1,"results":[]}"""
        assertTrue(h.repository().load()!!.isEmpty)

        h.now = 1_000L + WeeklyScheduleCachePolicy.TTL_MS + 1
        h.failPaths += "/tv/on_the_air"
        h.calls.clear()

        val stale = h.repository().load()

        assertNotNull(stale)
        assertTrue(stale!!.isEmpty)
        assertTrue(stale.fromCache)
        assertTrue(stale.stale)
        assertTrue(h.calls.contains("/tv/on_the_air"))
    }

    private suspend fun cancellationPropagates(block: suspend () -> Unit): Boolean = try {
        block()
        false
    } catch (_: CancellationException) {
        true
    }

    @Test
    fun repository_propagatesCancellationFromOnAirAndDetailCalls() = runBlocking {
        val h = harness()
        val cancelling = WeeklyScheduleRepository(
            transport = { _, _ -> throw CancellationException("stop") },
            now = { h.now },
            today = { LocalDate.of(2026, 12, 12) },
            readCache = { null },
            readCacheAt = { null },
            writeCache = { _, _ -> },
        )
        assertTrue(cancellationPropagates { cancelling.load() })

        val cancellingDetail = WeeklyScheduleRepository(
            transport = { path, _ ->
                if (path == "/tv/on_the_air") {
                    onAirJson
                } else {
                    throw CancellationException("stop details")
                }
            },
            now = { h.now },
            today = { LocalDate.of(2026, 12, 12) },
            readCache = { null },
            readCacheAt = { null },
            writeCache = { _, _ -> },
        )
        assertTrue(cancellationPropagates { cancellingDetail.load() })
    }

    @Test
    fun repository_readsOnlyTheFirstPagesItNeeds() = runBlocking {
        val h = harness()
        h.responses["/tv/on_the_air"] =
            """{"page":1,"total_pages":1,"results":[{"id":11,"name":"Show A"}]}"""

        h.repository().load()

        assertEquals(1, h.calls.count { it == "/tv/on_the_air" })
    }
}
