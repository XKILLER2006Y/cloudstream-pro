package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.base64Encode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkParserTest {

    private fun encode(value: String) = base64Encode(value.toByteArray(Charsets.UTF_8))

    private fun shareUri(apiName: String, url: String): String =
        "csshare:${encode(apiName)}?${encode(url)}"

    @Test
    fun parse_roundTripsGeneratedShareFormat() {
        val url = "https://example.com/watch?id=42&season=2"
        val parsed = ShareLinkParser.parse(shareUri("MyProvider", url))

        assertEquals(SharedLink("MyProvider", url), parsed)
    }

    @Test
    fun parse_handlesQuestionMarksInsideSharedUrl() {
        val url = "https://example.com/search?q=a?b"
        val parsed = ShareLinkParser.parse(shareUri("Provider", url))

        assertEquals(url, parsed?.url)
        assertEquals("Provider", parsed?.apiName)
    }

    @Test
    fun parse_rejectsWrongPrefixAndMalformedEncodings() {
        val encodedApi = encode("Provider")
        val encodedUrl = encode("https://example.com/a")

        assertNull(ShareLinkParser.parse(null))
        assertNull(ShareLinkParser.parse(""))
        assertNull(ShareLinkParser.parse("https://example.com"))
        assertNull(ShareLinkParser.parse("other:$encodedApi?$encodedUrl"))
        assertNull(ShareLinkParser.parse("csshare:$encodedApi"))
        assertNull(ShareLinkParser.parse("csshare:?$encodedUrl"))
        assertNull(ShareLinkParser.parse("csshare:$encodedApi?"))
        assertNull(ShareLinkParser.parse("csshare:***notbase64***?$encodedUrl"))
        assertNull(ShareLinkParser.parse("csshare:$encodedApi?***notbase64***"))
    }

    @Test
    fun parse_rejectsNonHttpSchemes() {
        assertNull(ShareLinkParser.parse(shareUri("Provider", "file:///etc/passwd")))
        assertNull(ShareLinkParser.parse(shareUri("Provider", "javascript:alert(1)")))
        assertNull(ShareLinkParser.parse(shareUri("Provider", "content://user/private")))
        assertNull(ShareLinkParser.parse(shareUri("Provider", "ftp://example.com/file")))
        assertNull(ShareLinkParser.parse(shareUri("Provider", "not a url")))
        assertNull(ShareLinkParser.parse(shareUri("Provider", "/relative/path")))
    }

    @Test
    fun resolveApiName_prefersUrlProviderAndFallsBackToDeclaredName() {
        val link = SharedLink("Declared", "https://example.com/watch/1")

        assertEquals(
            "UrlProvider",
            ShareLinkResolver.resolveApiName(link) { "UrlProvider" }
        )
        assertEquals(
            "Declared",
            ShareLinkResolver.resolveApiName(link) { null }
        )
        assertEquals(
            "Declared",
            ShareLinkResolver.resolveApiName(link) { "   " }
        )
    }
}
