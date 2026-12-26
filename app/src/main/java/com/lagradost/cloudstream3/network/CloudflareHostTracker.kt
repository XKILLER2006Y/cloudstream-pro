package com.lagradost.cloudstream3.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded per-host cookie cache and single-flight coordination for CloudflareKiller.
 * Deliberately free of Android dependencies so expiry, eviction and cancellation semantics
 * can be exercised from JVM unit tests with an injectable clock and solver.
 */
internal class CloudflareHostTracker(
    private val savedCookies: ConcurrentHashMap<String, Map<String, String>> = ConcurrentHashMap(),
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = CloudflareCachePolicy.MAX_HOST_ENTRIES,
    private val ttlMs: Long = CloudflareCachePolicy.ENTRY_TTL_MS,
) {
    private class SavedRecord(
        val createdAtMs: Long,
        var lastUsedAtMs: Long,
    )

    private class Flight(
        val createdAtMs: Long,
        @Volatile var lastUsedAtMs: Long,
        val deferred: CompletableDeferred<Map<String, String>?>,
    )

    private val lock = Any()
    private val savedMeta = HashMap<String, SavedRecord>()
    private val flights = HashMap<String, Flight>()

    fun getSavedCookies(host: String): Map<String, String>? = synchronized(lock) {
        val now = nowMs()
        pruneSavedLocked(now)
        val cookies = savedCookies[host] ?: return@synchronized null
        savedMeta[host]?.lastUsedAtMs = now
        cookies
    }

    fun putSavedCookies(host: String, cookies: Map<String, String>) {
        synchronized(lock) {
            val now = nowMs()
            pruneSavedLocked(now)
            savedCookies[host] = cookies
            savedMeta[host] = SavedRecord(now, now)
            pruneSavedLocked(now)
        }
    }

    fun removeSavedCookies(host: String, expected: Map<String, String>? = null) {
        synchronized(lock) {
            if (expected == null) {
                savedCookies.remove(host)
                savedMeta.remove(host)
            } else if (savedCookies.remove(host, expected)) {
                savedMeta.remove(host)
            }
        }
    }

    /**
     * Returns cached cookies for [host] or coordinates one [solver] invocation per host.
     * Waiters await the owner's deferred; the owner's cancellation completes it exceptionally
     * so waiters do not hang. [forceRefresh] drops cached cookies and replaces any in-flight
     * entry, and the old owner's cleanup uses an identity check so it cannot evict the new one.
     */
    suspend fun resolve(
        host: String,
        forceRefresh: Boolean = false,
        solver: suspend () -> Map<String, String>?,
    ): Map<String, String>? {
        val now = nowMs()
        val flight: Flight
        val owner: Boolean
        synchronized(lock) {
            pruneFlightsLocked(now)
            pruneSavedLocked(now)
            if (forceRefresh) {
                savedCookies.remove(host)
                savedMeta.remove(host)
            } else {
                val cached = savedCookies[host]
                if (cached != null) {
                    savedMeta[host]?.lastUsedAtMs = now
                    return cached
                }
            }
            val existing = flights[host]
            if (!forceRefresh &&
                existing != null &&
                !CloudflareCachePolicy.isExpired(existing.createdAtMs, existing.lastUsedAtMs, now, ttlMs)
            ) {
                existing.lastUsedAtMs = now
                flight = existing
                owner = false
            } else {
                if (existing != null) existing.deferred.complete(null)
                val created = Flight(now, now, CompletableDeferred())
                flights[host] = created
                flight = created
                owner = true
            }
        }

        if (!owner) return flight.deferred.await()

        return try {
            val result = try {
                solver()
            } catch (ce: CancellationException) {
                flight.deferred.completeExceptionally(ce)
                throw ce
            } catch (_: Throwable) {
                null
            }
            synchronized(lock) {
                if (flights[host] === flight) {
                    flights.remove(host)
                    if (result != null) {
                        val nowAfter = nowMs()
                        savedCookies[host] = result
                        savedMeta[host] = SavedRecord(nowAfter, nowAfter)
                        pruneSavedLocked(nowAfter)
                    }
                }
            }
            flight.deferred.complete(result)
            result
        } finally {
            synchronized(lock) {
                if (flights[host] === flight) {
                    flights.remove(host)
                }
            }
        }
    }

    internal fun activeFlightCount(): Int = synchronized(lock) { flights.size }

    private fun pruneSavedLocked(now: Long) {
        val cookies = savedCookies
        val currentKeys = cookies.keys.toList()
        savedMeta.keys.retainAll(currentKeys.toSet())
        currentKeys.forEach { host ->
            if (!savedMeta.containsKey(host)) {
                // Direct writes to the public savedCookies map still age and count toward the cap.
                savedMeta[host] = SavedRecord(now, now)
            }
        }
        val victims = CloudflareCachePolicy.evictionVictims(
            savedMeta.map { (host, record) ->
                CloudflareCachePolicy.HostEntry(host, record.createdAtMs, record.lastUsedAtMs)
            },
            now,
            maxEntries,
            ttlMs,
        )
        victims.forEach { host ->
            cookies.remove(host)
            savedMeta.remove(host)
        }
    }

    private fun pruneFlightsLocked(now: Long) {
        val victims = CloudflareCachePolicy.evictionVictims(
            flights.map { (host, flight) ->
                CloudflareCachePolicy.HostEntry(host, flight.createdAtMs, flight.lastUsedAtMs)
            },
            now,
            maxEntries,
            ttlMs,
        )
        victims.forEach { host ->
            flights.remove(host)?.let { flight ->
                flight.deferred.complete(null)
            }
        }
    }
}
