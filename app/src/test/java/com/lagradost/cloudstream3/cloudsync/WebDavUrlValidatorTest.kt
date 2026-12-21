package com.lagradost.cloudstream3.cloudsync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WebDavUrlValidatorTest {

    @Test
    fun httpsIsAlwaysAllowed() {
        assertTrue(WebDavUrlValidator.isAllowed("https://dav.example.com/remote.php/dav/files/user"))
        assertTrue(WebDavUrlValidator.isAllowed("  https://dav.example.com/file.json  "))
        assertEquals(
            "https://dav.example.com/file.json",
            WebDavUrlValidator.validateOrThrow("  https://dav.example.com/file.json  "),
        )
    }

    @Test
    fun httpIsAllowedOnlyForExplicitLoopbackHosts() {
        assertTrue(WebDavUrlValidator.isAllowed("http://localhost:8080/dav"))
        assertTrue(WebDavUrlValidator.isAllowed("http://127.0.0.1:8080/dav"))
        assertTrue(WebDavUrlValidator.isAllowed("http://[::1]:8080/dav"))
        assertTrue(WebDavUrlValidator.isLoopbackHost("::1"))
        assertTrue(WebDavUrlValidator.isLoopbackHost("[::1]"))
        assertTrue(WebDavUrlValidator.isLoopbackHost("127.0.0.1"))
        assertTrue(WebDavUrlValidator.isLoopbackHost("localhost."))
    }

    @Test
    fun cleartextRemoteUrlsAreRejected() {
        for (url in listOf(
            "http://dav.example.com/file.json",
            "http://localhost.evil.test/dav",
            "http://127.0.0.1.evil.test/dav",
            "ftp://dav.example.com/file.json",
            "",
            "not a url",
        )) {
            assertFalse("Expected $url to be rejected", WebDavUrlValidator.isAllowed(url))
        }

        try {
            WebDavUrlValidator.validateOrThrow("http://dav.example.com/file.json")
            fail("Expected cleartext remote WebDAV to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("HTTPS"))
        }
    }
}
