package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

class APIRepository(val api: MainAPI) {
    companion object {
        // Fail-fast timeout for provider scraping & link resolution.
        // Drops legacy 120s / 480s hangs down to realistic sub-15s bounds.
        private const val DEFAULT_TIMEOUT = 12_000L
        private const val MAX_TIMEOUT = 25_000L
        private const val MIN_TIMEOUT = 2_500L

        var dubStatusActive = HashSet<DubStatus>()

        val noneApi = object : MainAPI() {
            override var name = "None"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }
        val randomApi = object : MainAPI() {
            override var name = "Random"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }

        fun isInvalidData(data: String): Boolean {
            return data.isEmpty() || data == "[]" || data == "about:blank"
        }

        data class SavedLoadResponse(
            val unixTime: Long,
            val response: LoadResponse,
            val hash: Pair<String, String>
        )

        @Serializable
        data class SavedHomePageResponse(
            val unixTime: Long,
            val response: List<HomePageResponse?>,
            val hash: Pair<String, Pair<Int, Int?>>
        )

        private val cache = atomicListOf<SavedLoadResponse>()
        private var cacheIndex: Int = 0
        // Keep a bounded working set of recently opened titles. Deep recommendation chains used
        // to retain up to 100 full LoadResponse graphs (episodes, cast, trailers) globally.
        const val CACHE_SIZE = 32

        init {
            afterPluginsLoadedEvent += { forceReload ->
                if (forceReload) clearCache()
            }
        }

        private val homeCache = atomicListOf<SavedHomePageResponse>()
        private var homeCacheIndex: Int = 0
        const val HOME_CACHE_SIZE = 8
        const val HOME_CACHE_FOLDER = "home_cache"

        fun getTimeout(desired: Long?): Long {
            return (desired ?: DEFAULT_TIMEOUT).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        }

        fun clearCache(apiName: String? = null) {
            if (apiName == null) {
                cache.withLock {
                    cache.clear()
                    cacheIndex = 0
                }
                homeCache.withLock {
                    homeCache.clear()
                    homeCacheIndex = 0
                }
                CloudStreamApp.removeKeys(HOME_CACHE_FOLDER)
            } else {
                cache.withLock {
                    // Snapshot, then remove by element: the stdlib `removeAll { }`
                    // extension iterates a copy of an atomic list and removes nothing.
                    cache.filter { it.hash.first == apiName }.forEach { cache.remove(it) }
                    if (cacheIndex >= cache.size) {
                        cacheIndex = 0
                    }
                }
                homeCache.withLock {
                    homeCache.filter { it.hash.first == apiName }.forEach { homeCache.remove(it) }
                    if (homeCacheIndex >= homeCache.size) {
                        homeCacheIndex = 0
                    }
                }
                CloudStreamApp.getKeys(HOME_CACHE_FOLDER)?.forEach { key ->
                    if (key.startsWith("${HOME_CACHE_FOLDER}/${apiName}_")) {
                        CloudStreamApp.removeKey(key)
                    }
                }
            }
        }

        fun getEffectiveHomepageCacheTtl(maxHomepageCacheTimeMs: Long?): Long {
            val userTtl = DataStoreHelper.cacheTimeSeconds.coerceAtLeast(0L)
            return maxHomepageCacheTimeMs?.let { minOf(userTtl, it / 1000L).coerceAtLeast(0L) } ?: userTtl
        }

        fun hasHomePageCache(
            apiName: String,
            maxHomepageCacheTimeMs: Long? = null,
            page: Int = 1,
            nameIndex: Int? = null
        ): Boolean {
            val cacheTtl = getEffectiveHomepageCacheTtl(maxHomepageCacheTimeMs)
            if (cacheTtl <= 0L) return false
            val lookingForHash = Pair(apiName, Pair(page, nameIndex))
            if (homeCache.withLock {
                    homeCache.any { it.hash == lookingForHash && unixTime - it.unixTime < cacheTtl }
                }
            ) return true
            val diskKey = "${apiName}_${page}_${nameIndex}"
            val cachedOnDisk = CloudStreamApp.getKey<SavedHomePageResponse>(HOME_CACHE_FOLDER, diskKey)
            if (cachedOnDisk == null) return false
            if (unixTime - cachedOnDisk.unixTime < cacheTtl) return true
            // Drop the expired entry instead of leaving it on disk forever.
            CloudStreamApp.removeKey(HOME_CACHE_FOLDER, diskKey)
            return false
        }

        /**
         * Prunes expired and excess homepage cache entries from disk. Homepage cache entries are
         * device-local and unbounded across providers/pages, so they are also excluded from
         * backups and cloud sync (see `BackupUtils.isTransferable`).
         */
        fun pruneHomeCache(
            nowSeconds: Long = unixTime,
            ttlSeconds: Long = DataStoreHelper.cacheTimeSeconds,
        ) {
            val keys = CloudStreamApp.getKeys(HOME_CACHE_FOLDER) ?: return
            if (keys.isEmpty()) return
            val entries = ArrayList<Pair<String, Long>>(keys.size)
            val unreadable = ArrayList<String>()
            for (key in keys) {
                val entry = CloudStreamApp.getKey<SavedHomePageResponse>(key)
                if (entry != null) {
                    entries.add(key to entry.unixTime)
                } else {
                    unreadable.add(key)
                }
            }
            val prune = HomeCachePolicy.keysToPrune(entries, nowSeconds, ttlSeconds)
            (unreadable + prune).distinct().forEach { key -> CloudStreamApp.removeKey(key) }
        }
    }

