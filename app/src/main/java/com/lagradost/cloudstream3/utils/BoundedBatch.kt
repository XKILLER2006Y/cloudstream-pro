package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.mvvm.logError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Runs [transform] over [items] with at most [concurrency] in flight, returning results in the
 * original input order. A failing item yields null without cancelling the other items;
 * cancellation is always rethrown.
 */
suspend fun <T, R> mapBoundedOrdered(
    items: List<T>,
    concurrency: Int,
    transform: suspend (T) -> R,
): List<R?> = coroutineScope {
    if (items.isEmpty()) return@coroutineScope emptyList()
    val semaphore = Semaphore(concurrency.coerceAtLeast(1))
    items.map { item ->
        async {
            semaphore.withPermit {
                try {
                    transform(item)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    logError(t)
                    null
                }
            }
        }
    }.awaitAll()
}
