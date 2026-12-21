package com.lagradost.cloudstream3.ui.home

import android.os.Build
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getAllInFolder
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getAllInFolderEntries
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_FOCUSED
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.addProgramsToContinueWatching
import com.lagradost.cloudstream3.utils.AppContextUtils.filterHomePageListByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE_BACKUP
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ProfilePluginVisibility
import com.lagradost.cloudstream3.utils.RESULT_RESUME_WATCHING
import com.lagradost.cloudstream3.utils.VIDEO_POS_DUR
import com.lagradost.cloudstream3.utils.DataStoreHelper.deleteAllResumeStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllWatchStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getCurrentAccount
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList

class HomeViewModel : ViewModel() {
    companion object {
        private const val MAX_PREVIEW_ITEMS = 24

        suspend fun getResumeWatching(): List<DataStoreHelper.ResumeWatchingResult>? {
            return withContext(Dispatchers.IO) {
                val account = DataStoreHelper.currentAccount
                val resumeWatching =
                    getAllInFolder<DownloadObjects.ResumeWatching>("$account/$RESULT_RESUME_WATCHING")
                if (resumeWatching.isEmpty()) return@withContext emptyList()

                val headers = getAllInFolder<DownloadObjects.DownloadHeaderCached>(DOWNLOAD_HEADER_CACHE)
                    .associateBy { it.id.toString() }
                val backupHeaders =
                    getAllInFolder<DownloadObjects.DownloadHeaderCached>(DOWNLOAD_HEADER_CACHE_BACKUP)
                        .associateBy { it.id.toString() }
                val viewPositions =
                    getAllInFolderEntries<DataStoreHelper.PosDur>("$account/$VIDEO_POS_DUR")

                val plan = ResumeWatchingPolicy.merge(
                    resumeWatching = resumeWatching,
                    headers = headers,
                    backupHeaders = backupHeaders,
                    viewPositions = viewPositions,
                )
                plan.headersToRestore.forEach { restore ->
                    // We store resume watching data in download header cache because downloads
                    // automatically prune outdated download headers. Restore missing entries.
                    setKey(
                        DOWNLOAD_HEADER_CACHE,
                        restore.parentId.toString(),
                        restore.header,
                    )
                }
                plan.results
            }
        }
    }

    fun deleteResumeWatching() {
        deleteAllResumeStateIds()
        loadResumeWatching()
    }

    fun deleteBookmarks(list: List<SearchResponse>) {
        list.forEach { DataStoreHelper.deleteBookmarkedData(it.id) }
        loadStoredData()
    }

    var repo: APIRepository? = null

    private val _apiName = MutableLiveData<String>()
    val apiName: LiveData<String> = _apiName

    private val _currentAccount = MutableLiveData<DataStoreHelper.Account?>()
    val currentAccount: MutableLiveData<DataStoreHelper.Account?> = _currentAccount

    private val _randomItems = MutableLiveData<List<SearchResponse>?>(null)
    val randomItems: LiveData<List<SearchResponse>?> = _randomItems

    @Volatile
    private var currentShuffledList: List<SearchResponse> = listOf()
    private val previewLoadGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    private fun beginPreviewGeneration(): Long = previewLoadGeneration.incrementAndGet()

    private fun isCurrentPreviewGeneration(generation: Long): Boolean =
        previewLoadGeneration.get() == generation

    private fun autoloadRepo(): APIRepository {
        return APIRepository(apis.withLock { apis.firstOrNull { it.hasMainPage } } ?: noneApi)
    }

    private val _availableWatchStatusTypes =
        MutableLiveData<Pair<Set<WatchType>, Set<WatchType>>>()
    val availableWatchStatusTypes: LiveData<Pair<Set<WatchType>, Set<WatchType>>> =
        _availableWatchStatusTypes
    private val _bookmarks = MutableLiveData<Pair<Boolean, List<SearchResponse>>>()
    val bookmarks: LiveData<Pair<Boolean, List<SearchResponse>>> = _bookmarks

