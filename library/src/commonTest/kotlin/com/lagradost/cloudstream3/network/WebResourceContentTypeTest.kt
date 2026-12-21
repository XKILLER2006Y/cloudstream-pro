package com.lagradost.cloudstream3.network

import kotlin.test.Test
import kotlin.test.assertEquals

class WebResourceContentTypeTest {

    @Test
    fun missingOrBlankHeadersFallBackToOctetStream() {
        assertEquals(WebResourceContentType("application/octet-stream", null), parseWebResourceContentType(null))
        assertEquals(WebResourceContentType("application/octet-stream", null), parseWebResourceContentType(""))
        assertEquals(WebResourceContentType("application/octet-stream", null), parseWebResourceContentType("   "))
    }

    @Test
    fun mimeTypeAndCharsetAreSplitOnlyOnUnquotedSemicolons() {
        assertEquals(
            WebResourceContentType("text/html", "utf-8"),
            parseWebResourceContentType("text/html; charset=utf-8; boundary=x"),
        )
        assertEquals(
            WebResourceContentType("text/html", "utf-8"),
            parseWebResourceContentType("text/html; charset=\"utf-8\""),
        )
        assertEquals(
            WebResourceContentType("application/json", "iso-8859-1"),
            parseWebResourceContentType("application/json; boundary=\"a;b\"; charset=iso-8859-1"),
        )
        assertEquals(
            WebResourceContentType("text/plain", "UTF-8"),
            parseWebResourceContentType("text/plain; charset = UTF-8"),
        )
        assertEquals(
            WebResourceContentType("text/plain", "utf-8"),
            parseWebResourceContentType("text/plain; note=\"a\\\";b\"; charset=utf-8"),
        )
    }

    @Test
    fun malformedOrUnsafeCharsetsAreDropped() {
        assertEquals(
            WebResourceContentType("text/plain", null),
            parseWebResourceContentType("text/plain; charset=bad charset"),
        )
        assertEquals(
            WebResourceContentType("text/plain", null),
            parseWebResourceContentType("text/plain; charset="),
        )
        assertEquals(
            WebResourceContentType("text/plain", null),
            parseWebResourceContentType("text/plain; charset=\"utf-8"),
        )
        assertEquals(
            WebResourceContentType("application/octet-stream", "utf-8"),
            parseWebResourceContentType("not a mime type; charset=utf-8"),
        )
        assertEquals(
            WebResourceContentType("video/mp4", null),
            parseWebResourceContentType("video/mp4"),
        )
    }
}
