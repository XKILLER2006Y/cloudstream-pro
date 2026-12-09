package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.ExtractorLink

/**
 * Resolves the mirrors for one episode the way the cast path needs them.
 *
 * Shared by the DLNA prefetch/auto-advance path and the Cast session monitor, so both protocols
 * pick the same sources for the same episode.
 */
object CastLinkResolver {
    suspend fun resolve(episode: ResultEpisode): Pair<List<ExtractorLink>, List<SubtitleData>>? {
        val links = java.util.Collections.synchronizedSet(mutableSetOf<ExtractorLink>())
        val subs = java.util.Collections.synchronizedSet(mutableSetOf<SubtitleData>())
        val generator = RepoLinkGenerator(listOf(episode))
        val result = safeApiCall {
            generator.generateLinks(
                clearCache = false,
                sourceTypes = LOADTYPE_CHROMECAST,
                callback = { (link, _) -> link?.let { links.add(it) } },
                subtitleCallback = { subs.add(it) },
                offset = 0,
                isCasting = true,
            )
        }
        if (result !is Resource.Success) return null
        val sortedLinks = sortUrls(links)
        if (sortedLinks.isEmpty()) return null
        return sortedLinks to sortSubs(subs)
    }
}
