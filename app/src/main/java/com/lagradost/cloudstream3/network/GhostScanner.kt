package com.lagradost.cloudstream3.network

import androidx.compose.runtime.Immutable
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class ProviderStatusTier {
    FAST,     // < 1200ms (Ultra Fast / CDN)
    MEDIUM,   // 1200ms - 4500ms (Healthy Scraper / Normal)
    SLOW,     // 4501ms - 8000ms (High Latency Mirror)
    DEAD      // Failed / Offline (Rose/Red)
}

@Immutable
data class ProviderHealth(
    val providerName: String = "",
    val latencyMs: Long = -1L,
    val isOnline: Boolean = false,
    val statusTier: ProviderStatusTier = ProviderStatusTier.DEAD,
    val lastTestedMs: Long = 0L,
    val errorMessage: String? = null,
    val avgPlaybackStartMs: Long = -1L,
    val avgResolvedHeight: Int = 0,
    val playbackSuccessCount: Int = 0,
    val playbackFailureCount: Int = 0,
    val camRate: Float = 0f,
)

@Immutable
data class StreamProbeResult(
    val url: String,
    val rttMs: Long,
    val httpCode: Int,
    val isDead: Boolean,
    val failurePenalty: Int,
    val score: Int
)

data class CachedStreamProbe(
    val result: StreamProbeResult,
    val timestampMs: Long
)

enum class SourceHealthTier {
    PROBING,
    FAST,
    GOOD,
    FAIR,
    SLOW,
    DEAD,
    UNKNOWN
}

data class SourceDisplayInfo(
    val title: String,
    val qualityTag: String?,
    val protocolTag: String?,
    val audioTrackCount: Int,
    val healthTier: SourceHealthTier,
    val latencyMs: Long?,
) {
    fun healthLabel(): String? = when (healthTier) {
        SourceHealthTier.PROBING -> "Checking…"
        SourceHealthTier.FAST,
        SourceHealthTier.GOOD,
        SourceHealthTier.FAIR,
        SourceHealthTier.SLOW -> latencyMs?.let { "${it}ms" }
        SourceHealthTier.DEAD -> "Offline"
        SourceHealthTier.UNKNOWN -> null
    }
}

object GhostScanner {
    private const val GHOST_SCANNER_FOLDER = "ghost_scanner_health_v1"
    private val healthCache = ConcurrentHashMap<String, ProviderHealth>()
    private val _healthRevision = MutableStateFlow(0L)

    /** Increments whenever provider health changes so Compose HUD badges recompose. */
    val healthRevision: StateFlow<Long> = _healthRevision

    private fun putHealth(providerName: String, health: ProviderHealth) {
        val previous = healthCache.put(providerName, health)
        if (previous != health) _healthRevision.update { it + 1L }
    }

    private fun removeHealth(providerName: String) {
        if (healthCache.remove(providerName) != null) _healthRevision.update { it + 1L }
    }

    private fun bumpHealthRevision() {
        _healthRevision.update { it + 1L }
    }

    const val PROBE_TIMEOUT_MS = 3000L
    const val HARD_TIMEOUT_MS = 3000L
    const val HTTP_FAILURE_PENALTY = 100_000
    const val PROBE_CACHE_TTL_MS = 300_000L // 5 minutes
    const val MAX_PROBE_BANDWIDTH_BYTES = 32 * 1024 // 32 KB per link
    private const val MAX_PROBE_CACHE_SIZE = 500

