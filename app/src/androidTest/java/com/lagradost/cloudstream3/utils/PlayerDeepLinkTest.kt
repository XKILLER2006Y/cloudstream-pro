package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerDeepLinkTest {

    @Test
    fun opaqueUriIsRejectedInsteadOfCrashing() {
        // "cloudstreamplayer:x" is opaque; Uri.getQueryParameter throws on it.
        assertNull(parsePlayerDeepLink("cloudstreamplayer:x"))
    }

    @Test
    fun pathOnlyUriIsRejected() {
        assertNull(parsePlayerDeepLink("cloudstreamplayer:/x"))
    }

    @Test
    fun emptyAuthorityIsRejected() {
        assertNull(parsePlayerDeepLink("cloudstreamplayer://"))
    }

    @Test
    fun encodedUrlIsDecoded() {
        val link = parsePlayerDeepLink("cloudstreamplayer://https%3A%2F%2Fexample.com%2Fvideo.mp4")
        assertEquals("https://example.com/video.mp4", link?.url)
        assertNull(link?.name)
    }

    @Test
    fun nameQueryIsReturned() {
        val link = parsePlayerDeepLink(
            "cloudstreamplayer://https%3A%2F%2Fexample.com%2Fv.mp4?name=Episode%201"
        )
        assertEquals("https://example.com/v.mp4", link?.url)
        assertEquals("Episode 1", link?.name)
    }

    @Test
    fun malformedPercentEscapeFallsBackToRawAuthority() {
        val link = parsePlayerDeepLink("cloudstreamplayer://https%3A%2F%2Fbad%ZZ")
        assertEquals("https%3A%2F%2Fbad%ZZ", link?.url)
    }
}
