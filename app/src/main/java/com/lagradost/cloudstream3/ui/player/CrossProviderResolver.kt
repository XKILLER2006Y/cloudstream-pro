package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import kotlinx.coroutines.withTimeoutOrNull

internal data class ResolvedProviderEpisode(
    val api: MainAPI,
    val matchedTitle: String,
    val loadResponse: LoadResponse,
    val episodes: List<ResultEpisode>,
    val episodeIndex: Int,
) {
    fun createGenerator(): RepoLinkGenerator = RepoLinkGenerator(episodes, loadResponse)
}

/**
 * Shared provider title -> best match -> load -> episode alignment pipeline used by both
 * playback failover and the in-player All Extensions page.
 */
internal object CrossProviderResolver {
    const val MIN_MATCH_SCORE = 75
    const val DEFAULT_PROVIDER_TIMEOUT_MS = 7_000L

    /**
     * @param timeoutMs deadline for the whole resolve step; pass `null` when the caller already
     * wraps a wider timeout around resolve + link generation so the two deadlines cannot race.
     */
    suspend fun resolveProviderEpisode(
        api: MainAPI,
        title: String,
        targetYear: Int?,
        targetType: TvType?,
        seasonNum: Int?,
        episodeNum: Int?,
        timeoutMs: Long? = DEFAULT_PROVIDER_TIMEOUT_MS,
    ): ResolvedProviderEpisode? {
        if (timeoutMs == null) {
            return resolveProviderEpisodeUntimed(
                api = api,
                title = title,
                targetYear = targetYear,
                targetType = targetType,
                seasonNum = seasonNum,
                episodeNum = episodeNum,
            )
        }
        return withTimeoutOrNull(timeoutMs) {
            resolveProviderEpisodeUntimed(
                api = api,
                title = title,
                targetYear = targetYear,
                targetType = targetType,
                seasonNum = seasonNum,
                episodeNum = episodeNum,
            )
        }
    }

    private suspend fun resolveProviderEpisodeUntimed(
        api: MainAPI,
        title: String,
        targetYear: Int?,
        targetType: TvType?,
        seasonNum: Int?,
        episodeNum: Int?,
    ): ResolvedProviderEpisode? {
        val searchQuery = PlayerTitleMatcher.sanitizeSearchQuery(title)
        val repo = APIRepository(api)
        val searchResult = repo.search(searchQuery, 1)
        val items = (searchResult as? Resource.Success)?.value?.items.orEmpty()

        val bestMatch = items.asSequence()
            .map { candidate ->
                candidate to PlayerTitleMatcher.scoreCandidateMatch(
                    candidate,
                    title,
                    targetYear,
                    targetType,
                )
            }
            .filter { it.second >= MIN_MATCH_SCORE }
            .maxByOrNull { it.second }
            ?.first ?: return null

        val loadRes = repo.load(bestMatch.url)
        val data = (loadRes as? Resource.Success)?.value ?: return null
        val episodes = PlayerTitleMatcher.buildFailoverEpisodes(data, api.name)
        val matchedIndex = PlayerTitleMatcher.findMatchingEpisodeIndex(
            episodes,
            seasonNum,
            episodeNum,
        ) ?: return null

        return ResolvedProviderEpisode(
            api = api,
            matchedTitle = bestMatch.name,
            loadResponse = data,
            episodes = episodes,
            episodeIndex = matchedIndex,
        )
    }
}
