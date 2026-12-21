package com.lagradost.cloudstream3.network

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * JVM/desktop counterpart of the Android WebView resolver.
 *
 * There is no WebView implementation on this target, so resolution cannot run
 * and would otherwise report a successful empty result. Every resolution entry
 * point fails explicitly instead of silently returning no request. Intercepting
 * requests without a WebView is equally unsupported because it would skip the
 * captcha/script work the caller configured this resolver for.
 *
 * @param interceptUrl will stop the WebView when reaching this url.
 * @param additionalUrls this will make resolveUsingWebView also return all other requests matching the list of Regex.
 * @param userAgent if null then will use the default user agent
 * @param useOkhttp will try to use the okhttp client as much as possible, but this might cause some requests to fail. Disable for cloudflare.
 * @param script pass custom js to execute
 * @param scriptCallback will be called with the result from custom js
 * @param timeout close webview after timeout
 * */
actual class WebViewResolver actual constructor(
    interceptUrl: Regex,
    additionalUrls: List<Regex>,
    userAgent: String?,
    useOkhttp: Boolean,
    script: String?,
    scriptCallback: ((String) -> Unit)?,
    timeout: Long
) :
    Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response = unsupportedWebView()

    actual companion object {
        actual val DEFAULT_TIMEOUT = 60_000L
        actual var webViewUserAgent: String? = null
    }

    /**
     * JVM/desktop has no WebView; URL resolution fails with
     * [UnsupportedOperationException] rather than returning an empty result.
     */
    actual suspend fun resolveUsingWebView(
        url: String,
        referer: String?,
        method: String,
        requestCallBack: (Request) -> Boolean,
    ): Pair<Request?, List<Request>> = unsupportedWebView()

    /**
     * JVM/desktop has no WebView; URL resolution fails with
     * [UnsupportedOperationException] rather than returning an empty result,
     * including when the URL itself cannot be parsed into an HTTP request.
     */
    actual suspend fun resolveUsingWebView(
        url: String,
        referer: String?,
        headers: Map<String, String>,
        method: String,
        requestCallBack: (Request) -> Boolean
    ): Pair<Request?, List<Request>> = unsupportedWebView()

    /**
     * JVM/desktop has no WebView; request resolution fails with
     * [UnsupportedOperationException] rather than returning an empty result.
     */
    actual suspend fun resolveUsingWebView(
        request: Request,
        requestCallBack: (Request) -> Boolean
    ): Pair<Request?, List<Request>> = unsupportedWebView()
}

private const val JVM_WEBVIEW_UNSUPPORTED_MESSAGE =
    "WebViewResolver is only supported on Android; no WebView implementation is available on JVM/desktop"

private fun unsupportedWebView(): Nothing =
    throw UnsupportedOperationException(JVM_WEBVIEW_UNSUPPORTED_MESSAGE)
