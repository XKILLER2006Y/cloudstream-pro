package com.lagradost.cloudstream3.ui.schedule

import java.time.LocalDate

/**
 * One airing discovered from TMDB: a show, its next episode and the local air date.
 *
 * Kept free of Android types so the grouping and cache rules are JVM-tested.
 */
data class ScheduleEntry(
    val tmdbId: Int,
    val showName: String,
    val season: Int?,
    val episode: Int?,
    val episodeName: String?,
    val airDate: LocalDate,
    val posterUrl: String?,
) {
    val episodeCode: String?
        get() = if (season != null && episode != null) "S${season}E${episode}" else null

    internal val identity: String
        get() = if (season != null && episode != null) {
            "$tmdbId/$season/$episode"
        } else {
            "$tmdbId@$airDate"
        }
}

data class ScheduleDay(
    val date: LocalDate,
    val entries: List<ScheduleEntry>,
)

/**
 * Turns flat airings into a fixed week starting today.
 *
 * The reference fork groups the Monday-start calendar week; a today-forward window is used here
 * because the screen answers "what airs from now", and past days would only render empty.
 */
object WeeklySchedule {
    const val DAYS = 7

    fun parseAirDate(raw: String?): LocalDate? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value == "null") return null
        return try {
            LocalDate.parse(value)
        } catch (_: Throwable) {
            null
        }
    }

    fun dedupe(entries: List<ScheduleEntry>): List<ScheduleEntry> =
        entries.distinctBy { it.identity }

    fun buildWeek(
        entries: List<ScheduleEntry>,
        today: LocalDate,
        days: Int = DAYS,
    ): List<ScheduleDay> {
        val bucketCount = days.coerceIn(1, 31)
        val lastDate = today.plusDays(bucketCount.toLong() - 1)
        val inRange = dedupe(entries).filter { it.airDate >= today && it.airDate <= lastDate }
        return (0 until bucketCount).map { offset ->
            val date = today.plusDays(offset.toLong())
            ScheduleDay(
                date = date,
                entries = inRange
                    .filter { it.airDate == date }
                    .sortedWith(
                        compareBy(
                            { it.showName.lowercase() },
                            { it.season ?: 0 },
                            { it.episode ?: 0 },
                        )
                    ),
            )
        }
    }
}

/** Cache freshness is pure so it can be pinned without a clock. */
object WeeklyScheduleCachePolicy {
    const val TTL_MS = 6L * 60L * 60L * 1000L

    fun isFresh(fetchedAt: Long?, now: Long, ttlMs: Long = TTL_MS): Boolean {
        if (fetchedAt == null || fetchedAt <= 0L || ttlMs < 0L) return false
        val age = now - fetchedAt
        return age in 0L..ttlMs
    }
}