    private val _resumeWatching = MutableLiveData<List<SearchResponse>>()
    private val _preview = MutableLiveData<Resource<Pair<Boolean, List<LoadResponse>>>>()
    private val previewMutex = kotlinx.coroutines.sync.Mutex()
    private val previewResponses = CopyOnWriteArrayList<LoadResponse>()
    private val previewResponsesAdded =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    val resumeWatching: LiveData<List<SearchResponse>> = _resumeWatching
    val preview: LiveData<Resource<Pair<Boolean, List<LoadResponse>>>> = _preview

    private fun loadResumeWatching() = viewModelScope.launchSafe {
        val resumeWatchingResult = getResumeWatching()
        if (isLayout(TV) && resumeWatchingResult != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ioSafe {
                // this WILL crash on non tvs, so keep this inside a try catch
                activity?.addProgramsToContinueWatching(resumeWatchingResult)
            }
        }
        resumeWatchingResult?.let {
            val nonHidden = if (DataStoreHelper.hasAnyHiddenMedia()) {
                it.filterNot { item -> DataStoreHelper.isMediaHidden(item.id ?: (item.apiName + item.url).hashCode()) }
            } else it
            _resumeWatching.postValue(nonHidden)
        }
    }

    fun loadStoredData(preferredWatchStatus: Set<WatchType>?) = viewModelScope.launchSafe {
        val watchStatusIds = withContext(Dispatchers.IO) {
            getAllWatchStateIds()?.map { id ->
                Pair(id, getResultWatchState(id))
            }
        }?.distinctBy { it.first } ?: return@launchSafe

        val length = WatchType.entries.size
        val currentWatchTypes = mutableSetOf<WatchType>()

        for (watch in watchStatusIds) {
            currentWatchTypes.add(watch.second)
            if (currentWatchTypes.size >= length) {
                break
            }
        }

        currentWatchTypes.remove(WatchType.NONE)

        if (currentWatchTypes.size <= 0) {
            DataStoreHelper.homeBookmarkedList = intArrayOf()
            _availableWatchStatusTypes.postValue(setOf<WatchType>() to setOf())
            _bookmarks.postValue(Pair(false, ArrayList()))
            return@launchSafe
        }

        val selection = BookmarkPreferencePolicy.resolve(preferredWatchStatus, currentWatchTypes)
        DataStoreHelper.homeBookmarkedList = selection.preferred.map { it.internalId }.toIntArray()
        _availableWatchStatusTypes.postValue(
            selection.preferred to selection.visible,
        )

        if (!selection.showBookmarks) {
            _bookmarks.postValue(Pair(false, ArrayList()))
            return@launchSafe
        }

        val list = withContext(Dispatchers.IO) {
            watchStatusIds.filter { selection.preferred.contains(it.second) }
                .mapNotNull { getBookmarkedData(it.first) }
                .sortedBy { -it.latestUpdatedTime }
        }
        _bookmarks.postValue(Pair(true, list))
    }

    private val loadMutex = kotlinx.coroutines.sync.Mutex()
    private var onGoingLoad: Job? = null
    @Volatile
    private var isCurrentlyLoadingName: String? = null
    private fun loadAndCancel(api: MainAPI, forceReload: Boolean = false) {
        onGoingLoad?.cancel()
        isCurrentlyLoadingName = api.name
        onGoingLoad = load(api, forceReload)
    }

    data class ExpandableHomepageList(
        var list: HomePageList,
        var currentPage: Int,
        var hasNext: Boolean,
        var originSectionIndex: Int? = null,
    )

    private val expandable: MutableMap<String, ExpandableHomepageList> = java.util.concurrent.ConcurrentHashMap()
    private val _page =
        MutableLiveData<Resource<Map<String, ExpandableHomepageList>>>()
    val page: LiveData<Resource<Map<String, ExpandableHomepageList>>> = _page

