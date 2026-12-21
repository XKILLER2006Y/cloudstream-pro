package com.lagradost.cloudstream3.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

class LifecycleSecurityHelpersTest {

    @Test
    fun readBoundedTextAcceptsTheLimitAndRejectsOversizedInput() {
        assertEquals("hello", readBoundedText(ByteArrayInputStream("hello".toByteArray()), 5))
        try {
            readBoundedText(ByteArrayInputStream("hello!".toByteArray()), 5)
            fail("Expected oversized input to be rejected")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("limit"))
        }
    }

    @Test
    fun ownerScopedSlotOnlyServesAndClearsItsOwner() {
        val firstOwner = Any()
        val secondOwner = Any()
        val slot = OwnerScopedSlot<Any, String>()

        slot.bind(firstOwner, "first")
        assertEquals("first", slot.valueFor(firstOwner))
        assertNull(slot.valueFor(secondOwner))
        assertFalse(slot.setPending(secondOwner) { fail("wrong owner callback") })

        var granted = false
        assertTrue(slot.setPending(firstOwner) { granted = it })
        assertTrue(slot.hasPendingFor(firstOwner))
        assertFalse(slot.hasPendingFor(secondOwner))
        val callback = slot.consumePending(firstOwner)
        assertTrue(callback != null)
        callback?.invoke(true)
        assertTrue(granted)
        assertNull(slot.consumePending(firstOwner))

        assertFalse(slot.clearIfOwner(secondOwner))
        assertEquals("first", slot.valueFor(firstOwner))
        assertTrue(slot.clearIfOwner(firstOwner))
        assertNull(slot.valueFor(firstOwner))
        assertFalse(slot.hasPendingFor(firstOwner))
    }

    @Test
    fun withContextClassLoaderRestoresOnSuccessAndFailure() {
        val thread = Thread.currentThread()
        val original = thread.contextClassLoader
        val replacement = java.net.URLClassLoader(emptyArray(), original)

        val value = withContextClassLoader(replacement) {
            assertSame(replacement, thread.contextClassLoader)
            "ok"
        }
        assertEquals("ok", value)
        assertSame(original, thread.contextClassLoader)

        try {
            withContextClassLoader(replacement) {
                assertSame(replacement, thread.contextClassLoader)
                throw IllegalStateException("boom")
            }
            fail("Expected the block failure to propagate")
        } catch (_: IllegalStateException) {
            // expected
        }
        assertSame(original, thread.contextClassLoader)
    }

    @Test
    fun runCleanupSafelyLogsFailuresButPreservesCancellation() = runBlocking {
        var ran = false
        runCleanupSafely(onError = { fail("unexpected error: $it") }) {
            ran = true
        }
        assertTrue(ran)

        var reported: Throwable? = null
        runCleanupSafely(onError = { reported = it }) {
            throw IllegalStateException("cleanup failed")
        }
        assertTrue(reported is IllegalStateException)

        var cancelledReported = false
        val thrown = try {
            runCleanupSafely(onError = { cancelledReported = true }) {
                throw CancellationException("cancelled")
            }
            null
        } catch (error: CancellationException) {
            error
        }
        assertTrue(thrown is CancellationException)
        assertFalse(cancelledReported)
    }

    @Test
    fun miUiDetectorTimesOutAHangingProcess() {
        val hanging = HangingProcess(finish = false, value = "MIUI")
        val startedAt = System.nanoTime()
        val result = MiUiDetector.detect(
            timeoutMs = 50,
            startProcess = { hanging },
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

        assertFalse(result)
        assertTrue(hanging.destroyed || hanging.destroyForciblyCalled)
        assertTrue("detect blocked for $elapsedMs ms", elapsedMs < 2_000)
    }

    @Test
    fun miUiDetectorReadsACompletedProperty() {
        val finished = HangingProcess(finish = true, value = "V14.0.1\n")
        val property = MiUiDetector.readProperty(
            propName = MiUiDetector.MIUI_PROPERTY,
            timeoutMs = 1_000,
            startProcess = { finished },
        )
        assertEquals("V14.0.1", property)
        assertTrue(
            MiUiDetector.detect(
                timeoutMs = 1_000,
                startProcess = { HangingProcess(finish = true, value = "V14.0.1\n") },
            )
        )
    }

    private class HangingProcess(
        private val finish: Boolean,
        value: String,
    ) : Process() {
        private val input = ByteArrayInputStream(value.toByteArray())
        private val output = ByteArrayOutputStream()

        @Volatile
        var destroyForciblyCalled = false

        @Volatile
        var destroyed = false

        override fun getOutputStream(): OutputStream = output
        override fun getInputStream(): InputStream = input
        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            if (!finish) {
                while (true) {
                    Thread.sleep(10)
                }
            }
            return 0
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean = finish

        override fun exitValue(): Int {
            if (!finish) throw IllegalThreadStateException("still running")
            return 0
        }

        override fun destroy() {
            destroyed = true
        }

        override fun destroyForcibly(): Process {
            destroyForciblyCalled = true
            return this
        }

        override fun isAlive(): Boolean = !finish
    }
}
