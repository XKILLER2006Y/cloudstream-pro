package com.lagradost.cloudstream3.network

import androidx.annotation.AnyThread
import com.lagradost.cloudstream3.app
import com.lagradost.nicehttp.cookies
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * @param alwaysBypass will pre-emptively fetch ddos guard cookies if true.
 * If false it will only try to get cookies when a request returns 403
 * */
// As seen in https://github.com/anime-dl/anime-downloader/blob/master/anime_downloader/sites/erairaws.py
@AnyThread
class DdosGuardKiller(private val alwaysBypass: Boolean) : Interceptor {
    val savedCookiesMap = ConcurrentHashMap<String, Map<String, String>>()

    private class Flight(
        val createdAtMs: Long,
        @Volatile var lastUsedAtMs: Long,
        val deferred: CompletableDeferred<Map<String, String>>,
    )

    private val flights = ConcurrentHashMap<String, Flight>()
    private val flightsLock = Any()
    private val bypassPathFlight = AtomicReference<CompletableDeferred<String?>?>(null)

    @Volatile
    private var ddosBypassPath: String? = null

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (alwaysBypass) {
            return runBlocking(Dispatchers.IO) { bypassDdosGuard(chain, request) }
        }

        val host = request.url.host
        val cachedCookies = savedCookiesMap[host]
        val initialRequest = if (!cachedCookies.isNullOrEmpty()) {
            val headers = getHeaders(request.headers.toMap(), cachedCookies + request.cookies)
            request.newBuilder().headers(headers).build()
        } else {
            request
        }

        val response = chain.proceed(initialRequest)
        if (response.code != 403) return response
        response.close()
        if (cachedCookies != null) {
            savedCookiesMap.remove(host, cachedCookies)
        } else {
            savedCookiesMap.remove(host)
        }
        return runBlocking(Dispatchers.IO) { bypassDdosGuard(chain, request) }
    }

    private suspend fun bypassDdosGuard(chain: Interceptor.Chain, request: Request): Response {
        val host = request.url.host
        val cookies = savedCookiesMap[host] ?: fetchBypassCookiesSingleFlight(host, request)
        val headers = getHeaders(request.headers.toMap(), cookies + request.cookies)
        val res = chain.proceed(
            request.newBuilder()
                .headers(headers)
                .build()
        )
        if (res.code == 403) {
            savedCookiesMap.remove(host)
        }
        return res
    }

    /**
     * One network bypass per host at a time without holding a lock across the request: the first
     * caller owns a [CompletableDeferred], concurrent callers await it, and the map entry expires
     * and is evicted according to [DdosGuardFlightPolicy].
     */
    private suspend fun fetchBypassCookiesSingleFlight(
        host: String,
        request: Request,
    ): Map<String, String> {
        val now = System.currentTimeMillis()
        val flight: Flight
        val owner: Boolean
        synchronized(flightsLock) {
            pruneFlightsLocked(now)
            val existing = flights[host]
            if (existing != null &&
                !DdosGuardFlightPolicy.isExpired(existing.createdAtMs, existing.lastUsedAtMs, now)
            ) {
                existing.lastUsedAtMs = now
                flight = existing
                owner = false
            } else {
                val created = Flight(now, now, CompletableDeferred())
                flights[host] = created
                flight = created
                owner = true
            }
        }

        if (!owner) return flight.deferred.await()

        return try {
            val result = try {
                fetchBypassCookies(host, request)
            } catch (ce: CancellationException) {
                flight.deferred.completeExceptionally(ce)
                throw ce
            } catch (_: Throwable) {
                emptyMap()
            }
            flight.deferred.complete(result)
            result
        } finally {
            synchronized(flightsLock) {
                if (flights[host] === flight) {
                    flights.remove(host)
                }
            }
        }
    }

    private fun pruneFlightsLocked(nowMs: Long) {
        val victims = DdosGuardFlightPolicy.evictionVictims(
            flights.map { (host, flight) ->
                DdosGuardFlightPolicy.HostFlight(host, flight.createdAtMs, flight.lastUsedAtMs)
            },
            nowMs,
        )
        victims.forEach { flights.remove(it) }
    }

    private suspend fun fetchBypassCookies(host: String, request: Request): Map<String, String> {
        val path = resolveBypassPath() ?: return emptyMap()
        val bypassUrl = request.url.scheme + "://" + host + path
        return try {
            val resp = app.get(bypassUrl)
            resp.okhttpResponse.use {
                resp.cookies.also { fetchedCookies ->
                    if (fetchedCookies.isNotEmpty()) {
                        savedCookiesMap[host] = fetchedCookies
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    /** Single-flight check.js fetch; no lock is held while the network request runs. */
    private suspend fun resolveBypassPath(): String? {
        ddosBypassPath?.let { return it }
        while (true) {
            val existing = bypassPathFlight.get()
            if (existing != null) return existing.await()
            val flight = CompletableDeferred<String?>()
            if (!bypassPathFlight.compareAndSet(null, flight)) continue
            try {
                val result = try {
                    Regex("'(.*?)'").find(
                        app.get(
                            "https://check.ddos-guard.net/check.js"
                        ).text
                    )?.groupValues?.getOrNull(1)?.also { ddosBypassPath = it }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                flight.complete(result)
                return result
            } catch (ce: CancellationException) {
                flight.completeExceptionally(ce)
                throw ce
            } finally {
                bypassPathFlight.compareAndSet(flight, null)
            }
        }
    }
}
