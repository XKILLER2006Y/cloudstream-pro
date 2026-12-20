package com.lagradost.cloudstream3.utils

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastHelperAwaitTest {

    @Test
    fun `null pending result invokes failure callback immediately`() {
        var calls = 0
        var failed: Boolean? = null
        CastHelper.awaitLinks(pending = null, timeoutMs = 100L) { isFailure ->
            calls++
            failed = isFailure
        }
        assertEquals(1, calls)
        assertEquals(true, failed)
    }

    @Test
    fun `callback bridge returns an immediate result without cancelling`() = runBlocking {
        var cancelled = 0
        val result = CastHelper.awaitCallbackOrTimeout<Int>(
            timeoutMs = 1_000L,
            register = { onResult -> onResult(42) },
            cancel = { cancelled++ },
        )
        assertEquals(42, result)
        assertEquals(0, cancelled)
    }

    @Test
    fun `callback bridge treats a callback null result as completion`() = runBlocking {
        var cancelled = 0
        val result = CastHelper.awaitCallbackOrTimeout<Int>(
            timeoutMs = 1_000L,
            register = { onResult -> onResult(null) },
            cancel = { cancelled++ },
        )
        assertNull(result)
        assertEquals(0, cancelled)
    }

    @Test
    fun `callback bridge times out late callback is ignored and pending request is cancelled`() = runBlocking {
        var lateCallback: ((Int?) -> Unit)? = null
        var cancelled = 0
        val startedAt = System.currentTimeMillis()
        val result = CastHelper.awaitCallbackOrTimeout<Int>(
            timeoutMs = 40L,
            register = { onResult -> lateCallback = onResult },
            cancel = { cancelled++ },
        )
        val elapsed = System.currentTimeMillis() - startedAt
        assertNull(result)
        assertEquals(1, cancelled)
        assertTrue("timeout took ${elapsed}ms", elapsed < 1_000L)

        // The GMS callback can still arrive after the timeout; it must not throw or retry.
        lateCallback?.invoke(7)
        assertEquals(1, cancelled)
    }

    @Test
    fun `cancelling the awaiting coroutine cancels the pending request`() = runBlocking {
        var cancelled = 0
        val job = launch {
            CastHelper.awaitCallbackOrTimeout<Int>(
                timeoutMs = 10_000L,
                register = { },
                cancel = { cancelled++ },
            )
        }
        delay(30L)
        job.cancel()
        job.join()
        assertEquals(1, cancelled)
    }
}
