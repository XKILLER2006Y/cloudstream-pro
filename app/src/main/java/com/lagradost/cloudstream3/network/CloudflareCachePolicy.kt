package com.lagradost.cloudstream3.network

/**
 * Bounded lifetime rules for per-host Cloudflare bypass state and single-flight solves.
 * Mirrors [DdosGuardFlightPolicy] in DdosGuardPolicy.kt so the two plugin-facing interceptors
 * expire and evict host state identically.
 */
internal object CloudflareCachePolicy {
    const val MAX_HOST_FLIGHTS = 64
    const val FLIGHT_TTL_MS = 5 * 60_000L
    const val MAX_HOST_ENTRIES = MAX_HOST_FLIGHTS
    const val ENTRY_TTL_MS = FLIGHT_TTL_MS

    data class HostEntry(
        val host: String,
        val createdAtMs: Long,
        val lastUsedAtMs: Long,
    )

    fun effectiveActivityMs(createdAtMs: Long, lastUsedAtMs: Long): Long =
        maxOf(createdAtMs, lastUsedAtMs)

    fun isExpired(
        createdAtMs: Long,
        lastUsedAtMs: Long,
        nowMs: Long,
        ttlMs: Long = ENTRY_TTL_MS,
    ): Boolean = nowMs - effectiveActivityMs(createdAtMs, lastUsedAtMs) >= ttlMs

    /** Hosts to evict: all expired entries plus least-recently-used overflow above [maxEntries]. */
    fun evictionVictims(
        entries: List<HostEntry>,
        nowMs: Long,
        maxEntries: Int = MAX_HOST_ENTRIES,
        ttlMs: Long = ENTRY_TTL_MS,
    ): List<String> {
        val expired = entries.filter {
            isExpired(it.createdAtMs, it.lastUsedAtMs, nowMs, ttlMs)
        }
        val active = entries
            .filterNot {
                isExpired(it.createdAtMs, it.lastUsedAtMs, nowMs, ttlMs)
            }
            .sortedBy { effectiveActivityMs(it.createdAtMs, it.lastUsedAtMs) }
        val overflow = (active.size - maxEntries).coerceAtLeast(0)
        return (expired.map { it.host } + active.take(overflow).map { it.host }).distinct()
    }
}
