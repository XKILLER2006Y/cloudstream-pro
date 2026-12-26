package com.lagradost.cloudstream3.network

import android.util.Log
import android.webkit.CookieManager
import androidx.annotation.AnyThread
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.nicehttp.cookies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap

@AnyThread
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        private val ERROR_CODES = listOf(403, 503)
        private val CLOUDFLARE_SERVERS = listOf("cloudflare-nginx", "cloudflare")
        fun parseCookieMap(cookie: String): Map<String, String> {
            return cookie.split(";").associate {
                val split = it.split("=", limit = 2)
                (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
            }.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        }
    }

    val savedCookies = ConcurrentHashMap<String, Map<String, String>>()

    private val hostTracker = CloudflareHostTracker(savedCookies)

    /**
     * Gets the headers with cookies, webview user agent included!
     * */
    fun getCookieHeaders(url: String): Headers {
        val userAgentHeaders = WebViewResolver.webViewUserAgent?.let {
            mapOf("user-agent" to it)
        } ?: emptyMap()

        val host = url.toHttpUrlOrNull()?.host
        return getHeaders(userAgentHeaders, host?.let { hostTracker.getSavedCookies(it) } ?: emptyMap())
    }

    override fun intercept(chain: Interceptor.Chain): Response = runBlocking(Dispatchers.IO) {
        val request = chain.request()

        when (val cookies = hostTracker.getSavedCookies(request.url.host)) {
            null -> {
                val response = chain.proceed(request)
                if (!(response.header("Server") in CLOUDFLARE_SERVERS && response.code in ERROR_CODES)) {
                    return@runBlocking response
                } else if (chain.call().isCanceled() || WebViewSearchGuard.isBulkSearchActive()) {
                    return@runBlocking response
                } else {
                    response.close()
                    bypassCloudflare(chain, request)?.let {
                        Log.d(TAG, "Succeeded bypassing cloudflare: ${request.url}")
                        return@runBlocking it
                    }
                }
            }
            else -> {
                val response = proceed(chain, request, cookies)
                if (response.header("Server") in CLOUDFLARE_SERVERS && response.code in ERROR_CODES) {
                    if (chain.call().isCanceled() || WebViewSearchGuard.isBulkSearchActive()) {
                        return@runBlocking response
                    }
                    response.close()
                    hostTracker.removeSavedCookies(request.url.host, cookies)
                    bypassCloudflare(chain, request, forceWebView = true)?.let {
                        Log.d(TAG, "Succeeded refreshing expired cloudflare cookies: ${request.url}")
                        return@runBlocking it
                    }
                } else {
                    return@runBlocking response
                }
            }
        }

        debugWarning({ true }) { "Failed cloudflare at: ${request.url}" }
        return@runBlocking chain.proceed(request)
    }

    private fun getWebViewCookie(url: String): String? {
        return safe {
            CookieManager.getInstance()?.getCookie(url)
        }
    }

    /**
     * Expires only the cookies currently visible for [url]'s host. getCookie() exposes
     * name/value pairs without Domain or Path attributes, so this is best-effort scoped
     * cleanup; a failed clear leaves a stale-cookie retry for this host, never a global wipe.
     */
    internal fun clearHostCookies(url: String) {
        safe {
            val cookieManager = CookieManager.getInstance()
            val existing = cookieManager.getCookie(url) ?: return@safe
            val names = parseCookieMap(existing).keys
            if (names.isEmpty()) return@safe
            val parsed = url.toHttpUrlOrNull() ?: return@safe
            val originRoot = "${parsed.scheme}://${parsed.host}/"
            names.forEach { name ->
                val expired = "$name=; Max-Age=0; Path=/"
                cookieManager.setCookie(url, expired)
                if (originRoot != url) {
                    cookieManager.setCookie(originRoot, expired)
                }
            }
        }
    }

    /**
     * Returns true if the cf cookies were successfully fetched from the CookieManager
     * Also saves the cookies.
     * */
    private fun trySolveWithSavedCookies(request: Request): Boolean {
        // Not sure if this takes expiration into account
        return getWebViewCookie(request.url.toString())?.let { cookie ->
            cookie.contains("cf_clearance").also { solved ->
                if (solved) hostTracker.putSavedCookies(request.url.host, parseCookieMap(cookie))
            }
        } ?: false
    }

    private fun proceed(chain: Interceptor.Chain, request: Request, cookies: Map<String, String>): Response {
        val userAgentMap = WebViewResolver.getWebViewUserAgent()?.let {
            mapOf("user-agent" to it)
        } ?: emptyMap()

        val filteredHeaders = request.headers.toMap().filterKeys { !it.equals("user-agent", ignoreCase = true) }
        val headers =
            getHeaders(filteredHeaders + userAgentMap, cookies + request.cookies)
        return chain.proceed(
            request.newBuilder()
                .headers(headers)
                .build()
        )
    }

    private suspend fun bypassCloudflare(
        chain: Interceptor.Chain,
        request: Request,
        forceWebView: Boolean = false
    ): Response? {
        if (chain.call().isCanceled()) return null
        val host = request.url.host
        val url = request.url.toString()

        val cookies = hostTracker.resolve(host, forceRefresh = forceWebView) {
            if (!forceWebView) {
                hostTracker.getSavedCookies(host)?.let { return@resolve it }
            }
            if (chain.call().isCanceled() || WebViewSearchGuard.isBulkSearchActive()) {
                Log.d(TAG, "Skipping interactive cloudflare WebView during canceled/bulk search: ${request.url}")
                return@resolve null
            }
            if (forceWebView || !trySolveWithSavedCookies(request)) {
                Log.d(TAG, "Loading webview to solve cloudflare for ${request.url}")
                clearHostCookies(url)
                WebViewResolver(
                    // Never exit based on url
                    Regex(".^"),
                    // Cloudflare needs default user agent
                    userAgent = null,
                    // Cannot use okhttp (i think intercepting cookies fails which causes the issues)
                    useOkhttp = false,
                    // Match every url for the requestCallBack
                    additionalUrls = listOf(Regex(".")),
                    timeout = 20_000L
                ).resolveUsingWebView(
                    url
                ) {
                    trySolveWithSavedCookies(request)
                }
            }
            hostTracker.getSavedCookies(host)
        } ?: return null

        if (chain.call().isCanceled()) return null
        return proceed(chain, request, cookies)
    }
}
