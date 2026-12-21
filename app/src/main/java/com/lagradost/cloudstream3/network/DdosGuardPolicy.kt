package com.lagradost.cloudstream3.network

/**
 * Bounded lifetime rules for per-host DDoS-Guard bypass flights. Flights are single-flight
 * coordination entries, not mutexes held across the network call, so stale or abandoned entries
 * must expire and the map must stay bounded even if many hosts are contacted.
 */
internal object DdosGuardFlightPolicy {
    const val MAX_HOST_FLIGHTS = 64
    const val FLIGHT_TTL_MS = 5 * 60_000L

    data class HostFlight(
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
        ttlMs: Long = FLIGHT_TTL_MS,
    ): Boolean = nowMs - effectiveActivityMs(createdAtMs, lastUsedAtMs) >= ttlMs

    /** Hosts to evict: all expired entries plus least-recently-used overflow above [maxEntries]. */
    fun evictionVictims(
        flights: List<HostFlight>,
        nowMs: Long,
        maxEntries: Int = MAX_HOST_FLIGHTS,
    ): List<String> {
        val expired = flights.filter {
            isExpired(it.createdAtMs, it.lastUsedAtMs, nowMs)
        }
        val active = flights
            .filterNot {
                isExpired(it.createdAtMs, it.lastUsedAtMs, nowMs)
            }
            .sortedBy { effectiveActivityMs(it.createdAtMs, it.lastUsedAtMs) }
        val overflow = (active.size - maxEntries).coerceAtLeast(0)
        return (expired.map { it.host } + active.take(overflow).map { it.host }).distinct()
    }
}