    val hasMainPage = api.hasMainPage
    val providerType = api.providerType
    val name = api.name
    val mainUrl = api.mainUrl
    val mainPage = api.mainPage
    val hasQuickSearch = api.hasQuickSearch
    val vpnStatus = api.vpnStatus

    suspend fun load(url: String): Resource<LoadResponse> {
        return safeApiCall {
            withTimeout(getTimeout(api.loadTimeoutMs ?: 10_000L)) {
                if (isInvalidData(url)) throw ErrorLoadingException()
                val fixedUrl = api.fixUrl(url)
                val lookingForHash = Pair(api.name, fixedUrl)
                val cacheTtl = maxOf(DataStoreHelper.cacheTimeSeconds, 600L)

                cache.withLock {
                    cache.firstOrNull { item -> item.hash == lookingForHash && unixTime - item.unixTime < cacheTtl }?.response
                }?.let { return@withTimeout it }

                api.load(fixedUrl)?.also { response ->
                    // Remove all blank tags as early as possible
                    response.tags = response.tags?.filter { it.isNotBlank() }
                    val add = SavedLoadResponse(unixTime, response, lookingForHash)

                    cache.withLock {
                        if (cache.size >= CACHE_SIZE) {
                            cache[cacheIndex] = add // rolling cache
                            cacheIndex = (cacheIndex + 1) % CACHE_SIZE
                        } else {
                            cache.add(add)
                        }
                    }
                } ?: throw ErrorLoadingException()
            }
        }
    }

