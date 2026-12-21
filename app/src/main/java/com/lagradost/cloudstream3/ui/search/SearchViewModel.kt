package com.lagradost.cloudstream3.ui.search

import android.os.Looper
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
import com.lagradost.cloudstream3.network.WebViewSearchGuard
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.GenreCatalog
import com.lagradost.cloudstream3.utils.Coroutines.ioWorkSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.ui.settings.Globals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
        const val MAX_SELECTED_GENRES = 2
        private const val GENRE_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_GENRE_CACHE_ENTRIES = 4

        internal fun filterSearchItems(
            items: List<SearchResponse>,
            allowNsfw: Boolean,
        ): List<SearchResponse> =
            if (allowNsfw) items else items.filterNot { it.type == TvType.NSFW }

        internal fun filterGenreItems(
            items: List<SearchResponse>,
            allowNsfw: Boolean,
            selectedTypes: Set<TvType> = emptySet(),
        ): List<SearchResponse> {
            val nsfwFiltered = filterSearchItems(items, allowNsfw)
            if (selectedTypes.isEmpty()) return nsfwFiltered
            return nsfwFiltered.filter { item ->
                val type = item.type
                type == null ||
                    type in selectedTypes ||
                    (type == TvType.AnimeMovie && TvType.Movie in selectedTypes)
            }
        }

        internal fun intersectGenreItems(listsByGenre: List<List<SearchResponse>>): List<SearchResponse> {
            if (listsByGenre.isEmpty()) return emptyList()
            if (listsByGenre.size == 1) return listsByGenre[0]
            val primary = listsByGenre[0]
            if (primary.isEmpty()) return emptyList()

            val otherUrlSets = listsByGenre.drop(1).map { list ->
                list.mapTo(HashSet()) { it.url }
            }
            val otherNormSets = listsByGenre.drop(1).map { list ->
                list.mapNotNullTo(HashSet()) { item ->
                    SearchRelevanceHelper.normalizeTitle(item.name).takeIf { it.isNotBlank() }
                }
            }

            return primary.filter { item ->
                val norm = SearchRelevanceHelper.normalizeTitle(item.name)
                otherUrlSets.indices.all { idx ->
                    item.url in otherUrlSets[idx] || (norm.isNotBlank() && norm in otherNormSets[idx])
                }
            }
        }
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

    private val _selectedGenreIds: MutableLiveData<List<String>> = MutableLiveData(emptyList())
    val selectedGenreIds: LiveData<List<String>> get() = _selectedGenreIds

    private val _genreEmptyLabel: MutableLiveData<String?> = MutableLiveData(null)
    val genreEmptyLabel: LiveData<String?> get() = _genreEmptyLabel

    private data class GenreProviderPagination(
        val genreIds: List<String>,
        val matchedSectionIndices: List<Int>,
        val selectedTypes: Set<TvType>,
        val isTmdbDiscover: Boolean = false,
    )

    private data class GenreCacheKey(
        val genreIds: List<String>,
        val providers: Set<String>,
        val selectedTypes: Set<TvType>,
        val allowNsfw: Boolean,
    )

    private data class GenreCacheEntry(
        val timestampMs: Long,
        val results: Map<String, ExpandableSearchList>,
        val pagination: Map<String, GenreProviderPagination>,
    )

    private val providersWithoutGenreRows: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val genrePaginationState = java.util.concurrent.ConcurrentHashMap<String, GenreProviderPagination>()
    private val genreCacheMutex = Any()
    private val genreResultCache =
        object : LinkedHashMap<GenreCacheKey, GenreCacheEntry>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<GenreCacheKey, GenreCacheEntry>?
            ): Boolean = size > MAX_GENRE_CACHE_ENTRIES
        }

    private var suggestionJob: Job? = null
    @Volatile
    private var suggestionGeneration = 0L

    private var repos = apis.withLock { apis.map { APIRepository(it) } }

    fun clearSearch() {
        currentSearchIndex = SearchRequestGuard.nextGeneration(currentSearchIndex)
        onGoingSearch?.cancel()
        onGoingSearch = null
        lastQuery = null
        genrePaginationState.clear()
        _genreEmptyLabel.postValue(null)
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
        providersWithoutGenreRows.clear()
        synchronized(genreCacheMutex) {
            genreResultCache.clear()
        }
    }

    fun getSelectedGenreIds(): List<String> = _selectedGenreIds.value.orEmpty()

    fun setSelectedGenreIds(ids: List<String>) {
        val cleaned = ids.filter { GenreCatalog.byId(it) != null }
            .distinct()
            .takeLast(MAX_SELECTED_GENRES)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            _selectedGenreIds.value = cleaned
        } else {
            _selectedGenreIds.postValue(cleaned)
        }
    }

    fun clearSelectedGenres() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            _selectedGenreIds.value = emptyList()
            _genreEmptyLabel.value = null
        } else {
            _selectedGenreIds.postValue(emptyList())
            _genreEmptyLabel.postValue(null)
        }
        genrePaginationState.clear()
    }

    fun searchAndCancel(
        query: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) {
        currentSearchIndex = SearchRequestGuard.nextGeneration(currentSearchIndex)
        onGoingSearch?.cancel()
        onGoingSearch = search(query, providersActive, ignoreSettings, isQuickSearch)
    }

    /**
     * Genre browse/filter mode.
     *
     * Uses a 3-tier engine:
     * 1. Targeted provider mainPage section lookup (plus cached homepage scanning).
     * 2. Session negative cache to avoid re-scraping generic-only providers.
     * 3. TMDB Discover fallback/enrichment when extension coverage is sparse or multi-genre.
     */
    fun searchByGenre(
        genreId: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        selectedTypes: Set<TvType> = emptySet(),
    ) {
        searchByGenre(listOf(genreId), providersActive, ignoreSettings, selectedTypes)
    }

    fun searchByGenre(
        genreIds: List<String>,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        selectedTypes: Set<TvType> = emptySet(),
    ) {
        val cleaned = genreIds.filter { GenreCatalog.byId(it) != null }
            .distinct()
            .takeLast(MAX_SELECTED_GENRES)
        setSelectedGenreIds(cleaned)
        _genreEmptyLabel.postValue(null)
        if (cleaned.isEmpty()) {
            clearSearch()
            return
        }
        currentSearchIndex = SearchRequestGuard.nextGeneration(currentSearchIndex)
        onGoingSearch?.cancel()
        onGoingSearch = genreSearch(cleaned, providersActive, ignoreSettings, selectedTypes)
    }

    private fun genreSearch(
        genreIds: List<String>,
        providersActive: Set<String>,
        ignoreSettings: Boolean,
        selectedTypes: Set<TvType>,
    ) = viewModelScope.launchSafe {
        val genres = genreIds.mapNotNull { GenreCatalog.byId(it) }
        if (genres.isEmpty()) return@launchSafe
        val currentIndex = currentSearchIndex

        _searchResponse.postValue(Resource.Loading())
        _currentSearch.postValue(emptyMap())
        _genreEmptyLabel.postValue(null)
        genrePaginationState.clear()
        synchronized(searchMutex) {
            expandableSearches.clear()
        }
        lastQuery = ""

        ProviderHealthHelper.onNewSearchStarted()
        GhostScanner.regenerateForNewSearch()

        withContext(Dispatchers.IO) {
            val isTvOrEmu = Globals.isLayout(Globals.TV or Globals.EMULATOR)
            val memBudget = DeviceMemoryProfile.inspect(CloudStreamApp.context, isTvOrEmu)
            val concurrency = memBudget.searchConcurrency
            val providerTimeoutMs = memBudget.searchProviderTimeoutMs.coerceAtLeast(15_000L)
            val allowNsfw = ignoreSettings || isNsfwSearchAllowed()

            val cacheKey = GenreCacheKey(
                genreIds = genreIds,
                providers = if (ignoreSettings) emptySet() else providersActive,
                selectedTypes = selectedTypes,
                allowNsfw = allowNsfw,
            )
            val cachedEntry = synchronized(genreCacheMutex) {
                val existing = genreResultCache[cacheKey]
                if (existing != null && System.currentTimeMillis() - existing.timestampMs < GENRE_CACHE_TTL_MS) {
                    existing
                } else {
                    if (existing != null) genreResultCache.remove(cacheKey)
                    null
                }
            }
            if (cachedEntry != null) {
                if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@withContext
                val restored = cachedEntry.results.mapValues { (_, v) -> v.copy(list = v.list.toList()) }
                synchronized(searchMutex) {
                    expandableSearches.clear()
                    expandableSearches.putAll(restored)
                }
                genrePaginationState.clear()
                genrePaginationState.putAll(cachedEntry.pagination)
                _currentSearch.postValue(restored)
                _searchResponse.postValue(Resource.Success(bundleSearch(restored)))
                if (restored.isEmpty()) {
                    _genreEmptyLabel.postValue(GenreCatalog.formatLabels(CloudStreamApp.context, genres))
                }
                return@withContext
            }

            val activeRepos = GhostScanner.sortRepos(repos).filter { repo ->
                repo.hasMainPage && (ignoreSettings || providersActive.contains(repo.name))
            }

            data class RepoPlan(
                val repo: APIRepository,
                val compoundIndices: List<Int>,
                val perGenreIndices: List<List<Int>>,
                val hasPerGenreSplit: Boolean,
                val isCached: Boolean,
            )

            val targeted = ArrayList<RepoPlan>()
            val cached = ArrayList<RepoPlan>()
            val probe = ArrayList<RepoPlan>()

            for (repo in activeRepos) {
                val compoundIndices = repo.mainPage.mapIndexedNotNull { idx, data ->
                    val ok = if (genres.size == 1) {
                        GenreCatalog.matchesCategory(data.name, genres[0])
                    } else {
                        GenreCatalog.matchesAllCategories(data.name, genres)
                    }
                    if (ok) idx else null
                }
                val perGenreIndices = if (genres.size > 1 && compoundIndices.isEmpty()) {
                    genres.map { g ->
                        repo.mainPage.mapIndexedNotNull { idx, data ->
                            if (GenreCatalog.matchesCategory(data.name, g)) idx else null
                        }
                    }
                } else {
                    emptyList()
                }
                val hasPerGenreSplit = genres.size > 1 && perGenreIndices.isNotEmpty() && perGenreIndices.all { it.isNotEmpty() }

                when {
                    compoundIndices.isNotEmpty() || hasPerGenreSplit -> {
                        targeted.add(RepoPlan(repo, compoundIndices, perGenreIndices, hasPerGenreSplit, isCached = false))
                    }
                    APIRepository.hasHomePageCache(repo.name, repo.api.maxHomepageCacheTime, 1, null) -> {
                        cached.add(RepoPlan(repo, emptyList(), emptyList(), false, isCached = true))
                    }
                    repo.name !in providersWithoutGenreRows && repo.mainPage.size <= 3 -> {
                        probe.add(RepoPlan(repo, emptyList(), emptyList(), false, isCached = false))
                    }
                }
            }

            val orderedPlans = targeted + cached + probe.take(12)
            val lastUiPostMs = java.util.concurrent.atomic.AtomicLong(0L)

            fun publishDiscoverPage(discoverPage: GenreDiscoverApi.DiscoverPage?, postImmediately: Boolean) {
                if (discoverPage == null || discoverPage.items.isEmpty()) return
                if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return
                val visible = SearchRelevanceHelper.deduplicateItems(
                    filterGenreItems(discoverPage.items, allowNsfw, selectedTypes)
                )
                if (visible.isEmpty()) return
                synchronized(searchMutex) {
                    expandableSearches[GenreDiscoverApi.DISCOVER_PROVIDER_NAME] =
                        ExpandableSearchList(visible, 1, discoverPage.hasNext, false)
                }
                if (discoverPage.hasNext) {
                    genrePaginationState[GenreDiscoverApi.DISCOVER_PROVIDER_NAME] = GenreProviderPagination(
                        genreIds = genreIds,
                        matchedSectionIndices = emptyList(),
                        selectedTypes = selectedTypes,
                        isTmdbDiscover = true,
                    )
                }
                if (postImmediately) {
                    if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return
                    _currentSearch.postValue(synchronized(searchMutex) { HashMap(expandableSearches) })
                }
            }

            suspend fun runGenreBrowse() {
                orderedPlans.amap(concurrency) { plan ->
                    val repo = plan.repo
                    val t0 = System.currentTimeMillis()
                    var items: List<SearchResponse> = emptyList()
                    var hasNext = false
                    var isHorizontal = false
                    var paginationIndices: List<Int> = emptyList()

                    when {
                        plan.compoundIndices.isNotEmpty() -> {
                            val indices = plan.compoundIndices.take(4)
                            val responses = withTimeoutOrNull(providerTimeoutMs) {
                                indices.mapNotNull { idx ->
                                    (repo.getMainPage(1, idx, false) as? Resource.Success)?.value
                                }.flatten()
                            }.orEmpty()
                            val nonNull = responses.filterNotNull()
                            val lists = nonNull.flatMap { it.items }
                            val matchedLists = if (genres.size == 1) {
                                lists.filter { GenreCatalog.matchesCategory(it.name, genres[0]) }.ifEmpty { lists }
                            } else {
                                lists.filter { GenreCatalog.matchesAllCategories(it.name, genres) }.ifEmpty { lists }
                            }
                            items = matchedLists.flatMap { it.list }
                            hasNext = nonNull.any { it.hasNext }
                            isHorizontal = matchedLists.any { it.isHorizontalImages }
                            paginationIndices = indices
                        }
                        plan.hasPerGenreSplit -> {
                            val firstIndices = plan.perGenreIndices.map { it.first() }
                            val perGenreResults = withTimeoutOrNull(providerTimeoutMs) {
                                firstIndices.map { idx ->
                                    val resp = (repo.getMainPage(1, idx, false) as? Resource.Success)?.value
                                    resp?.filterNotNull()?.flatMap { it.items }.orEmpty()
                                }
                            }.orEmpty()
                            if (perGenreResults.size == genres.size) {
                                val itemLists = perGenreResults.map { lists -> lists.flatMap { it.list } }
                                items = intersectGenreItems(itemLists)
                                isHorizontal = perGenreResults.flatten().any { it.isHorizontalImages }
                            }
                        }
                        else -> {
                            val page = withTimeoutOrNull(providerTimeoutMs) {
                                repo.getMainPage(1, null, false)
                            }
                            if (page is Resource.Success) {
                                val allLists = page.value.filterNotNull().flatMap { it.items }
                                if (allLists.isNotEmpty() && allLists.none { GenreCatalog.genreIdsIn(it.name).isNotEmpty() }) {
                                    providersWithoutGenreRows.add(repo.name)
                                }
                                if (genres.size == 1) {
                                    val matchedLists = allLists.filter { GenreCatalog.matchesCategory(it.name, genres[0]) }
                                    items = matchedLists.flatMap { it.list }
                                    isHorizontal = matchedLists.any { it.isHorizontalImages }
                                } else {
                                    val compoundLists = allLists.filter { GenreCatalog.matchesAllCategories(it.name, genres) }
                                    if (compoundLists.isNotEmpty()) {
                                        items = compoundLists.flatMap { it.list }
                                        isHorizontal = compoundLists.any { it.isHorizontalImages }
                                    } else {
                                        val splitLists = genres.map { g ->
                                            allLists.filter { GenreCatalog.matchesCategory(it.name, g) }
                                        }
                                        if (splitLists.all { it.isNotEmpty() }) {
                                            items = intersectGenreItems(splitLists.map { lists -> lists.flatMap { it.list } })
                                            isHorizontal = splitLists.flatten().any { it.isHorizontalImages }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@amap

                    if (items.isNotEmpty()) {
                        val visible = SearchRelevanceHelper.deduplicateItems(
                            filterGenreItems(items, allowNsfw, selectedTypes)
                        )
                        if (visible.isNotEmpty()) {
                            ProviderHealthHelper.recordResult(repo.name, success = true)
                            GhostScanner.recordSearchLatency(repo.name, elapsed, isSuccess = true)
                            synchronized(searchMutex) {
                                expandableSearches[repo.name] =
                                    ExpandableSearchList(visible, 1, hasNext && paginationIndices.isNotEmpty(), isHorizontal)
                            }
                            if (hasNext && paginationIndices.isNotEmpty()) {
                                genrePaginationState[repo.name] = GenreProviderPagination(
                                    genreIds = genreIds,
                                    matchedSectionIndices = paginationIndices,
                                    selectedTypes = selectedTypes,
                                    isTmdbDiscover = false,
                                )
                            }
                        }
                    }

                    val now = System.currentTimeMillis()
                    val prev = lastUiPostMs.get()
                    if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@amap
                    if (now - prev > 100L && lastUiPostMs.compareAndSet(prev, now)) {
                        _currentSearch.postValue(synchronized(searchMutex) { HashMap(expandableSearches) })
                    }
                }
            }

            val streamTmdbImmediately = targeted.isEmpty() || genres.size > 1
            val shouldSpeculateTmdb = GenreDiscoverApi.isConfigured() && (targeted.size < 2 || genres.size > 1)

            coroutineScope {
                val tmdbJob = if (shouldSpeculateTmdb) {
                    async {
                        val page = withTimeoutOrNull(10_000L) {
                            GenreDiscoverApi.discover(
                                genres = genres,
                                selectedTypes = selectedTypes,
                                allowNsfw = allowNsfw,
                                page = 1,
                            )
                        }
                        if (streamTmdbImmediately) {
                            publishDiscoverPage(page, postImmediately = true)
                        }
                        page
                    }
                } else {
                    null
                }

                if (orderedPlans.size > 1) {
                    WebViewSearchGuard.withBulkSearch { runGenreBrowse() }
                } else if (orderedPlans.isNotEmpty()) {
                    runGenreBrowse()
                }

                if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) {
                    tmdbJob?.cancel()
                    return@coroutineScope
                }

                val nonDiscoverCount = synchronized(searchMutex) {
                    expandableSearches.keys.count { it != GenreDiscoverApi.DISCOVER_PROVIDER_NAME }
                }
                val needsDiscover = GenreDiscoverApi.isConfigured() && (nonDiscoverCount < 2 || genres.size > 1)
                if (needsDiscover) {
                    val alreadyPublished = synchronized(searchMutex) {
                        expandableSearches.containsKey(GenreDiscoverApi.DISCOVER_PROVIDER_NAME)
                    }
                    if (!alreadyPublished) {
                        val discoverPage = tmdbJob?.await() ?: withTimeoutOrNull(10_000L) {
                            GenreDiscoverApi.discover(
                                genres = genres,
                                selectedTypes = selectedTypes,
                                allowNsfw = allowNsfw,
                                page = 1,
                            )
                        }
                        publishDiscoverPage(discoverPage, postImmediately = false)
                    }
                } else if (!streamTmdbImmediately) {
                    tmdbJob?.cancel()
                }
            }

            if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@withContext

            val snapshot = synchronized(searchMutex) { HashMap(expandableSearches) }
            _currentSearch.postValue(snapshot)
            _searchResponse.postValue(Resource.Success(bundleSearch(snapshot)))
            if (snapshot.isEmpty()) {
                val label = GenreCatalog.formatLabels(CloudStreamApp.context, genres)
                _genreEmptyLabel.postValue(label)
            } else {
                val cachedResults = snapshot.mapValues { (_, v) -> v.copy(list = v.list.toList()) }
                val cachedPagination = HashMap(genrePaginationState)
                synchronized(genreCacheMutex) {
                    genreResultCache[cacheKey] = GenreCacheEntry(
                        timestampMs = System.currentTimeMillis(),
                        results = cachedResults,
                        pagination = cachedPagination,
                    )
                }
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
        suggestionJob = null

        val generation = ++suggestionGeneration
        val request = SearchSuggestionPolicy.start(query, clear = {
            // Never leave suggestions for the previous query visible during debounce/network.
            _searchSuggestions.postValue(emptyList())
        }) ?: return

        suggestionJob = viewModelScope.launchSafe {
            val suggestions = SearchSuggestionPolicy.suggestions(request) { currentQuery ->
                ioWorkSafe { SearchSuggestionApi.getSuggestions(currentQuery) } ?: emptyList()
            }
            if (generation != suggestionGeneration) return@launchSafe
            _searchSuggestions.postValue(suggestions)
        }
    }

    /**
     * Clears the current search suggestions.
     */
    fun clearSuggestions() {
        suggestionJob?.cancel()
        suggestionJob = null
        suggestionGeneration++
        _searchSuggestions.postValue(emptyList())
    }

    private val expandingProviders = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val searchMutex = Any()

    // ExpandableHomepageList because the home adapter is reused in the search fragment
    suspend fun expandAndReturn(name: String): HomeViewModel.ExpandableHomepageList? {
        if (!expandingProviders.add(name)) return null
        try {
            val searchIndex = currentSearchIndex
            val genrePage = genrePaginationState[name]
            if (genrePage != null) {
                val current = synchronized(searchMutex) { expandableSearches[name] } ?: return null
                if (!current.hasNext) {
                    return HomeViewModel.ExpandableHomepageList(
                        HomePageList(name, current.list, isHorizontalImages = current.isHorizontalImages),
                        current.currentPage,
                        false
                    )
                }

                val nextPage = current.currentPage + 1
                val allowNsfw = isNsfwSearchAllowed()
                val genres = genrePage.genreIds.mapNotNull { GenreCatalog.byId(it) }

                val (rawItems, nextHasNext, succeeded) = if (genrePage.isTmdbDiscover) {
                    val discoverNext = withTimeoutOrNull(10_000L) {
                        GenreDiscoverApi.discover(
                            genres = genres,
                            selectedTypes = genrePage.selectedTypes,
                            allowNsfw = allowNsfw,
                            page = nextPage,
                        )
                    }
                    if (discoverNext != null) {
                        Triple(discoverNext.items, discoverNext.hasNext, true)
                    } else {
                        Triple(emptyList(), false, false)
                    }
                } else {
                    val repo = repos.find { it.name == name } ?: return null
                    val responses = withTimeoutOrNull(15_000L) {
                        genrePage.matchedSectionIndices.mapNotNull { idx ->
                            (repo.getMainPage(nextPage, idx, false) as? Resource.Success)?.value
                        }.flatten()
                    }.orEmpty()
                    val nonNull = responses.filterNotNull()
                    val lists = nonNull.flatMap { it.items }
                    val matchedLists = if (genres.size == 1) {
                        lists.filter { GenreCatalog.matchesCategory(it.name, genres[0]) }.ifEmpty { lists }
                    } else {
                        lists.filter { GenreCatalog.matchesAllCategories(it.name, genres) }.ifEmpty { lists }
                    }
                    Triple(matchedLists.flatMap { it.list }, nonNull.any { it.hasNext }, nonNull.isNotEmpty())
                }

                if (!SearchRequestGuard.isActive(currentSearchIndex, searchIndex)) return null

                val snapshot = synchronized(searchMutex) {
                    val existing = expandableSearches[name]
                    if (existing != null) {
                        if (succeeded) {
                            val filteredItems = filterGenreItems(rawItems, allowNsfw, genrePage.selectedTypes)
                            val merged = SearchRelevanceHelper.deduplicateItems(existing.list + filteredItems)
                            expandableSearches[name] = existing.copy(
                                list = merged,
                                currentPage = nextPage,
                                hasNext = nextHasNext && merged.size > existing.list.size,
                            )
                        } else {
                            expandableSearches[name] = existing.copy(hasNext = false)
                        }
                    }
                    HashMap(expandableSearches)
                }

                _searchResponse.postValue(Resource.Success(bundleSearch(snapshot)))
                _currentSearch.postValue(snapshot)

                val item = synchronized(searchMutex) { expandableSearches[name] } ?: return null
                return HomeViewModel.ExpandableHomepageList(
                    HomePageList(name, item.list, isHorizontalImages = item.isHorizontalImages),
                    item.currentPage,
                    item.hasNext
                )
            }

            val query = lastQuery ?: return null
            val repo = repos.find { it.name == name } ?: return null

            val current = synchronized(searchMutex) { expandableSearches[name] }
            if (current != null) {
                debugAssert({ !current.hasNext }) {
                    "Expand called when not needed"
                }

                val nextPage = current.currentPage + 1
                val next = repo.search(query, nextPage)
                if (!SearchRequestGuard.isActive(currentSearchIndex, searchIndex) || lastQuery != query) return null

                val allowNsfw = isNsfwSearchAllowed()
                val snapshot = synchronized(searchMutex) {
                    val existing = expandableSearches[name]
                    if (next is Resource.Success) {
                        val nextValue = next.value
                        val filteredItems = filterSearchItems(nextValue.items, allowNsfw)
                        if (existing != null) {
                            debugWarning({ filteredItems.any { outer -> existing.list.any { it.url == outer.url } } }) {
                                "Expanded search contained an item that was previously already in the list.\nQuery = $query, $filteredItems = ${existing.list}"
                            }

                            // Replace with a fresh snapshot entry so other observers never see
                            // a half-mutated list while deep pagination keeps growing it.
                            expandableSearches[name] = existing.copy(
                                hasNext = nextValue.hasNext,
                                currentPage = nextPage,
                                list = SearchRelevanceHelper.deduplicateItems(existing.list + filteredItems),
                            )
                        } else {
                            debugWarning {
                                "Expanded an item not in search load named $name, current list is ${expandableSearches.keys}"
                            }
                        }
                    } else if (existing != null) {
                        expandableSearches[name] = existing.copy(hasNext = false)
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
                val key = SearchHistoryKey.encode(query)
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

            if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@launchSafe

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
                val lastUiPostMs = java.util.concurrent.atomic.AtomicLong(0L)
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
                        if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@amap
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

                        if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@amap
                        val now = System.currentTimeMillis()
                        val prev = lastUiPostMs.get()
                        if (now - prev > 100L && lastUiPostMs.compareAndSet(prev, now)) {
                            _currentSearch.postValue(synchronized(searchMutex) { HashMap(expandableSearches) })
                        }
                    }
                }
                if (activeRepos.size > 1) {
                    com.lagradost.cloudstream3.network.WebViewSearchGuard.withBulkSearch { runSearch() }
                } else {
                    runSearch()
                }

                if (!SearchRequestGuard.isActive(currentSearchIndex, currentIndex)) return@withContext // this should prevent rewrite of existing data bug

                val finalSnapshot = synchronized(searchMutex) { HashMap(expandableSearches) }
                _currentSearch.postValue(finalSnapshot)
                val list = bundleSearch(finalSnapshot)

                _searchResponse.postValue(Resource.Success(list))
            }
        }
}
