package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Test

class CastDiscoveryPolicyTest {
    private fun route(
        id: String,
        name: String = id,
        description: String? = null,
        recent: Boolean = false,
    ) = CastRouteEntry(id, name, description, recent)

    @Test
    fun `remembered tv is moved to the top and marked recent`() {
        val ordered = CastDiscoveryPolicy.orderRoutes(
            listOf(
                route("living", "Living Room TV"),
                route("bedroom", "Bedroom TV"),
            ),
            lastUsedName = " bedroom tv ",
        )
        assertEquals(listOf("bedroom", "living"), ordered.map { it.routeId })
        assertEquals(listOf(true, false), ordered.map { it.isRecent })
    }

    @Test
    fun `order routes dedupes ids and respects the requested cap`() {
        val ordered = CastDiscoveryPolicy.orderRoutes(
            listOf(
                route("a", "A"),
                route("a", "Duplicate A"),
                route("b", "B"),
                route("c", "C"),
            ),
            lastUsedName = "C",
            max = 2,
        )
        assertEquals(listOf("c", "a"), ordered.map { it.routeId })
        assertEquals("A", ordered.last().name)
    }

    @Test
    fun `merge keeps callback only routes and lets router entries win`() {
        val merged = CastDiscoveryPolicy.mergeRoutes(
            routerRoutes = listOf(
                route("living", "Living Room TV", "Chromecast"),
                route("bedroom", "Bedroom TV", "Chromecast"),
            ),
            callbackRoutes = listOf(
                route("living", "Living Room TV", "Old description"),
                route("kitchen", "Kitchen TV", "Chromecast"),
            ),
            lastUsedName = "Kitchen TV",
        )
        assertEquals(listOf("kitchen", "living", "bedroom"), merged.map { it.routeId })
        assertEquals("Chromecast", merged.first { it.routeId == "living" }.description)
        assertEquals(true, merged.first { it.routeId == "kitchen" }.isRecent)
    }

    @Test
    fun `merge dedupes cases where the same tv has different route ids`() {
        val merged = CastDiscoveryPolicy.mergeRoutes(
            routerRoutes = listOf(route("router-1", "Living Room TV")),
            callbackRoutes = listOf(route("callback-1", " living room tv ")),
            lastUsedName = null,
        )
        assertEquals(listOf("router-1"), merged.map { it.routeId })
    }
}
