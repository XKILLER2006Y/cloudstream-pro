package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.VideoWatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHelpersTest {

    private class FakeApi : MainAPI() {
        override var name: String = "TestProvider"
        override var mainUrl: String = "https://example.invalid"
    }

    private val api = FakeApi()

    private fun simpleSearchResponse(
        name: String,
        type: TvType,
        url: String = "https://example.invalid/item",
    ): SearchResponse = object : SearchResponse {
        override val name: String = name
        override val url: String = url
        override val apiName: String = api.name
        override var type: TvType? = type
        override var posterUrl: String? = null
        override var posterHeaders: Map<String, String>? = null
        override var id: Int? = null
        override var quality: SearchQuality? = null
        override var score: Score? = null
    }

    private fun sampleEpisode(season: Int?, episode: Int, id: Int = episode): ResultEpisode =
        ResultEpisode(
            headerName = "Show",
            name = "Episode $episode",
            poster = null,
            episode = episode,
            seasonIndex = season,
            season = season,
            data = "ep-$id",
            apiName = api.name,
            id = id,
            index = id,
            position = 0L,
            duration = 0L,
            score = null,
            description = null,
            isFiller = null,
            tvType = TvType.TvSeries,
            parentId = 0,
            videoWatchState = VideoWatchState.None,
        )

    @Test
    fun externalSubtitleLanguageMarksSidecarsAndRecognizesLegacyMarker() {
        val sidecar = PlayerSubtitleHelper.externalSubtitleLanguage("English [SDH]")
        assertEquals("-English [SDH]", sidecar)
        assertTrue(PlayerSubtitleHelper.isExternalSubtitleLanguage(sidecar))
        assertTrue(PlayerSubtitleHelper.isExternalSubtitleLanguage("_English"))
        assertTrue(PlayerSubtitleHelper.isExternalSubtitleLanguage("-"))
        assertFalse(PlayerSubtitleHelper.isExternalSubtitleLanguage("en"))
        assertFalse(PlayerSubtitleHelper.isExternalSubtitleLanguage(""))
        assertFalse(PlayerSubtitleHelper.isExternalSubtitleLanguage(null))
    }

    @Test
    fun oneShotFlagIsConsumedByTheNextLoadOnly() {
        val flag = OneShotFlag()
        assertFalse(flag.consume())

        flag.value = true
        assertTrue(flag.value)
        assertTrue(flag.consume())
        assertFalse(flag.value)
        assertFalse(flag.consume())

        flag.value = true
        assertTrue(flag.consume())
    }

    @Test
    fun extractYear_prefersValidExplicitYearAndFallsBackToTitle() {
        assertEquals(2024, PlayerTitleMatcher.extractYear("Dune (2021)", 2024))
        assertEquals(2021, PlayerTitleMatcher.extractYear("Dune (2021)", null))
        assertEquals(2019, PlayerTitleMatcher.extractYear("Joker [2019] 4K", 0))
        assertEquals(1999, PlayerTitleMatcher.extractYear("The Matrix 1999", 1800))
        assertNull(PlayerTitleMatcher.extractYear("Untitled Movie", null))
    }

    @Test
    fun sanitizeSearchQuery_stripsYearsAndQualityTagsWithFallback() {
        assertEquals("Inception", PlayerTitleMatcher.sanitizeSearchQuery("Inception (2010) 1080p BluRay"))
        assertEquals("Blade Runner", PlayerTitleMatcher.sanitizeSearchQuery("Blade Runner 2049"))
        assertEquals("2012", PlayerTitleMatcher.sanitizeSearchQuery("2012"))
    }

    @Test
    fun normalizeTitleForComparison_normalizesRomanNumeralsCaseAndPunctuation() {
        assertEquals("rocky 2", PlayerTitleMatcher.normalizeTitleForComparison("Rocky II"))
        assertEquals("rocky 3", PlayerTitleMatcher.normalizeTitleForComparison("Rocky III (1982)"))
        assertEquals("rocky 4", PlayerTitleMatcher.normalizeTitleForComparison("Rocky IV 1080p"))
        assertEquals("rocky 5 edition", PlayerTitleMatcher.normalizeTitleForComparison("Rocky V: Edition!"))
        assertEquals("rocky 6", PlayerTitleMatcher.normalizeTitleForComparison("Rocky VI [HDR]"))
    }

    @Test
    fun extractNumbers_returnsDistinctNumericTokens() {
        assertEquals(setOf("2", "2049"), PlayerTitleMatcher.extractNumbers("blade 2 2049"))
        assertEquals(emptySet<String>(), PlayerTitleMatcher.extractNumbers("dune"))
    }

    @Test
    fun scoreCandidateMatch_validatesTypeYearSequelsAndExactMatches() {
        val movieWrongType = simpleSearchResponse("Inception", TvType.TvSeries)
        assertEquals(
            0,
            PlayerTitleMatcher.scoreCandidateMatch(movieWrongType, "Inception", 2010, TvType.Movie)
        )

        val movieYearMismatch = api.newMovieSearchResponse("Dune", "/dune-1984", TvType.Movie) {
            year = 1984
        }
        assertEquals(
            0,
            PlayerTitleMatcher.scoreCandidateMatch(movieYearMismatch, "Dune", 2021, TvType.Movie)
        )

        val movieExactWithYear = api.newMovieSearchResponse("Dune", "/dune-2021", TvType.Movie) {
            year = 2021
        }
        assertEquals(
            100,
            PlayerTitleMatcher.scoreCandidateMatch(movieExactWithYear, "Dune", 2021, TvType.Movie)
        )

        val movieExactWithoutYear = simpleSearchResponse("Dune", TvType.Movie)
        assertEquals(
            95,
            PlayerTitleMatcher.scoreCandidateMatch(movieExactWithoutYear, "Dune", null, TvType.Movie)
        )

        val sequelMismatch = api.newMovieSearchResponse("Iron Man 2", "/im2", TvType.Movie)
        assertEquals(
            0,
            PlayerTitleMatcher.scoreCandidateMatch(sequelMismatch, "Iron Man 3", null, TvType.Movie)
        )

        val supersetTitle = api.newTvSeriesSearchResponse("The Last of Us HBO", "/tlou", TvType.TvSeries) {
            year = 2023
        }
        val score = PlayerTitleMatcher.scoreCandidateMatch(supersetTitle, "The Last of Us", 2023, TvType.TvSeries)
        assertTrue("Expected high score for all-words match, got $score", score >= 85)
    }

    @Test
    fun findMatchingEpisodeIndex_handlesSeasonEpisodeFallbackAndEmpty() {
        assertNull(PlayerTitleMatcher.findMatchingEpisodeIndex(emptyList(), 1, 1))

        val eps = listOf(
            sampleEpisode(season = 1, episode = 1, id = 10),
            sampleEpisode(season = 1, episode = 2, id = 11),
            sampleEpisode(season = 2, episode = 1, id = 12),
        )
        assertEquals(2, PlayerTitleMatcher.findMatchingEpisodeIndex(eps, seasonNum = 2, episodeNum = 1))
        assertEquals(1, PlayerTitleMatcher.findMatchingEpisodeIndex(eps, seasonNum = 9, episodeNum = 2))
        assertEquals(1, PlayerTitleMatcher.findMatchingEpisodeIndex(eps, seasonNum = null, episodeNum = 2))
        assertEquals(0, PlayerTitleMatcher.findMatchingEpisodeIndex(eps, seasonNum = null, episodeNum = null))
    }

    @Test
    fun playerMediaFormatters_formatsCodecsChannelsLanguageAndNerdStats() {
        assertEquals("AVC", PlayerMediaFormatters.videoCodecName("video/avc"))
        assertEquals("HEVC", PlayerMediaFormatters.videoCodecName("video/hevc"))
        assertEquals("AV1", PlayerMediaFormatters.videoCodecName("video/av01"))
        assertEquals("VP9", PlayerMediaFormatters.videoCodecName("video/x-vnd.on2.vp9"))
        assertNull(PlayerMediaFormatters.videoCodecName(null))

        assertEquals("Dolby Atmos", PlayerMediaFormatters.audioCodecName("audio/eac3-joc"))
        assertEquals("TrueHD", PlayerMediaFormatters.audioCodecName("audio/truehd"))
        assertEquals("E-AC3", PlayerMediaFormatters.audioCodecName("audio/eac3"))
        assertEquals("AC3", PlayerMediaFormatters.audioCodecName("audio/ac-3"))
        assertEquals("AAC", PlayerMediaFormatters.audioCodecName("audio/mp4a-latm"))
        assertEquals("Opus", PlayerMediaFormatters.audioCodecName("audio/opus"))
        assertEquals("", PlayerMediaFormatters.audioCodecName(null))

        assertEquals("", PlayerMediaFormatters.audioChannelLabel(null))
        assertEquals("", PlayerMediaFormatters.audioChannelLabel(0))
        assertEquals("Mono", PlayerMediaFormatters.audioChannelLabel(1))
        assertEquals("Stereo", PlayerMediaFormatters.audioChannelLabel(2))
        assertEquals("5.1", PlayerMediaFormatters.audioChannelLabel(6))
        assertEquals("7.1", PlayerMediaFormatters.audioChannelLabel(8))
        assertEquals("4ch", PlayerMediaFormatters.audioChannelLabel(4))

        assertEquals("English", PlayerMediaFormatters.resolveAudioLanguage("English", "eng"))
        assertEquals("Track 1", PlayerMediaFormatters.resolveAudioLanguage(" ", "Track 1"))
        assertNull(PlayerMediaFormatters.resolveAudioLanguage("", " "))

        val basic = PlayerMediaFormatters.formatMediaInfo(
            videoCodec = "HEVC",
            audioCodec = "E-AC3",
            languageName = "English",
            label = null,
            channelCount = 6,
            statsInfo = null,
            showDiagnostics = false,
        )
        assertEquals("HEVC • English • 5.1 • E-AC3", basic)

        val withHud = PlayerMediaFormatters.formatMediaInfo(
            videoCodec = "HEVC",
            audioCodec = "E-AC3",
            languageName = "English",
            label = null,
            channelCount = 6,
            statsInfo = PlayerStatsInfo(
                videoDecoder = "c2.android.hevc.decoder",
                resolution = "1920x1080",
                bitrate = "8.5 Mbps",
                fps = 24f,
                droppedFrames = 2,
                bufferHeadwayMs = 1500L,
                playbackSpeed = 1.25f,
            ),
            showDiagnostics = true,
        )
        assertTrue(withHud.startsWith("HEVC • English • 5.1 • E-AC3\n[NERD STATS] Dec: decoder"))
        assertTrue(withHud.contains("1920x1080 @ 24fps"))
        assertTrue(withHud.contains("Drops: 2"))
        assertTrue(withHud.contains("1.25x"))
    }
}
