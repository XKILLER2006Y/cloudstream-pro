package com.lagradost.cloudstream3

import androidx.media3.common.MediaMetadata
import com.lagradost.cloudstream3.network.WebViewSearchGuard
import com.lagradost.cloudstream3.ui.player.PlayerDataSourceFactory
import com.lagradost.cloudstream3.ui.player.PlayerNotificationFactory
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.VideoWatchState
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class StressAuditFixesTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Before
    fun setUp() {
        WebViewSearchGuard.resetForTest()
    }

    @After
    fun tearDown() {
        WebViewSearchGuard.resetForTest()
    }

    @Test
    fun webViewSearchGuard_tracksNestedBulkSearchAndResetsOnException() = runBlocking {
        assertFalse(WebViewSearchGuard.isBulkSearchActive())

        val result = WebViewSearchGuard.withBulkSearch {
            assertTrue(WebViewSearchGuard.isBulkSearchActive())
            WebViewSearchGuard.withBulkSearch {
                assertTrue(WebViewSearchGuard.isBulkSearchActive())
                "ok"
            }
        }
        assertEquals("ok", result)
        assertFalse(WebViewSearchGuard.isBulkSearchActive())

        val threw = runCatching {
            WebViewSearchGuard.withBulkSearch {
                assertTrue(WebViewSearchGuard.isBulkSearchActive())
                error("boom")
            }
        }
        assertTrue(threw.isFailure)
        assertFalse("Depth counter must reset cleanly in finally", WebViewSearchGuard.isBulkSearchActive())
    }

    @Test
    fun buildMediaMetadata_populatesTitleSubtitleArtistForMovieEpisodeAndFallback() = runBlocking {
        val movieEpisode = ResultEpisode(
            headerName = "Inception",
            name = "Inception",
            poster = "https://img.example.com/inception.jpg",
            episode = 1,
            seasonIndex = null,
            season = null,
            data = "data",
            apiName = "MovieBox",
            id = 1,
            index = 0,
            position = 0L,
            duration = 0L,
            score = null,
            description = null,
            isFiller = null,
            tvType = TvType.Movie,
            parentId = 1,
            videoWatchState = VideoWatchState.None
        )
        val movieMeta = PlayerNotificationFactory.buildMediaMetadata(movieEpisode)
        assertEquals("Inception", movieMeta.title?.toString())
        assertEquals("Inception", movieMeta.displayTitle?.toString())
        assertEquals("MovieBox", movieMeta.subtitle?.toString())
        assertEquals("MovieBox", movieMeta.artist?.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_VIDEO, movieMeta.mediaType)

        val tvEpisode = movieEpisode.copy(
            headerName = "Lupin",
            name = "Chapter 1",
            tvType = TvType.TvSeries,
            apiName = "UHDmovies"
        )
        val tvMeta = PlayerNotificationFactory.buildMediaMetadata(tvEpisode)
        assertEquals("Lupin", tvMeta.title?.toString())
        assertEquals("Chapter 1", tvMeta.subtitle?.toString())
        assertEquals("UHDmovies", tvMeta.artist?.toString())

        val linkOnly = newExtractorLink(
            source = "4K HDHUB",
            name = "4K HDHUB 1080p",
            url = "https://cdn.example.com/stream.mkv",
            type = ExtractorLinkType.VIDEO
        ) {
            quality = Qualities.P1080.value
        }
        val fallbackMeta = PlayerNotificationFactory.buildMediaMetadata(null, linkOnly)
        assertEquals("4K HDHUB 1080p", fallbackMeta.title?.toString())
        assertEquals("4K HDHUB", fallbackMeta.artist?.toString())
    }

    @Test
    fun playerDataSourceFactory_attachesMediaMetadataToMediaItem() {
        val metadata = MediaMetadata.Builder()
            .setTitle("Inception")
            .setSubtitle("MovieBox")
            .setArtist("MovieBox")
            .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
            .build()

        val urlItem = PlayerDataSourceFactory.getMediaItem(
            mimeType = "video/mp4",
            url = "https://cdn.example.com/inception.mp4",
            mediaMetadata = metadata
        )
        assertEquals("Inception", urlItem.mediaMetadata.title?.toString())
        assertEquals("MovieBox", urlItem.mediaMetadata.subtitle?.toString())
        assertEquals("MovieBox", urlItem.mediaMetadata.artist?.toString())
    }

    @Test
    fun webViewContainment_and_sessionActivity_wiringArePresent() {
        val svm = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt").readText()
        assertTrue(svm.contains("withBulkSearch"))

        val cf = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/network/CloudflareKiller.kt").readText()
        assertTrue(cf.contains("WebViewSearchGuard.isBulkSearchActive()"))
        assertTrue(cf.contains("timeout = 20_000L"))
        assertFalse(cf.contains("removeAllCookies("))
        assertFalse(cf.contains("clearCookies("))

        val wvr = resolveProjectFile("library/src/androidMain/kotlin/com/lagradost/cloudstream3/network/WebViewResolver.android.kt").readText()
        assertTrue(wvr.contains("WebViewSearchGuard.isBulkSearchActive()"))
        assertTrue(wvr.contains("applicationContext"))
        assertTrue(wvr.contains("invokeOnCompletion"))

        val pnf = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerNotificationFactory.kt").readText()
        assertTrue(pnf.contains("is ExtractorUri ->"))

        val pv = resolveProjectFile("app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerView.kt").readText()
        assertTrue(pv.contains("setSessionActivity(sessionActivity)"))
    }
}
