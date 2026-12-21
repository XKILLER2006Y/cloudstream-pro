package com.lagradost.cloudstream3.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebViewSupportTest {

    @Test
    fun onlyGetRequestsAreProxiedThroughOkHttp() {
        assertTrue(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = "GET"))
        assertTrue(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = "get"))
        assertTrue(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = " Get "))
        assertFalse(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = "POST"))
        assertFalse(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = "HEAD"))
        assertFalse(shouldProxyWebViewRequestWithOkHttp(useOkhttp = true, method = null))
        assertFalse(shouldProxyWebViewRequestWithOkHttp(useOkhttp = false, method = "GET"))
    }

    @Test
    fun scriptRunsOnlyOncePerResolution() {
        val gate = WebViewScriptGate()
        assertTrue(gate.claimExecution())
        assertFalse(gate.claimExecution())
        assertFalse(gate.claimExecution())
    }

    @Test
    fun scriptResultIsDeliveredAtMostOnce() {
        val gate = WebViewScriptGate()
        val delivered = mutableListOf<String>()

        assertTrue(gate.deliverResultOnce("first") { delivered += it })
        assertFalse(gate.deliverResultOnce("second") { delivered += it })
        assertFalse(gate.deliverResultOnce("third") { delivered += it })
        assertEquals(listOf("first"), delivered)
    }

    @Test
    fun executionAndCallbackGatesAreIndependent() {
        val gate = WebViewScriptGate()
        assertTrue(gate.deliverResultOnce("value") {})
        assertTrue(gate.claimExecution())
        assertFalse(gate.claimCallback())
    }
}
