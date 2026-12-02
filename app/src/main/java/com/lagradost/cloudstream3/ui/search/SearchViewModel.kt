package com.lagradost.cloudstream3.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getAllInFolder
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.GenreCatalog
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.ui.settings.Globals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ExpandableSearchList(
    var list: List<SearchResponse>,
    var currentPage: Int,
    var hasNext: Boolean,
    var isHorizontalImages: Boolean = false,
)

/**
 * Pure helper for search result deduplication (exact URL + normalized title/year) and
 * query-relevance scoring so off-query fallback catalogs drop below actual title matches.
 */
object SearchRelevanceHelper {
    private val STOP_WORDS = setOf(
        "the", "a", "an", "of", "in", "on", "to", "and", "or", "for", "at", "by", "is", "it"
    )
    private val YEAR_REGEX = Regex("""(?<!\d)((?:19|20)\d{2})(?!\d)""")
    private val TRAILING_NOISE_REGEX = Regex("""(\s*[\(\[](?:19|20)\d{2}[\)\]]|\s*[\(\[][^)\]]*[\)\]])+""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

    fun extractYear(item: SearchResponse): Int? {
        val explicit = when (item) {
            is MovieSearchResponse -> item.year
            is TvSeriesSearchResponse -> item.year
            is AnimeSearchResponse -> item.year
            else -> null
        }
        return explicit ?: YEAR_REGEX.find(item.name)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun normalizeTitle(raw: String): String {
        val stripped = raw.replace(TRAILING_NOISE_REGEX, " ")
        return stripped
            .lowercase()
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
    }

    fun deduplicateItems(items: List<SearchResponse>): List<SearchResponse> {
        if (items.size <= 1) return items
        val seenUrls = HashSet<String>(items.size)
        val seenTitleYear = HashSet<String>(items.size)
        val out = ArrayList<SearchResponse>(items.size)
        for (item in items) {
            if (!seenUrls.add(item.url)) continue
            val year = extractYear(item)
            if (year != null) {
                val norm = normalizeTitle(item.name)
                if (norm.isNotBlank() && !seenTitleYear.add("$norm|$year")) {
                    continue
                }
            }
            out.add(item)
        }
        return out
    }

    fun providerRelevanceTier(query: String, items: List<SearchResponse>): Int {
        if (query.isBlank() || items.isEmpty()) return 0
        val normQuery = normalizeTitle(query)
        if (normQuery.isBlank()) return 0

        val rawTokens = normQuery.split(' ').filter { it.length >= 2 }
        if (rawTokens.isEmpty()) return 0
        val meaningfulTokens = rawTokens.filterNot { it in STOP_WORDS }
        val matchTokens = meaningfulTokens.ifEmpty { rawTokens }

        var maxTier = 0
        for (item in items.take(10)) {
            val normTitle = normalizeTitle(item.name)
            if (normTitle.isBlank()) continue
            val titleTokens = normTitle.split(' ').toSet()
            val tier = when {
                normTitle == normQuery -> 3
                normTitle.contains(normQuery) || matchTokens.all { it in titleTokens } -> 2
                matchTokens.any { it in titleTokens } -> 1
                else -> 0
            }
            if (tier > maxTier) maxTier = tier
            if (maxTier == 3) return 3
        }
        return maxTier
    }
}

const val SEARCH_HISTORY_KEY = "search_history"

class SearchViewModel : ViewModel() {
    companion object {
        internal fun filterSearchItems(
            items: List<SearchResponse>,
            allowNsfw: Boolean,
        ): List<SearchResponse> =
            if (allowNsfw) items else items.filterNot { it.type == TvType.NSFW }
    }

    private fun isNsfwSearchAllowed(): Boolean {
        val ctx = CloudStreamApp.context ?: return false
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val key = ctx.getString(R.string.prefer_media_type_key)
        val preferred = prefs.getStringSet(key, null) ?: return false
        return preferred.contains(TvType.NSFW.ordinal.toString())
    }

    private val _searchResponse: MutableLiveData<Resource<ExpandableSearchList>> =
        MutableLiveData()
    val searchResponse: LiveData<Resource<ExpandableSearchList>> get() = _searchResponse

    private val _currentSearch: MutableLiveData<Map<String, ExpandableSearchList>> =
        MutableLiveData()
    val currentSearch: LiveData<Map<String, ExpandableSearchList>> get() = _currentSearch

    private val _currentHistory: MutableLiveData<List<SearchHistoryItem>> = MutableLiveData()
    val currentHistory: LiveData<List<SearchHistoryItem>> get() = _currentHistory

    private val _searchSuggestions: MutableLiveData<List<String>> = MutableLiveData()
    val searchSuggestions: LiveData<List<String>> get() = _searchSuggestions

    private val _genreSearchMessage: MutableLiveData<String?> = MutableLiveData()
    val genreSearchMessage: LiveData<String?> get() = _genreSearchMessage

    private var suggestionJob: Job? = null

    private var repos = apis.withLock { apis.map { APIRepository(it) } }

    fun clearSearch() {
        _searchResponse.postValue(Resource.Success(ExpandableSearchList(emptyList(), 0, false)))
        _currentSearch.postValue(emptyMap())
        synchronized(searchMutex) {
            expandableSearches.clear()
        }
    }

    var lastQuery: String? = null

    /** Save which providers can searched again and which search result page they are on.
     * Maps provider name to search list.
     * @see [HomeViewModel.expandable] */
    private val expandableSearches: MutableMap<String, ExpandableSearchList> = java.util.concurrent.ConcurrentHashMap()

    @Volatile
    private var currentSearchIndex = 0
    private var onGoingSearch: Job? = null

    fun reloadRepos() {
        repos = apis.withLock { apis.map { APIRepository(it) } }
    }

    fun searchAndCancel(
        query: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) {
        currentSearchIndex++
        onGoingSearch?.cancel()
        onGoingSearch = search(query, providersActive, ignoreSettings, isQuickSearch)
    }

    fun clearGenreSearchMessage() {
        _genreSearchMessage.postValue(null)
    }

    /**
     * Genre browse/filter mode.
     *
     * Providers do not accept a genre parameter in [com.lagradost.cloudstream3.MainAPI.search],
     * so the catalog is built from each provider's homepage categories whose names map to the
     * selected genre ("Action", "Action Movies", "Sci-Fi & Fantasy", ...). When a provider has
     * no matching category, its loaded results are filtered by genre tags instead.
     */
    fun searchByGenre(
        genreId: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
    ) {
        currentSearchIndex++
        onGoingSearch?.cancel()
        onGoingSearch = genreSearch(genreId, providersActive, ignoreSettings)
    }

    private fun genreSearch(
        genreId: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean,
    ) = viewModelScope.launchSafe {
        val genre = GenreCatalog.byId(genreId) ?: return@launchSafe
        val currentIndex = currentSearchIndex

        _searchResponse.postValue(Resource.Loading())
        _currentSearch.postValue(emptyMap())
        synchronized(searchMutex) {
            expandableSearches.clear()
        }
        lastQuery = ""

        ProviderHealthHelper.onNewSearchStarted()
        GhostScanner.regenerateForNewSearch()

        withContext(Dispatchers.IO) {
            val allowNsfw = ignoreSettings || isNsfwSearchAllowed()
            val activeRepos = repos.filter { repo ->
                repo.hasMainPage && (providersActive.isEmpty() || providersActive.contains(repo.name))
            }

            var lastUiPostMs = 0L
            activeRepos.amap(4) { repo ->
                val t0 = System.currentTimeMillis()
                val page = withTimeoutOrNull(20_000) {
                    repo.getMainPage(1, null, false)
                }
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (currentSearchIndex != currentIndex) return@amap

                if (page is Resource.Success) {
                    val lists = page.value.filterNotNull().flatMap { it.items }
                    val matched = lists.filter {
                        GenreCatalog.matchCategory(it.name)?.id == genre.id
                    }

                    var items = matched.flatMap { it.list }
                    if (items.isEmpty()) {
                        items = lists.flatMap { it.list }.filter {
                            GenreCatalog.matchesTags(it.tags, genre)
                        }
                    }

                    val visible = SearchRelevanceHelper.deduplicateItems(
                        filterSearchItems(items, allowNsfw)
                    )

                    if (visible.isNotEmpty()) {
                        ProviderHealthHelper.recordResult(repo.name, success = true)
                        GhostScanner.recordSearchLatency(repo.name, elapsed, isSuccess = true)
                        synchronized(searchMutex) {
                            expandableSearches[repo.name] =
                                ExpandableSearchList(visible, 1, false)
                        }
                    }
                }

                val now = System.currentTimeMillis()
                if (now - lastUiPostMs > 100L) {
                    lastUiPostMs = now
                    _currentSearch.postValue(synchronized(searchMutex) { HashMap(expandableSearches) })
                }
            }

            if (currentSearchIndex != currentIndex) return@withContext

            val snapshot = synchronized(searchMutex) { HashMap(expandableSearches) }
            _currentSearch.postValue(snapshot)
            _searchResponse.postValue(Resource.Success(bundleSearch(snapshot)))
            if (snapshot.isEmpty()) {
                _genreSearchMessage.postValue(genre.label)
            }
        }
    }

    fun updateHistory() = viewModelScope.launchSafe {
        ioWorkSafe {
            val items = getAllInFolder<SearchHistoryItem>("$currentAccount/$SEARCH_HISTORY_KEY")
                .sortedByDescending { it.searchedAt }
            _currentHistory.postValue(items)
        }
    }

    /**
     * Fetches search suggestions with debouncing.
     * Waits 300ms before making the API call to avoid too many requests.
     *
     * @param query The search query to get suggestions for
     */
    fun fetchSuggestions(query: String) {
        suggestionJob?.cancel()

        if (query.isBlank() || query.length < 2) {
            _searchSuggestions.postValue(emptyList())
            return
        }

        suggestionJob = viewModelScope.launchSafe {
            delay(300) // Debounce
            val suggestions = ioWorkSafe { SearchSuggestionApi.getSuggestions(query) } ?: emptyList()
            _searchSuggestions.postValue(suggestions)
        }
    }

    /**
     * Clears the current search suggestions.
     */
    fun clearSuggestions() {
        suggestionJob?.cancel()
        _searchSuggestions.postValue(emptyList())
    }

    private val expandingProviders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val searchMutex = Any()

    // ExpandableHomepageList because the home adapter is reused in the search fragment
    suspend fun expandAndReturn(name: String): HomeViewModel.ExpandableHomepageList? {
        if (!expandingProviders.add(name)) return null
        try {
            val searchIndex = currentSearchIndex
            val query = lastQuery ?: return null
            val repo = repos.find { it.name == name } ?: return null

            val current = synchronized(searchMutex) { expandableSearches[name] }
            if (current != null) {
                debugAssert({ !current.hasNext }) {
                    "Expand called when not needed"
                }

                val nextPage = current.currentPage + 1
                val next = repo.search(query, nextPage)
                if (currentSearchIndex != searchIndex || lastQuery != query) return null

                val allowNsfw = isNsfwSearchAllowed()
                val snapshot = synchronized(searchMutex) {
                    if (next is Resource.Success) {
                        val nextValue = next.value
                        val filteredItems = filterSearchItems(nextValue.items, allowNsfw)
                        expandableSearches[name]?.apply {
                            this.hasNext = nextValue.hasNext
                            this.currentPage = nextPage

                            debugWarning({ filteredItems.any { outer -> this.list.any { it.url == outer.url } } }) {
                                "Expanded search contained an item that was previously already in the list.\nQuery = $query, $filteredItems = ${this.list}"
                            }

                            // just to be sure we are not adding the same shit for some reason
                            // Avoids weird behavior in the recyclerview by recreating the list
                            this.list = SearchRelevanceHelper.deduplicateItems(this.list + filteredItems)
                        } ?: debugWarning {
                            "Expanded an item not in search load named $name, current list is ${expandableSearches.keys}"
                        }
                    } else {
                        current.hasNext = false
                    }
                    HashMap(expandableSearches)
                }

                _searchResponse.postValue(Resource.Success(bundleSearch(snapshot)))
                _currentSearch.postValue(snapshot)
            }

            val item = synchronized(searchMutex) { expandableSearches[name] } ?: return null
            return HomeViewModel.ExpandableHomepageList(
                HomePageList(name, item.list, isHorizontalImages = item.isHorizontalImages),
                item.currentPage,
                item.hasNext
            )
        } finally {
            expandingProviders.remove(name)
        }
    }

    private fun bundleSearch(lists: Map<String, ExpandableSearchList>): ExpandableSearchList {
        if (lists.size == 1) {
            return lists.values.firstOrNull() ?: ExpandableSearchList(emptyList(), 0, false)
        }

        val list = ArrayList<SearchResponse>()
        // Sort providers by health & latency so that fastest, verified-working providers
        // are interleaved first, while degraded or dead providers are placed at the back
        val sortedLists = lists.toList().sortedWith(compareBy<Pair<String, ExpandableSearchList>> { (name, _) ->
            when (ProviderHealthHelper.getHealth(name)) {
                ProviderHealthHelper.HealthStatus.ONLINE -> 0
                ProviderHealthHelper.HealthStatus.UNKNOWN -> 1
                ProviderHealthHelper.HealthStatus.DEGRADED -> 2
                ProviderHealthHelper.HealthStatus.OFFLINE -> 3
            }
        }.thenBy { (name, _) ->
            GhostScanner.getHealth(name)?.latencyMs ?: Long.MAX_VALUE
        })
        val nestedList = sortedLists.map { it.second.list }

        // I do it this way to move the relevant search results to the top
        var index = 0
        while (true) {
            var added = 0
            for (sublist in nestedList) {
                if (sublist.size > index) {
                    list.add(sublist[index])
                    added++
                }
            }
            if (added == 0) break
            index++
        }

        val isHorizontal = lists.values.any { it.isHorizontalImages }
        return ExpandableSearchList(list, 1, false, isHorizontal)
    }

    private fun search(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) =
        viewModelScope.launchSafe {
            val currentIndex = currentSearchIndex
            if (query.length <= 1) {
                clearSearch()
                return@launchSafe
            }

            if (!isQuickSearch) {
                val key = query.hashCode().toString()
                setKey(
                    "$currentAccount/$SEARCH_HISTORY_KEY",
                    key,
                    SearchHistoryItem(
                        searchedAt = System.currentTimeMillis(),
                        searchText = query,
                        type = emptyList(), // TODO implement tv type
                        key = key,
                    )
                )
            }

            _searchResponse.postValue(Resource.Loading())
            _currentSearch.postValue(emptyMap())
            synchronized(searchMutex) {
                expandableSearches.clear()
            }

            // Regenerate provider health states so prior search misses do not brand providers unhealthy
            ProviderHealthHelper.onNewSearchStarted()
            GhostScanner.regenerateForNewSearch()

            lastQuery = query

            withContext(Dispatchers.IO) { // This interrupts UI otherwise
                val isTvOrEmu = Globals.isLayout(Globals.TV or Globals.EMULATOR)
                val memBudget = DeviceMemoryProfile.inspect(CloudStreamApp.context, isTvOrEmu)
                val concurrency = memBudget.searchConcurrency
                val providerTimeoutMs = memBudget.searchProviderTimeoutMs
                var lastUiPostMs = 0L
                val allowNsfw = ignoreSettings || isNsfwSearchAllowed()
                val activeRepos = GhostScanner.sortRepos(repos).filter { a ->
                    (ignoreSettings || providersActive.contains(a.name)) && (!isQuickSearch || a.hasQuickSearch)
                }
                suspend fun runSearch() {
                    activeRepos.amap(concurrency) { a -> // Memory-tier bounded parallelism + per-provider timeout
                        val t0 = System.currentTimeMillis()
                        val search = withTimeoutOrNull(providerTimeoutMs) {
                            if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                        } ?: Resource.Failure(
                            isNetworkError = true,
                            errorString = "Timed out after ${providerTimeoutMs}ms",
                        )
                        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        if (currentSearchIndex != currentIndex) return@amap
                        if (search is Resource.Success) {
                            val searchValue = search.value
                            val visibleItems = SearchRelevanceHelper.deduplicateItems(
                                filterSearchItems(searchValue.items, allowNsfw)
                            )
                            if (visibleItems.isNotEmpty()) {
                                ProviderHealthHelper.recordResult(a.name, success = true)
                                GhostScanner.recordSearchLatency(a.name, elapsed, isSuccess = true)
                                synchronized(searchMutex) {
                                    expandableSearches[a.name] =
                                        ExpandableSearchList(
                                            visibleItems,
                                            1,
                                            searchValue.hasNext,
                                            searchValue.isHorizontalImages
                                        )
                                }
                            }
                        } else if (search is Resource.Failure && search.isNetworkError) {
                            val isCatalogMiss = search.errorString.contains("no result", ignoreCase = true) ||
                                search.errorString.contains("empty", ignoreCase = true) ||
                                search.errorString.contains("not found", ignoreCase = true)
                            if (!isCatalogMiss) {
                                ProviderHealthHelper.recordResult(a.name, success = false)
                                GhostScanner.recordSearchLatency(a.name, elapsed, isSuccess = false)
                            }
                        }

                        val now = System.currentTimeMillis()
                        if (now - lastUiPostMs > 100L) {
                            lastUiPostMs = now
                            _currentSearch.postValue(synchronized(searchMutex) { HashMap(expandableSearches) })
                        }
                    }
                }
                if (activeRepos.size > 1) {
                    com.lagradost.cloudstream3.network.WebViewSearchGuard.withBulkSearch { runSearch() }
                } else {
                    runSearch()
                }

                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug

                val finalSnapshot = synchronized(searchMutex) { HashMap(expandableSearches) }
                _currentSearch.postValue(finalSnapshot)
                val list = bundleSearch(finalSnapshot)

                _searchResponse.postValue(Resource.Success(list))
            }
        }
}