    val lock: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    suspend fun expandAndReturn(name: String): ExpandableHomepageList? {
        if (!lock.add(name)) return null
        try {
            repo?.apply {
                waitForHomeDelay()

                expandable[name]?.let { current ->
                    debugAssert({ !current.hasNext }) {
                        "Expand called when not needed"
                    }

                    val nextPage = current.currentPage + 1
                    val sectionIndex = HomepageExpansionPolicy.resolveSectionIndex(
                        originSectionIndex = current.originSectionIndex,
                        mainPageNames = mainPage.map { it.name },
                        name = name,
                    )
                    // Never fall back to getMainPage(page, null): that fetches every section.
                    val next = sectionIndex?.let { getMainPage(nextPage, it) }
                    if (next is Resource.Success) {
                        next.value.filterNotNull().forEach { main ->
                            main.items.forEach { newList ->
                                val key = newList.name
                                expandable[key]?.let { existing ->
                                    debugWarning({ newList.list.any { outer -> existing.list.list.any { it.url == outer.url } } }) {
                                        "Expanded contained an item that was previously already in the list\n${existing.list.name} = ${existing.list.list}\n${newList.name} = ${newList.list}"
                                    }

                                    // Replace the entry with an immutable snapshot so the previous
                                    // LiveData map is not mutated in place while DiffUtil reads it.
                                    val merged = (existing.list.list + newList.list).distinctBy { it.url }
                                    expandable[key] = existing.copy(
                                        list = existing.list.copy(list = merged),
                                        hasNext = main.hasNext,
                                        currentPage = nextPage,
                                        originSectionIndex = existing.originSectionIndex ?: sectionIndex,
                                    )
                                } ?: run {
                                    val filteredList =
                                        context?.filterHomePageListByFilmQuality(newList) ?: newList
                                    expandable[key] = ExpandableHomepageList(
                                        filteredList.copy(list = filteredList.list.toList()),
                                        nextPage,
                                        main.hasNext,
                                        sectionIndex,
                                    )
                                }
                            }
                        }
                    } else {
                        expandable[name]?.let { existing ->
                            expandable[name] = existing.copy(hasNext = false)
                        }
                    }
                }
                _page.postValue(Resource.Success(expandable.toMap()))
            }

            return expandable[name]
        } finally {
            lock.remove(name)
        }
    }

    // this is soo over engineered, but idk how I can make it clean without making the main api harder to use :pensive:
    fun expand(name: String) = viewModelScope.launchSafe {
        expandAndReturn(name)
    }

    // returns the amount of items added and modifies current
    private suspend fun updatePreviewResponses(
        current: MutableList<LoadResponse>,
        alreadyAdded: MutableSet<String>,
        shuffledList: List<SearchResponse>,
        size: Int,
        generation: Long? = null,
    ): Int {
        val addItems = previewMutex.withLock {
            PreviewResponsePolicy.reserve(shuffledList, alreadyAdded, size)
        }
        if (addItems.isEmpty()) return 0
        if (generation != null && !isCurrentPreviewGeneration(generation)) {
            previewMutex.withLock {
                PreviewResponsePolicy.rollback(alreadyAdded, addItems)
            }
            return 0
        }

        val results: List<Pair<SearchResponse, Resource<LoadResponse>?>> = try {
            addItems.amap { searchResponse ->
                searchResponse to repo?.load(searchResponse.url)
            }
        } catch (t: Throwable) {
            previewMutex.withLock {
                PreviewResponsePolicy.rollback(alreadyAdded, addItems)
            }
            throw t
        }

        val added = ArrayList<LoadResponse>()
        val failedUrls = ArrayList<String>()
        for ((searchResponse, resource) in results) {
            if (resource is Resource.Success) {
                added.add(resource.value)
            } else {
                failedUrls.add(searchResponse.url)
            }
        }

        var appliedCount = 0
        previewMutex.withLock {
            if (generation != null && !isCurrentPreviewGeneration(generation)) {
                PreviewResponsePolicy.rollback(alreadyAdded, addItems)
            } else {
                current.addAll(added)
                PreviewResponsePolicy.rollbackUrls(alreadyAdded, failedUrls)
                appliedCount = added.size
            }
        }
        return appliedCount
    }

