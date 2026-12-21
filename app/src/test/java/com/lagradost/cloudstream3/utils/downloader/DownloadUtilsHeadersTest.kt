package com.lagradost.cloudstream3.utils.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadUtilsHeadersTest {

    @Test
    fun headerNormalizationIsCaseAndOrderIndependent() {
        val first = mapOf(
            "Authorization" to " Bearer token ",
            "Referer" to "https://example.com/path",
            "X-Trace" to " abc ",
        )
        val second = mapOf(
            "x-trace" to "abc",
            "referer" to "https://example.com/path",
            "authorization" to "Bearer token",
        )

        val normalized = DownloadUtils.normalizeImageHeaders(first)
        assertEquals(normalized, DownloadUtils.normalizeImageHeaders(second))
        assertEquals(listOf("authorization", "referer", "x-trace"), normalized.keys.toList())
        assertEquals("Bearer token", normalized["authorization"])
        assertEquals("abc", normalized["x-trace"])
        assertTrue(DownloadUtils.normalizeImageHeaders(null).isEmpty())
        assertEquals(
            mapOf("authorization" to "Bearer token"),
            DownloadUtils.normalizeImageHeaders(mapOf("  " to "ignored", " AUTHorization " to " Bearer token ")),
        )
    }

    @Test
    fun cacheKeyIncludesNormalizedHeaders() {
        val url = "https://cdn.example.com/poster.jpg"

        assertEquals(
            DownloadUtils.imageRequestCacheKey(url, mapOf("Authorization" to "Bearer token")),
            DownloadUtils.imageRequestCacheKey(url, mapOf("authorization" to "Bearer token")),
        )
        assertNotEquals(
            DownloadUtils.imageRequestCacheKey(url, mapOf("Authorization" to "Bearer a")),
            DownloadUtils.imageRequestCacheKey(url, mapOf("Authorization" to "Bearer b")),
        )
        assertNotEquals(
            DownloadUtils.imageRequestCacheKey(url, null),
            DownloadUtils.imageRequestCacheKey(url, mapOf("Authorization" to "Bearer a")),
        )
        assertNotEquals(
            DownloadUtils.imageRequestCacheKey(url, mapOf("Authorization" to "Bearer a")),
            DownloadUtils.imageRequestCacheKey(url, mapOf("Referer" to "Bearer a")),
        )
        assertNotEquals(
            DownloadUtils.imageRequestCacheKey(url, null),
            DownloadUtils.imageRequestCacheKey("$url?v=2", null),
        )
    }

    @Test
    fun coilNetworkHeadersCarryNormalizedCallerHeaders() {
        val headers = DownloadUtils.buildImageNetworkHeaders(
            mapOf(
                "Authorization" to " Bearer token ",
                "Referer" to "https://example.com/watch",
                "X-Trace" to " abc ",
            )
        )

        assertEquals("Bearer token", headers.get("authorization"))
        assertEquals("https://example.com/watch", headers.get("referer"))
        assertEquals("abc", headers.get("x-trace"))
        assertTrue(headers.asMap().isNotEmpty())

        val empty = DownloadUtils.buildImageNetworkHeaders(null)
        assertNull(empty.get("authorization"))
        assertTrue(empty.asMap().isEmpty())
    }
}
