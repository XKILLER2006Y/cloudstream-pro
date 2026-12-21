package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleHelperPlatformTest {
    @Test
    fun localizedLanguageName_returnsNullForBlankAndUnknownTags() {
        assertNull(localizedLanguageName("", "en"))
        assertNull(localizedLanguageName("zzzz", "en"))
    }

    @Test
    fun localizedLanguageName_returnsKnownLocalizedNames() {
        assertEquals("English", localizedLanguageName("en", "en"))
        assertEquals("French", localizedLanguageName("fr", "en"))
        assertNotNull(localizedLanguageName("en-US", "en"))
    }

    @Test
    fun getCurrentLocale_isNonBlankIetfTag() {
        assertTrue(getCurrentLocale().isNotBlank())
    }

    @Test
    fun languageDisplayNameValidation_rejectsBlankEchoAndFallbackForms() {
        assertFalse(isUsableLanguageDisplayName("", "English"))
        assertFalse(isUsableLanguageDisplayName("en", ""))
        assertFalse(isUsableLanguageDisplayName("en", "   "))
        assertFalse(isUsableLanguageDisplayName("en", null))
        assertFalse(isUsableLanguageDisplayName("zzzz", "zzzz"))
        assertFalse(isUsableLanguageDisplayName("en-US", "en (United States)"))
        assertTrue(isUsableLanguageDisplayName("en", "English"))
        assertTrue(isUsableLanguageDisplayName("fr", "French"))
        assertTrue(isUsableLanguageDisplayName("en-US", "American English"))
    }
}
