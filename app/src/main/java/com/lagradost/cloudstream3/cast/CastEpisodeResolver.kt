package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultViewModel2.EpisodeIndexer

/**
 * Pure episode-selection rules for casting from the result page.
 *
 * The result page can show one season while watch history points at another, and a season can
 * contain many episodes. Both cases used to select nothing (multi-episode series) or fail the
 * lookup (cross-season resume point), so choosing a TV connected but never started playback.
 */
object CastEpisodeResolver {
    fun resolveTargetEpisode(
        movieEpisode: ResultEpisode?,
        resumeEpisode: ResultEpisode?,
        visibleEpisodes: List<ResultEpisode>?,
    ): ResultEpisode? {
        return movieEpisode ?: resumeEpisode ?: visibleEpisodes?.firstOrNull()
    }

    fun findEpisodeWindow(
        episodeLists: Map<EpisodeIndexer, List<ResultEpisode>>,
        episodeId: Int,
    ): Pair<List<ResultEpisode>, Int>? {
        episodeLists.entries
            .firstOrNull { (_, list) -> list.any { it.id == episodeId } }
            ?.let { (_, list) ->
                return list to list.indexOfFirst { it.id == episodeId }
            }
        return null
    }

    /**
     * Resolves the episode that owns [episodeId] plus the following episode, so cast progress can
     * update the same "continue watching" data as local playback. Returns nulls when the id is not
     * part of the cast queue (movies, local files, stale sessions).
     */
    fun progressPair(
        episodes: List<ResultEpisode>,
        episodeId: Int?,
    ): Pair<ResultEpisode?, ResultEpisode?> {
        if (episodeId == null) return null to null
        val index = episodes.indexOfFirst { it.id == episodeId }
        if (index < 0) return null to null
        return episodes[index] to episodes.getOrNull(index + 1)
    }

    /**
     * Builds a series-wide playback queue in season order, so auto-advance continues into the
     * next season instead of stopping at the end of the season that happened to be on screen.
     * Dub status is preserved (sub and dub episodes are not mixed into one queue).
     */
    fun buildPlaybackQueue(
        episodeLists: Map<EpisodeIndexer, List<ResultEpisode>>,
        episodeId: Int,
    ): Pair<List<ResultEpisode>, Int>? {
        val window = episodeLists.entries
            .firstOrNull { (_, list) -> list.any { it.id == episodeId } }
            ?: return null
        val queue = episodeLists.entries
            .filter { it.key.dubStatus == window.key.dubStatus }
            .sortedBy { it.key.season }
            .flatMap { it.value }
            .distinctBy { it.id }
        val index = queue.indexOfFirst { it.id == episodeId }
        if (index < 0) {
            return window.value to window.value.indexOfFirst { it.id == episodeId }
        }
        return queue to index
    }
}
