package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.result.VideoWatchState
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import okio.ByteString.Companion.encodeUtf8
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end protocol simulations for the cast stack.
 *
 * These tests run the production [CastProxyServer] code against a fake
 * HTTP CDN on loopback, so the exact wire behavior a real receiver
 * sees (HTTP range handling, HEAD probing, HLS rewriting, SOAP AVTransport) is verified
 * without needing a phone or a TV.
 */
class CastProtocolSimulationTest {
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val closeables = mutableListOf<AutoCloseable>()

    companion object {
        @BeforeClass
        @JvmStatic
        fun installJvmNetworkClient() {
            // The app client is normally initialized by CloudStreamApp on device. Unit tests have
            // no Application, so give the proxy a plain client with no DoH/interceptor stack.
            app.baseClient = OkHttpClient()
        }

        @AfterClass
        @JvmStatic
        fun restoreNothing() {
            CastProxyServer.stop()
        }
    }

    @Before
    fun startProxy() {
        CastProxyServer.ensureStarted()
    }

    @After
    fun tearDown() {
        closeables.asReversed().forEach { runCatching { it.close() } }
        closeables.clear()
        CastProxyServer.stop()
    }

    // ---------------------------------------------------------------------------------------
    // Result-page cast target selection (dead-tap regression)
    // ---------------------------------------------------------------------------------------

    @Test
    fun `cast target selection handles multi episode series and resume points`() {
        val visible = listOf(episode(101, season = 1), episode(102, season = 1), episode(103, season = 1))
        assertEquals(
            101,
            CastEpisodeResolver.resolveTargetEpisode(null, null, visible)?.id
        )
        assertEquals(
            900,
            CastEpisodeResolver.resolveTargetEpisode(null, episode(900, season = 5), visible)?.id
        )
        assertEquals(
            700,
            CastEpisodeResolver.resolveTargetEpisode(episode(700, season = 0), episode(900, season = 5), visible)?.id
        )
        assertNull(CastEpisodeResolver.resolveTargetEpisode(null, null, emptyList()))
        assertNull(CastEpisodeResolver.resolveTargetEpisode(null, null, null))
    }

    @Test
    fun `episode window finds resume points from another season`() {
        val seasonOne = listOf(episode(101, season = 1, number = 1), episode(102, season = 1, number = 2))
        val seasonTwo = listOf(episode(201, season = 2, number = 1), episode(202, season = 2, number = 2))
        val lists = mapOf(
            ResultViewModel2.EpisodeIndexer(DubStatus.None, 1) to seasonOne,
            ResultViewModel2.EpisodeIndexer(DubStatus.None, 2) to seasonTwo,
        )

        val (window, index) = CastEpisodeResolver.findEpisodeWindow(lists, 202)!!
        assertSame(seasonTwo, window)
        assertEquals(1, index)

        // An episode outside every loaded season must not be pinned to an unrelated list;
        // the caller falls back to a single-item window for metadata correctness.
        assertNull(CastEpisodeResolver.findEpisodeWindow(lists, 999))
        assertNull(CastEpisodeResolver.findEpisodeWindow(emptyMap(), 1))
    }

    @Test
    fun `playback queue spans seasons without mixing dub tracks`() {
        val seasonOneSub = listOf(
            episode(101, season = 1, number = 1),
            episode(102, season = 1, number = 2),
        )
        val seasonTwoSub = listOf(
            episode(201, season = 2, number = 1),
            episode(202, season = 2, number = 2),
        )
        val seasonTwoDub = listOf(
            episode(901, season = 2, number = 1),
            episode(902, season = 2, number = 2),
        )
        val lists = mapOf(
            ResultViewModel2.EpisodeIndexer(DubStatus.None, 2) to seasonTwoSub,
            ResultViewModel2.EpisodeIndexer(DubStatus.None, 1) to seasonOneSub,
            ResultViewModel2.EpisodeIndexer(DubStatus.Dubbed, 2) to seasonTwoDub,
        )

        val (subQueue, subIndex) = CastEpisodeResolver.buildPlaybackQueue(lists, 102)!!
        assertEquals(listOf(101, 102, 201, 202), subQueue.map { it.id })
        assertEquals(1, subIndex)

        val (dubQueue, dubIndex) = CastEpisodeResolver.buildPlaybackQueue(lists, 902)!!
        assertEquals(listOf(901, 902), dubQueue.map { it.id })
        assertEquals(1, dubIndex)

        assertNull(CastEpisodeResolver.buildPlaybackQueue(lists, 999))
        assertNull(CastEpisodeResolver.buildPlaybackQueue(emptyMap(), 1))
    }

    @Test
    fun `cast progress pair keeps the finished episode paired with the real next episode`() {
        val episodes = listOf(
            episode(101, season = 1, number = 1),
            episode(102, season = 1, number = 2),
            episode(201, season = 2, number = 1),
        )

        val (current, next) = CastEpisodeResolver.progressPair(episodes, 102)
        assertEquals(102, current?.id)
        assertEquals(201, next?.id)

        val (last, nothingAfter) = CastEpisodeResolver.progressPair(episodes, 201)
        assertEquals(201, last?.id)
        assertNull(nothingAfter)

        assertEquals(null to null, CastEpisodeResolver.progressPair(episodes, 999))
        assertEquals(null to null, CastEpisodeResolver.progressPair(episodes, null))
        assertEquals(null to null, CastEpisodeResolver.progressPair(emptyList(), 101))
    }

    // ---------------------------------------------------------------------------------------
    // Proxy: range, HEAD and DLNA preflight behavior
    // ---------------------------------------------------------------------------------------

