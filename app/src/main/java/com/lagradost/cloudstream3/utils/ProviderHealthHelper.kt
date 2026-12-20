package com.lagradost.cloudstream3.utils

import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.ProviderStatusTier
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import androidx.core.graphics.toColorInt

object ProviderHealthHelper {
    enum class HealthStatus {
        ONLINE,    // 🟢 >= 60% success rate or FAST/MEDIUM tier
        DEGRADED,  // 🟡 20% to 59% success rate or SLOW tier
        OFFLINE,   // 🔴 < 20% success rate or DEAD tier
        UNKNOWN    // No data yet
    }

    private class HealthRecord(
        var searchSuccesses: Int = 0,
        var searchFailures: Int = 0,
        var playbackSuccesses: Int = 0,
        var playbackFailures: Int = 0,
        @Volatile var lastSearchSession: Int = 0,
        @Volatile var lastUpdatedMs: Long = System.currentTimeMillis()
    )

    private val healthMap = ConcurrentHashMap<String, HealthRecord>()
    private val searchSessionCounter = AtomicInteger(1)
    private val localHealthRevision = AtomicLong(0)

    /** Combined revision for local health records and persisted GhostScanner health. */
    fun getHealthRevision(): Long {
        return localHealthRevision.get() + GhostScanner.healthRevision.value
    }

    private data class LabelCacheKey(
        val apiName: String?,
        val displayName: String?,
        val detailed: Boolean,
        val prefix: String,
        val revision: Long,
    )

