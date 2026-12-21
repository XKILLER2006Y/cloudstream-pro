package com.lagradost.cloudstream3.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class BoundedBatchTest {

    @Test
    fun mapBoundedOrdered_preservesInputOrderWhileCappingConcurrency() = runBlocking {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val items = (1..9).toList()

        val results = mapBoundedOrdered(items, concurrency = 3) { item ->
            val current = active.incrementAndGet()
            maxActive.updateAndGet { maxOf(it, current) }
            try {
                // Reverse delays so completion order differs from input order.
                delay((10 - item) * 5L)
                item * 10
            } finally {
                active.decrementAndGet()
            }
        }

        assertEquals(items.map { it * 10 }, results)
        assertEquals(3, maxActive.get())
    }

    @Test
    fun mapBoundedOrdered_isolatesItemFailures() = runBlocking {
        val results = mapBoundedOrdered(listOf(1, 2, 3, 4), concurrency = 2) { item ->
            if (item == 2) error("boom $item")
            item * 2
        }

        assertEquals(listOf(2, null, 6, 8), results)
    }

    @Test
    fun mapBoundedOrdered_returnsEmptyForEmptyInput() = runBlocking {
        assertEquals(emptyList<Int>(), mapBoundedOrdered(emptyList<Int>(), 3) { it })
    }

    @Test
    fun mapBoundedOrdered_rethrowsCancellation() = runBlocking {
        val cancelled = runCatching {
            mapBoundedOrdered(listOf(1), concurrency = 1) {
                throw CancellationException("stop")
            }
        }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }

    @Test
    fun mapBoundedOrdered_cancelsInFlightWorkers() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            mapBoundedOrdered(listOf(1, 2), concurrency = 2) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test
    fun mapBoundedOrdered_doesNotConvertCancellationToNull() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val deferred = async {
            mapBoundedOrdered(listOf(1), concurrency = 1) {
                started.complete(Unit)
                delay(10_000)
                1
            }
        }
        started.await()
        deferred.cancel()
        try {
            deferred.await()
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            // expected
        }
    }
}