    private var addJob: Job? = null
    fun loadMoreHomeScrollResponses() {
        addJob?.cancel()
        val generation = beginPreviewGeneration()
        addJob = viewModelScope.launchSafe {
            ioWorkSafe {
                if (!isCurrentPreviewGeneration(generation)) return@ioWorkSafe
                if (previewMutex.withLock { previewResponses.size } < MAX_PREVIEW_ITEMS) {
                    updatePreviewResponses(
                        previewResponses,
                        previewResponsesAdded,
                        currentShuffledList,
                        1,
                        generation,
                    )
                }
                if (!isCurrentPreviewGeneration(generation)) return@ioWorkSafe
                val snapshot = previewMutex.withLock { previewResponses.toList() }
                val hasMore = previewMutex.withLock {
                    PreviewResponsePolicy.hasMore(
                        snapshotSize = snapshot.size,
                        maxItems = MAX_PREVIEW_ITEMS,
                        addedUrls = previewResponsesAdded,
                        candidates = currentShuffledList,
                    )
                }
                if (!isCurrentPreviewGeneration(generation)) return@ioWorkSafe
                _preview.postValue(Resource.Success(hasMore to snapshot))
            }
        }
    }

    private fun load(api: MainAPI, forceReload: Boolean = false): Job = ioSafe {
        var previewGeneration = beginPreviewGeneration()
        try {
            repo = //if (api != null) {
                APIRepository(api)
            //} else {
            //    autoloadRepo()
            //}

            _apiName.postValue(repo?.name)
            _randomItems.postValue(listOf())
            addJob?.cancelAndJoin()
            previewMutex.withLock {
                previewResponses.clear()
                previewResponsesAdded.clear()
            }
            currentShuffledList = emptyList()

            if (repo?.hasMainPage != true) {
                _page.postValue(Resource.Success(emptyMap()))
                if (isCurrentPreviewGeneration(previewGeneration)) {
                    _preview.postValue(Resource.Failure(false, "No homepage"))
                }
                return@ioSafe
            }

        if (isCurrentPreviewGeneration(previewGeneration)) {
            _preview.postValue(Resource.Loading())
        }


        if (forceReload || !APIRepository.hasHomePageCache(api.name, api.maxHomepageCacheTime)) {
            _page.postValue(Resource.Loading())
            if (isCurrentPreviewGeneration(previewGeneration)) {
                _preview.postValue(Resource.Loading())
            }
        }

        val data = try {
            kotlinx.coroutines.withTimeoutOrNull(15_000) {
                repo?.getMainPage(1, null, forceReload)
            } ?: Resource.Failure(false, "Connection timed out")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logError(e)
            Resource.Failure(false, e.localizedMessage ?: "Failed to load homepage")
        }

        currentCoroutineContext().ensureActive()

        when (data) {
            is Resource.Success -> {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(api.name, true)
                try {
                    expandable.clear()
                    data.value.forEachIndexed { sectionIndex, home ->
                        home?.items?.forEach { list ->
                            val filteredList =
                                context?.filterHomePageListByFilmQuality(list) ?: list
                            expandable[list.name] =
                                ExpandableHomepageList(
                                    filteredList.copy(
                                        list = filteredList.list.toList()
                                    ),
                                    1,
                                    home.hasNext,
                                    sectionIndex,
                                )
                        }
                    }

                    _page.postValue(Resource.Success(expandable.toMap()))

                    val items = data.value.mapNotNull { it?.items }.flatten()

                    previewGeneration = beginPreviewGeneration()
                    previewMutex.withLock {
                        previewResponses.clear()
                        previewResponsesAdded.clear()
                    }

                    //val home = data.value
                    if (items.isNotEmpty()) {
                        val currentList =
                            items.shuffled().filter { it.list.isNotEmpty() }
                                .flatMap { it.list }
                                .distinctBy { it.url }.toList()

                        if (currentList.isNotEmpty()) {
                            val randomItems =
                                context?.filterSearchResultByFilmQuality(currentList.shuffled())
                                    ?: currentList.shuffled()

                            _randomItems.postValue(randomItems)
                            currentShuffledList = randomItems

                            addJob?.cancelAndJoin()
                            val generation = beginPreviewGeneration()
                            previewGeneration = generation
                            addJob = ioSafe {
                                updatePreviewResponses(
                                    previewResponses,
                                    previewResponsesAdded,
                                    randomItems,
                                    3,
                                    generation,
                                )
                                if (!isCurrentPreviewGeneration(generation)) return@ioSafe
                                val snapshot = previewMutex.withLock { previewResponses.toList() }
                                if (snapshot.isEmpty()) {
                                    _preview.postValue(
                                        Resource.Failure(
                                            false,
                                            "No homepage responses"
                                        )
                                    )
                                } else {
                                    val hasMore = previewMutex.withLock {
                                        PreviewResponsePolicy.hasMore(
                                            snapshotSize = snapshot.size,
                                            maxItems = MAX_PREVIEW_ITEMS,
                                            addedUrls = previewResponsesAdded,
                                            candidates = currentShuffledList,
                                        )
                                    }
                                    if (!isCurrentPreviewGeneration(generation)) return@ioSafe
                                    _preview.postValue(Resource.Success(hasMore to snapshot))
                                }
                            }
                        } else if (isCurrentPreviewGeneration(previewGeneration)) {
                            _preview.postValue(Resource.Failure(false, "No homepage responses"))
                        }
                    } else if (isCurrentPreviewGeneration(previewGeneration)) {
                        _preview.postValue(Resource.Failure(false, "No homepage responses"))
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _randomItems.postValue(emptyList())
                    logError(e)
                }
            }

            is Resource.Failure -> {
                if (data.isNetworkError) {
                    com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(api.name, false)
                }
                @Suppress("UNNECESSARY_NOT_NULL_ASSERTION")
                _page.postValue(data!!)
                if (isCurrentPreviewGeneration(previewGeneration)) {
                    @Suppress("UNNECESSARY_NOT_NULL_ASSERTION")
                    _preview.postValue(data!!)
                }
            }

            else -> Unit
            }
        } finally {
            if (isCurrentlyLoadingName == api.name) {
                isCurrentlyLoadingName = null
            }
        }
    }

    fun click(callback: SearchClickCallback) {
        if (callback.action != SEARCH_ACTION_FOCUSED) {
            SearchHelper.handleSearchClickCallback(callback)
        }
    }

    private val _popup = MutableLiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?>(null)
    val popup: LiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?> = _popup

    fun popup(list: ExpandableHomepageList?, deleteCallback: (() -> Unit)? = null) {
        if (list == null)
            _popup.postValue(null)
        else
            _popup.postValue(list to deleteCallback)
    }

    private fun bookmarksUpdated(unused: Boolean) {
        reloadStored()
    }

    private fun afterPluginsLoaded(forceReload: Boolean) {
        loadAndCancel(DataStoreHelper.currentHomePage, forceReload)
    }

    private fun afterMainPluginsLoaded(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, false)
    }

