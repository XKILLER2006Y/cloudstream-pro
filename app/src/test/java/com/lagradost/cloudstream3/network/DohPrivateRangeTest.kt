package com.lagradost.cloudstream3.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DohPrivateRangeTest {

    @Test
    fun privateRangesAreRecognizedAsLocal() {
        for (host in listOf(
            "127.0.0.1",
            "10.1.2.3",
            "192.168.1.20",
            "172.16.0.1",
            "172.20.10.1",
            "172.31.255.254",
            "169.254.1.1",
            "::1",
            "[fd00::1]",
            "fe80::1",
        )) {
            assertTrue("Expected $host to be local", ResilientDnsResolver.isLocalHostname(host))
        }

        assertTrue(ResilientDnsResolver.isLocalHostname("localhost"))
        assertTrue(ResilientDnsResolver.isLocalHostname("nas.local"))
        assertTrue(ResilientDnsResolver.isLocalHostname("printer.lan"))
        assertTrue(ResilientDnsResolver.isLocalHostname("router.internal"))
    }

    @Test
    fun publicAndNonPrivateRangesAreNotLocal() {
        for (host in listOf(
            "8.8.8.8",
            "1.1.1.1",
            "172.15.0.1",
            "172.32.0.1",
            "198.18.0.1",
            "example.com",
            "",
        )) {
            assertFalse("Expected $host to be public", ResilientDnsResolver.isLocalHostname(host))
        }
    }

    @Test
    fun poisoningStillRejectsPrivateAnswersForPublicHostnames() {
        val privateAnswer = InetAddress.getByName("172.20.10.1")
        assertTrue(ResilientDnsResolver.isPrivateRangeAddress(privateAnswer))
        assertTrue(ResilientDnsResolver.isPoisonedAddress(privateAnswer))
        assertFalse(ResilientDnsResolver.isPoisonedAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(ResilientDnsResolver.isPoisonedAddress(InetAddress.getByName("198.18.0.1")))

        val resolver = ResilientDnsResolver(upstreams = emptyList())
        assertTrue(
            "A public hostname resolving to a private range must be filtered",
            resolver.filterAndSanitize("example.com", listOf(privateAnswer)).isEmpty(),
        )
        assertEquals(
            listOf(privateAnswer),
            resolver.filterAndSanitize("172.20.10.1", listOf(privateAnswer)),
        )
        assertEquals(
            listOf(privateAnswer),
            resolver.filterAndSanitize("nas.local", listOf(privateAnswer)),
        )
    }
}
