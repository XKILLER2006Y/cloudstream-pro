package com.lagradost.cloudstream3.network

import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WebViewResolverJvmTest {

    private fun resolver() = WebViewResolver(
        interceptUrl = Regex(".*"),
        additionalUrls = emptyList(),
        userAgent = null,
        useOkhttp = true,
        script = null,
        scriptCallback = null,
        timeout = 1_000L,
    )

    private fun assertExplicitUnsupported(block: () -> Unit) {
        val error = assertFailsWith<UnsupportedOperationException> { block() }
        val message = error.message.orEmpty()
        assertTrue(message.contains("Android"), "expected Android platform message, got: $message")
        assertTrue(message.contains("JVM"), "expected JVM platform message, got: $message")
    }

    @Test
    fun interceptFailsExplicitlyOnJvm() {
        assertExplicitUnsupported {
            resolver().intercept(FakeChain())
        }
    }

    @Test
    fun urlResolutionFailsExplicitlyOnJvm() = runBlocking {
        assertExplicitUnsupported {
            runBlocking {
                resolver().resolveUsingWebView(
                    url = "https://example.com/watch",
                    referer = null,
                    method = "GET",
                    requestCallBack = { false },
                )
            }
        }
        assertExplicitUnsupported {
            runBlocking {
                resolver().resolveUsingWebView(
                    url = "https://example.com/watch",
                    referer = null,
                    headers = mapOf("Referer" to "https://example.com"),
                    method = "GET",
                    requestCallBack = { false },
                )
            }
        }
    }

    @Test
    fun invalidUrlOnJvmStillFailsExplicitlyInsteadOfReturningEmpty() = runBlocking {
        assertExplicitUnsupported {
            runBlocking {
                resolver().resolveUsingWebView(
                    url = "not a url",
                    referer = null,
                    method = "GET",
                    requestCallBack = { false },
                )
            }
        }
    }

    @Test
    fun requestResolutionFailsExplicitlyOnJvm() = runBlocking {
        val request = Request.Builder().url("https://example.com/watch").build()
        assertExplicitUnsupported {
            runBlocking {
                resolver().resolveUsingWebView(request = request, requestCallBack = { false })
            }
        }
    }

    private class FakeChain : Interceptor.Chain {
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun proceed(request: Request): Response = error("proceed must not run on JVM")
        override fun connection(): Connection? = null
        override fun call(): Call = error("call must not run on JVM")
        override fun connectTimeoutMillis(): Int = 0
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 0
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 0
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }
}
