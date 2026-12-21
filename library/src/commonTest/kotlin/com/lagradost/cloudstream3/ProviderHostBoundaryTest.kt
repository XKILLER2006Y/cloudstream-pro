package com.lagradost.cloudstream3

import com.lagradost.cloudstream3.utils.MainUrlMatcher
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertSame

class ProviderHostBoundaryTest {

    @Test
    fun providerLookupUsesHostBoundaries() {
        val api = object : MainAPI() {
            override var name = "BoundaryTestApi"
            override var mainUrl = "https://boundary-test.invalid"
        }
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(api) }
        try {
            assertSame(api, APIHolder.getApiFromUrlNull("https://boundary-test.invalid/watch/1"))
            assertSame(api, APIHolder.getApiFromUrlNull("  http://www.boundary-test.invalid/watch  "))
            assertNull(APIHolder.getApiFromUrlNull("https://boundary-test.invalid.evil.test/watch"))
            assertNull(APIHolder.getApiFromUrlNull("https://notboundary-test.invalid/watch"))
            assertNull(APIHolder.getApiFromUrlNull(""))
            assertNull(APIHolder.getApiFromUrlNull(null))
        } finally {
            APIHolder.allProviders.withLock { APIHolder.allProviders.remove(api) }
        }
    }

    @Test
    fun matcherRejectsLookalikePrefix() {
        kotlin.test.assertFalse(
            MainUrlMatcher.matches(
                "https://boundary-test.invalid.evil.test/watch",
                "https://boundary-test.invalid",
            )
        )
    }
}
