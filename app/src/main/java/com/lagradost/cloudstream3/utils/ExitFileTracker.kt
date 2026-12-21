package com.lagradost.cloudstream3.utils

/**
 * Thread-safe tracker for temporary files that should be removed when the activity exits.
 *
 * Persistence is injected so the tracker can be unit tested without Android. Every read-modify-
 * write happens under [lock], paths are only removed from persistence after a successful delete,
 * and failed deletions remain persisted for a later cleanup attempt.
 */
internal class ExitFileTracker(
    private val load: () -> Set<String>,
    private val save: (Set<String>) -> Unit,
    private val delete: (String) -> Boolean,
) {
    private val lock = Any()

    fun register(path: String) {
        synchronized(lock) {
            val current = load()
            if (path !in current) {
                save(current + path)
            }
        }
    }

    fun pending(): Set<String> = synchronized(lock) { load() }

    fun cleanupBestEffort(): Set<String> = synchronized(lock) {
        val snapshot = load()
        for (path in snapshot) {
            val deleted = try {
                delete(path)
            } catch (_: Throwable) {
                false
            }
            if (deleted) {
                val current = load()
                if (path in current) {
                    save(current - path)
                }
            }
        }
        load()
    }
}
