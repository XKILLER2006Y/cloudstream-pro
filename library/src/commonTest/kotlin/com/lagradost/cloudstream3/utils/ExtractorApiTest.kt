package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import kotlinx.coroutines.runBlocking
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

    private class ScriptedExtractor(
        override val name: String,
        override val mainUrl: String,
        private val onGetUrl: suspend (
            url: String,
            subtitleCallback: (SubtitleFile) -> Unit,
            callback: (ExtractorLink) -> Unit,
        ) -> Unit,
    ) : ExtractorApi() {
        override val requiresReferer: Boolean = false
        var calls: Int = 0
            private set

        override suspend fun getUrl(
            url: String,
            referer: String?,
            subtitleCallback: (SubtitleFile) -> Unit,
            callback: (ExtractorLink) -> Unit,
        ) {
            calls++
            onGetUrl(url, subtitleCallback, callback)
        }
    }

    private suspend fun registerAndLoad(
        url: String,
        vararg extractors: ExtractorApi,
    ): Triple<Boolean, List<ExtractorLink>, List<SubtitleFile>> {
        extractorApis.withLock { extractors.forEach { extractorApis.add(it) } }
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()
        val loaded = try {
            loadExtractor(
                url = url,
                subtitleCallback = { subtitles += it },
                callback = { links += it },
            )
        } finally {
            extractorApis.withLock {
                extractors.forEach { extractorApis.remove(it) }
            }
        }
        return Triple(loaded, links, subtitles)
    }

    @Test
    fun throwingExtractorReturnsFalseWhenNothingElseMatches() = runBlocking {
        val url = "https://lib01-throw-alone.invalid/watch/1"
        val thrower = ScriptedExtractor(
            name = "__lib01_throw_alone__",
            mainUrl = "https://lib01-throw-alone.invalid",
        ) { _, _, _ -> throw IllegalStateException("extractor failed") }

        val (loaded, links, subtitles) = registerAndLoad(url, thrower)
        assertFalse(loaded)
        assertTrue(links.isEmpty())
        assertTrue(subtitles.isEmpty())
        assertEquals(1, thrower.calls)
    }

    @Test
    fun throwingExtractorFallsThroughToAnotherMatchingExtractor() = runBlocking {
        val url = "https://lib01-fallthrough.invalid/watch/1"
        val fallback = ScriptedExtractor(
            name = "__lib01_fallback__",
            mainUrl = "https://lib01-fallthrough.invalid",
        ) { inputUrl, _, callback ->
            callback(newExtractorLink("Fallback", "Fallback", inputUrl))
        }
        val thrower = ScriptedExtractor(
            name = "__lib01_thrower__",
            mainUrl = "https://lib01-fallthrough.invalid",
        ) { _, _, _ -> throw IllegalStateException("extractor failed") }

        // The thrower is registered last, so reverse-order lookup tries it first.
        val (loaded, links, subtitles) = registerAndLoad(url, fallback, thrower)
        assertTrue(loaded)
        assertEquals(listOf(url), links.map { it.url })
        assertTrue(subtitles.isEmpty())
        assertEquals(1, thrower.calls)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun extractorThatEmitsNothingReturnsFalse() = runBlocking {
        val url = "https://lib01-empty.invalid/watch/1"
        val empty = ScriptedExtractor(
            name = "__lib01_empty__",
            mainUrl = "https://lib01-empty.invalid",
        ) { _, _, _ -> /* emitted nothing */ }

        val (loaded, links, subtitles) = registerAndLoad(url, empty)
        assertFalse(loaded)
        assertTrue(links.isEmpty())
        assertTrue(subtitles.isEmpty())
    }

    @Test
    fun subtitleOnlyExtractorCountsAsALoadedResult() = runBlocking {
        val url = "https://lib01-subtitle-only.invalid/watch/1"
        val subtitleUrl = "https://cdn.lib01-subtitle-only.invalid/en.srt"
        val subtitleOnly = ScriptedExtractor(
            name = "__lib01_subtitle_only__",
            mainUrl = "https://lib01-subtitle-only.invalid",
        ) { _, subtitleCallback, _ ->
            subtitleCallback(newSubtitleFile("English", subtitleUrl))
        }

        val (loaded, links, subtitles) = registerAndLoad(url, subtitleOnly)
        assertTrue(loaded)
        assertTrue(links.isEmpty())
        assertEquals(listOf(subtitleUrl), subtitles.map { it.url })
    }

    @Test
    fun emptyFuzzyMirrorFallsThroughToTheNextFuzzyMirror() = runBlocking {
        val url = "https://lib01-fuzzy.net/watch/1"
        val emitter = ScriptedExtractor(
            name = "__lib01_fuzzy_emitter__",
            mainUrl = "https://lib01-fuzzy.org",
        ) { inputUrl, _, callback ->
            callback(newExtractorLink("Fuzzy", "Fuzzy", inputUrl))
        }
        val empty = ScriptedExtractor(
            name = "__lib01_fuzzy_empty__",
            mainUrl = "https://lib01-fuzzy.com",
        ) { _, _, _ -> /* emitted nothing */ }

        // Registered last -> tried first in the fuzzy loop.
        val (loaded, links, _) = registerAndLoad(url, emitter, empty)
        assertTrue(loaded)
        assertEquals(listOf(url), links.map { it.url })
        assertEquals(1, empty.calls)
        assertEquals(1, emitter.calls)
    }

    @Test
    fun emptyExactExtractorDoesNotBlockLaterExactExtractor() = runBlocking {
        val url = "https://lib01-exact.invalid/watch/1"
        val emitter = ScriptedExtractor(
            name = "__lib01_exact_emitter__",
            mainUrl = "https://lib01-exact.invalid",
        ) { inputUrl, _, callback ->
            callback(newExtractorLink("Exact", "Exact", inputUrl))
        }
        val empty = ScriptedExtractor(
            name = "__lib01_exact_empty__",
            mainUrl = "https://lib01-exact.invalid",
        ) { _, _, _ -> /* emitted nothing */ }

        val (loaded, links, _) = registerAndLoad(url, emitter, empty)
        assertTrue(loaded)
        assertEquals(listOf(url), links.map { it.url })
        assertEquals(1, empty.calls)
        assertEquals(1, emitter.calls)
    }

    @Test
    fun qualityParsingReadsOnlyTheLeadingResolutionToken() {
        assertEquals(Qualities.P720.value, getQualityFromName("720p60"))
        assertEquals(Qualities.P1080.value, getQualityFromName("1080p60"))
        assertEquals(Qualities.P720.value, getQualityFromName("720p"))
        assertEquals(Qualities.P720.value, getQualityFromName("720"))
        assertEquals(Qualities.P480.value, getQualityFromName(" 480p30 "))
        assertEquals(Qualities.P144.value, getQualityFromName("144p"))
        assertEquals(Qualities.P1440.value, getQualityFromName("1440p60"))
        assertEquals(Qualities.P2160.value, getQualityFromName("2160p"))
        assertEquals(Qualities.P2160.value, getQualityFromName("4k"))
        assertEquals(Qualities.P2160.value, getQualityFromName("4K60"))
        assertEquals(Qualities.Unknown.value, getQualityFromName("576p"))
        assertEquals(Qualities.Unknown.value, getQualityFromName("72060"))
        assertEquals(Qualities.Unknown.value, getQualityFromName("unknown"))
        assertEquals(Qualities.Unknown.value, getQualityFromName(null))
    }
}
