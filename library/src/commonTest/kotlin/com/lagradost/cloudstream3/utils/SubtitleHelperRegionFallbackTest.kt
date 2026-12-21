package com.lagradost.cloudstream3.utils

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SubtitleHelperRegionFallbackTest {

    @Test
    fun regionalTagsFallBackToTheirBaseLanguage() {
        assertEquals("English", SubtitleHelper.fromTagToEnglishLanguageName("en-US"))
        assertEquals("en", SubtitleHelper.fromCodeToLangTagIETF("en-US"))
        assertEquals("French", SubtitleHelper.fromTagToEnglishLanguageName("fr-CA"))
        assertEquals("fr", SubtitleHelper.fromCodeToLangTagIETF("fr-CA"))
        assertEquals("zh-hant", SubtitleHelper.fromCodeToLangTagIETF("zh-Hant"))
    }

    @Test
    fun explicitRegionalLanguageEntriesArePreserved() {
        assertEquals(
            "Portuguese (Brazil)",
            SubtitleHelper.fromTagToEnglishLanguageName("pt-BR"),
        )
        assertEquals("pt-br", SubtitleHelper.fromCodeToLangTagIETF("pt-BR"))
        assertEquals("pt-br", SubtitleHelper.fromCodeToOpenSubtitlesTag("pt-BR"))
        assertEquals(
            "Chinese (Taiwan)",
            SubtitleHelper.fromTagToEnglishLanguageName("zh-Hant-TW"),
        )
        assertEquals("zh-hant-tw", SubtitleHelper.fromCodeToLangTagIETF("zh-Hant-TW"))
    }

    @Test
    fun underscoresAreNormalizedAndUnknownTagsReturnNull() {
        assertEquals("English", SubtitleHelper.fromTagToEnglishLanguageName("en_US"))
        assertEquals(
            "Portuguese (Brazil)",
            SubtitleHelper.fromTagToEnglishLanguageName("pt_BR"),
        )
        assertNull(SubtitleHelper.fromTagToEnglishLanguageName("zz-ZZ"))
        assertNull(SubtitleHelper.fromTagToEnglishLanguageName("not a language tag"))
        assertNull(SubtitleHelper.fromCodeToLangTagIETF("zz-ZZ"))
    }
}
