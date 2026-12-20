package com.lagradost.cloudstream3.cast

/**
 * A MediaRouter Cast route reduced to the fields needed for ordering and de-duplication.
 * Kept separate from Android's RouteInfo so the discovery merge rules are JVM-testable.
 */
data class CastRouteEntry(
    val routeId: String,
    val name: String,
    val description: String?,
    val isRecent: Boolean = false,
)

/**
 * Pure ordering/merge rules for Google Cast route discovery.
 *
 * The router callback and the one-shot scan can deliver routes in different orders and at
 * different times. A remembered TV must stay first and a slow scan must never drop routes the
 * live callback already found.
 */
object CastDiscoveryPolicy {
    fun orderRoutes(
        routes: List<CastRouteEntry>,
        lastUsedName: String?,
        max: Int = Int.MAX_VALUE,
    ): List<CastRouteEntry> {
        val recentName = lastUsedName?.trim()?.takeIf { it.isNotEmpty() }
        val ordered = routes.map { route ->
            if (recentName != null && route.name.trim().equals(recentName, ignoreCase = true)) {
                route.copy(isRecent = true)
            } else {
                route
            }
        }.distinctBy { it.routeId }
            .sortedByDescending { it.isRecent }
        return if (max < ordered.size) ordered.take(max) else ordered
    }

    /**
     * Merges the scan result (authoritative router routes) with routes delivered asynchronously
     * by the MediaRouter callback. Router entries win field conflicts; callback-only entries are
     * preserved after them. Recent devices stay at the top regardless of source list.
     */
    fun mergeRoutes(
        routerRoutes: List<CastRouteEntry>,
        callbackRoutes: List<CastRouteEntry>,
        lastUsedName: String?,
    ): List<CastRouteEntry> {
        val recentName = lastUsedName?.trim()?.takeIf { it.isNotEmpty() }
        fun marked(route: CastRouteEntry): CastRouteEntry {
            val recent = route.isRecent ||
                (recentName != null && route.name.trim().equals(recentName, ignoreCase = true))
            return if (recent) route.copy(isRecent = true) else route
        }

        val merged = ArrayList<CastRouteEntry>(routerRoutes.size + callbackRoutes.size)
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        for (route in routerRoutes.asSequence().map(::marked) + callbackRoutes.asSequence().map(::marked)) {
            val normalizedName = route.name.trim().lowercase()
            if (!seenIds.add(route.routeId)) continue
            if (normalizedName.isNotEmpty() && !seenNames.add(normalizedName)) continue
            merged += route
        }
        return merged.sortedByDescending { it.isRecent }
    }
}
