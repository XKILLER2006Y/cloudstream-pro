package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MainUrlMatcherTest {

    @Test
    fun matchesExactHostAndSubdomains() {
        assertTrue(MainUrlMatcher.matches("https://example.com/watch/1", "https://example.com"))
        assertTrue(MainUrlMatcher.matches("https://cdn.example.com/watch/1", "https://example.com"))
        assertFalse(MainUrlMatcher.matches("https://example.com.evil.test/watch", "https://example.com"))
        assertFalse(MainUrlMatcher.matches("https://notexample.com/watch", "https://example.com"))
        assertFalse(MainUrlMatcher.matches("https://example.org/watch", "https://example.com"))
    }

    @Test
    fun normalizesSchemeCaseWwwPortAndWhitespace() {
        assertTrue(
            MainUrlMatcher.matches(
                "  http://WWW.Example.COM:8080/watch?x=1  ",
                " https://example.com/ ",
            )
        )
        assertTrue(
            MainUrlMatcher.matches(
                "https://example.com/watch",
                "http://www.example.com",
            )
        )
        assertTrue(MainUrlMatcher.matches("example.com/watch", "https://example.com"))
        assertFalse(MainUrlMatcher.matches("https://example.com.evil.test", "www.example.com"))
    }

    @Test
    fun honorsOptionalMainPathPrefix() {
        assertTrue(
            MainUrlMatcher.matches(
                "https://example.com/watch/1",
                "https://example.com/watch",
            )
        )
        assertTrue(
            MainUrlMatcher.matches(
                "https://example.com/watch?page=2",
                "https://example.com/watch/",
            )
        )
        assertFalse(
            MainUrlMatcher.matches(
                "https://example.com/watching",
                "https://example.com/watch",
            )
        )
        assertFalse(
            MainUrlMatcher.matches(
                "https://example.com/other/watch",
                "https://example.com/watch",
            )
        )
    }

    @Test
    fun supportsExplicitWildcardHosts() {
        assertTrue(MainUrlMatcher.matches("https://hubcloud.xyz/file/1", "https://hubcloud.*"))
        assertFalse(MainUrlMatcher.matches("https://evilhubcloud.xyz/file/1", "https://hubcloud.*"))
        assertFalse(MainUrlMatcher.matches("https://hubcloud.xyz.evil.test/file/1", "https://hubcloud.*"))
    }

    @Test
    fun fuzzyMirrorSimilarityNeverMatchesLookalikeBoundaries() {
        val mirror = MainUrlMatcher.hostSimilarity("https://example.net/video", "https://example.com")
        assertTrue(mirror > 80, "expected mirror similarity > 80, got $mirror")
        assertTrue(MainUrlMatcher.hostSimilarity("https://example.com.evil.test/video", "https://example.com") == 0)
        assertTrue(MainUrlMatcher.hostSimilarity("https://cdn.example.com/video", "https://example.com") == 0)
        assertTrue(MainUrlMatcher.hostSimilarity("https://exampl3.com/video", "https://example.com") == 0)
    }
}
