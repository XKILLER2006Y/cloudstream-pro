package com.lagradost.cloudstream3.ui

/**
 * Pure bookkeeping rules for the on-disk homepage cache in [APIRepository].
 *
 * The cache is excluded from backups and cloud sync, so it must also stay bounded and self-prune
 * locally instead of growing for the lifetime of the install.
 */
internal object HomeCachePolicy {
    const val MAX_DISK_ENTRIES = 64

    /**
     * Returns disk keys that should be deleted.
     *
     * [entries] maps a disk key to the unix timestamp (seconds) when it was cached. Entries older
     * than [ttlSeconds] are expired; if the surviving entries still exceed [maxEntries], the
     * oldest ones are dropped so the cache stays bounded.
     */
    fun keysToPrune(
        entries: List<Pair<String, Long>>,
        nowSeconds: Long,
        ttlSeconds: Long,
        maxEntries: Int = MAX_DISK_ENTRIES,
    ): List<String> {
        if (entries.isEmpty()) return emptyList()
        val result = ArrayList<String>(entries.size)
        val live = ArrayList<Pair<String, Long>>(entries.size)
        for (entry in entries) {
            val age = nowSeconds - entry.second
            if (ttlSeconds <= 0L || age >= ttlSeconds) {
                result.add(entry.first)
            } else {
                live.add(entry)
            }
        }
        val limit = maxEntries.coerceAtLeast(0)
        if (live.size > limit) {
            live.sortBy { it.second }
            val overflow = live.size - limit
            for (index in 0 until overflow) {
                result.add(live[index].first)
            }
        }
        return result
    }
}