    @Test
    fun `cached probe bytes serve exact 206 range responses`() {
        val payload = ByteArray(1000) { (it % 251).toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val response = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=10-19"))
        assertEquals(206, response.code)
        assertEquals("bytes 10-19/1000", response.header("Content-Range"))
        assertEquals("bytes", response.header("Accept-Ranges"))
        assertEquals("Streaming", response.header("transferMode.dlna.org"))
        assertTrue(response.header("contentFeatures.dlna.org")!!.contains("DLNA.ORG_OP=01"))
        assertArrayEquals(payload.copyOfRange(10, 20), response.bodyBytes())
    }

    @Test
    fun `blank Range header serves a full 200 response without Content-Range`() {
        val payload = ByteArray(256) { (it % 251).toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val response = get("/stream/${entry.token}/video.mp4", mapOf("Range" to ""))
        assertEquals(200, response.code)
        assertNull(response.header("Content-Range"))
        assertEquals(payload.size.toString(), response.header("Content-Length"))
        assertArrayEquals(payload, response.bodyBytes())
    }

    @Test
    fun `open ended and suffix ranges are clamped to the real file length`() {
        val payload = ByteArray(2000) { (it % 199).toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val openEnded = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=1990-"))
        assertEquals(206, openEnded.code)
        assertEquals("bytes 1990-1999/2000", openEnded.header("Content-Range"))
        assertEquals(10, openEnded.bodyBytes().size)

        val suffix = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=-20"))
        assertEquals(206, suffix.code)
        assertEquals("bytes 1980-1999/2000", suffix.header("Content-Range"))
        assertEquals(20, suffix.bodyBytes().size)
    }

    @Test
    fun `unsatisfiable range returns 416 instead of leaking a bad request upstream`() {
        val payload = ByteArray(100) { it.toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val response = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=999999-"))
        assertEquals(416, response.code)
        assertEquals("bytes */100", response.header("Content-Range"))
    }

    @Test
    fun `HEAD advertises exact length and range support from probe cache`() {
        val payload = ByteArray(4096) { 7 }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mkv"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mkv",
                mimeType = "video/x-matroska",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val response = head("/stream/${entry.token}/video.mkv")
        assertEquals(200, response.code)
        assertEquals("4096", response.header("Content-Length"))
        assertEquals("video/x-matroska", response.header("Content-Type"))
        assertEquals("bytes", response.header("Accept-Ranges"))
        assertTrue(response.bodyBytes().isEmpty())
    }

    @Test
    fun `direct stream without probe passes bytes through and preserves headers`() {
        val upstream = FakeServer { exchange ->
            exchange.respondBytes(200, "hello-cast-world".toByteArray(), "video/mp4")
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/movie.mp4"), emptyList())

        val response = get("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("hello-cast-world", response.bodyAscii())
        assertEquals("video/mp4", response.header("Content-Type"))
    }

    @Test
    fun `HEAD rejected by CDN is synthesized from a GET bytes=0-0 probe`() {
        val upstream = FakeServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.respondEmpty(405)
            } else {
                val range = exchange.requestHeaders.getFirst("Range")
                if (range == "bytes=0-0") {
                    exchange.respondBytes(
                        206,
                        byteArrayOf(0x00),
                        "video/mp4",
                        mapOf("Content-Range" to "bytes 0-0/5000")
                    )
                } else {
                    val body = ByteArray(5000) { (it % 250).toByte() }
                    exchange.respondBytes(200, body, "video/mp4")
                }
            }
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/movie.mp4"), emptyList())

        val response = head("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("5000", response.header("Content-Length"))
        assertEquals("bytes", response.header("Accept-Ranges"))
    }

    @Test
    fun `HEAD with missing upstream length is repaired before the TV sees it`() {
        val upstream = FakeServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.respondEmpty(200, mapOf("Content-Type" to "video/mp4"))
            } else {
                exchange.respondBytes(
                    206,
                    byteArrayOf(1),
                    "video/mp4",
                    mapOf("Content-Range" to "bytes 0-0/123456")
                )
            }
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/movie.mp4"), emptyList())

        val response = head("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("123456", response.header("Content-Length"))
    }

    @Test
    fun `multiple range segments use the first range only`() {
        val payload = ByteArray(500) { it.toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val response = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=0-9,20-29"))
        assertEquals(206, response.code)
        assertEquals("bytes 0-9/500", response.header("Content-Range"))
        assertEquals(10, response.bodyBytes().size)
    }

    @Test
    fun `HEAD probe recovers total length from a server that ignores Range`() {
        val fullBody = ByteArray(4096) { (it % 200).toByte() }
        val upstream = FakeServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.respondEmpty(405)
            } else {
                // Ignoring Range: plain 200 + Content-Length
                exchange.respondBytes(200, fullBody, "video/mp4")
            }
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/movie.mp4"), emptyList())

        val response = head("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("4096", response.header("Content-Length"))
    }

    @Test
    fun `HEAD normalizes an upstream 206 into a full length 200 without Content-Range`() {
        val upstream = FakeServer { exchange ->
            exchange.respondBytes(
                206,
                byteArrayOf(0),
                "video/mp4",
                mapOf("Content-Range" to "bytes 0-0/777", "Content-Length" to "1")
            )
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/movie.mp4"), emptyList())

        val response = head("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("777", response.header("Content-Length"))
        assertNull(response.header("Content-Range"))
    }

    @Test
    fun `expired cached CDN url falls back to the original link once`() {
        val upstream = FakeServer { exchange ->
            when (exchange.requestURI.path) {
                "/expired.mp4" -> exchange.respondEmpty(403)
                "/fresh.mp4" -> exchange.respondBytes(200, "fresh-bytes".toByteArray(), "video/mp4")
                else -> exchange.respondEmpty(404)
            }
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(videoLink("${upstream.baseUrl}/fresh.mp4"), emptyList())
        entry.resolvedUrl = "${upstream.baseUrl}/expired.mp4"

        val response = get("/stream/${entry.token}/video.mp4")
        assertEquals(200, response.code)
        assertEquals("fresh-bytes", response.bodyAscii())
        assertEquals("${upstream.baseUrl}/fresh.mp4", entry.resolvedUrl)
    }


    @Test
    fun `HLS master is rewritten and every rewritten route resolves back through the proxy`() {
        val segmentBytes = byteArrayOf(0x47, 0x11, 0x22, 0x33)
        val keyBytes = ByteArray(16) { it.toByte() }
        val upstream = FakeServer { exchange ->
            when (exchange.requestURI.path) {
                "/master.m3u8" -> exchange.respondText(
                    200,
                    "#EXTM3U\n" +
                        "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\n" +
                        "chunklist.m3u8\n",
                    "application/vnd.apple.mpegurl"
                )
                "/chunklist.m3u8" -> exchange.respondText(
                    200,
                    "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-ENDLIST\n",
                    "application/vnd.apple.mpegurl"
                )
                "/seg1.ts" -> exchange.respondBytes(200, segmentBytes, "video/mp2t")
                "/key.bin" -> exchange.respondBytes(200, keyBytes, "application/octet-stream")
                else -> exchange.respondText(404, "missing")
            }
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            ExtractorLink(
                source = "test",
                name = "HLS 720p",
                url = "${upstream.baseUrl}/master.m3u8",
                referer = "",
                quality = 720,
                type = ExtractorLinkType.M3U8,
            ),
            emptyList(),
        )

        val master = get("/hls/${entry.token}/playlist.m3u8")
        assertEquals(200, master.code)
        val masterBody = master.bodyAscii()
        assertTrue(masterBody.contains("#EXTM3U"))
        assertTrue(masterBody.contains("/hls/${entry.token}/playlist.m3u8?u="))
        assertTrue(masterBody.contains("/hls/${entry.token}/seg?u="))

        val playlistRoute = masterBody.lines().first { it.contains("/playlist.m3u8?u=") }
        val variant = get(playlistRoute)
        assertEquals(200, variant.code)
        val variantBody = variant.bodyAscii()
        assertTrue(variantBody.contains("/hls/${entry.token}/seg?u="))

        val segmentRoute = variantBody.lines().first { it.contains("/seg?u=") }
        val segment = get(segmentRoute)
        assertEquals(200, segment.code)
        assertArrayEquals(segmentBytes, segment.bodyBytes())

        val keyRoute = masterBody.lines()
            .first { it.startsWith("#EXT-X-KEY") }
            .substringAfter("URI=\"")
            .substringBefore("\"")
        val key = get(keyRoute)
        assertEquals(200, key.code)
        assertArrayEquals(keyBytes, key.bodyBytes())
    }

    @Test
    fun `HLS tag semantics route renditions as playlists and keys as bytes`() {
        val manifest = listOf(
            "#EXTM3U",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"English\",URI=\"audio/en.m3u8\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"Commentary\",URI=\"https://cdn.example.com/live/audio?id=2\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO=\"a\"",
            "video/800k.m3u8?token=abc",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"keys/key.bin?x=1&y=2\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example.com/k?format=m3u8\"",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-CONTENT-STEERING:SERVER-URI=\"steering.json?m3u8=1\"",
            "#EXT-X-DATERANGE:ID=\"ad\",X-ASSET-URI=\"https://ads.example.com/asset.m3u8\"",
            "#EXT-X-PART:DURATION=0.5,URI=\"parts/part1.ts\"",
            "seg1.ts",
        ).joinToString("\n")

        val out = CastProxyServer.rewriteM3u8(
            manifest,
            "https://cdn.example.com/hls/master.m3u8",
            "tok",
        )

        fun routeOf(line: String): String =
            line.substringAfter("URI=\"").substringBefore('"')

        fun routeFor(line: String) = routeOf(line)

        fun lineWith(fragment: String) = out.lines().first { it.contains(fragment) }

        // Rendition playlists are playlists even when the URL has no .m3u8 extension.
        assertTrue(routeFor(lineWith("NAME=\"English\"")).startsWith("/hls/tok/playlist.m3u8?u="))
        assertTrue(routeFor(lineWith("NAME=\"Commentary\"")).startsWith("/hls/tok/playlist.m3u8?u="))
        assertTrue(
            out.lines().first { it.startsWith("/hls/tok/") }
                .startsWith("/hls/tok/playlist.m3u8?u=")
        )

        // Keys, init maps, parts and steering JSON are bytes, even when a query says m3u8.
        val keyRoutes = out.lines().filter { it.startsWith("#EXT-X-KEY") }.map(::routeFor)
        assertEquals(2, keyRoutes.size)
        keyRoutes.forEach { assertTrue(it.startsWith("/hls/tok/seg?u=")) }
        assertTrue(routeFor(lineWith("#EXT-X-MAP")).startsWith("/hls/tok/seg?u="))
        assertTrue(routeOf(lineWith("#EXT-X-CONTENT-STEERING")).startsWith("/hls/tok/seg?u="))
        assertTrue(routeOf(lineWith("#EXT-X-DATERANGE")).startsWith("/hls/tok/seg?u="))
        assertTrue(routeFor(lineWith("#EXT-X-PART")).startsWith("/hls/tok/seg?u="))
        assertTrue(out.trimEnd().lines().last().startsWith("/hls/tok/seg?u="))
    }

    @Test
    fun `HLS route relays an upstream error page instead of fabricating segment routes`() {
        val html = "<!doctype html><html><body>CDN token expired</body></html>"
        val upstream = FakeServer { exchange ->
            exchange.respondText(200, html, "text/html; charset=utf-8")
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            ExtractorLink(
                source = "test",
                name = "HLS 720p",
                url = "${upstream.baseUrl}/master.m3u8",
                referer = "",
                quality = 720,
                type = ExtractorLinkType.M3U8,
            ),
            emptyList(),
        )

        val response = get("/hls/${entry.token}/playlist.m3u8")
        assertEquals(200, response.code)
        assertEquals(html, response.bodyAscii())
        assertTrue(response.header("Content-Type")!!.startsWith("text/html"))
        assertFalse(response.bodyAscii().contains("/hls/${entry.token}/seg"))
        assertFalse(response.bodyAscii().contains("#EXTM3U"))
    }

    @Test
    fun `HLS routes reject unknown hosts without contacting them`() {
        val hits = AtomicInteger(0)
        val evil = FakeServer { exchange ->
            hits.incrementAndGet()
            exchange.respondBytes(200, "evil".toByteArray(), "video/mp2t")
        }
        closeables += evil
        val upstream = FakeServer { exchange ->
            exchange.respondText(200, "#EXTM3U\n#EXT-X-ENDLIST\n", "application/vnd.apple.mpegurl")
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            ExtractorLink(
                source = "test",
                name = "HLS 720p",
                url = "${upstream.baseUrl}/master.m3u8",
                referer = "https://private.example/",
                quality = 720,
                headers = mapOf("Authorization" to "Bearer secret-token"),
                type = ExtractorLinkType.M3U8,
            ),
            emptyList(),
        )

        val forged = "http://localhost:${evil.port}/steal.ts".encodeUtf8().base64Url()
        assertEquals(403, get("/hls/${entry.token}/seg?u=$forged").code)
        assertEquals(403, get("/hls/${entry.token}/playlist.m3u8?u=$forged").code)
        assertEquals(0, hits.get())
    }

    @Test
    fun `HLS routes allowlist cross-host targets only after a fetched playlist references them`() {
        val segmentBytes = "cross-host-segment".toByteArray()
        val segmentServer = FakeServer { exchange ->
            exchange.respondBytes(200, segmentBytes, "video/mp2t")
        }
        closeables += segmentServer
        val upstream = FakeServer { exchange ->
            exchange.respondText(
                200,
                "#EXTM3U\n#EXTINF:4.0,\nhttp://localhost:${segmentServer.port}/seg.ts\n#EXT-X-ENDLIST\n",
                "application/vnd.apple.mpegurl",
            )
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            ExtractorLink(
                source = "test",
                name = "HLS 720p",
                url = "${upstream.baseUrl}/master.m3u8",
                referer = "",
                quality = 720,
                type = ExtractorLinkType.M3U8,
            ),
            emptyList(),
        )

        val forged = "http://localhost:${segmentServer.port}/seg.ts".encodeUtf8().base64Url()
        assertEquals(403, get("/hls/${entry.token}/seg?u=$forged").code)

        val playlist = get("/hls/${entry.token}/playlist.m3u8")
        assertEquals(200, playlist.code)
        val route = playlist.bodyAscii().lines().first { it.contains("/seg?u=") }
        val segment = get(route)
        assertEquals(200, segment.code)
        assertArrayEquals(segmentBytes, segment.bodyBytes())
    }

    @Test
    fun `oversized request line and header line receive 431`() {
        val longRequestLine =
            "GET /" + "a".repeat(20_000) + " HTTP/1.1\r\nHost: x\r\n\r\n"
        assertTrue(rawRequestStatus(longRequestLine).contains("431"))

        val longHeaderLine =
            "GET / HTTP/1.1\r\nHost: x\r\nX-Big: " + "b".repeat(20_000) + "\r\n\r\n"
        assertTrue(rawRequestStatus(longHeaderLine).contains("431"))
    }

    @Test
    fun `WebM served without an extension probes as webm and not as matroska`() {
        val docType = "webm"
        val webm = byteArrayOf(
            0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(),
            0x42, 0x86.toByte(), 0x81.toByte(), 0x01,
            0x42, 0xF7.toByte(), 0x81.toByte(), 0x01,
            0x42, 0xF2.toByte(), 0x81.toByte(), 0x04,
            0x42, 0xF3.toByte(), 0x81.toByte(), 0x08,
            0x42, 0x82.toByte(), (0x80 or docType.length).toByte(),
        ) + docType.toByteArray(Charsets.US_ASCII) + ByteArray(512) { it.toByte() }

        val upstream = FakeServer { exchange ->
            exchange.respondBytes(200, webm, "application/octet-stream")
        }
        closeables += upstream

        val probe = CastProxyServer.probeStream(
            ExtractorLink(
                source = "test",
                name = "Mirror",
                url = "${upstream.baseUrl}/file",
                referer = "",
                quality = 0,
                type = ExtractorLinkType.VIDEO,
            )
        )

        assertTrue(probe.isPlayable)
        assertEquals("webm", probe.extension)
        assertEquals("video/webm", probe.mimeType)
        assertEquals(true, CastCodecs.chromecastSupport(probe.extension, probe.mimeType))
    }

    @Test
    fun `every rewritten URI attribute stays inside the proxy for odd upstream URLs`() {
        val manifest = listOf(
            "#EXTM3U",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example.com/k.bin?policy=%22x%22&sig=a+b\"",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"s\",NAME=\"English\",URI=\"subs/en.m3u8?x=1&y=2\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"a\",SUBTITLES=\"s\"",
            "https://cdn.example.com/v.m3u8?token=a%2Fb",
            "#EXT-X-ENDLIST",
        ).joinToString("\n")

        val out = CastProxyServer.rewriteM3u8(manifest, "https://cdn.example.com/master.m3u8", "tok")
        val uriAttrs = Regex("""(?<![-A-Za-z])URI="([^"]+)"""").findAll(out)
            .map { it.groupValues[1] }
            .toList()

        assertEquals(3, uriAttrs.size)
        assertTrue(uriAttrs[0].startsWith("/hls/tok/seg?u="))
        assertTrue(uriAttrs[1].startsWith("/hls/tok/seg?u="))
        assertTrue(uriAttrs[2].startsWith("/hls/tok/playlist.m3u8?u="))
        assertTrue(out.lines().first { it.startsWith("/hls/tok/") }.startsWith("/hls/tok/playlist.m3u8?u="))
        assertFalse(Regex("""URI="https?://""").containsMatchIn(out))
    }

    @Test
    fun `parallel range requests during a seek never interleave bytes`() {
        val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
        val entry = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/movie.mp4"),
            emptyList(),
            probe = CastProxyServer.StreamProbeResult(
                isPlayable = true,
                supportsRange = true,
                extension = "mp4",
                mimeType = "video/mp4",
                contentLengthBytes = payload.size.toLong(),
                headerBytes = payload,
            )
        )

        val executor = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 32).map { i ->
                val start = i * 997
                val end = minOf(start + 511, payload.size - 1)
                executor.submit {
                    val response = get("/stream/${entry.token}/video.mp4", mapOf("Range" to "bytes=$start-$end"))
                    assertEquals(206, response.code)
                    assertArrayEquals(payload.copyOfRange(start, end + 1), response.bodyBytes())
                }
            }
            futures.forEach { it.get(20, TimeUnit.SECONDS) }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `CP1252 subtitle accents survive the proxy instead of becoming replacement glyphs`() {
        val srt = "1\r\n00:00:01,000 --> 00:00:02,000\r\nCafé déjà vu\r\n"
        val upstream = FakeServer { exchange ->
            exchange.respondBytes(
                200,
                srt.toByteArray(java.nio.charset.Charset.forName("windows-1252")),
                "text/srt",
            )
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            videoLink("${upstream.baseUrl}/movie.mp4"),
            listOf(subtitle("${upstream.baseUrl}/legacy.srt")),
        )

        val response = get("/sub/${entry.token}/0.srt")
        assertEquals(200, response.code)
        assertTrue(response.bodyAscii().contains("Café déjà vu"))
    }

    @Test
    fun `SRT subtitle is converted to WebVTT for Chromecast`() {
        val upstream = FakeServer { exchange ->
            exchange.respondText(
                200,
                "1\r\n00:00:01,000 --> 00:00:02,500\r\nHello <i>world</i>\r\n\r\n" +
                    "2\r\n00:01:00,000 --> 00:01:02,000\r\nSecond\r\n",
                "text/srt"
            )
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            videoLink("${upstream.baseUrl}/movie.mp4"),
            listOf(subtitle("${upstream.baseUrl}/sub.srt")),
        )

        val response = get("/sub/${entry.token}/0.vtt")
        assertEquals(200, response.code)
        val body = response.bodyAscii()
        assertTrue(body.startsWith("WEBVTT"))
        assertTrue(body.contains("00:00:01.000 --> 00:00:02.500"))
        assertFalse(body.contains("00:00:01,000"))
    }

    @Test
    fun `WebVTT subtitle is converted to numbered SRT where SRT is required`() {
        val upstream = FakeServer { exchange ->
            exchange.respondText(
                200,
                "WEBVTT\n\nNOTE comment\n\n01:23.450 --> 01:25.900 align:start\nHello world\n",
                "text/vtt"
            )
        }
        closeables += upstream
        val entry = CastProxyServer.registerStream(
            videoLink("${upstream.baseUrl}/movie.mp4"),
            listOf(subtitle("${upstream.baseUrl}/sub.vtt")),
        )

        val response = get("/sub/${entry.token}/0.srt")
        assertEquals(200, response.code)
        assertEquals(
            "1\n00:01:23,450 --> 00:01:25,900\nHello world\n",
            response.bodyAscii()
        )
    }

    @Test
    fun `unknown tokens and routes return 404 without crashing`() {
        assertEquals(404, get("/stream/deadbeef/video.mp4").code)
        assertEquals(404, get("/hls/deadbeef/playlist.m3u8").code)
        assertEquals(404, get("/sub/deadbeef/0.vtt").code)
        assertEquals(404, get("/whatever").code)
    }

    @Test
    fun `OPTIONS returns a CORS preflight with private network approval`() {
        val response = request("OPTIONS", "/stream/anything/video.mp4")
        assertEquals(204, response.code)
        assertEquals("*", response.header("Access-Control-Allow-Origin"))
        assertEquals("true", response.header("Access-Control-Allow-Private-Network"))
    }




    @Test
    fun `container sniffing rejects short or unrelated byte sequences`() {
        assertNull(CastProxyServer.sniffContainer(ByteArray(0), 0))
        assertNull(CastProxyServer.sniffContainer(byteArrayOf(0x1A, 0x45), 2))
        assertNull(CastProxyServer.sniffContainer("not a video".toByteArray(), 11))

        val hls = "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()
        assertEquals("m3u8" to "application/vnd.apple.mpegurl", CastProxyServer.sniffContainer(hls, hls.size))

        val withBom = "\uFEFF#EXTM3U\n".toByteArray()
        assertEquals("m3u8" to "application/vnd.apple.mpegurl", CastProxyServer.sniffContainer(withBom, withBom.size))

        val ftyp = byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals("mp4" to "video/mp4", CastProxyServer.sniffContainer(ftyp, ftyp.size))
    }

    @Test
    fun `extension and mime inference covers query strings and odd hosts`() {
        assertEquals("mkv", CastProxyServer.inferExtension(videoLink("https://x/y/MOVIE.MKV?token=a")))
        assertEquals("mp4", CastProxyServer.inferExtension(videoLink("https://x/y/video.m4v#t=10")))
        assertEquals("m3u8", CastProxyServer.inferExtension(
            ExtractorLink("s", "hls", "https://x/live", "", 720, type = ExtractorLinkType.M3U8)
        ))
        assertEquals("video/webm", CastProxyServer.inferMimeType(videoLink("https://x/y.webm")))
        assertEquals("video/mp2t", CastProxyServer.inferMimeType(videoLink("https://x/y.ts")))
    }

    // ---------------------------------------------------------------------------------------
    // Capability awareness and remembered devices
    // ---------------------------------------------------------------------------------------









    @Test
    fun `chromecast codec preflight blocks known unsupported containers only`() {
        assertEquals(false, CastCodecs.chromecastSupport("mkv", "video/x-matroska"))
        assertEquals(false, CastCodecs.chromecastSupport("avi"))
        assertEquals(false, CastCodecs.chromecastSupport(null, "video/x-matroska"))
        assertEquals(true, CastCodecs.chromecastSupport("mp4", "video/mp4"))
        assertEquals(true, CastCodecs.chromecastSupport("webm"))
        // Unknown containers must be attempted, not blocked.
        assertNull(CastCodecs.chromecastSupport("mov", "video/quicktime"))
        assertNull(CastCodecs.chromecastSupport(""))
        assertNull(CastCodecs.chromecastSupport("weird", null))
    }

    // ---------------------------------------------------------------------------------------
    // Audit security and lifecycle fixes
    // ---------------------------------------------------------------------------------------

    @Test
    fun `debug route requires per-process secret and has no wildcard CORS`() {
        val denied = get("/debug")
        assertEquals(404, denied.code)
        assertNull(denied.header("Access-Control-Allow-Origin"))
        assertNull(denied.header("Access-Control-Allow-Private-Network"))

        val wrongSecret = get("/debug", mapOf("x-cast-debug-secret" to "wrong"))
        assertEquals(404, wrongSecret.code)

        val preflight = request("OPTIONS", "/debug")
        assertEquals(404, preflight.code)
        assertNull(preflight.header("Access-Control-Allow-Origin"))
        assertNull(preflight.header("Access-Control-Allow-Private-Network"))

        val liveToken = "supersecrettoken123456"
        assertEquals(404, get("/play/$liveToken").code)

        val allowed = get(
            "/debug",
            mapOf("x-cast-debug-secret" to CastProxyServer.debugSecretForTests()),
        )
        assertEquals(200, allowed.code)
        val body = allowed.bodyAscii()
        assertTrue(body.contains("/play/<redacted>"))
        assertFalse(body.contains(liveToken))
        assertNull(allowed.header("Access-Control-Allow-Origin"))
        assertNull(allowed.header("Access-Control-Allow-Private-Network"))
    }

    @Test
    fun `cross-origin redirect strips credentials while same-origin keeps them`() {
        val targetHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val target = FakeServer { exchange ->
            targetHeaders.set(headersOf(exchange))
            exchange.respondBytes(200, "redirected".toByteArray(), "video/mp4")
        }
        closeables += target

        val finalHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val upstream = FakeServer { exchange ->
            when (exchange.requestURI.path) {
                "/start.mp4" -> exchange.respondEmpty(302, mapOf("Location" to "/final.mp4"))
                "/final.mp4" -> {
                    finalHeaders.set(headersOf(exchange))
                    exchange.respondBytes(200, "same-origin".toByteArray(), "video/mp4")
                }
                "/cross.mp4" -> exchange.respondEmpty(
                    302,
                    mapOf("Location" to "${target.baseUrl}/landing.mp4"),
                )
                else -> exchange.respondEmpty(404)
            }
        }
        closeables += upstream

        val sameOriginEntry = CastProxyServer.registerStream(
            credentialLink("${upstream.baseUrl}/start.mp4"),
            emptyList(),
        )
        val sameOrigin = get("/stream/${sameOriginEntry.token}/video.mp4")
        assertEquals(200, sameOrigin.code)
        assertEquals("same-origin", sameOrigin.bodyAscii())
        val kept = finalHeaders.get()
        assertEquals("sid=secret", kept["cookie"])
        assertEquals("Bearer token", kept["authorization"])
        assertEquals("1", kept["x-keep"])

        val crossOriginEntry = CastProxyServer.registerStream(
            credentialLink("${upstream.baseUrl}/cross.mp4"),
            emptyList(),
        )
        val crossOrigin = get("/stream/${crossOriginEntry.token}/video.mp4")
        assertEquals(200, crossOrigin.code)
        assertEquals("redirected", crossOrigin.bodyAscii())
        val stripped = targetHeaders.get()
        assertEquals("1", stripped["x-keep"])
        assertNull(stripped["cookie"])
        assertNull(stripped["authorization"])
        assertNull(stripped["proxy-authorization"])
    }

    @Test
    fun `HLS cross-origin segments strip link credentials`() {
        val segmentHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val segmentBytes = byteArrayOf(0x47, 0x11, 0x22, 0x33)
        val cdn = FakeServer { exchange ->
            segmentHeaders.set(headersOf(exchange))
            exchange.respondBytes(200, segmentBytes, "video/mp2t")
        }
        closeables += cdn

        val playlistHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val origin = FakeServer { exchange ->
            playlistHeaders.set(headersOf(exchange))
            exchange.respondText(
                200,
                "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\n${cdn.baseUrl}/seg1.ts\n#EXT-X-ENDLIST\n",
                "application/vnd.apple.mpegurl",
            )
        }
        closeables += origin

        val entry = CastProxyServer.registerStream(
            credentialLink("${origin.baseUrl}/master.m3u8", ExtractorLinkType.M3U8),
            emptyList(),
        )
        val playlist = get("/hls/${entry.token}/playlist.m3u8")
        assertEquals(200, playlist.code)
        val originSeen = playlistHeaders.get()
        assertEquals("sid=secret", originSeen["cookie"])
        assertEquals("Bearer token", originSeen["authorization"])

        val segmentRoute = playlist.bodyAscii().lines().first { it.contains("/seg?u=") }
        val segment = get(segmentRoute)
        assertEquals(200, segment.code)
        assertArrayEquals(segmentBytes, segment.bodyBytes())
        val cdnSeen = segmentHeaders.get()
        assertEquals("1", cdnSeen["x-keep"])
        assertNull(cdnSeen["cookie"])
        assertNull(cdnSeen["authorization"])
        assertNull(cdnSeen["proxy-authorization"])
    }

    @Test
    fun `subtitle cross-origin fetch strips link credentials`() {
        val subtitleHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val cdn = FakeServer { exchange ->
            subtitleHeaders.set(headersOf(exchange))
            exchange.respondText(
                200,
                "1\n00:00:00,000 --> 00:00:01,000\nHello\n",
                "text/srt",
            )
        }
        closeables += cdn
        val origin = FakeServer { exchange ->
            exchange.respondText(200, "#EXTM3U\n", "application/vnd.apple.mpegurl")
        }
        closeables += origin

        val entry = CastProxyServer.registerStream(
            credentialLink("${origin.baseUrl}/video.mp4"),
            listOf(
                subtitle(
                    "${cdn.baseUrl}/subs.srt",
                    mapOf(
                        "Cookie" to "sid=secret",
                        "Authorization" to "Bearer token",
                        "Proxy-Authorization" to "Basic abc",
                        "X-Keep" to "1",
                    ),
                )
            ),
        )
        val response = get("/sub/${entry.token}/0.srt")
        assertEquals(200, response.code)
        assertTrue(response.bodyAscii().contains("Hello"))
        val seen = subtitleHeaders.get()
        assertEquals("1", seen["x-keep"])
        assertNull(seen["cookie"])
        assertNull(seen["authorization"])
        assertNull(seen["proxy-authorization"])
        assertTrue(!seen["user-agent"].isNullOrBlank())
    }

    @Test
    fun `subtitle cross-origin redirect strips credentials while same-origin keeps them`() {
        val cdnHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val cdn = FakeServer { exchange ->
            cdnHeaders.set(headersOf(exchange))
            exchange.respondText(
                200,
                "1\n00:00:00,000 --> 00:00:01,000\nRedirected\n",
                "text/srt",
            )
        }
        closeables += cdn
        val originHeaders = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val origin = FakeServer { exchange ->
            when (exchange.requestURI.path) {
                "/subs.srt" -> {
                    originHeaders.set(headersOf(exchange))
                    exchange.respondEmpty(
                        302,
                        mapOf("Location" to "${cdn.baseUrl}/landing.srt"),
                    )
                }
                else -> exchange.respondEmpty(404)
            }
        }
        closeables += origin

        val entry = CastProxyServer.registerStream(
            credentialLink("${origin.baseUrl}/video.mp4"),
            listOf(
                subtitle(
                    "${origin.baseUrl}/subs.srt",
                    mapOf(
                        "Cookie" to "sid=secret",
                        "Authorization" to "Bearer token",
                        "Proxy-Authorization" to "Basic abc",
                        "X-Keep" to "1",
                    ),
                )
            ),
        )
        val response = get("/sub/${entry.token}/0.srt")
        assertEquals(200, response.code)
        assertTrue(response.bodyAscii().contains("Redirected"))

        val sameOrigin = originHeaders.get()
        assertEquals("sid=secret", sameOrigin["cookie"])
        assertEquals("Bearer token", sameOrigin["authorization"])
        assertEquals("Basic abc", sameOrigin["proxy-authorization"])
        assertEquals("1", sameOrigin["x-keep"])

        val crossOrigin = cdnHeaders.get()
        assertEquals("1", crossOrigin["x-keep"])
        assertNull(crossOrigin["cookie"])
        assertNull(crossOrigin["authorization"])
        assertNull(crossOrigin["proxy-authorization"])
    }

    @Test
    fun `HLS playlist redirect to an origin outside the session is rejected`() {
        val evilHits = AtomicInteger(0)
        val evil = FakeServer { exchange ->
            evilHits.incrementAndGet()
            exchange.respondText(200, "#EXTM3U\n", "application/vnd.apple.mpegurl")
        }
        closeables += evil
        val origin = FakeServer { exchange ->
            exchange.respondEmpty(
                302,
                mapOf("Location" to "${evil.baseUrl}/master.m3u8"),
            )
        }
        closeables += origin

        val entry = CastProxyServer.registerStream(
            videoLink("${origin.baseUrl}/master.m3u8"),
            emptyList(),
        )
        val response = get("/hls/${entry.token}/playlist.m3u8")
        assertEquals(502, response.code)
        assertEquals(0, evilHits.get())
    }

    @Test
    fun `idle browser sessions expire while cast sessions remain and empty server stops`() {
        val browser = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/browser.mp4"),
            emptyList(),
            browser = true,
        )
        val cast = CastProxyServer.registerStream(
            videoLink("https://cdn.example.com/cast.mp4"),
            emptyList(),
        )
        val registeredAt = System.currentTimeMillis()
        assertEquals(0, CastProxyServer.expireIdleBrowserSessions(registeredAt + 60_000L))

        browser.lastClientActivityMs = registeredAt
        assertEquals(
            0,
            CastProxyServer.expireIdleBrowserSessions(
                registeredAt + CastProxySessionPolicy.BROWSER_IDLE_TIMEOUT_MS - 1_000L
            ),
        )
        assertEquals(
            1,
            CastProxyServer.expireIdleBrowserSessions(
                registeredAt + CastProxySessionPolicy.BROWSER_IDLE_TIMEOUT_MS + 1_000L
            ),
        )
        assertEquals(1, CastProxyServer.sessionCount())
        assertTrue(CastProxyServer.port > 0)
        assertEquals(404, get("/stream/${browser.token}/video.mp4").code)
        assertEquals(200, get("/play/${cast.token}").code)

        CastProxyServer.discardSession(cast.token)
        assertEquals(0, CastProxyServer.sessionCount())
        assertEquals(0, CastProxyServer.port)
    }

    @Test
    fun `stalled partial request headers return 408 and close the connection`() {
        Socket("127.0.0.1", CastProxyServer.port).use { socket ->
            socket.soTimeout = 9_000
            socket.getOutputStream().apply {
                write("GET / HTTP/1.1\r\nHost: localhost\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            val lines = socket.getInputStream()
                .bufferedReader(Charsets.US_ASCII)
                .readLines()
            assertTrue(lines.firstOrNull().orEmpty().contains("408"))
            assertTrue(lines.any { it.contains("Request header deadline exceeded") })
        }
    }

    private fun credentialLink(
        url: String,
        type: ExtractorLinkType = ExtractorLinkType.VIDEO,
    ) = ExtractorLink(
        source = "test",
        name = "Credentialed",
        url = url,
        referer = "",
        quality = 1080,
        headers = mapOf(
            "Cookie" to "sid=secret",
            "Authorization" to "Bearer token",
            "Proxy-Authorization" to "Basic abc",
            "X-Keep" to "1",
        ),
        type = type,
    )

    private fun headersOf(exchange: HttpExchange): Map<String, String> =
        exchange.requestHeaders.entries.associate { (key, values) ->
            key.lowercase() to values.firstOrNull().orEmpty()
        }


    private fun videoLink(url: String) = ExtractorLink(
        source = "test",
        name = "Mirror 1080p",
        url = url,
        referer = "",
        quality = 1080,
        type = ExtractorLinkType.VIDEO,
    )

    private fun subtitle(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ) = SubtitleData(
        originalName = "English",
        nameSuffix = "",
        url = url,
        origin = SubtitleOrigin.URL,
        mimeType = "text/srt",
        headers = headers,
        languageCode = "en",
    )

    private fun episode(
        id: Int,
        season: Int?,
        number: Int = id % 100,
    ) = ResultEpisode(
        headerName = "Season $season",
        name = "Episode $number",
        poster = null,
        episode = number,
        seasonIndex = season,
        season = season,
        data = "data-$id",
        apiName = "TestProvider",
        id = id,
        index = number - 1,
        position = 0L,
        duration = 0L,
        score = null,
        description = null,
        isFiller = false,
        tvType = TvType.TvSeries,
        parentId = 1,
        videoWatchState = VideoWatchState.None,
    )

    private fun rawRequestStatus(raw: String): String {
        Socket("127.0.0.1", CastProxyServer.port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write(raw.toByteArray(Charsets.US_ASCII))
                flush()
            }
            return socket.getInputStream()
                .bufferedReader(Charsets.US_ASCII)
                .readLine()
                .orEmpty()
        }
    }

    private fun get(path: String, headers: Map<String, String> = emptyMap()) = request("GET", path, headers)

    private fun head(path: String, headers: Map<String, String> = emptyMap()) = request("HEAD", path, headers)

    private fun request(method: String, path: String, headers: Map<String, String> = emptyMap()): WireResponse {
        val builder = Request.Builder().url("http://127.0.0.1:${CastProxyServer.port}$path")
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = when (method) {
            "HEAD" -> builder.head().build()
            else -> builder.method(method, null).build()
        }
        http.newCall(request).execute().use { response ->
            return WireResponse(
                code = response.code,
                headers = response.headers,
                body = response.body.bytes(),
            )
        }
    }

    private class WireResponse(
        val code: Int,
        val headers: okhttp3.Headers,
        val body: ByteArray,
    ) {
        fun header(name: String): String? = headers[name]
        fun bodyAscii(): String = String(body, Charsets.UTF_8)
        fun bodyBytes(): ByteArray = body
    }

    private class FakeServer(private val handler: (HttpExchange) -> Unit) : AutoCloseable {
        private val executor: ExecutorService = Executors.newCachedThreadPool()
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                try {
                    handler(exchange)
                } catch (t: Throwable) {
                    runCatching {
                        val msg = (t.message ?: "error").toByteArray()
                        exchange.sendResponseHeaders(500, msg.size.toLong())
                        exchange.responseBody.use { it.write(msg) }
                    }
                } finally {
                    exchange.close()
                }
            }
            this.executor = this@FakeServer.executor
            start()
        }

        val baseUrl: String get() = "http://127.0.0.1:$port"
        val port: Int get() = server.address.port

        override fun close() {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun HttpExchange.readBodyText(): String {
        val out = ByteArrayOutputStream()
        requestBody.use { it.copyTo(out) }
        return out.toString("UTF-8")
    }

    private fun HttpExchange.respondEmpty(code: Int, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (k, v) -> responseHeaders.set(k, v) }
        responseHeaders.set("Content-Length", "0")
        sendResponseHeaders(code, -1)
    }

    private fun HttpExchange.respondText(
        code: Int,
        text: String,
        contentType: String = "text/xml; charset=utf-8",
    ) {
        respondBytes(code, text.toByteArray(), contentType)
    }

    private fun HttpExchange.respondBytes(
        code: Int,
        body: ByteArray,
        contentType: String = "application/octet-stream",
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        responseHeaders.set("Content-Type", contentType)
        extraHeaders.forEach { (k, v) -> responseHeaders.set(k, v) }
        if (requestMethod.equals("HEAD", ignoreCase = true)) {
            responseHeaders.set("Content-Length", body.size.toString())
            sendResponseHeaders(code, -1)
            return
        }
        sendResponseHeaders(code, body.size.toLong())
        responseBody.use { it.write(body) }
    }

    private fun assertArrayEquals(expected: ByteArray, actual: ByteArray) {
        org.junit.Assert.assertArrayEquals(expected, actual)
    }
}
