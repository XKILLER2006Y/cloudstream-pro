package com.lagradost.cloudstream3.ui.search

import android.widget.Toast
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_PLAY_FILE
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup.handleDownloadClick
import com.lagradost.cloudstream3.ui.download.DownloadClickEvent
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.result.START_ACTION_LOAD_EP
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects

object SearchHelper {
    fun handleSearchClickCallback(callback: SearchClickCallback) {
        val card = callback.card
        val route = SearchActionRouting.route(callback.action)
        if (card.apiName == GenreDiscoverApi.DISCOVER_PROVIDER_NAME &&
            (route == SearchActionRoute.LOAD || route == SearchActionRoute.PLAY_FILE)
        ) {
            QuickSearchFragment.pushSearch(
                activity = activity,
                autoSearch = card.name,
                type = card.type,
            )
            return
        }
        when (route) {
            SearchActionRoute.LOAD -> {
                loadSearchResult(card, view = callback.view)
            }

            SearchActionRoute.PLAY_FILE -> {
                if (card is DataStoreHelper.ResumeWatchingResult) {
                    val id = card.id
                    if (id == null) {
                        showToast(R.string.error_invalid_id, Toast.LENGTH_SHORT)
                    } else {
                        if (card.isFromDownload) {
                            handleDownloadClick(
                                DownloadClickEvent(
                                    DOWNLOAD_ACTION_PLAY_FILE,
                                    DownloadObjects.DownloadEpisodeCached(
                                        name = card.name,
                                        poster = card.posterUrl,
                                        episode = card.episode ?: 0,
                                        season = card.season,
                                        id = id,
                                        parentId = card.parentId ?: return,
                                        score = null,
                                        description = null,
                                        cacheTime = System.currentTimeMillis(),
                                    )
                                )
                            )
                        } else {
                            loadSearchResult(card, START_ACTION_LOAD_EP, id, view = callback.view)
                        }
                    }
                } else {
                    handleSearchClickCallback(
                        SearchClickCallback(
                            SEARCH_ACTION_LOAD,
                            callback.view,
                            -1,
                            callback.card
                        )
                    )
                }
            }

            SearchActionRoute.SHOW_METADATA -> {
                (activity as? MainActivity?)?.apply {
                    loadPopup(callback.card)
                } ?: run {
                    showToast(callback.card.name, Toast.LENGTH_SHORT)
                }
            }

            SearchActionRoute.FOCUSED, SearchActionRoute.NONE -> Unit
        }
    }
}