    val DEAD_HTTP_CODES = setOf(401, 403, 404, 410, 415, 500, 502, 504)
    private val HLS_BANDWIDTH_REGEX = Regex("""BANDWIDTH=(\d+)""")
    private val CAM_QUALITY_REGEX = Regex(
        """(?<![a-z0-9])(cam|hdcam|camrip|hd-?ts|telesync|hdts|tsrip|telecine|workprint|predvd|dvdscr|screener)(?![a-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val HIGH_QUALITY_RELEASE_REGEX = Regex(
        """(?<![a-z0-9])(web-?dl|bluray|blu-?ray|bdrip|remux|webrip|2160p|4k|uhd|1080p)(?![a-z0-9])""",
        RegexOption.IGNORE_CASE
    )
    private val TITLE_TOKEN_REGEX = Regex("""[a-z0-9]+""", RegexOption.IGNORE_CASE)
    private val NON_PINGABLE_HOSTS = setOf(
        "localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]",
        "example.com", "example.org", "example.net", "none", "random"
    )

    private data class StreamProbeCacheKey(
        val url: String,
        val headerFingerprint: String,
        val quality: Int?,
    )

    private val streamProbeCache = ConcurrentHashMap<StreamProbeCacheKey, CachedStreamProbe>()
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probeSemaphore = Semaphore(6)

    private fun probeHeaderFingerprint(
        headers: Map<String, String>?,
        referer: String?,
    ): String {
        val normalized = LinkedHashMap<String, String>()
        headers?.forEach { (rawKey, value) ->
            val key = rawKey.trim().lowercase()
            if (key.isNotEmpty()) normalized[key] = value.trim()
        }
        if (!referer.isNullOrBlank() && !normalized.containsKey("referer")) {
            normalized["referer"] = referer.trim()
        }
        return normalized.entries
            .sortedBy { it.key }
            .joinToString("\u001f") { (key, value) -> "$key\u001e$value" }
    }

    private fun probeCacheKey(
        url: String,
        headers: Map<String, String>?,
        referer: String?,
        quality: Int?,
    ): StreamProbeCacheKey = StreamProbeCacheKey(
        url = url,
        headerFingerprint = probeHeaderFingerprint(headers, referer),
        quality = quality,
    )

    private fun lookupProbeCache(key: StreamProbeCacheKey): StreamProbeResult? {
        val cached = streamProbeCache[key] ?: return null
        if (System.currentTimeMillis() - cached.timestampMs > PROBE_CACHE_TTL_MS) {
            streamProbeCache.remove(key, cached)
            return null
        }
        return cached.result
    }

    init {
        loadPersistedHealth()
    }

    private fun loadPersistedHealth() {
        ioSafe {
            val keys = getKeys(GHOST_SCANNER_FOLDER) ?: return@ioSafe
            for (key in keys) {
                val health = getKey<ProviderHealth>(key) ?: continue
                val isBogusZeroIoLatency = health.playbackSuccessCount == 0 && health.latencyMs in 1L..10L
                if (health.isOnline && health.statusTier != ProviderStatusTier.DEAD && !isBogusZeroIoLatency) {
                    putHealth(health.providerName, health)
                } else {
                    removeKey(key)
                }
            }
        }
    }

    fun getHealth(providerName: String): ProviderHealth? {
        return healthCache[providerName]
    }

    fun isPingableProviderUrl(url: String?): Boolean {
        val trimmed = url?.trim() ?: return false
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
        val host = runCatching { java.net.URI(trimmed).host?.lowercase() }.getOrNull()
        if (host.isNullOrBlank()) return false
        if (host in NON_PINGABLE_HOSTS) return false
        if (host.endsWith(".localhost") || host.endsWith(".local")) return false
        return true
    }

    internal fun isHosterRedundantInName(sourceHoster: String, rawName: String): Boolean {
        if (rawName.contains(sourceHoster, ignoreCase = true)) return true
        val hosterTokens = TITLE_TOKEN_REGEX.findAll(sourceHoster).map { it.value.lowercase() }.toSet()
        if (hosterTokens.isEmpty()) return true
        val nameTokens = TITLE_TOKEN_REGEX.findAll(rawName).map { it.value.lowercase() }.toSet()
        return nameTokens.containsAll(hosterTokens)
    }

    private fun hasProvenPlayback(health: ProviderHealth?): Boolean {
        if (health == null || health.playbackSuccessCount <= 0) return false
        val total = (health.playbackSuccessCount + health.playbackFailureCount).coerceAtLeast(1)
        return (health.playbackSuccessCount.toFloat() / total) >= 0.50f
    }

    private suspend fun tryCatalogApiFallback(api: MainAPI, prev: ProviderHealth?): ProviderHealth? {
        if (!api.hasMainPage || api.mainPage.isEmpty()) return null
        val first = api.mainPage.firstOrNull() ?: return null
        val pageStart = System.currentTimeMillis()
        val pageRes = kotlinx.coroutines.withTimeoutOrNull(4500L) {
            runCatching {
                api.getMainPage(
                    1,
                    com.lagradost.cloudstream3.MainPageRequest(
                        first.name,
                        first.data,
                        first.horizontalImages
                    )
                )
            }.getOrNull()
        } ?: return null
        if (pageRes.items.none { it.list.isNotEmpty() }) return null
        val latency = (System.currentTimeMillis() - pageStart).coerceAtLeast(1L)
        val tier = when {
            latency < 1200L -> ProviderStatusTier.FAST
            latency < 4500L -> ProviderStatusTier.MEDIUM
            else -> ProviderStatusTier.SLOW
        }
        val health = ProviderHealth(
            providerName = api.name,
            latencyMs = latency,
            isOnline = true,
            statusTier = tier,
            lastTestedMs = System.currentTimeMillis(),
            errorMessage = null,
            avgPlaybackStartMs = prev?.avgPlaybackStartMs ?: -1L,
            avgResolvedHeight = prev?.avgResolvedHeight ?: 0,
            playbackSuccessCount = prev?.playbackSuccessCount ?: 0,
            playbackFailureCount = prev?.playbackFailureCount ?: 0,
            camRate = prev?.camRate ?: 0f,
        )
        putHealth(api.name, health)
        runCatching { setKey(GHOST_SCANNER_FOLDER, api.name, health) }
        return health
    }

    fun recordStreamExtractionTelemetry(
        providerName: String?,
        extractedLinkCount: Int,
        maxQualityHeight: Int,
    ) {
        if (providerName.isNullOrBlank() || extractedLinkCount <= 0) return
        val prev = healthCache[providerName]
        val tier = if (prev != null && prev.isOnline && prev.statusTier == ProviderStatusTier.FAST) {
            ProviderStatusTier.FAST
        } else {
            ProviderStatusTier.MEDIUM
        }
        val seededHeight = if ((prev?.avgResolvedHeight ?: 0) > 0) {
            prev!!.avgResolvedHeight
        } else {
            maxQualityHeight.takeIf { it >= 360 } ?: 0
        }
        val updated = ProviderHealth(
            providerName = providerName,
            latencyMs = prev?.latencyMs ?: -1L,
            isOnline = true,
            statusTier = tier,
            lastTestedMs = System.currentTimeMillis(),
            errorMessage = null,
            avgPlaybackStartMs = prev?.avgPlaybackStartMs ?: -1L,
            avgResolvedHeight = seededHeight,
            playbackSuccessCount = prev?.playbackSuccessCount ?: 0,
            playbackFailureCount = prev?.playbackFailureCount ?: 0,
            camRate = prev?.camRate ?: 0f,
        )
        putHealth(providerName, updated)
        runCatching { setKey(GHOST_SCANNER_FOLDER, providerName, updated) }
    }

    fun recordStreamProbeSample(
        providerName: String?,
        streamRttMs: Long,
        qualityHeight: Int,
        isLive: Boolean,
    ) {
        if (providerName.isNullOrBlank() || !isLive || streamRttMs <= 0L) return
        val prev = healthCache[providerName]
        val nextLatency = if (prev != null && prev.latencyMs > 0L) {
            ((prev.latencyMs * 0.5) + (streamRttMs * 0.5)).toLong().coerceAtLeast(1L)
        } else {
            streamRttMs
        }
        val tier = when {
            nextLatency < 1200L -> ProviderStatusTier.FAST
            nextLatency < 4500L -> ProviderStatusTier.MEDIUM
            else -> ProviderStatusTier.SLOW
        }
        val seededHeight = if ((prev?.avgResolvedHeight ?: 0) > 0) {
            prev!!.avgResolvedHeight
        } else {
            qualityHeight.takeIf { it >= 360 } ?: 0
        }
        val updated = ProviderHealth(
            providerName = providerName,
            latencyMs = nextLatency,
            isOnline = true,
            statusTier = tier,
            lastTestedMs = System.currentTimeMillis(),
            errorMessage = null,
            avgPlaybackStartMs = prev?.avgPlaybackStartMs ?: -1L,
            avgResolvedHeight = seededHeight,
            playbackSuccessCount = prev?.playbackSuccessCount ?: 0,
            playbackFailureCount = prev?.playbackFailureCount ?: 0,
            camRate = prev?.camRate ?: 0f,
        )
        putHealth(providerName, updated)
        runCatching { setKey(GHOST_SCANNER_FOLDER, providerName, updated) }
    }

    suspend fun pingProvider(api: MainAPI): ProviderHealth = withContext(Dispatchers.IO) {
        if (!isPingableProviderUrl(api.mainUrl)) {
            return@withContext healthCache[api.name] ?: ProviderHealth(
                providerName = api.name,
                latencyMs = -1L,
                isOnline = false,
                statusTier = ProviderStatusTier.SLOW,
            )
        }
        val start = System.currentTimeMillis()
        try {
            val probeClient = getProbeClient()
            val headCode = try {
                val req = Request.Builder()
                    .url(api.mainUrl)
                    .head()
                    .header("User-Agent", USER_AGENT)
                    .build()
                probeClient.newCall(req).execute().use { it.code }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                405
            }
            val code = if (headCode in setOf(400, 403, 404, 405, 501)) {
                if (testClient != null) {
                    val getReq = Request.Builder()
                        .url(api.mainUrl)
                        .get()
                        .header("User-Agent", USER_AGENT)
                        .build()
                    probeClient.newCall(getReq).execute().use { it.code }
                } else {
                    app.get(
                        url = api.mainUrl,
                        timeout = 8L,
                    ).okhttpResponse.use { it.code }
                }
            } else {
                headCode
            }
            val latency = (System.currentTimeMillis() - start).coerceAtLeast(1L)
            val isSuccess = code in 200..399
            val isCloudflareGated = code in setOf(401, 403, 405, 429, 503)

            val prev = healthCache[api.name]
            if (!isSuccess) {
                tryCatalogApiFallback(api, prev)?.let { return@withContext it }
                if (hasProvenPlayback(prev)) {
                    val preserved = prev!!.copy(lastTestedMs = System.currentTimeMillis())
                    putHealth(api.name, preserved)
                    return@withContext preserved
                }
            }

            val isRoot404 = code == 404
            val tier = when {
                isRoot404 -> ProviderStatusTier.SLOW
                !isSuccess && !isCloudflareGated -> ProviderStatusTier.DEAD
                isCloudflareGated -> ProviderStatusTier.SLOW
                latency < 1200L -> ProviderStatusTier.FAST
                latency < 4500L -> ProviderStatusTier.MEDIUM
                else -> ProviderStatusTier.SLOW
            }

            val health = ProviderHealth(
                providerName = api.name,
                latencyMs = latency,
                isOnline = isSuccess || isCloudflareGated || isRoot404,
                statusTier = tier,
                lastTestedMs = System.currentTimeMillis(),
                errorMessage = when {
                    isRoot404 -> "Root HTTP 404"
                    isCloudflareGated -> "Cloudflare/anti-bot challenge (HTTP $code)"
                    !isSuccess -> "HTTP $code"
                    else -> null
                },
                avgPlaybackStartMs = prev?.avgPlaybackStartMs ?: -1L,
                avgResolvedHeight = prev?.avgResolvedHeight ?: 0,
                playbackSuccessCount = prev?.playbackSuccessCount ?: 0,
                playbackFailureCount = prev?.playbackFailureCount ?: 0,
                camRate = prev?.camRate ?: 0f,
            )
            putHealth(api.name, health)
            // Only persist verified online health to disk; purge dead providers immediately
            if (isSuccess) {
                runCatching { setKey(GHOST_SCANNER_FOLDER, api.name, health) }
            } else if (tier == ProviderStatusTier.DEAD && (prev?.playbackSuccessCount ?: 0) == 0) {
                runCatching { removeKey(GHOST_SCANNER_FOLDER, api.name) }
            }
            health
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val prev = healthCache[api.name]
            tryCatalogApiFallback(api, prev)?.let { return@withContext it }
            if (hasProvenPlayback(prev)) {
                val preserved = prev!!.copy(lastTestedMs = System.currentTimeMillis())
                putHealth(api.name, preserved)
                return@withContext preserved
            }
            val isTerminal = t is java.net.UnknownHostException ||
                    t is java.net.ConnectException ||
                    t is java.net.NoRouteToHostException ||
                    t is javax.net.ssl.SSLHandshakeException ||
                    t is javax.net.ssl.SSLException
            val health = ProviderHealth(
                providerName = api.name,
                latencyMs = -1L,
                isOnline = !isTerminal,
                statusTier = if (isTerminal) ProviderStatusTier.DEAD else ProviderStatusTier.SLOW,
                lastTestedMs = System.currentTimeMillis(),
                errorMessage = t.message ?: t.javaClass.simpleName,
                avgPlaybackStartMs = prev?.avgPlaybackStartMs ?: -1L,
                avgResolvedHeight = prev?.avgResolvedHeight ?: 0,
                playbackSuccessCount = prev?.playbackSuccessCount ?: 0,
                playbackFailureCount = prev?.playbackFailureCount ?: 0,
                camRate = prev?.camRate ?: 0f,
            )
            putHealth(api.name, health)
            if (isTerminal && (prev?.playbackSuccessCount ?: 0) == 0) {
                runCatching { removeKey(GHOST_SCANNER_FOLDER, api.name) }
            }
            health
        }
    }

    fun recordSearchLatency(providerName: String, latencyMs: Long, isSuccess: Boolean) {
        val existing = healthCache[providerName]
        if (!isSuccess) {
            // A search query failure is query-dependent (empty results, timeout, or rate limit for that specific query).
            // It MUST NOT mark the provider permanently DEAD or write DEAD to disk!
            if (existing != null && existing.isOnline) {
                // Keep existing online status & playback telemetry with transient miss note
                putHealth(
                    providerName,
                    existing.copy(
                        lastTestedMs = System.currentTimeMillis(),
                        errorMessage = "Transient search miss"
                    )
                )
            } else {
                putHealth(
                    providerName,
                    ProviderHealth(
                        providerName = providerName,
                        latencyMs = latencyMs,
                        isOnline = false,
                        statusTier = ProviderStatusTier.SLOW, // Treat as SLOW instead of DEAD!
                        lastTestedMs = System.currentTimeMillis(),
                        errorMessage = "Transient search miss",
                        avgPlaybackStartMs = existing?.avgPlaybackStartMs ?: -1L,
                        avgResolvedHeight = existing?.avgResolvedHeight ?: 0,
                        playbackSuccessCount = existing?.playbackSuccessCount ?: 0,
                        playbackFailureCount = existing?.playbackFailureCount ?: 0,
                        camRate = existing?.camRate ?: 0f,
                    )
                )
            }
            return
        }

        val tier = when {
            latencyMs < 1200L -> ProviderStatusTier.FAST
            latencyMs < 4500L -> ProviderStatusTier.MEDIUM
            else -> ProviderStatusTier.SLOW
        }
        val health = ProviderHealth(
            providerName = providerName,
            latencyMs = latencyMs,
            isOnline = true,
            statusTier = tier,
            lastTestedMs = System.currentTimeMillis(),
            errorMessage = null,
            avgPlaybackStartMs = existing?.avgPlaybackStartMs ?: -1L,
            avgResolvedHeight = existing?.avgResolvedHeight ?: 0,
            playbackSuccessCount = existing?.playbackSuccessCount ?: 0,
            playbackFailureCount = existing?.playbackFailureCount ?: 0,
            camRate = existing?.camRate ?: 0f,
        )
        putHealth(providerName, health)
        runCatching { setKey(GHOST_SCANNER_FOLDER, providerName, health) }
    }

    fun isLowQualityCamLabel(name: String?, url: String? = null): Boolean {
        val nameHit = !name.isNullOrBlank() && CAM_QUALITY_REGEX.containsMatchIn(name)
        val urlHit = !url.isNullOrBlank() && CAM_QUALITY_REGEX.containsMatchIn(url.substringBefore('?'))
        return nameHit || urlHit
    }

    fun isHighQualityReleaseLabel(name: String?): Boolean =
        !name.isNullOrBlank() && HIGH_QUALITY_RELEASE_REGEX.containsMatchIn(name)

    /**
     * Records real-time end-to-end playback telemetry (TTFF + rendered resolution + CAM detection)
     * across any provider without provider-specific hardcoding.
     */
    fun recordPlaybackTelemetry(
        providerName: String?,
        ttffMs: Long,
        resolvedHeight: Int,
        success: Boolean,
        isCamQuality: Boolean = false,
    ) {
        if (providerName.isNullOrBlank()) return
        val prev = healthCache[providerName]
        val now = System.currentTimeMillis()
        val sampleTtff = if (success) ttffMs.coerceIn(100L, 30_000L) else 15_000L
        val nextAvgTtff = if (prev != null && prev.avgPlaybackStartMs > 0L) {
            ((prev.avgPlaybackStartMs * 0.6) + (sampleTtff * 0.4)).toLong().coerceAtLeast(1L)
        } else {
            sampleTtff
        }

        val nextAvgHeight = when {
            resolvedHeight > 0 && prev != null && prev.avgResolvedHeight > 0 ->
                ((prev.avgResolvedHeight * 0.6) + (resolvedHeight * 0.4)).toInt()
            resolvedHeight > 0 -> resolvedHeight
            else -> prev?.avgResolvedHeight ?: 0
        }

        var nextSuccess = (prev?.playbackSuccessCount ?: 0) + if (success) 1 else 0
        var nextFailure = (prev?.playbackFailureCount ?: 0) + if (success) 0 else 1
        if (nextSuccess + nextFailure > 30) {
            nextSuccess = (nextSuccess * 0.75f).toInt()
            nextFailure = (nextFailure * 0.75f).toInt()
        }

        val nextCamRate = if (success) {
            val sampleCam = if (isCamQuality) 1f else 0f
            if (prev != null && prev.playbackSuccessCount > 0) {
                ((prev.camRate * 0.6f) + (sampleCam * 0.4f)).coerceIn(0f, 1f)
            } else {
                sampleCam
            }
        } else {
            prev?.camRate ?: 0f
        }

        val playTotal = (nextSuccess + nextFailure).coerceAtLeast(1)
        val playRate = nextSuccess.toFloat() / playTotal
        val derivedTier = when {
            nextFailure >= 3 && playRate < 0.25f -> ProviderStatusTier.DEAD
            !success && nextSuccess == 0 -> ProviderStatusTier.SLOW
            nextAvgTtff <= 3000L && playRate >= 0.6f -> ProviderStatusTier.FAST
            nextAvgTtff <= 6500L && playRate >= 0.5f -> ProviderStatusTier.MEDIUM
            else -> ProviderStatusTier.SLOW
        }

        val updated = ProviderHealth(
            providerName = providerName,
            latencyMs = prev?.latencyMs ?: -1L,
            isOnline = if (derivedTier == ProviderStatusTier.DEAD) false else (prev?.isOnline ?: success),
            statusTier = derivedTier,
            lastTestedMs = now,
            errorMessage = if (success) null else "Playback failure",
            avgPlaybackStartMs = nextAvgTtff,
            avgResolvedHeight = nextAvgHeight,
            playbackSuccessCount = nextSuccess,
            playbackFailureCount = nextFailure,
            camRate = nextCamRate,
        )
        putHealth(providerName, updated)
        if (derivedTier != ProviderStatusTier.DEAD) {
            runCatching { setKey(GHOST_SCANNER_FOLDER, providerName, updated) }
        } else {
            runCatching { removeKey(GHOST_SCANNER_FOLDER, providerName) }
        }
    }

    /**
     * Composite provider readiness score blending proven playback reliability, real TTFF,
     * resolved resolution, and CAM ratio; falls back to live search/ping latency until
     * playback samples exist for that provider.
     */
    fun computePlaybackReadinessScore(providerName: String): Int {
        val health = healthCache[providerName]
        val helperStatus = com.lagradost.cloudstream3.utils.ProviderHealthHelper.getHealth(providerName)
        if (helperStatus == com.lagradost.cloudstream3.utils.ProviderHealthHelper.HealthStatus.OFFLINE) {
            return -8_000
        }
        val playTotal = if (health != null) health.playbackSuccessCount + health.playbackFailureCount else 0
        if (health != null && playTotal > 0) {
            val playRate = health.playbackSuccessCount.toFloat() / playTotal
            if (health.playbackFailureCount >= 2 && playRate < 0.30f) {
                return -6_000 + (playRate * 1000).toInt()
            }
            var score = (playRate * 4_000).toInt()
            score += when {
                health.avgPlaybackStartMs <= 0L -> 0
                health.avgPlaybackStartMs <= 2_500L -> 2_500
                health.avgPlaybackStartMs <= 5_000L -> 1_500
                health.avgPlaybackStartMs <= 9_000L -> 500
                else -> -1_000
            }
            score += when {
                health.avgResolvedHeight >= 2160 -> 1_600
                health.avgResolvedHeight >= 1080 -> 1_200
                health.avgResolvedHeight >= 720 -> 600
                health.avgResolvedHeight in 1..719 -> -400
                else -> 0
            }
            score -= (health.camRate * 1_800).toInt()
            if (health.playbackSuccessCount >= 1 && playRate >= 0.50f) {
                score += 1_000
            }
            if (helperStatus == com.lagradost.cloudstream3.utils.ProviderHealthHelper.HealthStatus.DEGRADED) {
                score -= 1_200
            }
            return score
        }

        val coldScore = when (health?.statusTier) {
            ProviderStatusTier.FAST -> 1_400 - (health.latencyMs.coerceIn(0L, 1200L) / 4L).toInt()
            ProviderStatusTier.MEDIUM -> 800 - (health.latencyMs.coerceIn(0L, 4500L) / 15L).toInt()
            ProviderStatusTier.SLOW -> 150
            ProviderStatusTier.DEAD -> -5_000
            null -> 350
        }
        return if (helperStatus == com.lagradost.cloudstream3.utils.ProviderHealthHelper.HealthStatus.DEGRADED) {
            coldScore - 1_000
        } else {
            coldScore
        }
    }

    fun clearAllHealthForTest() {
        healthCache.clear()
        bumpHealthRevision()
        clearProbeCache()
    }

    /**
     * Clears transient search misses so that providers marked unhealthy or missing
     * in one search query automatically regenerate and get a clean slate in the next search.
     */
    fun regenerateForNewSearch() {
        healthCache.forEach { (name, health) ->
            if (health.errorMessage?.contains("search", ignoreCase = true) == true ||
                health.statusTier == ProviderStatusTier.DEAD
            ) {
                val saved = getKey<ProviderHealth>(GHOST_SCANNER_FOLDER, name)
                if (saved != null && saved.isOnline) {
                    putHealth(name, saved)
                } else if (health.errorMessage?.contains("search", ignoreCase = true) == true) {
                    removeHealth(name)
                }
            }
        }
    }

    suspend fun scanAll(
        apis: List<MainAPI>,
        onProgress: ((current: Int, total: Int, health: ProviderHealth) -> Unit)? = null
    ): Map<String, ProviderHealth> = withContext(Dispatchers.IO) {
        val semaphore = Semaphore(4)
        val completed = AtomicInteger(0)
        val total = apis.size

        apis.map { api ->
            async {
                val health = semaphore.withPermit {
                    pingProvider(api)
                }
                val count = completed.incrementAndGet()
                if (onProgress != null) {
                    withContext(Dispatchers.Main) {
                        onProgress.invoke(count, total, health)
                    }
                }
                health
            }
        }.awaitAll()

        healthCache
    }

    fun sortApis(apis: List<MainAPI>): List<MainAPI> {
        val snapshots = apis.associateWith { api ->
            val readiness = computePlaybackReadinessScore(api.name)
            val latency = healthCache[api.name]?.latencyMs?.takeIf { it >= 0L } ?: Long.MAX_VALUE
            readiness to latency
        }
        return apis.sortedWith(
            compareByDescending<MainAPI> { snapshots.getValue(it).first }
                .thenBy { snapshots.getValue(it).second }
        )
    }

    fun sortRepos(repos: List<APIRepository>): List<APIRepository> {
        val snapshots = repos.associateWith { repo ->
            val readiness = computePlaybackReadinessScore(repo.name)
            val latency = healthCache[repo.name]?.latencyMs?.takeIf { it >= 0L } ?: Long.MAX_VALUE
            readiness to latency
        }
        return repos.sortedWith(
            compareByDescending<APIRepository> { snapshots.getValue(it).first }
                .thenBy { snapshots.getValue(it).second }
        )
    }

    fun getResolutionWeight(quality: Int?): Int {
        return when (quality) {
            Qualities.P2160.value -> 8
            Qualities.P1440.value -> 7
            Qualities.P1080.value -> 6
            Qualities.P720.value -> 5
            Qualities.P480.value -> 4
            Qualities.P360.value -> 3
            Qualities.P240.value -> 2
            Qualities.P144.value -> 1
            Qualities.Unknown.value -> 4
            null -> 4
            else -> when {
                quality >= 2160 -> 8
                quality >= 1440 -> 7
                quality >= 1080 -> 6
                quality >= 720 -> 5
                quality >= 480 -> 4
                quality >= 360 -> 3
                quality >= 240 -> 2
                else -> 1
            }
        }
    }

    /**
     * Compute Composite Quality Score:
     * Score = Resolution Weight * 1000 - RTT (ms) - (HTTP Failure Penalty)
     */
    fun calculateScore(quality: Int?, rttMs: Long, isDead: Boolean, httpCode: Int): Int {
        val resolutionWeight = getResolutionWeight(quality)
        val penalty = if (isDead) HTTP_FAILURE_PENALTY else 0
        val safeRtt = if (rttMs > 0) rttMs.coerceAtMost(HARD_TIMEOUT_MS).toInt() else 1200
        return (resolutionWeight * 1000) - safeRtt - penalty
    }

    fun getProbeResult(
        url: String?,
        headers: Map<String, String>? = null,
        referer: String? = null,
        quality: Int? = null,
    ): StreamProbeResult? {
        if (url.isNullOrBlank()) return null
        val key = probeCacheKey(url, headers, referer, quality)
        lookupProbeCache(key)?.let { return it }
        // Backwards-compatible quality-less entries (seeded by URL-only callers)
        // only match when URL, headers and referer already agree.
        if (quality != null) {
            lookupProbeCache(probeCacheKey(url, headers, referer, null))?.let { return it }
        }
        // Legacy callers used putProbeResult(url, result) and expect URL-only
        // entries to be visible for headerless links, even when the link carries
        // an automatic referer. Header-bearing requests must never inherit them.
        if (headers.isNullOrEmpty()) {
            lookupProbeCache(StreamProbeCacheKey(url, headerFingerprint = "", quality = null))
                ?.let { return it }
        }
        return null
    }

    fun getProbeResult(link: ExtractorLink?): StreamProbeResult? {
        if (link == null || link.url.isBlank()) return null
        return getProbeResult(link.url, link.headers, link.referer, link.quality)
    }

    fun isDead(
        url: String?,
        headers: Map<String, String>? = null,
        referer: String? = null,
        quality: Int? = null,
    ): Boolean {
        if (url.isNullOrBlank()) return false
        return getProbeResult(url, headers, referer, quality)?.isDead == true
    }

    fun isDead(link: ExtractorLink?): Boolean {
        if (link == null) return false
        return getProbeResult(link)?.isDead == true
    }

    fun getProbeScore(link: ExtractorLink?): Int {
        if (link == null) return calculateScore(null, 0L, false, 200)
        val cached = getProbeResult(link)
        return cached?.score ?: calculateScore(link.quality, 500L, false, 200)
    }

    fun putProbeResult(
        url: String,
        result: StreamProbeResult,
        timestampMs: Long = System.currentTimeMillis(),
        headers: Map<String, String>? = null,
        referer: String? = null,
        quality: Int? = null,
    ) {
        val key = probeCacheKey(url, headers, referer, quality)
        if (streamProbeCache.size >= MAX_PROBE_CACHE_SIZE) {
            val now = System.currentTimeMillis()
            streamProbeCache.entries.removeIf { now - it.value.timestampMs > PROBE_CACHE_TTL_MS }
            if (streamProbeCache.size >= MAX_PROBE_CACHE_SIZE) {
                val oldestKey = streamProbeCache.keys.asSequence().firstOrNull()
                if (oldestKey != null) streamProbeCache.remove(oldestKey)
            }
        }
        streamProbeCache[key] = CachedStreamProbe(result, timestampMs)
    }

    fun putProbeResult(
        link: ExtractorLink,
        result: StreamProbeResult,
        timestampMs: Long = System.currentTimeMillis(),
    ) = putProbeResult(
        url = link.url,
        result = result,
        timestampMs = timestampMs,
        headers = link.headers,
        referer = link.referer,
        quality = link.quality,
    )

    fun clearProbeResult(url: String?) {
        if (url.isNullOrBlank()) return
        streamProbeCache.keys
            .filter { it.url == url }
            .forEach { streamProbeCache.remove(it) }
    }

    fun clearProbeResult(link: ExtractorLink?) {
        if (link == null || link.url.isBlank()) return
        streamProbeCache.remove(probeCacheKey(link.url, link.headers, link.referer, link.quality))
    }

    fun clearProbeCache() {
        streamProbeCache.clear()
    }

    var testClient: OkHttpClient? = null

    @Volatile
    private var cachedBaseClient: OkHttpClient? = null

    @Volatile
    private var cachedProbeClient: OkHttpClient? = null

    private fun getProbeClient(): OkHttpClient {
        testClient?.let { return it }
        return try {
            val currentBase = app.baseClient
            cachedProbeClient?.takeIf { currentBase === cachedBaseClient } ?: currentBase.newBuilder()
                .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
                .also { built ->
                    cachedBaseClient = currentBase
                    cachedProbeClient = built
                }
        } catch (_: Throwable) {
            cachedProbeClient ?: OkHttpClient.Builder()
                .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
                .also { cachedProbeClient = it }
        }
    }

    private fun isDirectMedia(url: String, contentType: String?): Boolean {
        val lowerUrl = url.substringBefore('?').lowercase()
        val lowerType = contentType?.lowercase() ?: ""
        return lowerUrl.endsWith(".mp4") || lowerUrl.endsWith(".mkv") || lowerUrl.endsWith(".webm") ||
                lowerUrl.endsWith(".avi") || lowerUrl.endsWith(".mov") ||
                lowerType.startsWith("video/") || lowerType.contains("application/octet-stream")
    }

    private fun isHls(url: String, contentType: String?): Boolean {
        val lowerUrl = url.substringBefore('?').lowercase()
        val lowerType = contentType?.lowercase() ?: ""
        return lowerUrl.endsWith(".m3u8") ||
                lowerType.contains("application/x-mpegurl") ||
                lowerType.contains("application/vnd.apple.mpegurl") ||
                lowerType.contains("audio/x-mpegurl")
    }

    fun resolveUri(base: String, ref: String): String {
        return try {
            val baseUri = java.net.URI(base)
            baseUri.resolve(ref).toString()
        } catch (_: Throwable) {
            if (ref.startsWith("http://") || ref.startsWith("https://")) {
                ref
            } else {
                val lastSlash = base.lastIndexOf('/')
                if (lastSlash != -1) base.substring(0, lastSlash + 1) + ref else ref
            }
        }
    }

    fun validateMediaBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val textHeader = String(bytes.take(128).toByteArray(), Charsets.UTF_8).lowercase().trimStart()
        if (textHeader.startsWith("<!doctype") ||
            textHeader.startsWith("<html") ||
            textHeader.startsWith("{\"error\"") ||
            textHeader.startsWith("{\"message\"")
        ) {
            return false
        }

        // MP4 / fragmented MP4: bytes 4..7 contain "ftyp" or "styp"
        if (bytes.size >= 8) {
            val boxType = String(bytes.copyOfRange(4, 8), Charsets.US_ASCII)
            if (boxType == "ftyp" || boxType == "styp" || boxType == "moov") {
                return true
            }
        }

        // MKV / WebM EBML check: starts with 0x1A, 0x45, 0xDF, 0xA3
        if (bytes.size >= 4) {
            if (bytes[0] == 0x1A.toByte() &&
                bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() &&
                bytes[3] == 0xA3.toByte()
            ) {
                return true
            }
        }

        // MPEG-TS sync byte check
        if (bytes[0] == 0x47.toByte()) {
            return true
        }

        // AVI RIFF check
        if (bytes.size >= 12 && String(bytes.copyOfRange(0, 4), Charsets.US_ASCII) == "RIFF") {
            return true
        }

        return false
    }

    private fun readUpTo(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(maxBytes)
        var offset = 0
        while (offset < maxBytes) {
            val read = stream.read(buf, offset, maxBytes - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == maxBytes) buf else buf.copyOf(offset)
    }

    fun validateHlsStream(
        url: String,
        headers: Map<String, String>,
        referer: String?,
        okClient: OkHttpClient
    ): Boolean {
        try {
            // 1. Fetch manifest body (capped at 16 KB)
            val reqBuilder = Request.Builder().url(url).get().header("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                reqBuilder.header("Referer", referer)
            }
            val bytes = okClient.newCall(reqBuilder.build()).execute().use { res ->
                if (res.code !in 200..299) {
                    return false
                }
                readUpTo(res.body.byteStream(), 16384)
            }

            if (bytes.isEmpty()) return false
            val text = String(bytes, Charsets.UTF_8).trim()
            if (!text.contains("#EXTM3U") && !text.contains("#EXT")) {
                return false
            }
            if (text.startsWith("<!DOCTYPE", ignoreCase = true) || text.startsWith("<html", ignoreCase = true) || text.startsWith("{\"error\"", ignoreCase = true)) {
                return false
            }

            var mediaPlaylistUrl = url
            var mediaPlaylistText = text

            // Master Playlist check: contains #EXT-X-STREAM-INF
            if (text.contains("#EXT-X-STREAM-INF")) {
                var bestBandwidth = -1L
                var bestUri: String? = null
                val lines = text.lines()
                for (i in lines.indices) {
                    val line = lines[i].trim()
                    if (line.startsWith("#EXT-X-STREAM-INF")) {
                        val bwMatch = HLS_BANDWIDTH_REGEX.find(line)
                        val bw = bwMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                        for (j in (i + 1) until lines.size) {
                            val nextLine = lines[j].trim()
                            if (nextLine.isNotEmpty() && !nextLine.startsWith("#")) {
                                if (bw > bestBandwidth || bestUri == null) {
                                    bestBandwidth = bw
                                    bestUri = nextLine
                                }
                                break
                            }
                        }
                    }
                }

                if (bestUri == null) return false
                mediaPlaylistUrl = resolveUri(url, bestUri)

                // Fetch media playlist (capped at 16 KB)
                val childReq = Request.Builder().url(mediaPlaylistUrl).get().header("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> childReq.header(k, v) }
                if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                    childReq.header("Referer", referer)
                }
                val childBytes = okClient.newCall(childReq.build()).execute().use { childRes ->
                    if (childRes.code !in 200..299) {
                        return false
                    }
                    readUpTo(childRes.body.byteStream(), 16384)
                }
                mediaPlaylistText = String(childBytes, Charsets.UTF_8).trim()
                if (!mediaPlaylistText.contains("#EXT")) return false
            }

            // Media Playlist check: find first segment URI after #EXTINF
            var segmentUri: String? = null
            val mediaLines = mediaPlaylistText.lines()
            for (i in mediaLines.indices) {
                val line = mediaLines[i].trim()
                if (line.startsWith("#EXTINF")) {
                    for (j in (i + 1) until mediaLines.size) {
                        val nextLine = mediaLines[j].trim()
                        if (nextLine.isNotEmpty() && !nextLine.startsWith("#")) {
                            segmentUri = nextLine
                            break
                        }
                    }
                    if (segmentUri != null) break
                }
            }

            if (segmentUri == null) return false
            val resolvedSegmentUrl = resolveUri(mediaPlaylistUrl, segmentUri)

            // Segment probe: GET with Range: bytes=0-512 (not HEAD)
            val segReq = Request.Builder()
                .url(resolvedSegmentUrl)
                .get()
                .header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-512")
            headers.forEach { (k, v) -> segReq.header(k, v) }
            if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                segReq.header("Referer", referer)
            }
            val segBytes = okClient.newCall(segReq.build()).execute().use { segRes ->
                val segCode = segRes.code
                if (segCode !in 200..206) {
                    return false
                }
                readUpTo(segRes.body.byteStream(), 512)
            }

            if (segBytes.isEmpty()) return false

            val isEncryptedHls = mediaPlaylistText.contains("#EXT-X-KEY", ignoreCase = true) &&
                !mediaPlaylistText.contains("METHOD=NONE", ignoreCase = true)
            val segPeek = String(segBytes.take(32).toByteArray(), Charsets.UTF_8).lowercase().trimStart()
            val segIsHtml = segPeek.startsWith("<!doctype") ||
                segPeek.startsWith("<html") ||
                segPeek.startsWith("{\"error\"") ||
                segPeek.startsWith("{\"message\"")

            val isTs = segBytes[0] == 0x47.toByte()
            val isId3Prefixed = segBytes.size >= 3 &&
                segBytes[0] == 0x49.toByte() &&
                segBytes[1] == 0x44.toByte() &&
                segBytes[2] == 0x33.toByte()
            val boxType = if (segBytes.size >= 8) String(segBytes.copyOfRange(4, 8), Charsets.US_ASCII) else ""
            val isFmp4 = boxType == "ftyp" || boxType == "styp" || boxType == "moof"

            return isTs || isId3Prefixed || isFmp4 || (isEncryptedHls && !segIsHtml)
        } catch (_: Throwable) {
            return false
        }
    }

    suspend fun probeUrl(link: ExtractorLink): StreamProbeResult =
        probeUrl(link.url, link.headers, link.referer, link.quality, link.source)

    suspend fun probeUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        referer: String? = null,
        quality: Int? = null,
        source: String? = null,
        client: OkHttpClient? = null,
        forceRefresh: Boolean = false,
    ): StreamProbeResult = withContext(Dispatchers.IO) {
        if (url.isBlank()) {
            return@withContext StreamProbeResult(
                url = url,
                rttMs = -1L,
                httpCode = -1,
                isDead = true,
                failurePenalty = HTTP_FAILURE_PENALTY,
                score = calculateScore(quality, -1L, true, -1)
            )
        }

        if (!forceRefresh) {
            val cached = getProbeResult(url, headers, referer, quality)
            if (cached != null) return@withContext cached
        }

        val okClient = client ?: getProbeClient()
        val startNano = System.nanoTime()

        val probeResult = try {
            val knownHls = isHls(url, null)
            val knownDirect = !knownHls && isDirectMedia(url, null)
            var code: Int
            var isDead: Boolean

            if (knownHls) {
                val hlsValid = validateHlsStream(url, headers, referer, okClient)
                if (!hlsValid) {
                    isDead = true
                    code = 415
                } else {
                    isDead = false
                    code = 200
                }
            } else if (knownDirect) {
                val getReqBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", USER_AGENT)
                    .header("Range", "bytes=0-2048")
                headers.forEach { (k, v) -> getReqBuilder.header(k, v) }
                if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                    getReqBuilder.header("Referer", referer)
                }
                val (getCode, getContentType, peekBytes) = okClient.newCall(getReqBuilder.build()).execute().use { getResponse ->
                    val bytes = try {
                        readUpTo(getResponse.body.byteStream(), 2048)
                    } catch (_: Throwable) {
                        ByteArray(0)
                    }
                    Triple(getResponse.code, getResponse.header("Content-Type")?.lowercase(), bytes)
                }
                code = getCode
                val peekText = String(peekBytes.take(256).toByteArray(), Charsets.UTF_8).lowercase().trimStart()
                val isHtmlPayload = getContentType?.contains("text/html") == true ||
                    peekText.startsWith("<!doctype") ||
                    peekText.startsWith("<html") ||
                    peekText.startsWith("{\"error\"") ||
                    peekText.startsWith("{\"message\"")

                if (code in DEAD_HTTP_CODES) {
                    isDead = true
                } else if (isHtmlPayload || peekBytes.isEmpty() || !validateMediaBytes(peekBytes)) {
                    isDead = true
                    code = 415
                } else {
                    isDead = false
                }
            } else {
                val headReqBuilder = Request.Builder().url(url).head()
                headReqBuilder.header("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> headReqBuilder.header(k, v) }
                if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                    headReqBuilder.header("Referer", referer)
                }

                val headResult = okClient.newCall(headReqBuilder.build()).execute().use { response ->
                    response.code to response.header("Content-Type")?.lowercase()
                }
                code = headResult.first
                val contentType = headResult.second

                val isHlsStream = isHls(url, contentType)
                val isDirectMediaStream = isDirectMedia(url, contentType)
                var isHtmlPayload = contentType?.contains("text/html") == true
                isDead = code in DEAD_HTTP_CODES

                if (isHlsStream && (!isDead || code == 403)) {
                    val hlsValid = validateHlsStream(url, headers, referer, okClient)
                    if (!hlsValid) {
                        isDead = true
                        code = 415
                    } else {
                        isDead = false
                        code = 200
                    }
                } else if ((!isDead && (isDirectMediaStream || isHtmlPayload || code == 405 || code == 400)) || code == 403) {
                    val getReqBuilder = Request.Builder()
                        .url(url)
                        .get()
                        .header("User-Agent", USER_AGENT)
                        .header("Range", "bytes=0-2048")
                    headers.forEach { (k, v) -> getReqBuilder.header(k, v) }
                    if (!referer.isNullOrBlank() && !headers.containsKey("referer") && !headers.containsKey("Referer")) {
                        getReqBuilder.header("Referer", referer)
                    }
                    val (getCode, getContentType, peekBytes) = okClient.newCall(getReqBuilder.build()).execute().use { getResponse ->
                        val bytes = try {
                            readUpTo(getResponse.body.byteStream(), 2048)
                        } catch (_: Throwable) {
                            ByteArray(0)
                        }
                        Triple(getResponse.code, getResponse.header("Content-Type")?.lowercase(), bytes)
                    }
                    code = getCode

                    isDead = false

                    val peekText = String(peekBytes.take(256).toByteArray(), Charsets.UTF_8).lowercase().trimStart()
                    isHtmlPayload = getContentType?.contains("text/html") == true ||
                        peekText.startsWith("<!doctype") ||
                        peekText.startsWith("<html") ||
                        peekText.startsWith("{\"error\"") ||
                        peekText.startsWith("{\"message\"")

                    if (code in DEAD_HTTP_CODES || isHtmlPayload || peekBytes.isEmpty()) {
                        isDead = true
                        if (isHtmlPayload || peekBytes.isEmpty()) code = 415
                    } else if (isDirectMediaStream) {
                        val mediaValid = validateMediaBytes(peekBytes)
                        if (!mediaValid) {
                            isDead = true
                            code = 415
                        }
                    }
                } else if (code in DEAD_HTTP_CODES) {
                    isDead = true
                }
            }

            val rttMs = ((System.nanoTime() - startNano) / 1_000_000L).coerceAtLeast(1L)
            val penalty = if (isDead) HTTP_FAILURE_PENALTY else 0
            val score = calculateScore(quality, rttMs, isDead, code)

            StreamProbeResult(
                url = url,
                rttMs = rttMs,
                httpCode = code,
                isDead = isDead,
                failurePenalty = penalty,
                score = score
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            val rttMs = ((System.nanoTime() - startNano) / 1_000_000L).coerceAtLeast(1L)
            val isTerminalNetworkFailure = e is java.net.UnknownHostException ||
                    e is java.net.ConnectException ||
                    e is java.net.NoRouteToHostException

            val isDead = isTerminalNetworkFailure
            val penalty = if (isDead) HTTP_FAILURE_PENALTY else (HTTP_FAILURE_PENALTY / 2)
            val simulatedRtt = if (isDead) 5000L else 2500L
            val simulatedCode = if (isDead) 504 else -1
            val score = calculateScore(quality, simulatedRtt, isDead, simulatedCode)

            StreamProbeResult(
                url = url,
                rttMs = -1L,
                httpCode = simulatedCode,
                isDead = isDead,
                failurePenalty = penalty,
                score = score
            )
        }

        putProbeResult(
            url = url,
            result = probeResult,
            headers = headers,
            referer = referer,
            quality = quality,
        )
        probeResult
    }

    fun probeLinkAsync(
        link: ExtractorLink,
        forceRefresh: Boolean = false,
        onComplete: ((StreamProbeResult) -> Unit)? = null
    ) {
        if (link.url.isBlank()) return
        probeScope.launch {
            probeSemaphore.withPermit {
                val res = probeUrl(
                    url = link.url,
                    headers = link.getAllHeaders(),
                    referer = link.referer,
                    quality = link.quality,
                    source = link.source,
                    forceRefresh = forceRefresh,
                )
                onComplete?.invoke(res)
            }
        }
    }

    fun rankExtractorLinks(links: List<ExtractorLink>): List<ExtractorLink> {
        val snapshots = links.associateWith { link ->
            val probe = getProbeResult(link)
            val primary = if (probe?.isDead == true) {
                -1_000_000 + probe.score
            } else if (probe != null && probe.httpCode in 200..399) {
                probe.score
            } else {
                calculateScore(link.quality, 500L, false, 200)
            }
            val rtt = probe?.rttMs?.takeIf { it >= 0L } ?: Long.MAX_VALUE
            primary to rtt
        }
        return links.sortedWith(
            compareByDescending<ExtractorLink> { snapshots.getValue(it).first }
                .thenBy { snapshots.getValue(it).second }
        )
    }

    /**
     * Extracts structured display metadata (title, quality, protocol, audio count, probe health)
     * for rendering clean source pills without inline emoji strings.
     */
    fun describeExtractorLink(link: ExtractorLink?, uri: Any? = null): SourceDisplayInfo {
        if (link == null && uri == null) {
            return SourceDisplayInfo(
                title = "Unknown Source",
                qualityTag = null,
                protocolTag = null,
                audioTrackCount = 0,
                healthTier = SourceHealthTier.UNKNOWN,
                latencyMs = null
            )
        }

        val sourceHoster = link?.source?.trim()?.takeIf { it.isNotBlank() }
        val rawName = link?.name?.trim()?.takeIf { it.isNotBlank() }
            ?: uri?.toString()?.trim()?.takeIf { it.isNotBlank() }
            ?: "Stream"

        // Prefix hoster if distinct from stream title (token-subset dedup)
        val baseTitle = if (sourceHoster != null && !isHosterRedundantInName(sourceHoster, rawName)) {
            "$sourceHoster • $rawName"
        } else {
            rawName
        }

        val qualityTag = Qualities.getStringByInt(link?.quality).trim().takeIf { it.isNotBlank() }
        val protocolTag = when {
            link?.isM3u8 == true -> "HLS"
            link?.isDash == true -> "DASH"
            else -> null
        }
        val audioTrackCount = link?.audioTracks?.size ?: 0

        // Strip trailing redundant protocol/quality tokens when they will render in dedicated pills
        var cleaned = baseTitle.trim()
        var changed = true
        val escapedQuality = qualityTag?.let { Regex.escape(it) }
        val trailingQualityRegex = escapedQuality?.let {
            Regex("""\s*(?:\[$it\]|\($it\)|$it)\s*$""", RegexOption.IGNORE_CASE)
        }
        val trailingProtocolRegex = Regex("""\s*\[(?:HLS|DASH)\]\s*$""", RegexOption.IGNORE_CASE)
        while (changed) {
            changed = false
            if (protocolTag != null) {
                val next = cleaned.replace(trailingProtocolRegex, "").trimEnd()
                if (next != cleaned) {
                    cleaned = next
                    changed = true
                }
            }
            if (trailingQualityRegex != null) {
                val next = cleaned.replace(trailingQualityRegex, "").trimEnd(' ', '-', '·', '|')
                if (next != cleaned) {
                    cleaned = next
                    changed = true
                }
            }
        }
        val cleanTitle = cleaned.ifBlank { baseTitle }

        val probe = getProbeResult(link)
        val (healthTier, latencyMs) = when {
            link?.url.isNullOrBlank() -> SourceHealthTier.UNKNOWN to null
            probe == null -> SourceHealthTier.PROBING to null
            probe.isDead -> SourceHealthTier.DEAD to null
            probe.httpCode !in 200..399 && probe.rttMs <= 0L -> SourceHealthTier.UNKNOWN to null
            probe.rttMs in 1L..599L -> SourceHealthTier.FAST to probe.rttMs
            probe.rttMs in 600L..1799L -> SourceHealthTier.GOOD to probe.rttMs
            probe.rttMs in 1800L..3499L -> SourceHealthTier.FAIR to probe.rttMs
            probe.rttMs >= 3500L -> SourceHealthTier.SLOW to probe.rttMs
            else -> SourceHealthTier.UNKNOWN to null
        }

        return SourceDisplayInfo(
            title = cleanTitle,
            qualityTag = qualityTag,
            protocolTag = protocolTag,
            audioTrackCount = audioTrackCount,
            healthTier = healthTier,
            latencyMs = latencyMs
        )
    }

    /**
     * Clean editorial plain-text source formatter for single-line contexts (toasts, TV/sheets, downloads).
     */
    fun formatExtractorLink(link: ExtractorLink?, uri: Any? = null): String {
        val info = describeExtractorLink(link, uri)
        val headline = if (info.qualityTag != null && !info.title.contains(info.qualityTag, ignoreCase = true)) {
            "${info.title} ${info.qualityTag}"
        } else {
            info.title
        }

        val metaParts = buildList {
            info.protocolTag?.let { add(it) }
            if (info.audioTrackCount > 0) {
                add("${info.audioTrackCount}\u00A0Audio")
            }
            info.healthLabel()?.let { add(it) }
        }

        return if (metaParts.isNotEmpty()) {
            "$headline · ${metaParts.joinToString(" · ")}"
        } else {
            headline
        }
    }
}
