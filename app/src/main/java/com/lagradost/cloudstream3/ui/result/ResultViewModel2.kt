package com.lagradost.cloudstream3.ui.result

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.util.Log
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.LoadResponse.Companion.getAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.getKitsuId
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.isMovie
import com.lagradost.cloudstream3.LoadResponse.Companion.readIdFromString
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.SimklSyncServices
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TorrentLoadResponse
import com.lagradost.cloudstream3.TrackerType
import com.lagradost.cloudstream3.TrailerData
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.actions.AlwaysAskAction
import com.lagradost.cloudstream3.actions.VideoClickActionHolder
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.metaproviders.SyncRedirector
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugException
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.runAllAsync
import com.lagradost.cloudstream3.sortUrls
import com.lagradost.cloudstream3.syncproviders.AccountManager
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.secondsToReadable
import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.providers.Kitsu
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.SyncWatchType
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.player.GeneratorPlayer
import com.lagradost.cloudstream3.ui.player.LOADTYPE_ALL
import com.lagradost.cloudstream3.ui.player.LOADTYPE_CHROMECAST
import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP
import com.lagradost.cloudstream3.ui.player.LOADTYPE_INAPP_DOWNLOAD
import com.lagradost.cloudstream3.ui.player.RepoLinkGenerator
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.result.EpisodeAdapter.Companion.getPlayerAction
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.CastHelper.startCast
import com.lagradost.cloudstream3.utils.Coroutines.ioWork
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DataStore.editor
import com.lagradost.cloudstream3.utils.DataStore.getFolderName
import com.lagradost.cloudstream3.utils.DataStore.setKey
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.DataStoreHelper.deleteBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllFavorites
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllSubscriptions
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getDub
import com.lagradost.cloudstream3.utils.DataStoreHelper.getFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getLastWatched
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultEpisode
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultSeason
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getVideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.DataStoreHelper.removeFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.removeSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setDub
import com.lagradost.cloudstream3.utils.DataStoreHelper.setFavoritesData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultEpisode
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultSeason
import com.lagradost.cloudstream3.utils.DataStoreHelper.setResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.setSubscribedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.setVideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.updateSubscribedData
import com.lagradost.cloudstream3.utils.Editor
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.FillerEpisodeCheck
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.VIDEO_WATCH_STATE
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.sanitizeFilename
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.DownloadQueueManager
import com.lagradost.cloudstream3.utils.downloader.DownloadUtils.downloadSubtitle
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.mapBoundedOrdered
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream3.utils.txt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ResultViewModel2 : ViewModel() {
    private fun ioSafe(work: suspend CoroutineScope.() -> Unit): Job =
        viewModelScope.launch(Dispatchers.IO) {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logError(t)
            }
        }

    private var currentResponse: LoadResponse? = null
    var EPISODE_RANGE_SIZE: Int = 20

    private val loadGeneration = LoadGenerationTracker()
    private var loadJob: Job? = null
    private var trailersJob: Job? = null
    private var autoStartJob: Job? = null
    private var batchDownloadJob: Job? = null
    private var currentLoadLinkJob: Job? = null
    private var currentLinkSession: LinkLoadingSession? = null
    private var reloadEpisodeJob: Job? = null
    private val pendingPathActions = PendingPathActionQueue()
    private val pendingStartAction = PendingStartActionStore()
    private var restartHandled = false

    private suspend fun isLoadCurrent(token: Long?): Boolean {
        if (token != null && !loadGeneration.isCurrent(token)) return false
        return currentCoroutineContext().isActive
    }

    private fun cancelTrackedJobs() {
        loadJob?.cancel()
        loadJob = null
        trailersJob?.cancel()
        trailersJob = null
        autoStartJob?.cancel()
        autoStartJob = null
        batchDownloadJob?.cancel()
        batchDownloadJob = null
        currentLoadLinkJob?.cancel()
        currentLoadLinkJob = null
        currentLinkSession?.skipLoading()
        currentLinkSession = null
        reloadEpisodeJob?.cancel()
        reloadEpisodeJob = null
        _loadedLinks.postValue(null)
        abortPrewarm()
    }

    private fun beginLoad(): Long {
        val token = loadGeneration.begin()
        cancelTrackedJobs()
        return token
    }

    fun clear() {
        loadGeneration.invalidate()
        cancelTrackedJobs()
        currentResponse = null
        _page.postValue(null)
    }

    data class EpisodeIndexer(
        val dubStatus: DubStatus,
        val season: Int,
    )

    /** map<dub, map<season, List<episode>>> */
    private var currentEpisodes: Map<EpisodeIndexer, List<ResultEpisode>> = mapOf()
    private var currentRanges: Map<EpisodeIndexer, List<EpisodeRange>> = mapOf()
    private var currentSeasons: List<Int> = listOf()
    private var currentDubStatus: List<DubStatus> = listOf()
    private var currentMeta: SyncAPI.SyncResult? = null
    private var currentSync: Map<String, String>? = null
    private var currentIndex: EpisodeIndexer? = null
    private var currentSorting: EpisodeSortType? = null
    private var currentRange: EpisodeRange? = null
    private var currentShowFillers: Boolean = false
    var currentRepo: APIRepository? = null
    private var currentId: Int? = null
    private var fillers: HashSet<Int> = hashSetOf()
    private var generator: RepoLinkGenerator? = null
    private var preferDubStatus: DubStatus? = null
    private var preferStartEpisode: Int? = null
    private var preferStartSeason: Int? = null
    //private val currentIsMovie get() = currentResponse?.isEpisodeBased() == false
    //private val currentHeaderName get() = currentResponse?.name

    private val _page: MutableLiveData<Resource<ResultData>?> =
        MutableLiveData(null)
    val page: LiveData<Resource<ResultData>?> = _page

    fun isRecommendationsHorizontal(): Boolean {
        return (page.value as? Resource.Success)?.value?.isHorizontalImages == true
    }

    private val _episodes: MutableLiveData<Resource<List<ResultEpisode>>?> =
        MutableLiveData(Resource.Loading())
    val episodes: LiveData<Resource<List<ResultEpisode>>?> = _episodes

    private val _movie: MutableLiveData<Resource<Pair<UiText, ResultEpisode>>?> =
        MutableLiveData(null)
    val movie: LiveData<Resource<Pair<UiText, ResultEpisode>>?> = _movie

    private val _episodesCountText: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val episodesCountText: LiveData<UiText?> = _episodesCountText

    private val _trailers: MutableLiveData<List<ExtractedTrailerData>> =
        MutableLiveData(mutableListOf())
    val trailers: LiveData<List<ExtractedTrailerData>> = _trailers

    private val _dubSubSelections: MutableLiveData<List<Pair<UiText?, DubStatus>>> =
        MutableLiveData(emptyList())
    val dubSubSelections: LiveData<List<Pair<UiText?, DubStatus>>> = _dubSubSelections

    private val _rangeSelections: MutableLiveData<List<Pair<UiText?, EpisodeRange>>> =
        MutableLiveData(emptyList())
    val rangeSelections: LiveData<List<Pair<UiText?, EpisodeRange>>> = _rangeSelections

    private val _seasonSelections: MutableLiveData<List<Pair<UiText?, Int>>> =
        MutableLiveData(emptyList())
    val seasonSelections: LiveData<List<Pair<UiText?, Int>>> = _seasonSelections

    private val _recommendations: MutableLiveData<List<SearchResponse>> =
        MutableLiveData(emptyList())
    val recommendations: LiveData<List<SearchResponse>> = _recommendations

    private val _selectedRange: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedRange: LiveData<UiText?> = _selectedRange

    private val _selectedSorting: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedSorting: LiveData<UiText?> = _selectedSorting

    private val _selectedSortingIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedSortingIndex: LiveData<Int> = _selectedSortingIndex

    private val _sortSelections: MutableLiveData<List<Pair<UiText, EpisodeSortType>>> =
        MutableLiveData(emptyList())
    val sortSelections: LiveData<List<Pair<UiText, EpisodeSortType>>> = _sortSelections

    private val _selectedSeason: MutableLiveData<UiText?> =
        MutableLiveData(null)
    val selectedSeason: LiveData<UiText?> = _selectedSeason

    private val _selectedDubStatus: MutableLiveData<UiText?> = MutableLiveData(null)
    val selectedDubStatus: LiveData<UiText?> = _selectedDubStatus

    private val _selectedRangeIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedRangeIndex: LiveData<Int> = _selectedRangeIndex

    private val _selectedSeasonIndex: MutableLiveData<Int> =
        MutableLiveData(-1)
    val selectedSeasonIndex: LiveData<Int> = _selectedSeasonIndex

    private val _selectedDubStatusIndex: MutableLiveData<Int> = MutableLiveData(-1)
    val selectedDubStatusIndex: LiveData<Int> = _selectedDubStatusIndex

    private val _loadedLinks: MutableLiveData<LinkProgress?> = MutableLiveData(null)
    val loadedLinks: LiveData<LinkProgress?> = _loadedLinks

    private val _resumeWatching: MutableLiveData<ResumeWatchingStatus?> =
        MutableLiveData(null)
    val resumeWatching: LiveData<ResumeWatchingStatus?> = _resumeWatching

    private val _episodeSynopsis: MutableLiveData<String?> = MutableLiveData(null)
    val episodeSynopsis: LiveData<String?> = _episodeSynopsis

    private val _subscribeStatus: MutableLiveData<Boolean?> = MutableLiveData(null)
    val subscribeStatus: LiveData<Boolean?> = _subscribeStatus

    private val _favoriteStatus: MutableLiveData<Boolean?> = MutableLiveData(null)
    val favoriteStatus: LiveData<Boolean?> = _favoriteStatus

    companion object {
        const val TAG = "RVM2"
        private val EPISODE_NUM_REGEX = Regex("^[eE]pisode [0-9]*(.*)")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val DUB_TAG_REGEX = Regex("""\(?[ds]ub(bed)?\)?(\s|$)""")

        private fun List<SeasonData>?.getSeason(season: Int?): SeasonData? {
            if (season == null) return null
            return this?.firstOrNull { it.season == season }
        }

        fun seasonToTxt(seasonData: SeasonData?, season: Int?): UiText? {
            if (season == 0) {
                return txt(R.string.no_season)
            }

            // If displaySeason is null then only show the name!
            return if (seasonData?.name != null && seasonData.displaySeason == null) {
                txt(seasonData.name)
            } else {
                val suffix = seasonData?.name?.let { " $it" } ?: ""
                txt(
                    R.string.season_format,
                    txt(R.string.season),
                    seasonData?.displaySeason ?: season,
                    suffix
                )
            }
        }

        private fun List<SeasonData>?.getSeasonTxt(season: Int?): UiText? =
            seasonToTxt(getSeason(season), season)

        private fun filterName(name: String?): String? {
            if (name == null) return null
            EPISODE_NUM_REGEX.find(name)?.groupValues?.get(1)?.let {
                if (it.isEmpty())
                    return null
            }
            return name
        }

        fun singleMap(ep: ResultEpisode): Map<EpisodeIndexer, List<ResultEpisode>> =
            mapOf(
                EpisodeIndexer(DubStatus.None, 0) to listOf(
                    ep
                )
            )

        private fun getRanges(
            allEpisodes: Map<EpisodeIndexer, List<ResultEpisode>>,
            EPISODE_RANGE_SIZE: Int
        ): Map<EpisodeIndexer, List<EpisodeRange>> {
            return allEpisodes.mapNotNull { (index, episodes) ->
                if (episodes.isEmpty()) return@mapNotNull null
                index to EpisodeRangePolicy.ranges(episodes, EPISODE_RANGE_SIZE)
            }.toMap()
        }
    }

    private val _watchStatus: MutableLiveData<WatchType> = MutableLiveData(WatchType.NONE)
    val watchStatus: LiveData<WatchType> get() = _watchStatus

    private val _selectPopup: MutableLiveData<SelectPopup?> = MutableLiveData(null)
    val selectPopup: LiveData<SelectPopup?> = _selectPopup

    fun updateWatchStatus(
        status: WatchType,
        context: Context?,
        loadResponse: LoadResponse? = null,
        statusChangedCallback: ((statusChanged: Boolean) -> Unit)? = null
    ) {
        val (response, currentId) = loadResponse?.let { load ->
            (load to load.getId())
        } ?: ((currentResponse ?: return) to (currentId ?: return))

        val currentStatus = getResultWatchState(currentId)

        // If the current status is "NONE" and the new status is not "NONE",
        // fetch the bookmarked data to check for duplicates, otherwise set this
        // to an empty list, so that we don't show the duplicate warning dialog,
        // but we still want to update the current bookmark and refresh the data anyway.
        val bookmarkedData = if (currentStatus == WatchType.NONE && status != WatchType.NONE) {
            getAllBookmarkedData()
        } else emptyList()

        checkAndWarnDuplicates(
            context,
            LibraryListType.BOOKMARKS,
            CheckDuplicateData(
                name = response.name,
                year = response.year,
                syncData = response.syncData,
            ),
            bookmarkedData
        ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
            if (!shouldContinue) return@checkAndWarnDuplicates

            if (duplicateIds.isNotEmpty()) {
                duplicateIds.forEach { duplicateId ->
                    deleteBookmarkedData(duplicateId)
                }
            }

            setResultWatchState(currentId, status.internalId)

            // We don't need to store if WatchType.NONE.
            // The key is removed in setResultWatchState, we don't want to
            // re-add it again here if it was just removed.
            if (status != WatchType.NONE) {
                val current = getBookmarkedData(currentId)

                setBookmarkedData(
                    currentId,
                    DataStoreHelper.BookmarkedData(
                        current?.bookmarkedTime ?: unixTimeMS,
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        tags = response.tags,
                        score = response.score
                    )
                )
            }

            if (currentStatus != status) {
                MainActivity.bookmarksUpdatedEvent(true)
                MainActivity.reloadLibraryEvent(true)
                syncWatchStatus(response.syncData, status)
            }

            _watchStatus.postValue(status)

            statusChangedCallback?.invoke(true)
        }
    }

    /**
     * Mirrors a bookmark status change to every logged in sync account (AniList, MAL, ...)
     * that has an id for this title. The TV layout has no sync controls of its own,
     * so this is the only way to add titles to those lists there.
     */
    private fun syncWatchStatus(syncData: Map<String, String>?, status: WatchType) = ioSafe {
        if (syncData.isNullOrEmpty()) return@ioSafe
        val ctx = context ?: return@ioSafe
        if (!com.lagradost.cloudstream4.AppSettings(ctx).security.syncBookmarks.get()) return@ioSafe
        // WatchType.NONE and SyncWatchType.NONE have different internal ids
        val syncStatus = if (status == WatchType.NONE) SyncWatchType.NONE
        else SyncWatchType.fromInternalId(status.internalId)

        val results = AccountManager.syncApis.toList().amap { repo ->
            val id = syncData[repo.idPrefix] ?: return@amap false
            if (repo.authUser() == null) return@amap false
            val newStatus = repo.status(id).getOrNull()?.apply { this.status = syncStatus }
                ?: SyncAPI.SyncStatus(status = syncStatus, score = null, watchedEpisodes = null)
            val result = repo.updateStatus(id, newStatus)
            Log.i(TAG, "syncWatchStatus ${repo.name} $id => $syncStatus: $result")
            result.getOrNull() == true
        }
        // The library reload fired by the bookmark change has most likely already fetched
        // the remote list before this update landed, so reload it again
        if (results.any { it }) MainActivity.reloadLibraryEvent(true)
    }

    private fun startChromecast(
        activity: Activity?,
        result: ResultEpisode,
        isVisible: Boolean = true
    ) {
        if (activity == null) return
        loadLinks(
            result,
            isVisible = isVisible,
            sourceTypes = LOADTYPE_CHROMECAST,
            isCasting = true
        ) { data ->
            startChromecast(activity, result, data.links, data.subs, 0)
        }
    }

    /**
     * Toggles the subscription status of an item.
     *
     * @param context The context to use for operations.
     * @param statusChangedCallback A callback that is invoked when the subscription status changes.
     *        It provides the new subscription status (true if subscribed, false if unsubscribed, null if action was canceled).
     */
    fun toggleSubscriptionStatus(
        context: Context?,
        statusChangedCallback: ((newStatus: Boolean?) -> Unit)? = null
    ) {
        val isSubscribed = _subscribeStatus.value ?: return
        val response = currentResponse ?: return
        val currentId = currentId ?: return

        // This might be a bit confusing, but even if the loadresponse is not a EpisodeResponse
        // _subscribeStatus might be true.

        if (isSubscribed) {
            removeSubscribedData(currentId)
            statusChangedCallback?.invoke(false)
            _subscribeStatus.postValue(if (response is EpisodeResponse) false else null)
            MainActivity.reloadLibraryEvent(true)
        } else {
            if (response !is EpisodeResponse) {
                return
            }
            checkAndWarnDuplicates(
                context,
                LibraryListType.SUBSCRIPTIONS,
                CheckDuplicateData(
                    name = response.name,
                    year = response.year,
                    syncData = response.syncData,
                ),
                getAllSubscriptions(),
            ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
                if (!shouldContinue) {
                    statusChangedCallback?.invoke(null)
                    return@checkAndWarnDuplicates
                }

                if (duplicateIds.isNotEmpty()) {
                    duplicateIds.forEach { duplicateId ->
                        removeSubscribedData(duplicateId)
                    }
                }

                val current = getSubscribedData(currentId)

                setSubscribedData(
                    currentId,
                    DataStoreHelper.SubscribedData(
                        current?.subscribedTime ?: unixTimeMS,
                        response.getLatestEpisodes(),
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        score = response.score,
                        tags = response.tags
                    )
                )

                _subscribeStatus.postValue(true)
                statusChangedCallback?.invoke(true)
                MainActivity.reloadLibraryEvent(true)
            }
        }
    }

    private fun getMeta(
        episode: ResultEpisode,
        titleName: String,
        apiName: String,
        currentPoster: String?,
        currentIsMovie: Boolean,
        tvType: TvType,
    ): DownloadObjects.DownloadEpisodeMetadata {
        return DownloadObjects.DownloadEpisodeMetadata(
            episode.id,
            episode.parentId,
            sanitizeFilename(titleName),
            apiName,
            episode.poster ?: currentPoster,
            episode.name,
            if (currentIsMovie) null else episode.season,
            if (currentIsMovie) null else episode.episode,
            tvType,
        )
    }

    /**
     * Toggles the favorite status of an item.
     *
     * @param context The context to use.
     * @param statusChangedCallback A callback that is invoked when the favorite status changes.
     *        It provides the new favorite status (true if added to favorites, false if removed, null if action was canceled).
     */
    fun toggleFavoriteStatus(
        context: Context?,
        statusChangedCallback: ((newStatus: Boolean?) -> Unit)? = null
    ) {
        val isFavorite = _favoriteStatus.value ?: return
        val response = currentResponse ?: return

        val currentId = currentId ?: return

        if (isFavorite) {
            removeFavoritesData(currentId)
            statusChangedCallback?.invoke(false)
            _favoriteStatus.postValue(false)
            MainActivity.reloadLibraryEvent(true)
        } else {
            checkAndWarnDuplicates(
                context,
                LibraryListType.FAVORITES,
                CheckDuplicateData(
                    name = response.name,
                    year = response.year,
                    syncData = response.syncData,
                ),
                getAllFavorites(),
            ) { shouldContinue: Boolean, duplicateIds: List<Int?> ->
                if (!shouldContinue) {
                    statusChangedCallback?.invoke(null)
                    return@checkAndWarnDuplicates
                }

                if (duplicateIds.isNotEmpty()) {
                    duplicateIds.forEach { duplicateId ->
                        removeFavoritesData(duplicateId)
                    }
                }

                val current = getFavoritesData(currentId)

                setFavoritesData(
                    currentId,
                    DataStoreHelper.FavoritesData(
                        current?.favoritesTime ?: unixTimeMS,
                        currentId,
                        unixTimeMS,
                        response.name,
                        response.url,
                        response.apiName,
                        response.type,
                        response.posterUrl,
                        response.year,
                        response.syncData,
                        plot = response.plot,
                        score = response.score,
                        tags = response.tags
                    )
                )

                _favoriteStatus.postValue(true)
                statusChangedCallback?.invoke(true)
                MainActivity.reloadLibraryEvent(true)
            }
        }
    }

    @MainThread
    private fun checkAndWarnDuplicates(
        context: Context?,
        listType: LibraryListType,
        checkDuplicateData: CheckDuplicateData,
        data: List<DataStoreHelper.LibrarySearchResponse>,
        checkDuplicatesCallback: (shouldContinue: Boolean, duplicateIds: List<Int?>) -> Unit
    ) {
        fun normalizeString(input: String): String {
            /**
             * Trim the input string and replace consecutive spaces with a single space.
             * This covers some edge-cases where the title does not match exactly across providers,
             * and one provider has the title with an extra whitespace. This is minor enough that
             * it should still match in this case.
             */
            return input.trim().replace(WHITESPACE_REGEX, " ")
        }

        val syncData = checkDuplicateData.syncData

        val imdbId = getImdbIdFromSyncData(syncData)
        val tmdbId = getTMDbIdFromSyncData(syncData)
        val malId = syncData?.get(AccountManager.malApi.idPrefix)
        val aniListId = syncData?.get(AccountManager.aniListApi.idPrefix)
        val normalizedName = normalizeString(checkDuplicateData.name)
        val year = checkDuplicateData.year

        val duplicateEntries = data.filter { it: DataStoreHelper.LibrarySearchResponse ->
            val librarySyncData = it.syncData
            val yearCheck = year == it.year || year == null || it.year == null

            val checks = listOf(
                { imdbId != null && getImdbIdFromSyncData(librarySyncData) == imdbId },
                { tmdbId != null && getTMDbIdFromSyncData(librarySyncData) == tmdbId },
                { malId != null && librarySyncData?.get(AccountManager.malApi.idPrefix) == malId },
                { aniListId != null && librarySyncData?.get(AccountManager.aniListApi.idPrefix) == aniListId },
                { normalizedName == normalizeString(it.name) && yearCheck }
            )

            checks.any { it() }
        }

        if (duplicateEntries.isEmpty() || context == null) {
            checkDuplicatesCallback.invoke(true, emptyList())
            return
        }

        val replaceMessage = if (duplicateEntries.size > 1) {
            R.string.duplicate_replace_all
        } else R.string.duplicate_replace

        val message = if (duplicateEntries.size == 1) {
            val list = when (listType) {
                LibraryListType.BOOKMARKS -> getResultWatchState(
                    duplicateEntries[0].id ?: 0
                ).stringRes

                LibraryListType.FAVORITES -> R.string.favorites_list_name
                LibraryListType.SUBSCRIPTIONS -> R.string.subscription_list_name
            }

            context.getString(
                R.string.duplicate_message_single,
                "${normalizeString(duplicateEntries[0].name)} (${context.getString(list)}) — ${duplicateEntries[0].apiName}"
            )
        } else {
            val bulletPoints = duplicateEntries.joinToString("\n") {
                val list = when (listType) {
                    LibraryListType.BOOKMARKS -> getResultWatchState(it.id ?: 0).stringRes
                    LibraryListType.FAVORITES -> R.string.favorites_list_name
                    LibraryListType.SUBSCRIPTIONS -> R.string.subscription_list_name
                }

                "• ${it.apiName}: ${normalizeString(it.name)} (${context.getString(list)})"
            }

            context.getString(R.string.duplicate_message_multiple, bulletPoints)
        }

        val activity = context.getActivity() ?: (context as? Activity)
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            checkDuplicatesCallback.invoke(true, emptyList())
            return
        }

        try {
            val builder: AlertDialog.Builder = AlertDialog.Builder(activity)

            val dialogClickListener =
                DialogInterface.OnClickListener { _, which ->
                    when (which) {
                        DialogInterface.BUTTON_POSITIVE -> {
                            checkDuplicatesCallback.invoke(true, emptyList())
                        }

                        DialogInterface.BUTTON_NEGATIVE -> {
                            checkDuplicatesCallback.invoke(false, emptyList())
                        }

                        DialogInterface.BUTTON_NEUTRAL -> {
                            checkDuplicatesCallback.invoke(true, duplicateEntries.map { it.id })
                        }
                    }
                }

            builder.setTitle(R.string.duplicate_title)
                .setMessage(message)
                .setPositiveButton(R.string.duplicate_add, dialogClickListener)
                .setNegativeButton(R.string.duplicate_cancel, dialogClickListener)
                .setNeutralButton(replaceMessage, dialogClickListener)
                .setOnCancelListener {
                    checkDuplicatesCallback.invoke(false, emptyList())
                }
                .show().setDefaultFocus()
        } catch (e: Exception) {
            logError(e)
            checkDuplicatesCallback.invoke(true, emptyList())
        }
    }

    private fun getImdbIdFromSyncData(syncData: Map<String, String>?): String? {
        return safe {
            val imdbId = readIdFromString(
                syncData?.get(AccountManager.simklApi.idPrefix)
            )[SimklSyncServices.Imdb]
            if (imdbId == "null") null else imdbId
        }
    }

    private fun getTMDbIdFromSyncData(syncData: Map<String, String>?): String? {
        return safe {
            val tmdbId = readIdFromString(
                syncData?.get(AccountManager.simklApi.idPrefix)
            )[SimklSyncServices.Tmdb]
            if (tmdbId == "null") null else tmdbId
        }
    }

    private fun startChromecast(
        activity: Activity?,
        result: ResultEpisode,
        links: List<ExtractorLink>,
        subs: List<SubtitleData>,
        startIndex: Int,
    ) {
        if (activity == null) return
        val response = currentResponse ?: return
        // Resume-watching can point at an episode from a season other than the one currently
        // displayed, so locate the season list that actually contains this episode. If the
        // episode is not part of any loaded list, cast it as a single-item window.
        val (episodeList, castEpisodeIndex) = com.lagradost.cloudstream3.cast.CastEpisodeResolver
            .buildPlaybackQueue(currentEpisodes, result.id)
            ?: (listOf(result) to 0)

        val started = com.lagradost.cloudstream3.cast.TvCastManager.castMedia(
            activity = activity,
            apiName = response.apiName,
            isMovie = response.isMovie(),
            title = response.name,
            poster = response.posterUrl,
            currentEpisodeIndex = castEpisodeIndex,
            episodes = episodeList,
            links = links,
            subtitles = subs,
            startIndex = startIndex,
            startTimeMs = result.getRealPosition(),
            durationMs = result.duration,
        )
        if (!started &&
            com.lagradost.cloudstream3.cast.TvCastManager.state.value.errorMessage == null
        ) {
            showToast(R.string.cast_start_failed, Toast.LENGTH_SHORT)
        }
    }

    fun cancelLinks() {
        currentLoadLinkJob?.cancel()
        currentLoadLinkJob = null
        currentLinkSession?.skipLoading()
        currentLinkSession = null
        _loadedLinks.postValue(null)
    }

    fun postPopup(text: UiText, options: List<UiText>, callback: suspend (Int?) -> Unit) {
        _selectPopup.postValue(
            SelectPopup.SelectText(
                text,
                options
            ) { value ->
                viewModelScope.launchSafe {
                    _selectPopup.postValue(null)
                    callback.invoke(value)
                }
            }
        )
    }

    @JvmName("postPopupArray")
    private fun postPopup(
        text: UiText,
        options: List<Pair<UiText, Int>>,
        callback: suspend (Int?) -> Unit
    ) {
        _selectPopup.postValue(
            SelectPopup.SelectArray(
                text,
                options,
            ) { value ->
                viewModelScope.launchSafe {
                    _selectPopup.postValue(null)
                    callback.invoke(value)
                }
            }
        )
    }

    private fun loadLinks(
        result: ResultEpisode,
        isVisible: Boolean,
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_ALL,
        clearCache: Boolean = false,
        isCasting: Boolean = false,
        work: suspend (CoroutineScope.(LinkLoadingResult) -> Unit)
    ) {
        cancelSpeculativePrewarm()
        currentLoadLinkJob?.cancel()
        currentLinkSession?.skipLoading()
        val token = loadGeneration.current()
        val session = LinkLoadingSession()
        currentLinkSession = session
        currentLoadLinkJob = viewModelScope.launchSafe {
            ioWorkSafe {
                collectLinkLoading(
                    session = session,
                    load = { accumulator ->
                        loadLinksInto(
                            result,
                            isVisible = isVisible,
                            sourceTypes = sourceTypes,
                            clearCache = clearCache,
                            isCasting = isCasting,
                            accumulator = accumulator
                        )
                    },
                    buildResult = { accumulator ->
                        accumulator.buildResult(currentResponse?.syncData ?: emptyMap())
                    },
                    work = { resultLinks ->
                        if (!isLoadCurrent(token)) return@collectLinkLoading
                        work(resultLinks)
                    }
                )
            }
        }
    }

    private fun acquireSingleLink(
        result: ResultEpisode,
        sourceTypes: Set<ExtractorLinkType>,
        text: UiText,
        isCasting: Boolean = false,
        callback: (Pair<LinkLoadingResult, Int>) -> Unit
    ) {
        // TODO Add skip loading here
        loadLinks(result, isVisible = true, sourceTypes, isCasting = isCasting) { links ->
            val options = links.links.map { link ->
                txt(com.lagradost.cloudstream3.network.GhostScanner.formatExtractorLink(link))
            }
            val emptyMessage = ResultSelectionPolicy.emptySelectionMessage(
                isSubtitle = false,
                optionCount = options.size
            )
            if (emptyMessage != null) {
                showToast(emptyMessage, Toast.LENGTH_SHORT)
                return@loadLinks
            }
            // Could not find a better way to do this
            //val context = CloudStreamApp.context
            postPopup(
                text,
                options
                ) {
                callback.invoke(links to (it ?: return@postPopup))
            }
        }
    }

    private fun acquireSingleSubtitle(
        result: ResultEpisode,
        text: UiText,
        callback: (Pair<LinkLoadingResult, Int>) -> Unit,
    ) {
        loadLinks(result, isVisible = true) { links ->
            val options = links.subs.map { txt(it.name) }
            val emptyMessage = ResultSelectionPolicy.emptySelectionMessage(
                isSubtitle = true,
                optionCount = options.size
            )
            if (emptyMessage != null) {
                showToast(emptyMessage, Toast.LENGTH_SHORT)
                return@loadLinks
            }
            postPopup(
                text,
                options)
            {
                callback.invoke(links to (it ?: return@postPopup))
            }
        }
    }

    fun skipLoading() {
        currentLinkSession?.skipLoading()
    }

    fun queueBatchDownloads(episodes: List<ResultEpisode>) {
        if (episodes.isEmpty()) return
        val response = currentResponse ?: return
        val token = loadGeneration.current()
        batchDownloadJob?.cancel()
        batchDownloadJob = ioSafe {
            val extracted = mapBoundedOrdered(episodes, concurrency = 3) { ep ->
                loadLinks(
                    ep,
                    isVisible = false,
                    sourceTypes = LOADTYPE_INAPP_DOWNLOAD
                )
            }
            if (!isLoadCurrent(token)) return@ioSafe
            var queuedCount = 0
            for ((index, ep) in episodes.withIndex()) {
                if (!isActive) break
                val links = extracted.getOrNull(index) ?: continue
                if (links.links.isNotEmpty()) {
                    DownloadQueueManager.addToQueue(
                        DownloadObjects.DownloadQueueItem(
                            ep,
                            response.isMovie(),
                            response.name,
                            response.type,
                            response.posterUrl,
                            response.apiName,
                            response.getId(),
                            response.url,
                            links.links,
                            links.subs,
                        ).toWrapper()
                    )
                    queuedCount++
                }
            }
            if (queuedCount > 0 && isActive) {
                showToast(R.string.download_started, Toast.LENGTH_SHORT)
            }
        }
    }

    private suspend fun CoroutineScope.loadLinks(
        result: ResultEpisode,
        isVisible: Boolean,
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_ALL,
        clearCache: Boolean = false,
        isCasting: Boolean = false,
    ): LinkLoadingResult {
        val accumulator = LinkAccumulator()
        loadLinksInto(
            result,
            isVisible = isVisible,
            sourceTypes = sourceTypes,
            clearCache = clearCache,
            isCasting = isCasting,
            accumulator = accumulator
        )
        return accumulator.buildResult(currentResponse?.syncData ?: emptyMap())
    }

    /**
     * Reloads one episode's links with a tracked job. The caller awaits the result so a failed or
     * empty extraction is never reported as success, and repeated taps cancel the previous reload.
     */
    private suspend fun reloadEpisodeLinks(episode: ResultEpisode) {
        reloadEpisodeJob?.cancel()
        val token = loadGeneration.current()
        val job = viewModelScope.launch(Dispatchers.IO) {
            val result = loadLinks(
                episode,
                isVisible = false,
                sourceTypes = LOADTYPE_INAPP,
                clearCache = true
            )
            if (!isActive || !isLoadCurrent(token)) return@launch
            // Reloading runs without the loading sheet; make sure no stale progress remains.
            _loadedLinks.postValue(null)
            showToast(LinkReloadPolicy.toastRes(result), Toast.LENGTH_SHORT)
        }
        reloadEpisodeJob = job
        job.join()
    }

    private suspend fun CoroutineScope.loadLinksInto(
        result: ResultEpisode,
        isVisible: Boolean,
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_ALL,
        clearCache: Boolean = false,
        isCasting: Boolean = false,
        accumulator: LinkAccumulator,
    ) {
        val tempGenerator = RepoLinkGenerator(listOf(result))
        fun updatePage() {
            if (isVisible && isActive) {
                _loadedLinks.postValue(
                    LinkProgress(accumulator.linkCount, accumulator.subtitleCount)
                )
            }
        }
        try {
            updatePage()
            tempGenerator.generateLinks(
                clearCache,
                sourceTypes = sourceTypes,
                callback = { (link, _) ->
                    if (link != null) {
                        accumulator.addLink(link)
                        com.lagradost.cloudstream3.network.GhostScanner.probeLinkAsync(link)
                        updatePage()
                    }
                },
                subtitleCallback = { sub ->
                    accumulator.addSubtitle(sub)
                    updatePage()
                },
                isCasting = isCasting,
                offset = 0
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            logError(e)
        } finally {
            if (isVisible) {
                _loadedLinks.postValue(null)
            }
        }
    }

    fun handleAction(click: EpisodeClickEvent) =
        viewModelScope.launchSafe {
            handleEpisodeClickEvent(click)
        }

    fun releaseEpisodeSynopsis() {
        _episodeSynopsis.postValue(null)
    }

    private fun markEpisodes(
        editor: Editor,
        episodeIds: Array<String>,
        watchState: VideoWatchState
    ) {
        val watchStateString = watchState.toJson()
        episodeIds.forEach {
            if (getVideoWatchState(it.toInt()) != watchState) {
                editor.setKeyRaw(
                    getFolderName("$currentAccount/$VIDEO_WATCH_STATE", it),
                    watchStateString
                )
            }
        }
    }

    private suspend fun handleEpisodeClickEvent(click: EpisodeClickEvent) {
        when (click.action) {
            ACTION_SHOW_OPTIONS -> {
                val options = mutableListOf<Pair<UiText, Int>>()

                if (com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(activity)) {
                    options.addAll(
                        listOf(
                            txt(R.string.episode_action_cast_episode) to ACTION_CHROME_CAST_EPISODE,
                            txt(R.string.episode_action_cast_mirror_select) to ACTION_CHROME_CAST_MIRROR,
                        )
                    )
                }

                options.add(txt(R.string.episode_action_play_in_app) to ACTION_PLAY_EPISODE_IN_PLAYER)
                options.addAll(
                    listOf(
                        txt(R.string.episode_action_auto_download) to ACTION_DOWNLOAD_EPISODE,
                        txt(R.string.episode_action_download_mirror) to ACTION_DOWNLOAD_MIRROR,
                        txt(R.string.episode_action_download_subtitle) to ACTION_DOWNLOAD_EPISODE_SUBTITLE_MIRROR,
                        txt(R.string.episode_action_reload_links) to ACTION_RELOAD_EPISODE,
                    )
                )

                options.addAll(
                    VideoClickActionHolder.makeOptionMap(activity, click.data)
                )

                // Do not add mark as watched on movies
                if (!listOf(TvType.Movie, TvType.AnimeMovie).contains(click.data.tvType)) {
                    val isWatched =
                        getVideoWatchState(click.data.id) == VideoWatchState.Watched

                    val watchedText = if (isWatched) R.string.action_remove_from_watched
                    else R.string.action_mark_as_watched

                    val markUpToText =
                        if (isWatched) R.string.action_remove_mark_watched_up_to_this_episode
                        else R.string.action_mark_watched_up_to_this_episode

                    options.add(txt(watchedText) to ACTION_MARK_AS_WATCHED)

                    options.add(txt(markUpToText) to ACTION_MARK_WATCHED_UP_TO_THIS_EPISODE)
                }
                postPopup(
                    txt(
                        activity?.getNameFull(
                            click.data.name,
                            click.data.episode,
                            click.data.season
                        ) ?: ""
                    ), // TODO FIX
                    options
                ) { result ->
                    handleEpisodeClickEvent(
                        click.copy(action = result ?: return@postPopup)
                    )
                }
            }

            ACTION_CLICK_DEFAULT -> {
                activity?.let { ctx ->
                    if (com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(ctx)) {
                        handleEpisodeClickEvent(
                            click.copy(action = ACTION_CHROME_CAST_EPISODE)
                        )
                    } else {
                        val action = getPlayerAction(ctx)
                        handleEpisodeClickEvent(
                            click.copy(action = action)
                        )
                    }
                }
            }

            ACTION_SHOW_DESCRIPTION -> {
                _episodeSynopsis.postValue(click.data.description)
            }

            /* not implemented, not used
            ACTION_DOWNLOAD_EPISODE_SUBTITLE -> {
                loadLinks(click.data, isVisible =  false, isCasting = false) { links ->
                    downloadSubtitle(activity,links.subs,)
                }
            }*/
            ACTION_DOWNLOAD_EPISODE_SUBTITLE_MIRROR -> {
                val response = currentResponse ?: return

                acquireSingleSubtitle(
                    click.data,
                    txt(R.string.episode_action_download_subtitle)
                ) { (links, index) ->
                    downloadSubtitle(
                        activity,
                        links.subs[index],
                        getMeta(
                            click.data,
                            response.name,
                            response.apiName,
                            response.posterUrl,
                            response.isMovie(),
                            response.type
                        )
                    )
                    showToast(
                        R.string.download_started,
                        Toast.LENGTH_SHORT
                    )
                }
            }

            ACTION_SHOW_TOAST -> {
                showToast(R.string.play_episode_toast, Toast.LENGTH_SHORT)
            }

            ACTION_DOWNLOAD_EPISODE -> {
                val response = currentResponse ?: return
                // Let the user choose the exact available server/quality before queuing.
                acquireSingleLink(
                    click.data,
                    LOADTYPE_INAPP_DOWNLOAD,
                    txt(R.string.episode_action_download_mirror)
                ) { (links, index) ->
                    DownloadQueueManager.addToQueue(
                        DownloadObjects.DownloadQueueItem(
                            click.data,
                            response.isMovie(),
                            response.name,
                            response.type,
                            response.posterUrl,
                            response.apiName,
                            response.getId(),
                            response.url,
                            listOf(links.links[index]),
                            links.subs,
                        ).toWrapper()
                    )
                    showToast(R.string.download_started, Toast.LENGTH_SHORT)
                }
            }

            ACTION_DOWNLOAD_MIRROR -> {
                val response = currentResponse ?: return
                acquireSingleLink(
                    click.data,
                    LOADTYPE_INAPP_DOWNLOAD,
                    txt(R.string.episode_action_download_mirror)
                ) { (result, index) ->
                    DownloadQueueManager.addToQueue(
                        DownloadObjects.DownloadQueueItem(
                            click.data,
                            response.isMovie(),
                            response.name,
                            response.type,
                            response.posterUrl,
                            response.apiName,
                            response.getId(),
                            response.url,
                            listOf(result.links[index]),
                            result.subs,
                        ).toWrapper()
                    )
                    showToast(
                        R.string.download_started,
                        Toast.LENGTH_SHORT
                    )
                }
            }

            ACTION_RELOAD_EPISODE -> {
                reloadEpisodeLinks(click.data)
            }

            ACTION_CHROME_CAST_MIRROR -> {
                acquireSingleLink(
                    click.data,
                    LOADTYPE_CHROMECAST,
                    txt(R.string.episode_action_chromecast_mirror),
                    isCasting = true
                ) { (result, index) ->
                    startChromecast(activity, click.data, result.links, result.subs, index)
                }
            }

            ACTION_CHROME_CAST_EPISODE -> {
                startChromecast(activity, click.data)
            }

            ACTION_PLAY_EPISODE_IN_PLAYER -> {
                cancelSpeculativePrewarm()
                val list = HashMap<String, String>(currentResponse?.syncData ?: emptyMap())
                val generator = generator ?: return

                // I know kinda shit to iterate all, but it is 100% sure to work
                val index = generator.videos.indexOfFirst { value -> value.id == click.data.id }

                if (ResultEpisodeActionPolicy.playDestination(currentResponse?.type) ==
                    EpisodePlayDestination.GENERATOR_PLAYER
                ) {
                    activity?.navigate(
                        R.id.global_to_navigation_player,
                        GeneratorPlayer.newInstance(
                            generator, index, list
                        )
                    )
                }
            }

            ACTION_MARK_AS_WATCHED -> {
                val isWatched =
                    getVideoWatchState(click.data.id) == VideoWatchState.Watched
                if (isWatched) {
                    setVideoWatchState(click.data.id, VideoWatchState.None)
                } else {
                    setVideoWatchState(click.data.id, VideoWatchState.Watched)
                }
                // Kinda dirty to reload all episodes :(
                reloadEpisodes()
            }

            ACTION_MARK_WATCHED_UP_TO_THIS_EPISODE -> ioSafe {
                val editor = context?.let { it1 -> editor(it1, false) }

                if (editor != null) {
                    val targetIndexer = MarkWatchedPolicy.findIndexer(currentEpisodes, click.data.id)
                    if (targetIndexer == null) {
                        showToast(
                            activity,
                            txt(R.string.episode_not_found, click.data.episode),
                            Toast.LENGTH_SHORT
                        )
                        return@ioSafe
                    }
                    val clickEpisode = click.data.episode
                    val watchState =
                        if (getVideoWatchState(click.data.id) == VideoWatchState.Watched) VideoWatchState.None else VideoWatchState.Watched
                    val episodeIdsBySeason = MarkWatchedPolicy.episodeIdsUpTo(
                        currentEpisodes,
                        targetIndexer,
                        clickEpisode,
                    ).map { it.toString() }.toTypedArray()

                    markEpisodes(editor, episodeIdsBySeason, watchState)
                    editor.apply()
                    reloadEpisodes()
                }
            }

            else -> {
                val action = VideoClickActionHolder.getActionById(click.action) ?: return

                // Special handling for AlwaysAskAction - show player selection dialog
                if (action is AlwaysAskAction) {
                    activity?.let { ctx ->
                        // Show player selection dialog
                        val players = VideoClickActionHolder.getPlayers(ctx)
                        val options = mutableListOf<Pair<UiText, Int>>()

                        // Add internal player option
                        options.add(txt(R.string.episode_action_play_in_app) to ACTION_PLAY_EPISODE_IN_PLAYER)

                        // Add external player options
                        options.addAll(players.filter { it !is AlwaysAskAction }.map { player ->
                            player.name to (VideoClickActionHolder.uniqueIdToId(player.uniqueId())
                                ?: ACTION_PLAY_EPISODE_IN_PLAYER)
                        })

                        postPopup(
                            txt(R.string.player_pref),
                            options
                        ) { selectedAction ->
                            if (selectedAction != null) {
                                handleEpisodeClickEvent(
                                    click.copy(action = selectedAction)
                                )
                            }
                        }
                    }
                    return
                }

                activity?.setKey("last_click_action", action.uniqueId())
                if (action.oneSource) {
                    acquireSingleLink(
                        click.data,
                        action.sourceTypes,
                        action.name
                    ) { (result, index) ->
                        action.runActionSafe(
                            activity,
                            click.data,
                            result,
                            index
                        )
                    }
                } else {
                    loadLinks(click.data, isVisible = true, action.sourceTypes) { links ->
                        action.runActionSafe(
                            activity,
                            click.data,
                            links,
                            null
                        )
                    }
                }
            }
        }
    }

    private val metaMutex = Mutex()
    private val responseSyncLock = Any()
    private val responseMutateMutex = Mutex()

    private suspend fun applyMeta(
        resp: LoadResponse,
        meta: SyncAPI.SyncResult?,
        syncs: Map<String, String>? = null
    ): Pair<LoadResponse, Boolean> {
        //if (meta == null) return resp to false
        var updateEpisodes = false
        val out = resp.apply {
            Log.i(TAG, "applyMeta")

            if (meta != null) {
                duration = duration ?: meta.duration
                score = score ?: meta.publicScore
                tags = tags ?: meta.genres
                plot = if (plot.isNullOrBlank()) meta.synopsis else plot
                posterUrl = posterUrl ?: meta.posterUrl ?: meta.backgroundPosterUrl
                actors = actors ?: meta.actors

                if (this is EpisodeResponse) {
                    nextAiring = nextAiring ?: meta.nextAiring
                }

                val realRecommendations = ArrayList<SearchResponse>()
                val apiNames = apis.filter {
                    it.name.contains("gogoanime", true) ||
                        it.name.contains("9anime", true)
                }.map {
                    it.name
                }

                meta.recommendations?.forEach { rec ->
                    apiNames.forEach { name ->
                        realRecommendations.add(rec.copy(apiName = name))
                    }
                }

                recommendations = recommendations?.union(realRecommendations)?.toList()
                    ?: realRecommendations
            }

            synchronized(responseSyncLock) {
                for ((k, v) in syncs ?: emptyMap()) {
                    syncData[k] = v
                }
            }

            val (initialMalId, initialAniListId) = synchronized(responseSyncLock) {
                (if (this is AnimeLoadResponse) getMalId() else null) to
                    (if (this is AnimeLoadResponse) getAniListId() else null)
            }

            runAllAsync(
                {
                    if (this !is AnimeLoadResponse) return@runAllAsync
                    val (hasAni, hasKitsu, hasMal) = synchronized(responseSyncLock) {
                        Triple(getAniListId() != null, getKitsuId() != null, getMalId() != null)
                    }
                    // already exist, no need to run getTracker
                    if (hasAni && hasKitsu && hasMal) return@runAllAsync

                    val res = APIHolder.getTracker(
                        listOfNotNull(
                            this.engName,
                            this.name,
                            this.japName
                        ).filter { it.length > 2 }
                            .distinct().map {
                                // this actually would be nice if we improved a bit as 3rd season == season 3 == III ect
                                // right now it just removes the dubbed status
                                it.lowercase().replace(DUB_TAG_REGEX, "")
                                    .trim()
                            },
                        TrackerType.getTypes(this.type),
                        this.year
                    )

                    val kitsuId = AccountManager.kitsuApi.getAnimeIdByTitle(this.name)

                    val ids = arrayOf(
                        AccountManager.malApi.idPrefix to res?.malId?.toString(),
                        AccountManager.aniListApi.idPrefix to res?.aniId,
                        AccountManager.kitsuApi.idPrefix to kitsuId
                    )

                    synchronized(responseSyncLock) {
                        if (ids.any { (id, new) ->
                                val current = syncData[id]
                                new != null && current != null && current != new
                            }
                        ) {
                            // getTracker fucked up as it conflicts with current implementation
                            return@synchronized
                        }

                        // set all the new data, prioritise old correct data
                        ids.forEach { (id, new) ->
                            new?.let {
                                syncData[id] = syncData[id] ?: it
                            }
                        }

                        // set posters, might fuck up due to headers idk
                        posterUrl = posterUrl ?: res?.image
                        backgroundPosterUrl = backgroundPosterUrl ?: res?.cover
                        logoUrl = logoUrl
                    }
                },
                {
                    if (meta == null) return@runAllAsync
                    responseMutateMutex.withLock {
                        addTrailer(meta.trailers)
                    }
                }, {
                    if (this !is AnimeLoadResponse) return@runAllAsync
                    val (malId, aniId) = synchronized(responseSyncLock) {
                        (getMalId() ?: initialMalId) to (getAniListId() ?: initialAniListId)
                    }
                    val map =
                        Kitsu.getEpisodesDetails(
                            malId,
                            aniId,
                            isResponseRequired = false
                        )
                    if (map.isNullOrEmpty()) return@runAllAsync
                    synchronized(responseSyncLock) {
                        updateEpisodes = DubStatus.entries.map { dubStatus ->
                            val current =
                                this.episodes[dubStatus]?.mapIndexed { index, episode ->
                                    episode.apply {
                                        this.episode = this.episode ?: (index + 1)
                                    }
                                }?.sortedBy { it.episode ?: 0 }?.toMutableList()
                            if (current.isNullOrEmpty()) return@map false
                            val episodeNumbers = current.map { ep -> ep.episode!! }
                            var updateCount = 0
                            map.forEach { (episode, node) ->
                                episodeNumbers.binarySearch(episode).let { index ->
                                    current.getOrNull(index)?.let { currentEp ->
                                        current[index] = currentEp.apply {
                                            updateCount++
                                            this.description = this.description ?: node.description?.en
                                            this.name = this.name ?: node.titles?.canonical
                                            this.episode =
                                                this.episode ?: node.num ?: episodeNumbers[index]
                                            this.posterUrl =
                                                this.posterUrl ?: node.thumbnail?.original?.url
                                        }
                                    }
                                }
                            }
                            this.episodes[dubStatus] = current
                            updateCount > 0
                        }.any { it }
                    }
                })
        }
        return out to updateEpisodes
    }

    fun setMeta(meta: SyncAPI.SyncResult, syncs: Map<String, String>?) {
        // I dont want to update everything if the metadata is not relevant
        if (currentMeta == meta && currentSync == syncs) {
            Log.i(TAG, "setMeta same")
            return
        }
        Log.i(TAG, "setMeta")
        val loadToken = loadGeneration.current()
        viewModelScope.launchSafe {
            metaMutex.withLock {
                currentMeta = meta
                currentSync = syncs
                if (!isLoadCurrent(loadToken)) return@withLock
                val (value, updateEpisodes) = ioWork {
                    currentResponse?.let { resp ->
                        return@ioWork applyMeta(resp, meta, syncs)
                    }
                    return@ioWork null to null
                }
                if (!isLoadCurrent(loadToken)) return@withLock

                postSuccessful(
                    value ?: return@withLock,
                    currentId ?: return@withLock,
                    currentRepo ?: return@withLock,
                    updateEpisodes ?: return@withLock,
                    false,
                    loadToken = loadToken
                )
            }
        }
    }

    private suspend fun updateFillers(data: LoadResponse): HashSet<Int> {
        return ioWorkSafe {
            FillerEpisodeCheck.getFillerEpisodes(data)
        } ?: hashSetOf()
    }

    fun changeDubStatus(status: DubStatus) {
        postEpisodeRange(
            currentIndex?.copy(dubStatus = status),
            currentRange,
            currentSorting ?: DataStoreHelper.resultsSortingMode
        )
    }

    fun changeRange(range: EpisodeRange) {
        postEpisodeRange(currentIndex, range, currentSorting ?: DataStoreHelper.resultsSortingMode)
    }

    fun changeSeason(season: Int) {
        postEpisodeRange(
            currentIndex?.copy(season = season),
            currentRange,
            currentSorting ?: DataStoreHelper.resultsSortingMode
        )
    }

    fun setSort(sortType: EpisodeSortType) {
        // we only update here as postEpisodeRange might change the sorting mode if it does not fit
        DataStoreHelper.resultsSortingMode = sortType
        postEpisodeRange(currentIndex, currentRange, sortType)
    }

    private fun getMovie(): ResultEpisode? {
        return currentEpisodes.entries.firstOrNull()?.value?.firstOrNull()?.let { ep ->
            val posDur = getViewPos(ep.id)
            ep.copy(position = posDur?.position ?: 0, duration = posDur?.duration ?: 0)
        }
    }

    private fun getEpisodes(
        indexer: EpisodeIndexer?,
        range: EpisodeRange?,
    ): List<ResultEpisode> {
        return EpisodeReloadPolicy.slice(currentEpisodes, indexer, range).map {
            val posDur = getViewPos(it.id)
            val watchState = getVideoWatchState(it.id) ?: VideoWatchState.None
            it.copy(
                position = posDur?.position ?: 0,
                duration = posDur?.duration ?: 0,
                videoWatchState = watchState
            )
        }
    }

    private fun getSortedEpisodes(
        episodes: List<ResultEpisode>,
        sorting: EpisodeSortType
    ): List<ResultEpisode> {
        return when (sorting) {
            EpisodeSortType.NUMBER_ASC -> episodes.sortedBy { it.episode }
            EpisodeSortType.NUMBER_DESC -> episodes.sortedByDescending { it.episode }
            EpisodeSortType.RATING_HIGH_LOW -> episodes.sortedByDescending {
                it.score?.toDouble() ?: 0.0
            }

            EpisodeSortType.RATING_LOW_HIGH -> episodes.sortedBy { it.score?.toDouble() ?: 0.0 }
            EpisodeSortType.DATE_NEWEST -> episodes.sortedByDescending { it.airDate }
            EpisodeSortType.DATE_OLDEST -> episodes.sortedBy { it.airDate }
        }
    }

    private fun postMovie() {
        val response = currentResponse
        _episodes.postValue(null)

        if (response == null) {
            _movie.postValue(null)
            return
        }

        val text = txt(
            when (response.type) {
                TvType.Torrent -> R.string.play_torrent_button
                TvType.TvSeries -> R.string.play_full_series_button
                else -> {
                    if (response.type.isLiveStream())
                        R.string.play_livestream_button
                    else if (response.isMovie()) // this wont break compatibility as you only need to override isMovieType
                        R.string.play_movie_button
                    else null
                }
            }
        )
        val data = getMovie()
        _episodes.postValue(null)
        if (text == null || data == null) {
            _movie.postValue(null)
        } else {
            _movie.postValue(Resource.Success(text to data))
        }
    }

    fun reloadEpisodes() {
        if (currentResponse?.isMovie() == true) {
            postMovie()
        } else {
            val episodes = getEpisodes(currentIndex, currentRange)
            _episodes.postValue(
                Resource.Success(
                    getSortedEpisodes(
                        episodes,
                        currentSorting ?: EpisodeSortType.NUMBER_ASC
                    )
                )
            )
            _movie.postValue(null)
        }
        postResume()
        speculativePrewarmPrimaryEpisode()
    }

    /** Returns the exact range containing [targetEpisode], or null when it does not exist. */
    fun findJumpRange(targetEpisode: Int): EpisodeRange? {
        val indexer = currentIndex ?: return null
        return EpisodeJumpPolicy.findContainingRange(
            ranges = currentRanges[indexer] ?: return null,
            episodes = currentEpisodes[indexer] ?: return null,
            targetEpisode = targetEpisode,
        )
    }

    fun enqueuePendingPathActions(actions: Collection<Pair<Int, ResultEpisode>>) {
        pendingPathActions.addAll(actions)
    }

    fun drainPendingPathActions(): List<Pair<Int, ResultEpisode>> {
        return pendingPathActions.drain()
    }

    fun hasPendingPathActions(): Boolean = !pendingPathActions.isEmpty()

    fun clearPendingPathActions() {
        pendingPathActions.clear()
    }

    /** True only for the first view creation of this ViewModel. */
    fun consumeRestartRequest(restart: Boolean): Boolean {
        if (!restart || restartHandled) return false
        restartHandled = true
        return true
    }

    /** Re-applies a restored one-shot auto-start after the cached page/episodes are available. */
    fun reapplyPendingStartAction(activity: Activity?) {
        if (!hasLoaded()) return
        if (activity == null) return
        val action = pendingStartAction.consume() ?: return
        handleAutoStart(activity, action, loadGeneration.current())
    }

    private fun postSubscription(loadResponse: LoadResponse) {
        val id = loadResponse.getId()
        val data = getSubscribedData(id)
        if (loadResponse.isEpisodeBased()) {
            updateSubscribedData(id, data, loadResponse as? EpisodeResponse)
            _subscribeStatus.postValue(data != null)
        }
        // lets say that we have subscribed, then we must be able to unsubscribe no matter what
        else if (data != null) {
            _subscribeStatus.postValue(true)
        } else _subscribeStatus.postValue(null)
    }

    private fun postFavorites(loadResponse: LoadResponse) {
        val id = loadResponse.getId()
        val isFavorite = getFavoritesData(id) != null
        _favoriteStatus.postValue(isFavorite)
    }

    private fun shouldEnableSort(type: EpisodeSortType, episodes: List<ResultEpisode>?): Boolean {
        if (episodes.isNullOrEmpty()) return false
        return when (type) {
            EpisodeSortType.NUMBER_ASC, EpisodeSortType.NUMBER_DESC -> true
            EpisodeSortType.RATING_HIGH_LOW, EpisodeSortType.RATING_LOW_HIGH ->
                episodes.any { it.score != null }

            EpisodeSortType.DATE_NEWEST, EpisodeSortType.DATE_OLDEST ->
                episodes.any { it.airDate != null }
        }
    }

    private fun postEpisodeRange(
        indexer: EpisodeIndexer?,
        range: EpisodeRange?,
        sorting: EpisodeSortType?
    ) {
        if (range == null || indexer == null || sorting == null) {
            return
        }

        val ranges = currentRanges[indexer]

        if (ranges?.contains(range) != true) {
            // if the current ranges does not include the range then select the range with the closest matching start episode
            // this usually happens when dub has less episodes then sub -> the range does not exist
            ranges?.minByOrNull { kotlin.math.abs(it.startEpisode - range.startEpisode) }
                ?.let { r ->
                    postEpisodeRange(indexer, r, sorting)
                    return
                }
        }

        val isMovie = currentResponse?.isMovie() == true
        currentIndex = indexer
        currentRange = range

        _rangeSelections.postValue(ranges?.map { r ->
            val text = txt(R.string.episodes_range, r.startEpisode, r.endEpisode)
            text to r
        } ?: emptyList())

        val size = currentEpisodes[indexer]?.size ?: 0
        _episodesCountText.postValue(

            if (isMovie) null else
                txt(
                    R.string.episode_format,
                    size,
                    txt(if (size == 1) R.string.episode else R.string.episodes),
                )

        )

        _selectedSeasonIndex.postValue(
            currentSeasons.indexOf(indexer.season)
        )

        _selectedSeason.postValue(
            if (isMovie || currentSeasons.size <= 1) null else
                (currentResponse as? EpisodeResponse)?.seasonNames.getSeasonTxt(indexer.season)
        )

        _selectedRangeIndex.postValue(
            ranges?.indexOf(range) ?: -1
        )

        _selectedRange.postValue(

            if (isMovie) null else if ((currentRanges[indexer]?.size ?: 0) > 1) {
                txt(R.string.episodes_range, range.startEpisode, range.endEpisode)
            } else {
                null
            }

        )

        _selectedDubStatusIndex.postValue(
            currentDubStatus.indexOf(indexer.dubStatus)
        )

        _selectedDubStatus.postValue(

            if (isMovie || currentDubStatus.size <= 1) null else
                txt(indexer.dubStatus)

        )

        currentId?.let { id ->
            setDub(id, indexer.dubStatus)
            setResultSeason(id, indexer.season)
            setResultEpisode(id, range.startEpisode)
        }

        preferStartEpisode = range.startEpisode
        preferStartSeason = indexer.season
        preferDubStatus = indexer.dubStatus

        generator = if (isMovie) {
            getMovie()?.let { RepoLinkGenerator(listOf(it), page = currentResponse) }
        } else {
            val episodes = currentEpisodes.filter { it.key.dubStatus == indexer.dubStatus }
                .toList()
                .sortedBy { it.first.season }
                .flatMap { it.second }

            RepoLinkGenerator(episodes, page = currentResponse)
        }

        if (isMovie) {
            _sortSelections.postValue(emptyList())
            _selectedSortingIndex.postValue(-1)
            _selectedSorting.postValue(null)

            postMovie()
        } else {
            val ret = getEpisodes(indexer, range)

            if (ret.size <= 1) {
                // we cant sort on an empty list or a list with only 1 episode
                _sortSelections.postValue(emptyList())
                _selectedSortingIndex.postValue(-1)
                _selectedSorting.postValue(null)
                _episodes.postValue(Resource.Success(ret))
            } else {
                val sortOptions = mutableListOf<Pair<UiText, EpisodeSortType>>().apply {
                    // Episode number sorting is always available
                    add(txt(R.string.sort_episodes_number_asc) to EpisodeSortType.NUMBER_ASC)
                    add(txt(R.string.sort_episodes_number_desc) to EpisodeSortType.NUMBER_DESC)

                    // Only add rating options if any episodes have ratings
                    if (shouldEnableSort(EpisodeSortType.RATING_HIGH_LOW, ret)) {
                        add(txt(R.string.sort_episodes_rating_high_low) to EpisodeSortType.RATING_HIGH_LOW)
                        add(txt(R.string.sort_episodes_rating_low_high) to EpisodeSortType.RATING_LOW_HIGH)
                    }

                    // Only add air date options if any episodes have air dates
                    if (shouldEnableSort(EpisodeSortType.DATE_NEWEST, ret)) {
                        add(txt(R.string.sort_episodes_date_newest) to EpisodeSortType.DATE_NEWEST)
                        add(txt(R.string.sort_episodes_date_oldest) to EpisodeSortType.DATE_OLDEST)
                    }
                }

                var sortIndex = sortOptions.indexOfFirst { it.second == sorting }

                // correct the sorting order so if we have a selected that is not possible we just choose the default NUMBER_ASC
                val correctedSorting = if (sortIndex == -1) {
                    sortIndex = 0
                    EpisodeSortType.NUMBER_ASC
                } else {
                    sorting
                }

                currentSorting = correctedSorting
                _sortSelections.postValue(sortOptions)
                _selectedSortingIndex.postValue(sortIndex)
                _selectedSorting.postValue(
                    when (correctedSorting) {
                        EpisodeSortType.NUMBER_ASC -> txt(R.string.sort_button_episode, "↑")
                        EpisodeSortType.NUMBER_DESC -> txt(R.string.sort_button_episode, "↓")
                        EpisodeSortType.RATING_HIGH_LOW -> txt(R.string.sort_button_rating, "↓")
                        EpisodeSortType.RATING_LOW_HIGH -> txt(R.string.sort_button_rating, "↑")
                        EpisodeSortType.DATE_NEWEST -> txt(R.string.sort_button_date, "↓")
                        EpisodeSortType.DATE_OLDEST -> txt(R.string.sort_button_date, "↑")
                    }
                )
                _episodes.postValue(Resource.Success(getSortedEpisodes(ret, correctedSorting)))
            }
        }
    }

    private suspend fun postSuccessful(
        loadResponse: LoadResponse,
        mainId: Int,
        apiRepository: APIRepository,
        updateEpisodes: Boolean,
        updateFillers: Boolean,
        loadToken: Long? = null,
    ) {
        if (!isLoadCurrent(loadToken)) return
        currentId = mainId
        currentResponse = loadResponse
        postPage(loadResponse, apiRepository)
        postSubscription(loadResponse)
        postFavorites(loadResponse)
        _watchStatus.postValue(getResultWatchState(mainId))

        if (updateEpisodes)
            postEpisodes(loadResponse, mainId, updateFillers, loadToken)
    }

    private suspend fun postEpisodes(
        loadResponse: LoadResponse,
        mainId: Int,
        updateFillers: Boolean,
        loadToken: Long? = null,
    ) {
        if (!isLoadCurrent(loadToken)) return
        _episodes.postValue(Resource.Loading())

        if (updateFillers) {
            val loadedFillers = updateFillers(loadResponse)
            if (!isLoadCurrent(loadToken)) return
            fillers = loadedFillers
        }
        if (!isLoadCurrent(loadToken)) return

        val allEpisodes = when (loadResponse) {
            is AnimeLoadResponse -> {
                val existingEpisodes = HashSet<Int>()
                val episodes: MutableMap<EpisodeIndexer, MutableList<ResultEpisode>> =
                    mutableMapOf()
                loadResponse.episodes.map { ep ->
                    val idIndex = ep.key.id
                    for ((index, i) in ep.value.withIndex()) {
                        val episode = i.episode ?: (index + 1)
                        val id =
                            mainId + episode + idIndex * 1_000_000 + (i.season?.times(10_000)
                                ?: 0)

                        val totalIndex =
                            i.season?.let { season ->
                                loadResponse.getTotalEpisodeIndex(
                                    episode,
                                    season
                                )
                            }

                        if (!existingEpisodes.contains(id)) {
                            existingEpisodes.add(id)
                            val seasonData = loadResponse.seasonNames.getSeason(i.season)
                            val eps =
                                buildResultEpisode(
                                    loadResponse.name,
                                    filterName(i.name),
                                    i.posterUrl,
                                    episode,
                                    i.season,
                                    if (seasonData != null) seasonData.displaySeason else i.season,
                                    i.data,
                                    loadResponse.apiName,
                                    id,
                                    index,
                                    i.score,
                                    i.description,
                                    fillers.contains(episode),
                                    loadResponse.type,
                                    mainId,
                                    totalIndex,
                                    airDate = i.date,
                                    runTime = i.runTime,
                                    seasonData = seasonData,
                                )

                            val season = eps.seasonIndex ?: 0
                            val indexer = EpisodeIndexer(ep.key, season)
                            episodes[indexer]?.add(eps) ?: run {
                                episodes[indexer] = mutableListOf(eps)
                            }
                        }
                    }
                }
                episodes
            }

            is TvSeriesLoadResponse -> {
                val episodes: MutableMap<EpisodeIndexer, MutableList<ResultEpisode>> =
                    mutableMapOf()
                val existingEpisodes = HashSet<Int>()
                for ((index, episode) in loadResponse.episodes.sortedBy {
                    (it.season?.times(10_000) ?: 0) + (it.episode ?: 0)
                }.withIndex()) {
                    val episodeIndex = episode.episode ?: (index + 1)
                    val id =
                        mainId + (episode.season?.times(100_000) ?: 0) + episodeIndex + 1
                    if (!existingEpisodes.contains(id)) {
                        existingEpisodes.add(id)
                        val seasonData =
                            loadResponse.seasonNames.getSeason(episode.season)

                        val totalIndex =
                            episode.season?.let { season ->
                                loadResponse.getTotalEpisodeIndex(
                                    episodeIndex,
                                    season
                                )
                            }

                        val ep =
                            buildResultEpisode(
                                loadResponse.name,
                                filterName(episode.name),
                                episode.posterUrl,
                                episodeIndex,
                                episode.season,
                                if (seasonData != null) seasonData.displaySeason else episode.season,
                                episode.data,
                                loadResponse.apiName,
                                id,
                                index,
                                episode.score,
                                episode.description,
                                null,
                                loadResponse.type,
                                mainId,
                                totalIndex,
                                airDate = episode.date,
                                runTime = episode.runTime,
                                seasonData = seasonData,
                            )

                        val season = ep.seasonIndex ?: 0
                        val indexer = EpisodeIndexer(DubStatus.None, season)

                        episodes.getOrPut(indexer) { mutableListOf() }.add(ep)
                    }
                }
                episodes
            }

            is MovieLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.dataUrl,
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null,
                    )
                )
            }

            is LiveStreamLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.dataUrl,
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null
                    )
                )
            }

            is TorrentLoadResponse -> {
                singleMap(
                    buildResultEpisode(
                        loadResponse.name,
                        loadResponse.name,
                        null,
                        0,
                        null,
                        null,
                        loadResponse.torrent ?: loadResponse.magnet ?: "",
                        loadResponse.apiName,
                        (mainId), // HAS SAME ID
                        0,
                        null,
                        null,
                        null,
                        loadResponse.type,
                        mainId,
                        null
                    )
                )
            }

            else -> {
                mapOf()
            }
        }

        val seasonsSelection = mutableSetOf<Int>()
        val dubSelection = mutableSetOf<DubStatus>()
        allEpisodes.keys.forEach { key ->
            seasonsSelection += key.season
            dubSelection += key.dubStatus
        }
        currentDubStatus = dubSelection.toList()
        currentSeasons = seasonsSelection.toList()
        _dubSubSelections.postValue(dubSelection.map { txt(it) to it })
        if (loadResponse is EpisodeResponse) {
            _seasonSelections.postValue(seasonsSelection.map { seasonNumber ->
                loadResponse.seasonNames.getSeasonTxt(seasonNumber) to seasonNumber
            })
        }

        if (!isLoadCurrent(loadToken)) return
        // Anime/provider maps are not guaranteed to be ordered; ranges and subList slicing are.
        // Keep ResultEpisode.index as the provider index while ordering the stored list by episode.
        val sortedEpisodes = EpisodeListOrdering.sortByEpisode(allEpisodes)
        currentEpisodes = sortedEpisodes
        val ranges = getRanges(sortedEpisodes, EPISODE_RANGE_SIZE)
        currentRanges = ranges

        // this takes the indexer most preferable by the user given the current sorting
        val min = ranges.keys.minByOrNull { index ->
            kotlin.math.abs(
                index.season - (preferStartSeason ?: 1)
            ) + if (index.dubStatus == preferDubStatus) 0 else 100000
        }

        // this takes the range most preferable by the user given the current sorting
        val ranger = ranges[min]
        val range = ranger?.firstOrNull {
            it.startEpisode >= (preferStartEpisode ?: 0)
        } ?: ranger?.lastOrNull()

        postEpisodeRange(min, range, DataStoreHelper.resultsSortingMode)
        postResume()
        speculativePrewarmPrimaryEpisode()
    }

    private fun postResume() {
        _resumeWatching.postValue(resume())
    }

    private var prewarmedTargetEpisodeId: Int? = null
    private var prewarmJob: Job? = null
    private val prewarmGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile
    private var prewarmStartedGeneration: Long = -1L

    private fun abortPrewarm() {
        prewarmJob?.cancel()
        prewarmJob = null
        prewarmedTargetEpisodeId = null
        prewarmStartedGeneration = -1L
        prewarmGeneration.incrementAndGet()
    }

    /**
     * Cancels speculative prewarm while it is still only waiting to start. Once provider
     * extraction has started it may be shared through RepoLinkGenerator's in-flight dedup with
     * the player, so it is left to finish instead of aborting a joined playback load.
     */
    fun cancelSpeculativePrewarm() {
        if (prewarmStartedGeneration == prewarmGeneration.get()) return
        abortPrewarm()
    }

    fun speculativePrewarmPrimaryEpisode() {
        val targetEp = resume()?.result
            ?: (if (currentResponse?.isMovie() == true) getMovie() else currentEpisodes.values.flatten().firstOrNull())
            ?: return

        if (prewarmedTargetEpisodeId == targetEp.id) return
        prewarmedTargetEpisodeId = targetEp.id
        if (prewarmStartedGeneration == prewarmGeneration.get()) {
            // Previous speculative extraction already started and may be shared with playback,
            // so let it finish rather than cancelling the shared in-flight extraction.
            prewarmJob = null
        } else {
            prewarmJob?.cancel()
            prewarmJob = null
        }
        val generation = prewarmGeneration.incrementAndGet()

        prewarmJob = viewModelScope.launchSafe {
            ioWorkSafe {
                try {
                    // Give quick browse/play/back navigation a window to cancel before running
                    // provider extraction and stream probes in the background.
                    kotlinx.coroutines.delay(1200)
                    if (!isActive) return@ioWorkSafe
                    prewarmStartedGeneration = generation
                    android.util.Log.d("OTTPreWarm", "Speculatively pre-warming primary stream for epId=${targetEp.id} name=${targetEp.name}")
                    val generator = RepoLinkGenerator(listOf(targetEp))
                    generator.generateLinks(
                        clearCache = false,
                        sourceTypes = LOADTYPE_INAPP,
                        callback = { (link, _) ->
                            if (link != null && link.url.isNotBlank()) {
                                com.lagradost.cloudstream3.network.GhostScanner.probeLinkAsync(link)
                            }
                        },
                        subtitleCallback = {},
                        offset = 0,
                        isCasting = false
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    android.util.Log.d("OTTPreWarm", "Prewarm non-fatal error: ${t.message}")
                }
            }
        }
    }

    private fun resume(): ResumeWatchingStatus? {
        val correctId = currentId ?: return null
        val resume = getLastWatched(correctId)
        val resumeParentId = resume?.parentId
        if (resumeParentId != correctId) return null // is null or smth went wrong with getLastWatched
        val resumeId = resume.episodeId ?: return null// invalid episode id
        val response = currentResponse ?: return null
        // kinda ugly ik
        val episode =
            currentEpisodes.values.flatten().firstOrNull { it.id == resumeId } ?: return null

        val isMovie = response.isMovie()

        val progress = getViewPos(resume.episodeId)?.let { viewPos ->
            ResumeProgress(
                progress = (viewPos.position / 1000).toInt(),
                maxProgress = (viewPos.duration / 1000).toInt(),
                txt(
                    R.string.resume_remaining,
                    secondsToReadable(
                        ((viewPos.duration - viewPos.position) / 1_000).toInt(),
                        "0 mins"
                    )
                )
            )
        }

        return ResumeWatchingStatus(progress = progress, isMovie = isMovie, result = episode)
    }

    private suspend fun LoadResponse.copyTrailersSnapshot(): List<TrailerData> =
        responseMutateMutex.withLock { trailers.toList() }

    private fun loadTrailers(trailersSnapshot: List<TrailerData>, loadToken: Long) {
        trailersJob?.cancel()
        trailersJob = ioSafe {
            val trailers = getTrailers(
                trailersSnapshot,
                3
            ) // we dont want to fetch too many trailers
            if (!isLoadCurrent(loadToken)) return@ioSafe
            _trailers.postValue(trailers)
        }
    }

    private suspend fun getTrailers(
        trailers: List<TrailerData>,
        limit: Int = 0
    ): List<ExtractedTrailerData> =
        coroutineScope {
            val returnlist = ArrayList<ExtractedTrailerData>()
            trailers.windowed(limit, limit, true).takeWhile { list ->
                list.amap { trailerData ->
                    try {
                        val links = arrayListOf<Pair<ExtractorLink, String>>()
                        val subs = arrayListOf<SubtitleFile>()
                        if (!loadExtractor(
                                trailerData.extractorUrl,
                                trailerData.referer,
                                { subs.add(it) },
                                {
                                    links.add(
                                        Pair(
                                            it,
                                            trailerData.extractorUrl
                                        )
                                    )
                                }) && trailerData.raw
                        ) {
                            arrayListOf(
                                Pair(
                                    newExtractorLink(
                                        "",
                                        "Trailer",
                                        trailerData.extractorUrl,
                                        type = INFER_TYPE
                                    ) {
                                        this.referer = trailerData.referer ?: ""
                                        this.quality = Qualities.Unknown.value
                                        this.headers = trailerData.headers
                                    }, trailerData.extractorUrl
                                )
                            ) to arrayListOf()
                        } else {
                            links to subs
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        logError(e)
                        null
                    }
                }.filterNotNull().map { (links, subs) -> ExtractedTrailerData(links, subs) }.let {
                    returnlist.addAll(it)
                }

                returnlist.size < limit
            }
            return@coroutineScope returnlist
        }

    // this instantly updates the metadata on the page
    private fun postPage(loadResponse: LoadResponse, apiRepository: APIRepository) {
        _page.postValue(Resource.Success(loadResponse.toResultData(apiRepository)))
        _recommendations.postValue(loadResponse.recommendations ?: emptyList())
    }

    fun hasLoaded() = currentResponse != null

    private fun orderedResumeEpisodes(): List<ResultEpisode> {
        val preferredDub = currentIndex?.dubStatus ?: preferDubStatus
        return currentEpisodes.entries
            .sortedWith(
                compareBy(
                    { (indexer, _) -> indexer.dubStatus != preferredDub },
                    { (indexer, _) -> indexer.season },
                )
            )
            .flatMap { (_, episodes) ->
                episodes.map { ep ->
                    // Manual mark-watched and progress updates only touch persisted state, so
                    // refresh the episode snapshot before deciding what to resume.
                    val posDur = getViewPos(ep.id)
                    val watchState = getVideoWatchState(ep.id) ?: VideoWatchState.None
                    if (posDur == null && watchState == ep.videoWatchState) {
                        ep
                    } else {
                        ep.copy(
                            position = posDur?.position ?: 0,
                            duration = posDur?.duration ?: 0,
                            videoWatchState = watchState,
                        )
                    }
                }
            }
    }

    private fun handleAutoStart(activity: Activity?, autostart: AutoResume?, loadToken: Long) {
        autoStartJob?.cancel()
        autoStartJob = viewModelScope.launchSafe {
            if (autostart == null || activity == null) return@launchSafe
            if (!isLoadCurrent(loadToken)) return@launchSafe

            when (autostart.startAction) {
                START_ACTION_RESUME_LATEST -> {
                    if (!isLoadCurrent(loadToken)) return@launchSafe
                    val current = currentId
                    val savedResume = current?.let { getLastWatched(it) }
                        ?.takeIf { it.parentId == current }
                    val episode = ResumeLatestPolicy.resolve(
                        orderedEpisodes = orderedResumeEpisodes(),
                        savedEpisodeId = savedResume?.episodeId,
                        targetSeason = autostart.season ?: currentIndex?.season,
                        targetEpisode = autostart.episode ?: currentRange?.startEpisode,
                    ) ?: return@launchSafe
                    if (!isLoadCurrent(loadToken)) return@launchSafe

                    // Keep the visible range in sync when the resume target lives in another
                    // season/range, but never play an episode from a stale range.
                    EpisodeRangeLocator.locate(currentEpisodes, currentRanges, episode.id)
                        ?.let { (indexer, range) ->
                            if (indexer != currentIndex || range != currentRange) {
                                postEpisodeRange(
                                    indexer,
                                    range,
                                    currentSorting ?: DataStoreHelper.resultsSortingMode,
                                )
                            }
                        }
                    if (!isLoadCurrent(loadToken)) return@launchSafe
                    handleEpisodeClickEvent(
                        EpisodeClickEvent(
                            ACTION_CLICK_DEFAULT,
                            episode
                        )
                    )
                }

                START_ACTION_LOAD_EP -> {
                    if (!isLoadCurrent(loadToken)) return@launchSafe
                    val all = currentEpisodes.values.flatten()
                    val episode =
                        autostart.id?.let { id -> all.firstOrNull { it.id == id } }
                            ?: autostart.episode?.let { ep ->
                                currentEpisodes[currentIndex]?.firstOrNull {
                                    it.episode == ep && (autostart.season == null || it.season == autostart.season)
                                } ?: all.firstOrNull {
                                    it.episode == ep && (autostart.season == null || it.season == autostart.season)
                                }
                            }
                            ?: return@launchSafe
                    if (!isLoadCurrent(loadToken)) return@launchSafe
                    handleEpisodeClickEvent(
                        EpisodeClickEvent(
                            ACTION_CLICK_DEFAULT,
                            episode
                        )
                    )
                }
            }
        }
    }

    data class LoadResponseFromSearch(
        override var name: String,
        override var url: String,
        override var apiName: String,
        override var type: TvType,
        override var posterUrl: String?,
        override var year: Int? = null,
        override var plot: String? = null,
        override var score: Score? = null,
        override var tags: List<String>? = null,
        override var duration: Int? = null,
        override var trailers: MutableList<TrailerData> = mutableListOf(),
        override var recommendations: List<SearchResponse>? = null,
        override var isHorizontalImages: Boolean = false,
        override var actors: List<ActorData>? = null,
        override var comingSoon: Boolean = false,
        override var syncData: MutableMap<String, String> = mutableMapOf(),
        override var posterHeaders: Map<String, String>? = null,
        override var backgroundPosterUrl: String? = null,
        override var logoUrl: String? = null,
        override var contentRating: String? = null,
        override var uniqueUrl: String = url,
        val id: Int?,
    ) : LoadResponse

    fun loadSmall(searchResponse: SearchResponse): Job {
        val token = beginLoad()
        val url = searchResponse.url
        _page.postValue(Resource.Loading(url))
        _episodes.postValue(Resource.Loading())
        loadJob = ioSafe {
            if (!isLoadCurrent(token)) return@ioSafe
            val api =
                APIHolder.getApiFromNameNull(searchResponse.apiName) ?: APIHolder.getApiFromUrlNull(
                    searchResponse.url
                ) ?: APIRepository.noneApi
            val repo = APIRepository(api)
            val response = LoadResponseFromSearch(
                name = searchResponse.name,
                url = searchResponse.url,
                apiName = api.name,
                type = searchResponse.type ?: TvType.Others,
                posterUrl = searchResponse.posterUrl,
                id = searchResponse.id
            ).apply {
                if (searchResponse is SyncAPI.LibraryItem) {
                    this.plot = searchResponse.plot
                    this.score = searchResponse.personalRating ?: searchResponse.score
                    this.tags = searchResponse.tags
                }
                if (searchResponse is DataStoreHelper.BookmarkedData) {
                    this.plot = searchResponse.plot
                    this.score = searchResponse.score
                    this.tags = searchResponse.tags
                }
            }
            val mainId = response.getId()
            if (!isLoadCurrent(token)) return@ioSafe

            postSuccessful(
                loadResponse = response,
                mainId = mainId,
                apiRepository = repo,
                updateEpisodes = false,
                updateFillers = false,
                loadToken = token
            )
        }
        return loadJob!!
    }

    fun load(
        activity: Activity?,
        url: String,
        apiName: String,
        showFillers: Boolean,
        dubStatus: DubStatus,
        autostart: AutoResume?,
        loadTrailers: Boolean = true,
    ): Job {
        val token = beginLoad()
        preferDubStatus = dubStatus
        currentShowFillers = showFillers
        pendingStartAction.remember(autostart)
        _page.postValue(Resource.Loading(url))
        _episodes.postValue(Resource.Loading())

        loadJob = ioSafe {
            if (!isLoadCurrent(token)) return@ioSafe
            // set api
            val api = APIHolder.getApiFromNameNull(apiName) ?: APIHolder.getApiFromUrlNull(url)
            if (api == null) {
                if (isLoadCurrent(token)) {
                    _page.postValue(
                        Resource.Failure(
                            false,
                            "This provider does not exist"
                        )
                    )
                }
                return@ioSafe
            }

            // validate url
            val validUrlResource = safeApiCall {
                SyncRedirector.redirect(
                    url,
                    api
                )
            }
            if (!isLoadCurrent(token)) return@ioSafe

            if (validUrlResource !is Resource.Success) {
                if (isLoadCurrent(token)) {
                    if (validUrlResource is Resource.Failure) {
                        _page.postValue(validUrlResource)
                    } else {
                        _page.postValue(
                            Resource.Failure(
                                isNetworkError = true,
                                errorString = "Unable to resolve page URL"
                            )
                        )
                    }
                }

                return@ioSafe
            }

            val validUrl = validUrlResource.value
            val repo = APIRepository(api)
            if (!isLoadCurrent(token)) return@ioSafe
            currentRepo = repo

            val loadOutcome = kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                repo.load(validUrl)
            } ?: Resource.Failure(
                isNetworkError = true,
                errorString = "Timed out loading from $apiName (the site may be blocked or running a security check). Tap Reload or Open in Browser."
            ).also {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(apiName, success = false)
            }
            if (!isLoadCurrent(token)) return@ioSafe

            when (val data = loadOutcome) {
                is Resource.Failure -> {
                    if (isLoadCurrent(token)) {
                        _page.postValue(data)
                    }
                }

                is Resource.Success -> {
                    if (!isLoadCurrent(token) || !isActive) return@ioSafe
                    val loadResponse = ioWork {
                        metaMutex.withLock {
                            applyMeta(data.value, currentMeta, currentSync).first
                        }
                    }
                    if (!isLoadCurrent(token) || !isActive) return@ioSafe
                    val mainId = loadResponse.getId()

                    preferDubStatus = getDub(mainId) ?: preferDubStatus
                    preferStartEpisode = getResultEpisode(mainId)
                    preferStartSeason = getResultSeason(mainId) ?: 1

                    setKey(
                        DOWNLOAD_HEADER_CACHE,
                        mainId.toString(),
                        DownloadObjects.DownloadHeaderCached(
                            apiName = apiName,
                            url = validUrl,
                            type = loadResponse.type,
                            name = loadResponse.name,
                            poster = loadResponse.posterUrl,
                            id = mainId,
                            cacheTime = System.currentTimeMillis(),
                        )
                    )
                    if (loadTrailers) {
                        val trailersCopy = data.value.copyTrailersSnapshot()
                        if (!isLoadCurrent(token)) return@ioSafe
                        loadTrailers(trailersCopy, token)
                    }
                    if (!isLoadCurrent(token)) return@ioSafe
                    postSuccessful(
                        data.value,
                        mainId,
                        updateEpisodes = true,
                        updateFillers = showFillers,
                        apiRepository = repo,
                        loadToken = token
                    )
                    if (!isLoadCurrent(token) || !isActive) return@ioSafe
                    val startAction =
                        if (autostart != null && activity != null) pendingStartAction.consume()
                        else null
                    handleAutoStart(activity, startAction, token)
                }

                is Resource.Loading -> {
                    debugException { "Invalid load result" }
                }
            }
        }
        return loadJob!!
    }
}