    private val labelCache = object : LinkedHashMap<LabelCacheKey, CharSequence>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<LabelCacheKey, CharSequence>?
        ): Boolean = size > 64
    }

    /**
     * Called whenever a new search query begins.
     * Applies exponential decay to historical search failures rather than wiping them.
     * Historical playback failures are NEVER erased across search sessions.
     */
    fun onNewSearchStarted() {
        val newSession = searchSessionCounter.incrementAndGet()
        val now = System.currentTimeMillis()
        healthMap.forEach { (_, record) ->
            synchronized(record) {
                // Decay transient search failures by 0.75 across search sessions; do NOT wipe
                record.searchFailures = (record.searchFailures * 0.75).toInt()
                record.lastSearchSession = newSession
                record.lastUpdatedMs = now
            }
        }
        localHealthRevision.incrementAndGet()
    }

    fun recordResult(apiName: String?, success: Boolean, isPlayback: Boolean = false) {
        if (apiName.isNullOrBlank()) return
        val currentSession = searchSessionCounter.get()
        val record = healthMap.getOrPut(apiName) {
            HealthRecord(lastSearchSession = currentSession)
        }

        synchronized(record) {
            record.lastSearchSession = currentSession
            record.lastUpdatedMs = System.currentTimeMillis()

            if (isPlayback) {
                if (success) {
                    record.playbackSuccesses++
                } else {
                    record.playbackFailures++
                }
                // Rolling window for playback attempts (max 20) with exponential decay
                val playTotal = record.playbackSuccesses + record.playbackFailures
                if (playTotal > 20) {
                    record.playbackSuccesses = (record.playbackSuccesses * 0.75).toInt()
                    record.playbackFailures = (record.playbackFailures * 0.75).toInt()
                }
            } else {
                if (success) {
                    record.searchSuccesses++
                } else {
                    record.searchFailures++
                }
                // Rolling window for search attempts (max 20) with exponential decay
                val searchTotal = record.searchSuccesses + record.searchFailures
                if (searchTotal > 20) {
                    record.searchSuccesses = (record.searchSuccesses * 0.75).toInt()
                    record.searchFailures = (record.searchFailures * 0.75).toInt()
                }
            }
        }
        // Failure count is NOT erased to 0 on success. Historical playback failures persist.
        localHealthRevision.incrementAndGet()
    }

    fun getHealth(apiName: String?): HealthStatus {
        if (apiName.isNullOrBlank()) return HealthStatus.UNKNOWN
        val record = healthMap[apiName]
        if (record != null) {
            val playSucc: Int
            val playFail: Int
            val succ: Int
            val fail: Int
            synchronized(record) {
                playSucc = record.playbackSuccesses
                playFail = record.playbackFailures
                succ = record.searchSuccesses + record.playbackSuccesses
                fail = record.searchFailures + record.playbackFailures
            }
            val playTotal = playSucc + playFail

            // Decoupled Playback Health Gate:
            // If playbackFailures >= 3 and playback success rate is below 30%,
            // force status to DEGRADED (🟡) or OFFLINE (🔴) regardless of search API speed!
            if (playFail >= 3) {
                val playRate = if (playTotal > 0) playSucc.toFloat() / playTotal else 0f
                if (playRate < 0.30f) {
                    return if (playSucc == 0 || playRate < 0.15f) HealthStatus.OFFLINE else HealthStatus.DEGRADED
                }
            }

            val total = succ + fail
            if (total >= 2) {
                val rate = succ.toFloat() / total
                return when {
                    rate >= 0.50f -> HealthStatus.ONLINE
                    rate >= 0.20f -> HealthStatus.DEGRADED
                    else -> HealthStatus.OFFLINE
                }
            } else if (succ > 0) {
                return HealthStatus.ONLINE
            }
        }
        // Fallback to GhostScanner's persisted or active provider health cache
        val ghost = GhostScanner.getHealth(apiName)
        if (ghost != null) {
            if (!ghost.isOnline || ghost.statusTier == ProviderStatusTier.DEAD) {
                return HealthStatus.OFFLINE
            }
            return when (ghost.statusTier) {
                ProviderStatusTier.FAST, ProviderStatusTier.MEDIUM -> HealthStatus.ONLINE
                ProviderStatusTier.SLOW -> HealthStatus.DEGRADED
                ProviderStatusTier.DEAD -> HealthStatus.OFFLINE
            }
        }
        return HealthStatus.UNKNOWN
    }

    fun isHealthy(apiName: String?): Boolean {
        return getHealth(apiName) != HealthStatus.OFFLINE
    }

    fun getHealthBadge(apiName: String?): String {
        return when (getHealth(apiName)) {
            HealthStatus.ONLINE -> "🟢"
            HealthStatus.DEGRADED -> "🟡"
            HealthStatus.OFFLINE -> "🔴"
            HealthStatus.UNKNOWN -> ""
        }
    }

    fun getDetailedHealthBadge(apiName: String?): String {
        if (apiName.isNullOrBlank()) return ""
        val ghost = GhostScanner.getHealth(apiName)
        if (ghost != null) {
            val playTotal = ghost.playbackSuccessCount + ghost.playbackFailureCount
            if (playTotal > 0) {
                val playRate = ghost.playbackSuccessCount.toFloat() / playTotal
                if (getHealth(apiName) == HealthStatus.OFFLINE || (ghost.playbackFailureCount >= 2 && playRate < 0.30f)) {
                    return "🔴"
                }
                val secLabel = if (ghost.avgPlaybackStartMs > 0L) {
                    String.format(Locale.US, "%.1fs", ghost.avgPlaybackStartMs / 1000.0)
                } else {
                    ""
                }
                val resLabel = when {
                    ghost.avgResolvedHeight >= 2160 -> "4K"
                    ghost.avgResolvedHeight >= 1080 -> "1080p"
                    ghost.avgResolvedHeight >= 720 -> "720p"
                    ghost.avgResolvedHeight > 0 -> "${ghost.avgResolvedHeight}p"
                    else -> ""
                }
                val metric = listOf(secLabel, resLabel).filter { it.isNotBlank() }.joinToString(" • ")
                val isFastHd = ghost.avgPlaybackStartMs in 1L..3_500L &&
                    playRate >= 0.60f &&
                    (ghost.avgResolvedHeight == 0 || ghost.avgResolvedHeight >= 720)
                val isHealthyPlay = playRate >= 0.50f && ghost.avgPlaybackStartMs <= 7_000L
                return when {
                    isFastHd && metric.isNotBlank() -> "⚡ $metric 🟢"
                    isFastHd -> "⚡ 🟢"
                    isHealthyPlay && metric.isNotBlank() -> "$metric 🟢"
                    metric.isNotBlank() -> "$metric 🟡"
                    else -> getHealthBadge(apiName)
                }
            }
            if (ghost.latencyMs > 0 && ghost.isOnline) {
                return when (ghost.statusTier) {
                    ProviderStatusTier.FAST -> "⚡ ${ghost.latencyMs}ms 🟢"
                    ProviderStatusTier.MEDIUM -> "${ghost.latencyMs}ms 🟢"
                    ProviderStatusTier.SLOW -> "${ghost.latencyMs}ms 🟡"
                    ProviderStatusTier.DEAD -> "${ghost.latencyMs}ms 🔴"
                }
            }
        }
        return getHealthBadge(apiName)
    }

    fun getFormattedProviderName(apiName: String?, detailed: Boolean = false): String {
        if (apiName.isNullOrBlank()) return ""
        val badge = if (detailed) getDetailedHealthBadge(apiName) else getHealthBadge(apiName)
        return if (badge.isNotBlank()) "$apiName $badge" else apiName
    }

    private fun statusDotColor(status: HealthStatus): Int? = when (status) {
        HealthStatus.ONLINE -> "#34D399".toColorInt()
        HealthStatus.DEGRADED -> "#FBBF24".toColorInt()
        HealthStatus.OFFLINE -> "#F87171".toColorInt()
        HealthStatus.UNKNOWN -> null
    }

    /**
     * Clean editorial status badge using a subtle colored vector dot (no structural emojis)
     * plus optional latency/resolution telemetry.
     */
    fun formatCleanBadge(apiName: String?, detailed: Boolean = false): CharSequence {
        if (apiName.isNullOrBlank()) return ""
        var resolvedStatus = getHealth(apiName)
        var metricText = ""

        if (detailed) {
            val ghost = GhostScanner.getHealth(apiName)
            if (ghost != null) {
                val playTotal = ghost.playbackSuccessCount + ghost.playbackFailureCount
                if (playTotal > 0) {
                    val playRate = ghost.playbackSuccessCount.toFloat() / playTotal
                    if (resolvedStatus == HealthStatus.OFFLINE || (ghost.playbackFailureCount >= 2 && playRate < 0.30f)) {
                        resolvedStatus = HealthStatus.OFFLINE
                    } else {
                        val secLabel = if (ghost.avgPlaybackStartMs > 0L) {
                            String.format(Locale.US, "%.1fs", ghost.avgPlaybackStartMs / 1000.0)
                        } else {
                            ""
                        }
                        val resLabel = when {
                            ghost.avgResolvedHeight >= 2160 -> "4K"
                            ghost.avgResolvedHeight >= 1080 -> "1080p"
                            ghost.avgResolvedHeight >= 720 -> "720p"
                            ghost.avgResolvedHeight > 0 -> "${ghost.avgResolvedHeight}p"
                            else -> ""
                        }
                        metricText = listOf(secLabel, resLabel).filter { it.isNotBlank() }.joinToString(" · ")
                        val isHealthyPlay = playRate >= 0.50f && ghost.avgPlaybackStartMs <= 7_000L
                        resolvedStatus = if (isHealthyPlay) HealthStatus.ONLINE else HealthStatus.DEGRADED
                    }
                } else if (ghost.latencyMs > 0 && ghost.isOnline) {
                    metricText = "${ghost.latencyMs}ms"
                    resolvedStatus = when (ghost.statusTier) {
                        ProviderStatusTier.FAST, ProviderStatusTier.MEDIUM -> HealthStatus.ONLINE
                        ProviderStatusTier.SLOW -> HealthStatus.DEGRADED
                        ProviderStatusTier.DEAD -> HealthStatus.OFFLINE
                    }
                }
            }
        }

        val dotColor = statusDotColor(resolvedStatus) ?: return metricText
        val sb = SpannableStringBuilder()
        sb.append("●")
        sb.setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(0.68f), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (metricText.isNotBlank()) {
            sb.append(" ").append(metricText)
        }
        return sb
    }

    fun formatProviderLabel(
        apiName: String?,
        displayName: String? = apiName,
        detailed: Boolean = false,
        prefix: String = "",
    ): CharSequence {
        val base = displayName ?: apiName ?: return ""
        val key = LabelCacheKey(
            apiName = apiName,
            displayName = displayName,
            detailed = detailed,
            prefix = prefix,
            revision = getHealthRevision(),
        )
        synchronized(labelCache) {
            labelCache[key]?.let { return it }
        }
        val badge = formatCleanBadge(apiName, detailed = detailed)
        val sb = SpannableStringBuilder()
        if (prefix.isNotBlank()) sb.append(prefix)
        sb.append(base)
        if (badge.isNotEmpty()) {
            sb.append("  ").append(badge)
        }
        val result: CharSequence = sb
        synchronized(labelCache) {
            labelCache[key] = result
        }
        return result
    }

    fun recordResponse(apiName: String?, latencyMs: Long, success: Boolean) {
        if (apiName.isNullOrBlank()) return
        recordResult(apiName, success)
        GhostScanner.recordSearchLatency(apiName, latencyMs, success)
    }

    private val activeProbes = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val lastProbeTime = ConcurrentHashMap<String, Long>()

    private fun hasProvenPlayback(apiName: String): Boolean {
        val record = healthMap[apiName]
        val hasLocalPlayback = record != null && synchronized(record) {
            record.playbackSuccesses > 0 && record.playbackSuccesses >= record.playbackFailures
        }
        if (hasLocalPlayback) return true
        return GhostScanner.getHealth(apiName)?.let {
            it.playbackSuccessCount > 0 && it.playbackSuccessCount >= it.playbackFailureCount
        } == true
    }

    /**
     * Viewport-scoped lazy micro-probing: probes visible/candidate HTTP providers
     * with bounded concurrency and a 60-second cooldown cache so list updates stay responsive.
     * Fires onUpdate on Dispatchers.Main throttled during the batch and once on completion.
     */
    fun probeViewportProviders(
        apis: List<MainAPI>,
        limit: Int = 18,
        forceRefresh: Boolean = false,
        onUpdate: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        val now = System.currentTimeMillis()
        val targets = apis
            .filter { api ->
                val isPingable = GhostScanner.isPingableProviderUrl(api.mainUrl)
                val last = lastProbeTime[api.name] ?: 0L
                isPingable && (forceRefresh || now - last > 60_000L) && !activeProbes.contains(api.name)
            }
            .take(limit)

        if (targets.isEmpty()) {
            onComplete?.invoke()
            return
        }

        targets.forEach { activeProbes.add(it.name) }
        val semaphore = Semaphore(4)
        val lastNotifyMs = AtomicLong(0L)

        ioSafe {
            try {
                targets.map { api ->
                    async {
                        try {
                            semaphore.withPermit {
                                val health = GhostScanner.pingProvider(api)
                                if (health.isOnline || !hasProvenPlayback(api.name)) {
                                    recordResult(api.name, health.isOnline)
                                }
                                lastProbeTime[api.name] = System.currentTimeMillis()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            lastProbeTime[api.name] = System.currentTimeMillis()
                        } finally {
                            activeProbes.remove(api.name)
                        }
                        if (onUpdate != null) {
                            val tNow = System.currentTimeMillis()
                            val prev = lastNotifyMs.get()
                            if (tNow - prev >= 300L && lastNotifyMs.compareAndSet(prev, tNow)) {
                                withContext(Dispatchers.Main) {
                                    onUpdate.invoke()
                                }
                            }
                        }
                    }
                }.awaitAll()
            } finally {
                if (onUpdate != null || onComplete != null) {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                        onUpdate?.invoke()
                        onComplete?.invoke()
                    }
                }
            }
        }
    }

    fun clear() {
        healthMap.clear()
        activeProbes.clear()
        lastProbeTime.clear()
        localHealthRevision.incrementAndGet()
    }
}
