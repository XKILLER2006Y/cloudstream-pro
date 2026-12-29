package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.StreamProbeResult
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ProviderHealthHelper

/**
 * Pure provider/stream aggregation helpers for the in-player All Extensions page.
 * Android provider discovery stays in GeneratorPlayer; this file holds the testable policy.
 */
object AllExtensionsHelper {
    data class ProviderDescriptor(
        val apiName: String,
        val supportedTypes: Set<TvType>,
        val healthStatus: ProviderHealthHelper.HealthStatus,
        val readinessScore: Int,
        val isPingable: Boolean,
    )

    data class ProviderEntry<T>(
        val api: T,
        val descriptor: ProviderDescriptor,
    )

    /**
     * Keeps enabled providers that support the current title type and are not marked OFFLINE.
     * UNKNOWN health remains eligible. Healthy providers and pingable hosts are ordered first,
     * then playback readiness score descending.
     */
    fun <T> selectAndOrderCandidates(
        entries: List<ProviderEntry<T>>,
        currentApiName: String?,
        requiredType: TvType,
    ): List<T> {
        return entries
            .filter { entry ->
                val info = entry.descriptor
                info.apiName != currentApiName &&
                    info.supportedTypes.contains(requiredType) &&
                    info.healthStatus != ProviderHealthHelper.HealthStatus.OFFLINE
            }
            .sortedWith(
                compareByDescending<ProviderEntry<T>> {
                    when (it.descriptor.healthStatus) {
                        ProviderHealthHelper.HealthStatus.ONLINE -> 2
                        ProviderHealthHelper.HealthStatus.DEGRADED -> 1
                        ProviderHealthHelper.HealthStatus.UNKNOWN -> 0
                        ProviderHealthHelper.HealthStatus.OFFLINE -> -1
                    }
                }
                    .thenByDescending { it.descriptor.isPingable }
                    .thenByDescending { it.descriptor.readinessScore }
                    .thenBy { it.descriptor.apiName }
            )
            .map { it.api }
    }

    /** Production adapter that builds descriptors from the live MainAPI list. */
    fun candidateProviders(
        apis: List<MainAPI>,
        currentApiName: String?,
        requiredType: TvType,
    ): List<MainAPI> {
        val entries = apis.map { api ->
            ProviderEntry(
                api = api,
                descriptor = ProviderDescriptor(
                    apiName = api.name,
                    supportedTypes = api.supportedTypes,
                    healthStatus = ProviderHealthHelper.getHealth(api.name),
                    readinessScore = GhostScanner.computePlaybackReadinessScore(api.name),
                    isPingable = GhostScanner.isPingableProviderUrl(api.mainUrl),
                )
            )
        }
        return selectAndOrderCandidates(entries, currentApiName, requiredType)
    }

    data class StreamCandidate(
        val link: ExtractorLink,
        val providerApiName: String,
        val providerDisplayName: String = providerApiName,
        val isCurrentProvider: Boolean = false,
        val providerHealthy: Boolean = true,
        val probe: StreamProbeResult? = null,
    )

    data class AggregatedStream(
        val link: ExtractorLink,
        val providerApiName: String,
        val providerDisplayName: String,
        val isCurrentProvider: Boolean = false,
    )

    /**
     * Bounds provider aggregation parallelism to the device memory tier's search budget so
     * the All Extensions page scales with available RAM without unbounded fan-out.
     */
    fun resolveProviderConcurrency(searchConcurrency: Int): Int {
        return searchConcurrency.coerceIn(4, 8)
    }

    private data class DedupeKey(val url: String, val quality: Int)

    private fun hasValidProbe(probe: StreamProbeResult?): Boolean {
        return probe != null && !probe.isDead && probe.rttMs >= 0L
    }

    private fun isBetterRepresentative(
        candidate: StreamCandidate,
        existing: StreamCandidate,
    ): Boolean {
        if (candidate.isCurrentProvider != existing.isCurrentProvider) {
            return candidate.isCurrentProvider
        }
        if (candidate.providerHealthy != existing.providerHealthy) {
            return candidate.providerHealthy
        }
        val candidateProbe = hasValidProbe(candidate.probe)
        val existingProbe = hasValidProbe(existing.probe)
        if (candidateProbe != existingProbe) {
            return candidateProbe
        }
        return false
    }

    /**
     * Collapses identical stream URL+quality pairs. Distinct URLs never merge.
     * Among duplicates, the current/first healthy provider with a valid probe result wins.
     */
    fun dedupeStreams(candidates: List<StreamCandidate>): List<AggregatedStream> {
        val merged = LinkedHashMap<DedupeKey, StreamCandidate>()
        for (candidate in candidates) {
            val key = DedupeKey(candidate.link.url.trim(), candidate.link.quality)
            val existing = merged[key]
            if (existing == null || isBetterRepresentative(candidate, existing)) {
                merged[key] = candidate
            }
        }
        return merged.values.map { candidate ->
            AggregatedStream(
                link = candidate.link,
                providerApiName = candidate.providerApiName,
                providerDisplayName = candidate.providerDisplayName,
                isCurrentProvider = candidate.isCurrentProvider,
            )
        }
    }
}
