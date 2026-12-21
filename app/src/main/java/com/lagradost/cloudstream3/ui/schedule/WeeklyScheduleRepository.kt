package com.lagradost.cloudstream3.ui.schedule

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.ui.discover.TmdbCatalog
import com.lagradost.cloudstream3.ui.discover.TmdbJson
import com.lagradost.cloudstream3.ui.discover.TmdbTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

internal data class WeeklyScheduleResult(
    val days: List<ScheduleDay>,
    val fetchedAt: Long,
    val fromCache: Boolean,
    val stale: Boolean,
) {
    val isEmpty: Boolean get() = days.all { it.entries.isEmpty() }
}

/**
 * Loads the next seven days of airings from TMDB.
 *
 * `/tv/on_the_air` gives candidates but no episode date, so each candidate needs one
 * `/tv/{id}` call; those run bounded-parallel (TMDB allows ~40 requests per 10 s). The mapped
 * entries are cached as JSON for six hours, and a failed refresh falls back to the last cache.
 * Every collaborator is injectable so the caching contract is JVM-tested.
 */
internal class WeeklyScheduleRepository(
    private val transport: suspend (path: String, params: Map<String, String>) -> String =
        { path, params -> TmdbCatalog.request(path, params) },
    private val now: () -> Long = { System.currentTimeMillis() },
    private val today: () -> LocalDate = { LocalDate.now() },
    private val readCache: () -> String? = { getKey<String>(CACHE_KEY) },
    private val readCacheAt: () -> Long? = { getKey<Long>(CACHE_TIME_KEY) },
    private val writeCache: (String, Long) -> Unit = { raw, at ->
        setKey(CACHE_KEY, raw)
        setKey(CACHE_TIME_KEY, at)
    },
) {
    companion object {
        internal const val CACHE_KEY = "weekly_schedule_cache_v1"
        internal const val CACHE_TIME_KEY = "weekly_schedule_cache_at_v1"
        internal const val MAX_PAGES = 3
        internal const val PARALLEL_DETAILS = 6

        fun isConfigured(): Boolean = TmdbCatalog.isConfigured()
    }

    suspend fun load(force: Boolean = false): WeeklyScheduleResult? = withContext(Dispatchers.IO) {
        val cachedEntries = readCachedEntries()
        val cachedAt = readCacheAt()
        if (!force && cachedEntries != null &&
            WeeklyScheduleCachePolicy.isFresh(cachedAt, now())
        ) {
            return@withContext WeeklyScheduleResult(
                days = WeeklySchedule.buildWeek(cachedEntries, today()),
                fetchedAt = cachedAt ?: 0L,
                fromCache = true,
                stale = false,
            )
        }

        val fetched = try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

        if (fetched != null) {
            val at = now()
            // A valid empty week is still a successful result and must be cached, otherwise
            // every open refetches forever and stale data can outlive the refresh.
            writeCache(encodeEntries(fetched), at)
            return@withContext WeeklyScheduleResult(
                days = WeeklySchedule.buildWeek(fetched, today()),
                fetchedAt = at,
                fromCache = false,
                stale = false,
            )
        }

        if (cachedEntries != null) {
            return@withContext WeeklyScheduleResult(
                days = WeeklySchedule.buildWeek(cachedEntries, today()),
                fetchedAt = cachedAt ?: 0L,
                fromCache = true,
                stale = true,
            )
        }

        null
    }

    private suspend fun fetch(): List<ScheduleEntry> {
        val start = today()
        val candidates = LinkedHashMap<Int, TmdbTitle>()

        var page = 1
        while (page <= MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val raw = transport("/tv/on_the_air", mapOf("page" to page.toString(), "language" to "en-US"))
            currentCoroutineContext().ensureActive()
            val payload = WeeklyScheduleParser.parseOnAir(raw) ?: break
            payload.items.forEach { item ->
                val id = item.id ?: return@forEach
                if (id > 0 && !candidates.containsKey(id)) candidates[id] = item
            }
            if (page >= payload.totalPages || payload.items.isEmpty()) break
            page++
        }
        if (candidates.isEmpty()) return emptyList()

        val semaphore = Semaphore(PARALLEL_DETAILS)
        // A parsed detail response with no episode inside the window is a valid empty week.
        // Only a total detail-call failure is an error that should reach the stale-cache path.
        val anyDetailsParsed = AtomicBoolean(false)
        val entries = coroutineScope {
            candidates.map { (id, candidate) ->
                async {
                    currentCoroutineContext().ensureActive()
                    val details = try {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val raw = transport("/tv/$id", mapOf("language" to "en-US"))
                            currentCoroutineContext().ensureActive()
                            WeeklyScheduleParser.parseDetails(raw)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        null
                    }
                    if (details != null) anyDetailsParsed.set(true)
                    WeeklyScheduleParser.toEntry(details, id, candidate.displayTitle, start)
                }
            }.awaitAll().filterNotNull()
        }
        if (entries.isEmpty() && !anyDetailsParsed.get()) {
            error("TMDB detail calls returned no usable air dates")
        }
        return WeeklySchedule.dedupe(entries)
    }

    /** Null means there is no usable cache entry; an empty list is a valid cached empty week. */
    private fun readCachedEntries(): List<ScheduleEntry>? {
        val raw = readCache() ?: return null
        return try {
            TmdbJson.decodeFromString<CachedSchedulePayload>(raw)
                .entries.mapNotNull { it.toModel() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun encodeEntries(entries: List<ScheduleEntry>): String =
        TmdbJson.encodeToString(
            CachedSchedulePayload(entries.map { CachedScheduleEntry.from(it) })
        )
}

@Serializable
private data class CachedSchedulePayload(
    @JsonProperty("entries") @SerialName("entries") val entries: List<CachedScheduleEntry> = emptyList(),
)

@Serializable
private data class CachedScheduleEntry(
    @JsonProperty("tmdb_id") @SerialName("tmdb_id") val tmdbId: Int,
    @JsonProperty("show_name") @SerialName("show_name") val showName: String,
    @JsonProperty("season") @SerialName("season") val season: Int? = null,
    @JsonProperty("episode") @SerialName("episode") val episode: Int? = null,
    @JsonProperty("episode_name") @SerialName("episode_name") val episodeName: String? = null,
    @JsonProperty("air_date") @SerialName("air_date") val airDate: String,
    @JsonProperty("poster_url") @SerialName("poster_url") val posterUrl: String? = null,
) {
    fun toModel(): ScheduleEntry? {
        if (tmdbId <= 0 || showName.isBlank()) return null
        val date = WeeklySchedule.parseAirDate(airDate) ?: return null
        return ScheduleEntry(
            tmdbId = tmdbId,
            showName = showName,
            season = season,
            episode = episode,
            episodeName = episodeName,
            airDate = date,
            posterUrl = posterUrl,
        )
    }

    companion object {
        fun from(entry: ScheduleEntry) = CachedScheduleEntry(
            tmdbId = entry.tmdbId,
            showName = entry.showName,
            season = entry.season,
            episode = entry.episode,
            episodeName = entry.episodeName,
            airDate = entry.airDate.toString(),
            posterUrl = entry.posterUrl,
        )
    }
}