    private fun reloadHome(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, true)
    }

    private fun reloadAccount(unused: Boolean = false) {
        _currentAccount.postValue(
            getCurrentAccount()
        )
    }

    private val bookmarksUpdatedCallback: (Boolean) -> Unit = { bookmarksUpdated(it) }
    private val afterPluginsLoadedCallback: (Boolean) -> Unit = { afterPluginsLoaded(it) }
    private val afterMainPluginsLoadedCallback: (Boolean) -> Unit = { afterMainPluginsLoaded(it) }
    private val reloadHomeCallback: (Boolean) -> Unit = { reloadHome(it) }
    private val reloadAccountCallback: (Boolean) -> Unit = { reloadAccount(it) }

    init {
        MainActivity.bookmarksUpdatedEvent += bookmarksUpdatedCallback
        MainActivity.afterPluginsLoadedEvent += afterPluginsLoadedCallback
        MainActivity.mainPluginsLoadedEvent += afterMainPluginsLoadedCallback
        MainActivity.reloadHomeEvent += reloadHomeCallback
        MainActivity.reloadAccountEvent += reloadAccountCallback
    }

    override fun onCleared() {
        previewLoadGeneration.incrementAndGet()
        onGoingLoad?.cancel()
        onGoingLoad = null
        addJob?.cancel()
        addJob = null
        MainActivity.bookmarksUpdatedEvent -= bookmarksUpdatedCallback
        MainActivity.afterPluginsLoadedEvent -= afterPluginsLoadedCallback
        MainActivity.mainPluginsLoadedEvent -= afterMainPluginsLoadedCallback
        MainActivity.reloadHomeEvent -= reloadHomeCallback
        MainActivity.reloadAccountEvent -= reloadAccountCallback
    }

    fun queryTextSubmit(query: String) {
        QuickSearchFragment.pushSearch(
            query,
            repo?.name?.let { arrayOf(it) })
    }

    fun queryTextChange(newText: String) {
        // do nothing
    }

    fun loadStoredData() {
        val stored = DataStoreHelper.homeBookmarkedList
        if (stored.isEmpty()) {
            loadStoredData(null)
        } else {
            val list = EnumSet.noneOf(WatchType::class.java)
            stored.map { WatchType.fromInternalId(it) }.let {
                list.addAll(it)
            }
            loadStoredData(list)
        }
    }

    fun reloadStored() {
        loadResumeWatching()
        loadStoredData()
    }

    fun click(load: LoadClickCallback) {
        loadResult(load.response.url, load.response.apiName, load.response.name, load.action)
    }

    // only save the key if it is from UI, as we don't want internal functions changing the setting
    fun loadAndCancel(
        preferredApiName: String?,
        forceReload: Boolean = false,
        fromUI: Boolean = false
    ) =
        ioSafe {
            //println("trying to load $preferredApiName")
            // Since plugins are loaded in stages this function can get called multiple times.
            // The issue with this is that the homepage may be fetched multiple times while the first request is loading
            // api?.let { expandable[it.name]?.list?.list?.isNotEmpty() } == true
            val currentPage = page.value

            // if we don't need to reload and we have a valid homepage or currently loading the same thing then return
            loadMutex.withLock {
                val currentLoading = isCurrentlyLoadingName
                if (!forceReload && ((_apiName.value == preferredApiName && currentPage is Resource.Success && currentPage.value.isNotEmpty()) || (currentLoading != null && currentLoading == preferredApiName))) {
                    return@ioSafe
                }

                if (forceReload && preferredApiName != null) {
                    APIRepository.clearCache(preferredApiName)
                }

                val preferredApi = getApiFromNameNull(preferredApiName)
                // An extension hidden in this profile must not load just because it is the
                // selected homepage; fall through to the normal auto-pick instead.
                val api = preferredApi?.takeUnless {
                    ProfilePluginVisibility.isProviderHidden(
                        DataStoreHelper.profileHiddenPlugins,
                        it.sourcePlugin
                    )
                }
                if (preferredApiName == noneApi.name) {
                    // just set to random
                    if (fromUI) DataStoreHelper.currentHomePage = noneApi.name
                    loadAndCancel(noneApi, forceReload)
                } else if (preferredApiName == randomApi.name) {
                    // randomize the api, if none exist like if not loaded or not installed
                    // then use nothing
                    val validAPIs = context?.filterProviderByPreferredMedia()
                    if (validAPIs.isNullOrEmpty()) {
                        loadAndCancel(noneApi, forceReload)
                    } else {
                        val apiRandom = validAPIs.random()
                        loadAndCancel(apiRandom, forceReload)
                        if (fromUI) DataStoreHelper.currentHomePage = apiRandom.name
                    }
                } else if (api == null) {
                    // Also auto-pick when a hidden profile extension was the selected homepage.
                    val autoApi = if ((preferredApiName == null || preferredApi != null) && !PluginManager.isSafeMode()) {
                        val validAPIs = context?.filterProviderByPreferredMedia()?.filter { it.hasMainPage }
                        validAPIs?.firstOrNull {
                            it.name.equals("4K HDHUB", ignoreCase = true) ||
                                it.name.equals("UHDmovies", ignoreCase = true) ||
                                it.name.equals("SuperStream", ignoreCase = true)
                        } ?: validAPIs?.firstOrNull()
                    } else {
                        null
                    }
                    if (autoApi != null) {
                        loadAndCancel(autoApi, forceReload)
                    } else if (PluginManager.loadedOnlinePlugins || PluginManager.isSafeMode()) {
                        loadAndCancel(noneApi, forceReload)
                    } else {
                        _page.postValue(Resource.Loading())
                        if (preferredApiName != null)
                            _apiName.postValue(preferredApiName)
                    }
                } else {
                    // if the api is found, then set it to it and save key
                    if (fromUI) DataStoreHelper.currentHomePage = api.name
                    loadAndCancel(api, forceReload)
                }
            }
            reloadAccount()
        }
}