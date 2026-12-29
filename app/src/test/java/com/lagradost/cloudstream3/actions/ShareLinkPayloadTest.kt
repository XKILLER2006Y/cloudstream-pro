package com.lagradost.cloudstream3.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkPayloadTest {
    @Test
    fun preservesUrlQueryAndFragmentAfterTrimming() {
        val payload = ShareLinkPayloadFactory.create(
            "  https://cdn.example.com/video.mp4?token=signed%2Bvalue&expires=123#t=10  ",
            "Episode 1"
        )

        assertNotNull(payload)
        assertEquals(
            "https://cdn.example.com/video.mp4?token=signed%2Bvalue&expires=123#t=10",
            payload!!.url
        )
    }

    @Test
    fun returnsNullForNullOrBlankUrl() {
        assertNull(ShareLinkPayloadFactory.create(null, "Episode 1"))
        assertNull(ShareLinkPayloadFactory.create("", "Episode 1"))
        assertNull(ShareLinkPayloadFactory.create("   \t\n  ", "Episode 1"))
    }

    @Test
    fun returnsNullSubjectForNullOrBlankTitle() {
        val url = "https://cdn.example.com/video.mp4"

        assertNull(ShareLinkPayloadFactory.create(url, null)?.subject)
        assertNull(ShareLinkPayloadFactory.create(url, "")?.subject)
        assertNull(ShareLinkPayloadFactory.create(url, "   \t\n  ")?.subject)
    }

    @Test
    fun trimsNonBlankTitleIntoSubject() {
        val payload = ShareLinkPayloadFactory.create(
            "https://cdn.example.com/video.mp4",
            "  Episode 1  "
        )

        assertEquals("Episode 1", payload?.subject)
    }

    @Test
    fun urlIsBareWithoutTitleOrExtraText() {
        val payload = ShareLinkPayloadFactory.create(
            "  https://cdn.example.com/video.mp4?token=abc#frag  ",
            "Episode 1"
        )

        assertEquals("https://cdn.example.com/video.mp4?token=abc#frag", payload?.url)
    }
}
