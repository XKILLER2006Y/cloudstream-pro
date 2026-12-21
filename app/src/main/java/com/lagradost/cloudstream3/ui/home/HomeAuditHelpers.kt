package com.lagradost.cloudstream3.ui.home

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects

internal object HomepageExpansionPolicy {
    /**
     * Resolves the main-page section that produced a homepage row. Never returns -1:
     * -1 would make APIRepository treat the request as "all sections".
     */
    fun resolveSectionIndex(
        originSectionIndex: Int?,
        mainPageNames: List<String>,
        name: String,
    ): Int? {
        return originSectionIndex?.takeIf { it >= 0 }
            ?: mainPageNames.indexOfFirst { it == name }.takeIf { it >= 0 }
    }
}

internal object PreviewResponsePolicy {
    /**
     * Reserves up to [size] candidate URLs in [alreadyAdded]. Call under the preview mutex;
     * [rollback] releases every reservation that did not become a successful preview.
     */
    fun reserve(
        shuffledList: List<SearchResponse>,
        alreadyAdded: MutableSet<String>,
        size: Int,
    ): List<SearchResponse> {
        if (size <= 0) return emptyList()
        val reserved = ArrayList<SearchResponse>(size)
        for (response in shuffledList) {
            if (reserved.size >= size) break
            if (alreadyAdded.add(response.url)) {
                reserved.add(response)
            }
        }
        return reserved
    }

    fun rollback(alreadyAdded: MutableSet<String>, reserved: Iterable<SearchResponse>) {
        reserved.forEach { alreadyAdded.remove(it.url) }
    }

    fun rollbackUrls(alreadyAdded: MutableSet<String>, urls: Iterable<String>) {
        urls.forEach { alreadyAdded.remove(it) }
    }

    fun hasMore(
        snapshotSize: Int,
        maxItems: Int,
        addedUrls: Set<String>,
        candidates: List<SearchResponse>,
    ): Boolean {
        return snapshotSize < maxItems && candidates.any { it.url !in addedUrls }
    }
}

internal object BookmarkPreferencePolicy {
    data class Selection(
        val preferred: Set<WatchType>,
        val visible: Set<WatchType>,
        val showBookmarks: Boolean,
    )

    fun resolve(preferred: Set<WatchType>?, available: Set<WatchType>): Selection {
        if (available.isEmpty()) {
            return Selection(emptySet(), emptySet(), false)
        }
        val selected = preferred ?: setOf(available.first())
        return Selection(selected, available, selected.isNotEmpty())
    }
}

internal object ResumeWatchingPolicy {
    data class HeaderRestore(
        val parentId: Int,
        val header: DownloadObjects.DownloadHeaderCached,
    )

    data class Plan(
        val results: List<DataStoreHelper.ResumeWatchingResult>,
        val headersToRestore: List<HeaderRestore>,
    )

    fun merge(
        resumeWatching: Collection<DownloadObjects.ResumeWatching>,
        headers: Map<String, DownloadObjects.DownloadHeaderCached>,
        backupHeaders: Map<String, DownloadObjects.DownloadHeaderCached>,
        viewPositions: Map<String, DataStoreHelper.PosDur>,
    ): Plan {
        val results = ArrayList<DataStoreHelper.ResumeWatchingResult>()
        val restores = ArrayList<HeaderRestore>()

        resumeWatching.sortedByDescending { it.updateTime }.forEach { resume ->
            val parentKey = resume.parentId.toString()
            val cachedHeader = headers[parentKey]
            val header = if (cachedHeader != null) {
                cachedHeader
            } else {
                val backup = backupHeaders[parentKey] ?: return@forEach
                restores.add(HeaderRestore(resume.parentId, backup))
                backup
            }

            results.add(
                DataStoreHelper.ResumeWatchingResult(
                    header.name,
                    header.url,
                    header.apiName,
                    header.type,
                    header.poster,
                    resume.episodeId?.let { viewPositions[it.toString()] },
                    resume.episodeId,
                    resume.parentId,
                    resume.episode,
                    resume.season,
                    resume.isFromDownload,
                )
            )
        }

        return Plan(results, restores)
    }
}
