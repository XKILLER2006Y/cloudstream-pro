package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class CloudflareCookieIsolationTest {
    companion object {
        private const val URL_A = "https://cookie-a.example.com/"
        private const val URL_B = "https://cookie-b.example.com/"
        private const val COOKIE_A = "cf_clearance=cookie-a-value"
        private const val COOKIE_B = "cf_clearance=cookie-b-value"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        setCookie(URL_A, "$COOKIE_A; Path=/")
        setCookie(URL_B, "$COOKIE_B; Path=/")
    }

    @After
    fun tearDown() {
        clearHost(URL_A)
        clearHost(URL_B)
        awaitCookieAbsent(URL_A, "cf_clearance")
        awaitCookieAbsent(URL_B, "cf_clearance")
    }

    @Test
    fun constructingCloudflareKillerDoesNotWipeCookies() {
        CloudflareKiller()

        assertTrue(getCookie(URL_A).orEmpty().contains(COOKIE_A))
        assertTrue(getCookie(URL_B).orEmpty().contains(COOKIE_B))
    }

    @Test
    fun hostScopedClearOnlyExpiresChallengedHost() {
        instrumentation.runOnMainSync {
            CloudflareKiller().clearHostCookies(URL_A)
        }

        awaitCookieAbsent(URL_A, "cf_clearance")
        assertFalse(getCookie(URL_A).orEmpty().contains("cf_clearance"))
        assertTrue(getCookie(URL_B).orEmpty().contains(COOKIE_B))
    }

    private fun setCookie(url: String, value: String) {
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(url, value) { latch.countDown() }
        }
        assertTrue("setCookie timed out for $url", latch.await(5, TimeUnit.SECONDS))
    }

    private fun getCookie(url: String): String? {
        var result: String? = null
        instrumentation.runOnMainSync {
            result = CookieManager.getInstance().getCookie(url)
        }
        return result
    }

    private fun clearHost(url: String) {
        instrumentation.runOnMainSync {
            CloudflareKiller().clearHostCookies(url)
        }
    }

    private fun awaitCookieAbsent(url: String, name: String) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (!getCookie(url).orEmpty().contains(name)) return
            Thread.sleep(50)
        }
        assertFalse("Cookie $name still present for $url", getCookie(url).orEmpty().contains(name))
    }
}
