package com.lagradost.cloudstream3.ui.result

/** Pure episode-count rules for the sync watched-episode controls. */
internal object SyncEpisodePolicy {
    /**
     * Applies an absolute watched count. Negative values are ignored (returns null) and values
     * above the provider's known total episode count are capped.
     */
    fun resolveSet(episodes: Int, totalEpisodes: Int?): Int? {
        if (episodes < 0) return null
        val max = totalEpisodes?.takeIf { it >= 0 } ?: return episodes
        return minOf(episodes, max)
    }

    /** Treats a null watched count as 0 before applying the delta. */
    fun resolveDelta(current: Int?, delta: Int, totalEpisodes: Int?): Int? {
        val base = current?.coerceAtLeast(0) ?: 0
        return resolveSet(base + delta, totalEpisodes)
    }

    /** Treats a null watched count as 0 when taking the maximum episode. */
    fun resolveMaxEpisode(current: Int?, episodeNum: Int): Int {
        return maxOf(episodeNum, current?.coerceAtLeast(0) ?: 0)
    }
}
