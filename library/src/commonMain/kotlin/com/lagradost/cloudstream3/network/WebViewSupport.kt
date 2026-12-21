package com.lagradost.cloudstream3.network

import kotlinx.atomicfu.atomic

/**
 * Only GET requests can be safely proxied through the OkHttp client: a
 * `WebResourceRequest` does not expose a request body, so replacing a POST
 * would send an empty body. Other methods fall through to the WebView.
 */
internal fun shouldProxyWebViewRequestWithOkHttp(
    useOkhttp: Boolean,
    method: String?,
): Boolean = useOkhttp && method?.trim()?.equals("GET", ignoreCase = true) == true

/**
 * Runs a custom script once per resolution and delivers its result callback at
 * most once, even when the WebView reports the page or callback more than once.
 */
internal class WebViewScriptGate {
    private val executed = atomic(false)
    private val callbackDelivered = atomic(false)

    /** Returns true only for the first caller. */
    fun claimExecution(): Boolean = executed.compareAndSet(false, true)

    /** Returns true only for the first caller. */
    fun claimCallback(): Boolean = callbackDelivered.compareAndSet(false, true)

    /** Invokes [deliver] on the first call and ignores every later call. */
    fun deliverResultOnce(result: String, deliver: (String) -> Unit): Boolean {
        if (!claimCallback()) return false
        deliver(result)
        return true
    }
}