    suspend fun search(query: String, page: Int): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return safeApiCall {
            withTimeout(getTimeout(api.searchTimeoutMs ?: 6_000L)) {
                (api.search(query, page)
                    ?: throw ErrorLoadingException())
                //                .filter { typesActive.contains(it.type) }
            }
        }
    }

    suspend fun quickSearch(query: String): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return safeApiCall {
            withTimeout(getTimeout(api.quickSearchTimeoutMs ?: 3_500L)) {
                newSearchResponseList(
                    api.quickSearch(query) ?: throw ErrorLoadingException(),
                    false
                )
            }
        }
    }

    suspend fun waitForHomeDelay() {
        val delta = api.sequentialMainPageScrollDelay + api.lastHomepageRequest - unixTimeMS
        if (delta < 0) return
        delay(delta)
    }

    suspend fun getMainPage(page: Int, nameIndex: Int? = null, forceReload: Boolean = false): Resource<List<HomePageResponse?>> {
        val lookingForHash = Pair(api.name, Pair(page, nameIndex))
        val cacheTtl = getEffectiveHomepageCacheTtl(api.maxHomepageCacheTime)
        val isCacheEnabled = cacheTtl > 0L
        val diskKey = "${api.name}_${page}_${nameIndex}"

        if (isCacheEnabled && !forceReload) {
            homeCache.withLock {
                homeCache.firstOrNull { item -> item.hash == lookingForHash && unixTime - item.unixTime < cacheTtl }?.response
            }?.let { return Resource.Success(it) }

            val cachedOnDisk = CloudStreamApp.getKey<SavedHomePageResponse>(HOME_CACHE_FOLDER, diskKey)
            if (cachedOnDisk != null && unixTime - cachedOnDisk.unixTime < cacheTtl) {
                homeCache.withLock {
                    if (homeCache.size >= HOME_CACHE_SIZE) {
                        homeCache[homeCacheIndex] = cachedOnDisk
                        homeCacheIndex = (homeCacheIndex + 1) % HOME_CACHE_SIZE
                    } else {
                        homeCache.add(cachedOnDisk)
                    }
                }
                return Resource.Success(cachedOnDisk.response)
            }
            if (cachedOnDisk != null) {
                // Expired on disk: remove it so a large stale homepage payload does not linger.
                CloudStreamApp.removeKey(HOME_CACHE_FOLDER, diskKey)
            }
        }

        return safeApiCall {
            withTimeout(getTimeout(api.getMainPageTimeoutMs)) {
                api.lastHomepageRequest = unixTimeMS

                val res = nameIndex?.let { api.mainPage.getOrNull(it) }?.let { data ->
                    listOf(
                        api.getMainPage(
                            page,
                            MainPageRequest(data.name, data.data, data.horizontalImages)
                        )
                    )
                } ?: run {
                    if (api.sequentialMainPage) {
                        var first = true
                        api.mainPage.map { data ->
                            if (!first) // dont want to sleep on first request
                                delay(api.sequentialMainPageDelay)
                            first = false

                            api.getMainPage(
                                page,
                                MainPageRequest(data.name, data.data, data.horizontalImages)
                            )
                        }
                    } else {
                        val firstError = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
                        val sectionResults = kotlinx.coroutines.supervisorScope {
                            api.mainPage.map { data ->
                                async {
                                    try {
                                        api.getMainPage(
                                            page,
                                            MainPageRequest(data.name, data.data, data.horizontalImages)
                                        )
                                    } catch (ce: kotlinx.coroutines.CancellationException) {
                                        throw ce
                                    } catch (t: Throwable) {
                                        logError(t)
                                        firstError.compareAndSet(null, t)
                                        null
                                    }
                                }
                            }.awaitAll()
                        }
                        if (sectionResults.all { it == null }) {
                            firstError.get()?.let { throw it }
                        }
                        sectionResults
                    }
                }

                if (isCacheEnabled && res.isNotEmpty()) {
                    val add = SavedHomePageResponse(unixTime, res, lookingForHash)
                    homeCache.withLock {
                        if (homeCache.size >= HOME_CACHE_SIZE) {
                            homeCache[homeCacheIndex] = add // rolling cache
                            homeCacheIndex = (homeCacheIndex + 1) % HOME_CACHE_SIZE
                        } else {
                            homeCache.add(add)
                        }
                    }
                    CloudStreamApp.setKey(HOME_CACHE_FOLDER, diskKey, add)
                    pruneHomeCache()
                }

                res
            }
        }
    }

    suspend fun extractorVerifierJob(extractorData: String?) {
        safeApiCall {
            api.extractorVerifierJob(extractorData)
        }
    }

    suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isInvalidData(data)) return false // this makes providers cleaner
        val linksEmitted = java.util.concurrent.atomic.AtomicInteger(0)
        return try {
            val res = withTimeout(getTimeout(api.loadLinksTimeoutMs ?: 14_000L)) {
                api.loadLinks(data, isCasting, subtitleCallback) { link ->
                    linksEmitted.incrementAndGet()
                    callback(link)
                }
            }
            if (linksEmitted.get() > 0) {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(api.name, true)
            } else if (!res) {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(api.name, false)
            }
            res
        } catch (throwable: Throwable) {
            if (throwable is kotlinx.coroutines.CancellationException &&
                throwable !is kotlinx.coroutines.TimeoutCancellationException
            ) {
                throw throwable
            }
            if (linksEmitted.get() == 0) {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(api.name, false)
            }
            logError(throwable)
            return false
        }
    }
}
