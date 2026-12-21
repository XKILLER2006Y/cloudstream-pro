package com.lagradost.cloudstream3

import kotlin.time.Clock

/**
 * Small insertion-ordered LRU cache used by [MainAPI.getTracker] so long sessions
 * cannot retain every AniList search response forever.
 *
 * Not thread-safe by itself; [MainAPI] guards it with its cache lock.
 */
internal class AniTrackerCache(
    private val maxSize: Int = DEFAULT_MAX_SIZE,
    private val ttlMs: Long? = DEFAULT_TTL_MS,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private data class Entry(
        val value: AniSearch,
        val storedAt: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()

    init {
        require(maxSize > 0) { "maxSize must be positive" }
    }

    val size: Int get() = entries.size

    fun get(key: String): AniSearch? {
        val entry = entries.remove(key) ?: return null
        if (isExpired(entry)) return null
        // Re-insert to mark the entry as most recently used.
        entries[key] = entry
        return entry.value
    }

    fun put(key: String, value: AniSearch) {
        entries.remove(key)
        entries[key] = Entry(value, now())
        while (entries.size > maxSize) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    fun clear() {
        entries.clear()
    }

    private fun isExpired(entry: Entry): Boolean {
        val ttl = ttlMs ?: return false
        if (ttl <= 0L) return false
        return now() - entry.storedAt >= ttl
    }

    companion object {
        const val DEFAULT_MAX_SIZE = 64
        const val DEFAULT_TTL_MS = 6L * 60L * 60L * 1000L
    }
}
