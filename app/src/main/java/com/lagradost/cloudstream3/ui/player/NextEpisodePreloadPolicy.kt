package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.ExtractorLink

/** Selection rules for the next-episode preload warm-up. */
internal object NextEpisodePreloadPolicy {
    /**
     * Picks the highest-ranked playable link from a callback batch. Blank URLs are ignored;
     * ties keep the first callback order so behavior is deterministic.
     */
    fun selectTopRankedLink(
        links: List<ExtractorLink>,
        score: (ExtractorLink) -> Int,
    ): ExtractorLink? = links
        .filter { it.url.isNotBlank() }
        .maxByOrNull(score)
}
