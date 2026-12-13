package com.lagradost.cloudstream3.ui.schedule

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.ui.discover.TmdbJson
import com.lagradost.cloudstream3.ui.discover.TmdbTitle
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import java.time.LocalDate

@Serializable
internal data class TmdbOnAirPayload(
    @JsonProperty("page") @SerialName("page") val page: Int? = null,
    @JsonProperty("total_pages") @SerialName("total_pages") val totalPages: Int? = null,
    @JsonProperty("results") @SerialName("results") val results: List<TmdbTitle>? = null,
)

@Serializable
internal data class TmdbNextEpisode(
    @JsonProperty("air_date") @SerialName("air_date") val airDate: String? = null,
    @JsonProperty("season_number") @SerialName("season_number") val seasonNumber: Int? = null,
    @JsonProperty("episode_number") @SerialName("episode_number") val episodeNumber: Int? = null,
    @JsonProperty("name") @SerialName("name") val name: String? = null,
)

@Serializable
internal data class TmdbShowDetails(
    @JsonProperty("id") @SerialName("id") val id: Int? = null,
    @JsonProperty("name") @SerialName("name") val name: String? = null,
    @JsonProperty("poster_path") @SerialName("poster_path") val posterPath: String? = null,
    @JsonProperty("next_episode_to_air") @SerialName("next_episode_to_air") val nextEpisode: TmdbNextEpisode? = null,
)

internal data class OnAirPage(
    val items: List<TmdbTitle>,
    val totalPages: Int,
)

/**
 * Pure TMDB payload handling, split from the transport so the mapping runs in JVM tests.
 *
 * `next_episode_to_air.air_date` is the only usable air date: the top-level `first_air_date` is
 * the series premiere, and `last_episode_to_air` is the previous episode.
 */
internal object WeeklyScheduleParser {
    const val POSTER_BASE = "https://image.tmdb.org/t/p/w342"

    fun parseOnAir(raw: String): OnAirPage? {
        val payload = try {
            TmdbJson.decodeFromString<TmdbOnAirPayload>(raw)
        } catch (_: Throwable) {
            return null
        }
        return OnAirPage(
            items = payload.results.orEmpty(),
            totalPages = payload.totalPages?.coerceAtLeast(1) ?: 1,
        )
    }

    fun parseDetails(raw: String): TmdbShowDetails? = try {
        TmdbJson.decodeFromString<TmdbShowDetails>(raw)
    } catch (_: Throwable) {
        null
    }

    fun toEntry(
        details: TmdbShowDetails?,
        candidateId: Int,
        candidateName: String?,
        today: LocalDate,
        days: Int = WeeklySchedule.DAYS,
        posterBase: String = POSTER_BASE,
    ): ScheduleEntry? {
        val show = details ?: return null
        val airDate = WeeklySchedule.parseAirDate(show.nextEpisode?.airDate) ?: return null
        val lastDate = today.plusDays(days.coerceIn(1, 31).toLong() - 1)
        if (airDate < today || airDate > lastDate) return null

        val id = show.id?.takeIf { it > 0 } ?: candidateId.takeIf { it > 0 } ?: return null
        val name = show.name?.takeIf { it.isNotBlank() }
            ?: candidateName?.takeIf { it.isNotBlank() }
            ?: return null
        val poster = show.posterPath?.takeIf { it.isNotBlank() }?.let { path ->
            if (path.startsWith("/")) posterBase + path else path
        }

        return ScheduleEntry(
            tmdbId = id,
            showName = name.trim(),
            season = show.nextEpisode?.seasonNumber,
            episode = show.nextEpisode?.episodeNumber,
            episodeName = show.nextEpisode?.name?.takeIf { it.isNotBlank() }?.trim(),
            airDate = airDate,
            posterUrl = poster,
        )
    }
}
