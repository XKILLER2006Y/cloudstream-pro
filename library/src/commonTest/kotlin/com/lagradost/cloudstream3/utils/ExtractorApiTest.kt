package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ExtractorApiTest {

    private class FakeExtractor(
        override val name: String,
        override val mainUrl: String,
        override val requiresReferer: Boolean,
    ) : ExtractorApi()

    @Test
    fun unknownExtractorReturnsNullInsteadOfFirstRegistered() {
        assertNull(getExtractorApiFromName("__missing_extractor__"))
        assertFalse(requireReferer("__missing_extractor__"))
    }

    @Test
    fun knownExtractorIsFoundWithItsRefererRequirement() {
        val fake = FakeExtractor(
            name = "__test_extractor__",
            mainUrl = "https://extractor-test.invalid",
            requiresReferer = true,
        )
        extractorApis.withLock { extractorApis.add(fake) }
        try {
            assertSame(fake, getExtractorApiFromName("__test_extractor__"))
            assertTrue(requireReferer("__test_extractor__"))
        } finally {
            extractorApis.withLock { extractorApis.remove(fake) }
        }
    }

    @Test
    fun extractorLookupMatchesNameExactly() {
        val fake = FakeExtractor(
            name = "__case_extractor__",
            mainUrl = "https://extractor-test.invalid",
            requiresReferer = false,
        )
        extractorApis.withLock { extractorApis.add(fake) }
        try {
            assertEquals(fake, getExtractorApiFromName("__case_extractor__"))
            assertNull(getExtractorApiFromName("__CASE_EXTRACTOR__"))
        } finally {
            extractorApis.withLock { extractorApis.remove(fake) }
        }
    }
}
