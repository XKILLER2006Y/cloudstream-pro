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
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

/**
 * End-to-end protocol simulations for the cast stack.
 *
 * These tests run the production [CastProxyServer] and [DlnaCastEngine] code against a fake
 * HTTP CDN and a fake DLNA MediaRenderer on loopback, so the exact wire behavior a real TV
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
    fun `SSDP LOCATION parsing is case insensitive and ignores missing headers`() {
        val response = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nlocation: http://192.168.1.5:52323/dmr.xml\r\nST: upnp:rootdevice\r\n\r\n"
        assertEquals(
            "http://192.168.1.5:52323/dmr.xml",
            DlnaCastEngine.extractHeader(response, "LOCATION")
        )
        assertNull(DlnaCastEngine.extractHeader("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n\r\n", "LOCATION"))
        assertEquals(
            "http://192.168.1.6/desc.xml",
            DlnaCastEngine.extractHeader(
                "HTTP/1.1 200 OK\nLOCATION: http://192.168.1.6/desc.xml\n\n",
                "LOCATION"
            )
        )
    }

    // ---------------------------------------------------------------------------------------
    // Proxy: HLS and subtitles
    // ---------------------------------------------------------------------------------------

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
    fun `WebVTT subtitle is converted to numbered SRT for DLNA TVs`() {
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

    // ---------------------------------------------------------------------------------------
    // DLNA engine: SOAP AVTransport against a fake renderer
    // ---------------------------------------------------------------------------------------

    @Test
    fun `SetAVTransportURI escapes URLs and metadata into valid SOAP XML`() {
        val captured = Collections.synchronizedList(mutableListOf<CapturedRequest>())
        val renderer = soapRenderer(captured)
        closeables += renderer
        val device = testDevice(renderer)

        val mediaUrl = "http://192.168.1.20:8123/stream/abc123/video.mkv?x=1&y=2"
        val result = runBlocking {
            DlnaCastEngine.setAvTransportUri(
                device = device,
                mediaUrl = mediaUrl,
                title = "Tom & Jerry <4K> \"cut\"",
                mimeType = "video/x-matroska",
                subtitleUrl = "http://192.168.1.20:8123/sub/abc123/0.srt",
                supportsRange = true,
            )
        }
        assertTrue(result.isSuccess)
        assertEquals(1, captured.size)
        val request = captured.first()
        assertEquals(
            "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"",
            request.soapAction
        )
        assertTrue(request.body.contains("SetAVTransportURI"))

        val soapDoc = parseXml(request.body)
        val currentUri = textOf(soapDoc, "CurrentURI")
        assertEquals(mediaUrl, currentUri)

        val metadataText = textOf(soapDoc, "CurrentURIMetaData")
        assertTrue(metadataText.startsWith("<DIDL-Lite"))
        val didlDoc = parseXml(metadataText)
        assertEquals("Tom & Jerry <4K> \"cut\"", textOf(didlDoc, "dc:title"))
        val resNode = didlDoc.getElementsByTagName("res").item(0) as Element
        assertEquals(mediaUrl, resNode.textContent)
        assertTrue(resNode.getAttribute("protocolInfo").contains("DLNA.ORG_OP=01"))
        assertEquals(2, didlDoc.getElementsByTagName("res").length)
    }

    @Test
    fun `SetAVTransportURI retries with bare metadata when the renderer rejects DIDL`() {
        val captured = Collections.synchronizedList(mutableListOf<CapturedRequest>())
        var rejectFirst = true
        val renderer = FakeServer { exchange ->
            val body = exchange.readBodyText()
            captured += CapturedRequest(
                exchange.requestHeaders.getFirst("SOAPACTION").orEmpty(),
                body
            )
            if (rejectFirst) {
                rejectFirst = false
                exchange.respondText(500, "UPnP error 714")
            } else {
                exchange.respondText(200, soapEnvelope("SetAVTransportURI"))
            }
        }
        closeables += renderer

        val result = runBlocking {
            DlnaCastEngine.setAvTransportUri(
                device = testDevice(renderer),
                mediaUrl = "http://192.168.1.20:8123/stream/abc/video.mp4",
                title = "Movie",
                mimeType = "video/mp4",
            )
        }
        assertTrue(result.isSuccess)
        assertEquals(2, captured.size)
        val fallbackDoc = parseXml(captured[1].body)
        assertEquals("", textOf(fallbackDoc, "CurrentURIMetaData"))
    }

    @Test
    fun `Play Seek volume and transport info speak correct SOAP actions`() {
        val captured = Collections.synchronizedList(mutableListOf<CapturedRequest>())
        val renderer = FakeServer { exchange ->
            val body = exchange.readBodyText()
            val action = exchange.requestHeaders.getFirst("SOAPACTION").orEmpty()
            captured += CapturedRequest(action, body)
            val response = when {
                action.contains("#GetTransportInfo") -> soapEnvelope(
                    "GetTransportInfoResponse",
                    "<CurrentTransportState>PLAYING</CurrentTransportState>" +
                        "<CurrentTransportStatus>OK</CurrentTransportStatus>"
                )
                action.contains("#GetPositionInfo") -> soapEnvelope(
                    "GetPositionInfoResponse",
                    "<RelTime>00:01:23</RelTime>" +
                        "<TrackDuration>01:52:09</TrackDuration>" +
                        "<TrackURI>http://192.168.1.20:8123/stream/x/video.mkv</TrackURI>"
                )
                action.contains("#GetVolume") -> soapEnvelope(
                    "GetVolumeResponse",
                    "<CurrentVolume>42</CurrentVolume>"
                )
                else -> soapEnvelope(action.substringAfter('#').substringBefore('"'), "<Result>OK</Result>")
            }
            exchange.respondText(200, response)
        }
        closeables += renderer
        val device = testDevice(renderer)

        runBlocking {
            assertTrue(DlnaCastEngine.play(device).isSuccess)
            assertTrue(DlnaCastEngine.seek(device, 10_000L).isSuccess)
            val info = DlnaCastEngine.getTransportInfo(device)
            assertEquals("PLAYING", info?.state)
            assertEquals("OK", info?.status)
            val pos = DlnaCastEngine.getPositionInfo(device)
            assertEquals(83_000L, pos?.positionMs)
            assertEquals(6_729_000L, pos?.durationMs)
            assertEquals(42, DlnaCastEngine.getVolume(device))
            assertTrue(DlnaCastEngine.setVolume(device, 150).isSuccess)
        }

        assertTrue(captured.any { it.body.contains("<Speed>1</Speed>") })
        assertTrue(captured.any { it.body.contains("<Target>00:00:10</Target>") })
        assertTrue(captured.any { it.body.contains("<DesiredVolume>100</DesiredVolume>") })
    }

    @Test
    fun `renderer without RenderingControl fails volume gracefully`() {
        val renderer = FakeServer { exchange -> exchange.respondText(200, soapEnvelope("GetVolume")) }
        closeables += renderer
        val device = testDevice(renderer).copy(renderingControlUrl = null)

        val info = runBlocking { DlnaCastEngine.getVolume(device) }
        assertNull(info)
        val set = runBlocking { DlnaCastEngine.setVolume(device, 30) }
        assertFalse(set.isSuccess)
    }

    // ---------------------------------------------------------------------------------------
    // Pure parsers and edge cases
    // ---------------------------------------------------------------------------------------

    @Test
    fun `parseDeviceXml handles URLBase absolute and relative control paths`() {
        val withBase = DlnaCastEngine.parseDeviceXml(
            "http://192.168.1.50:4000/desc.xml",
            """
                <root>
                  <URLBase>http://192.168.1.50:9999/upnp</URLBase>
                  <device>
                    <friendlyName>Base TV</friendlyName>
                    <UDN>uuid:base</UDN>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                        <controlURL>control/AVT</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </root>
            """.trimIndent()
        )
        assertNotNull(withBase)
        assertEquals("http://192.168.1.50:9999/upnp/control/AVT", withBase!!.avTransportControlUrl)
        assertEquals("Base TV", withBase.friendlyName)

        val absolute = DlnaCastEngine.parseDeviceXml(
            "http://192.168.1.50:4000/desc.xml",
            """
                <root><device>
                  <friendlyName>Absolute</friendlyName>
                  <UDN>uuid:abs</UDN>
                  <serviceList><service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>http://10.0.0.9:5555/avt</controlURL>
                  </service></serviceList>
                </device></root>
            """.trimIndent()
        )
        assertEquals("http://10.0.0.9:5555/avt", absolute!!.avTransportControlUrl)
    }

    @Test
    fun `parseDeviceXml falls back to model then host and rejects malformed documents`() {
        val modelFallback = DlnaCastEngine.parseDeviceXml(
            "http://192.168.1.77:1234/desc.xml",
            """
                <root><device>
                  <modelName>X90J</modelName>
                  <UDN>uuid:model</UDN>
                  <serviceList><service>
                    <serviceType>AVTransport</serviceType>
                    <controlURL>/ctl</controlURL>
                  </service></serviceList>
                </device></root>
            """.trimIndent()
        )
        assertEquals("X90J", modelFallback!!.friendlyName)
        assertEquals("http://192.168.1.77:1234/ctl", modelFallback.avTransportControlUrl)

        val hostFallback = DlnaCastEngine.parseDeviceXml(
            "http://192.168.1.88:1234/desc.xml",
            """
                <root><device>
                  <UDN>uuid:host</UDN>
                  <serviceList><service>
                    <serviceType>AVTransport</serviceType>
                    <controlURL>/ctl</controlURL>
                  </service></serviceList>
                </device></root>
            """.trimIndent()
        )
        assertEquals("192.168.1.88", hostFallback!!.friendlyName)

        assertNull(
            DlnaCastEngine.parseDeviceXml(
                "http://192.168.1.1/desc.xml",
                "<root><device><friendlyName>broken"
            )
        )
        assertNull(
            DlnaCastEngine.parseDeviceXml(
                "http://192.168.1.1/desc.xml",
                "<root/>"
            )
        )
    }

    @Test
    fun `resolveUrl handles ports paths queries and missing trailing slashes`() {
        assertEquals(
            "http://10.0.0.2:1234/a/b",
            DlnaCastEngine.resolveUrl("http://10.0.0.2:1234/a/", "b")
        )
        assertEquals(
            "http://10.0.0.2:1234/ctl?x=1",
            DlnaCastEngine.resolveUrl("http://10.0.0.2:1234", "/ctl?x=1")
        )
        assertEquals(
            "http://10.0.0.2:1234/upnp/control",
            DlnaCastEngine.resolveUrl("http://10.0.0.2:1234/desc.xml", "upnp/control")
        )
    }

    @Test
    fun `DLNA time parsing tolerates renderer quirks`() {
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs(null))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs(""))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs("NOT_IMPLEMENTED"))
        assertEquals(0L, DlnaCastEngine.parseDlnaTimeMs("00:00:00"))
        assertEquals(3_723_000L, DlnaCastEngine.parseDlnaTimeMs("01:02:03"))
        assertEquals(3_723_000L, DlnaCastEngine.parseDlnaTimeMs("1:2:3"))
        assertEquals(3_723_000L, DlnaCastEngine.parseDlnaTimeMs("01:02:03.999"))
        assertEquals(360_000_000L, DlnaCastEngine.parseDlnaTimeMs("100:00:00"))
        assertEquals("01:02:03", DlnaCastEngine.formatDlnaTime(3_723_999L))
        assertEquals("00:00:00", DlnaCastEngine.formatDlnaTime(-50L))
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
    fun `sink protocol info becomes a capability profile`() {
        val profile = DlnaCapabilities.parseSinkProtocolInfo(
            "http-get:*:video/mp4:DLNA.ORG_PN=AVC_MP4_HP_HD_AAC," +
                "http-get:*:video/x-matroska:*," +
                "http-get:*:audio/mpeg:*," +
                "http-get:*:video/mp2t:*"
        )
        assertNotNull(profile)
        assertEquals(true, DlnaCapabilities.supportFor(profile, "video/mp4"))
        assertEquals(true, DlnaCapabilities.supportFor(profile, "video/x-matroska; codecs=hvc1"))
        assertEquals(true, DlnaCapabilities.supportFor(profile, "video/mp2t"))
        assertEquals(false, DlnaCapabilities.supportFor(profile, "video/quicktime"))
        assertEquals(2, DlnaCapabilities.supportRank(profile, "video/mp4"))
        assertEquals(0, DlnaCapabilities.supportRank(profile, "video/quicktime"))
    }

    @Test
    fun `capability matching handles wildcards unknown and empty lists`() {
        val wildcard = DlnaCapabilities.parseSinkProtocolInfo("http-get:*:*:*")
        assertEquals(true, DlnaCapabilities.supportFor(wildcard, "video/hevc"))

        val audioOnly = DlnaCapabilities.parseSinkProtocolInfo("http-get:*:audio/mpeg:*")
        assertNotNull(audioOnly)
        assertEquals(null, DlnaCapabilities.supportFor(audioOnly, "video/mp4"))
        assertEquals(false, DlnaCapabilities.supportFor(audioOnly, "audio/flac"))

        assertNull(DlnaCapabilities.parseSinkProtocolInfo(null))
        assertNull(DlnaCapabilities.parseSinkProtocolInfo(""))
        assertNull(DlnaCapabilities.parseSinkProtocolInfo("not,a,valid,list"))
        assertNull(DlnaCapabilities.supportFor(null, "video/mp4"))
        assertNull(DlnaCapabilities.supportFor(wildcard, null))
    }

    @Test
    fun `renderer protocol info is fetched over ConnectionManager SOAP`() {
        val renderer = FakeServer { exchange ->
            val action = exchange.requestHeaders.getFirst("SOAPACTION").orEmpty()
            if (action.contains("GetProtocolInfo")) {
                exchange.respondText(
                    200,
                    soapEnvelope(
                        "GetProtocolInfo",
                        "<SourceProtocolInfo></SourceProtocolInfo>" +
                            "<SinkProtocolInfo>http-get:*:video/mp4:*,http-get:*:video/mp2t:*</SinkProtocolInfo>"
                    )
                )
            } else {
                exchange.respondText(200, soapEnvelope(action.substringAfterLast('#')))
            }
        }
        closeables += renderer
        val device = testDevice(renderer)

        val csv = runBlocking { DlnaCastEngine.getSinkProtocolInfo(device) }
        assertNotNull(csv)
        val profile = DlnaCapabilities.parseSinkProtocolInfo(csv)
        assertEquals(true, DlnaCapabilities.supportFor(profile, "video/mp4"))
        assertEquals(false, DlnaCapabilities.supportFor(profile, "video/x-matroska"))
    }

    @Test
    fun `remembered device round trips through the storage codec`() {
        val remembered = CastDeviceMemory.RememberedDlna(
            udn = "uuid:living-room",
            name = "Living Room TV",
            manufacturer = "Sony",
            modelName = "KD-55X90J",
            locationUrl = "http://192.168.1.40:52323/dmr.xml",
            host = "192.168.1.40",
            avTransportUrl = "http://192.168.1.40:52323/AVTransport",
            renderingControlUrl = "http://192.168.1.40:52323/RenderingControl",
            connectionManagerUrl = "http://192.168.1.40:52323/ConnectionManager",
            lastUsedAtMs = 1234L,
        )
        val decoded = CastDeviceMemory.decode(CastDeviceMemory.encode(remembered))
        assertEquals(remembered, decoded)

        val device = decoded!!.toDevice()
        assertEquals("Living Room TV", device.friendlyName)
        assertEquals("http://192.168.1.40:52323/AVTransport", device.avTransportControlUrl)
        assertEquals("http://192.168.1.40:52323/ConnectionManager", device.connectionManagerControlUrl)

        assertNull(CastDeviceMemory.decode(null))
        assertNull(CastDeviceMemory.decode("not json"))
        assertNull(CastDeviceMemory.decode(""))
    }

    @Test
    fun `parseDeviceXml resolves the ConnectionManager control url`() {
        val device = DlnaCastEngine.parseDeviceXml(
            "http://192.168.1.60:8080/desc.xml",
            """
                <root><device>
                  <friendlyName>CM TV</friendlyName>
                  <UDN>uuid:cm</UDN>
                  <serviceList>
                    <service>
                      <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                      <controlURL>/avt</controlURL>
                    </service>
                    <service>
                      <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
                      <controlURL>/cm</controlURL>
                    </service>
                  </serviceList>
                </device></root>
            """.trimIndent()
        )
        assertNotNull(device)
        assertEquals("http://192.168.1.60:8080/cm", device!!.connectionManagerControlUrl)
    }

    @Test
    fun `auto advance only fires on a real end of playback`() {
        val duration = 24 * 60_000L
        // The initial STOPPED while the TV is still probing must not advance.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", 0L, duration, 0L, hasPlayed = false, alreadyAdvanced = false
            )
        )
        // Mid-episode stop (user pressed stop) must not advance.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", 12 * 60_000L, duration, 12 * 60_000L, hasPlayed = true, alreadyAdvanced = false
            )
        )
        // Paused near the end is still a user action.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "PAUSED_PLAYBACK", duration - 1_000L, duration, duration - 2_000L, true, false
            )
        )
        // Renderer reports STOPPED at the final position.
        assertTrue(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", duration - 1_000L, duration, duration - 3_000L, true, false
            )
        )
        // Some renderers reset position to zero when stopping; the previous poll covers it.
        assertTrue(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", 0L, duration, duration - 2_000L, true, false
            )
        )
        assertTrue(
            CastAutoAdvance.shouldAdvance(
                "NO_MEDIA_PRESENT", 0L, duration, duration - 2_000L, true, false
            )
        )
        // Only once per load.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", duration, duration, duration, true, alreadyAdvanced = true
            )
        )
        // Unknown duration cannot be classified as the end.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "STOPPED", 0L, 0L, 0L, true, false
            )
        )
    }

    @Test
    fun `renderer that never stops is advanced once pinned at the end`() {
        val duration = 24 * 60_000L
        val end = duration - 500L
        // A single pinned poll could be a buffer hiccup in the final seconds.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "PLAYING", end, duration, end, true, false, nearEndPlayingPolls = 1
            )
        )
        assertTrue(
            CastAutoAdvance.shouldAdvance(
                "PLAYING", end, duration, end, true, false, nearEndPlayingPolls = 2
            )
        )
        // Position still moving at the reported end (bad duration metadata) must not advance.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "PLAYING", end, duration, duration - 20_000L, true, false, nearEndPlayingPolls = 0
            )
        )
        // A pause at the end is a user action.
        assertFalse(
            CastAutoAdvance.shouldAdvance(
                "PAUSED_PLAYBACK", end, duration, end, true, false, nearEndPlayingPolls = 5
            )
        )
    }

    @Test
    fun `next episode prefetch starts in the final stretch and only once`() {
        val duration = 100_000L
        assertFalse(CastAutoAdvance.shouldPrefetchNext(84_999L, duration, hasNext = true, alreadyAttempted = false))
        assertTrue(CastAutoAdvance.shouldPrefetchNext(85_000L, duration, hasNext = true, alreadyAttempted = false))
        assertFalse(CastAutoAdvance.shouldPrefetchNext(85_000L, duration, hasNext = false, alreadyAttempted = false))
        assertFalse(CastAutoAdvance.shouldPrefetchNext(85_000L, duration, hasNext = true, alreadyAttempted = true))
        assertFalse(CastAutoAdvance.shouldPrefetchNext(10_000L, 0L, hasNext = true, alreadyAttempted = false))
    }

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

    @Test
    fun `dlna local preflight rejects only an explicit mismatch`() {
        val mp4Only = DlnaCapabilities.parseSinkProtocolInfo(
            "http-get:*:video/mp4:*,http-get:*:audio/mpeg:*"
        )
        assertTrue(CastCodecs.dlnaRejects(mp4Only, "video/x-matroska"))
        assertFalse(CastCodecs.dlnaRejects(mp4Only, "video/mp4"))
        assertFalse(CastCodecs.dlnaRejects(null, "video/x-matroska"))
        val wildcard = DlnaCapabilities.parseSinkProtocolInfo("http-get:*:*:*")
        assertFalse(CastCodecs.dlnaRejects(wildcard, "video/x-matroska"))
    }

    // ---------------------------------------------------------------------------------------
    // Fake world helpers
    // ---------------------------------------------------------------------------------------

    private fun videoLink(url: String) = ExtractorLink(
        source = "test",
        name = "Mirror 1080p",
        url = url,
        referer = "",
        quality = 1080,
        type = ExtractorLinkType.VIDEO,
    )

    private fun subtitle(url: String) = SubtitleData(
        originalName = "English",
        nameSuffix = "",
        url = url,
        origin = SubtitleOrigin.URL,
        mimeType = "text/srt",
        headers = emptyMap(),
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

    private fun testDevice(renderer: FakeServer): DlnaCastEngine.DlnaDevice {
        return DlnaCastEngine.DlnaDevice(
            udn = "uuid:fake-renderer",
            friendlyName = "Fake BRAVIA",
            manufacturer = "Test",
            modelName = "KD-TEST",
            locationUrl = "${renderer.baseUrl}/description.xml",
            host = "127.0.0.1",
            avTransportControlUrl = "${renderer.baseUrl}/avt",
            renderingControlUrl = "${renderer.baseUrl}/rc",
            connectionManagerControlUrl = "${renderer.baseUrl}/cm",
        )
    }

    private fun soapRenderer(captured: MutableList<CapturedRequest>): FakeServer {
        return FakeServer { exchange ->
            val body = exchange.readBodyText()
            val action = exchange.requestHeaders.getFirst("SOAPACTION").orEmpty()
            captured += CapturedRequest(action, body)
            exchange.respondText(200, soapEnvelope("SetAVTransportURI"))
        }
    }

    private fun soapEnvelope(action: String, inner: String = "<Result>OK</Result>"): String {
        val cleanAction = action.substringAfterLast('#')
        return """<?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:${cleanAction}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  $inner
                </u:${cleanAction}Response>
              </s:Body>
            </s:Envelope>""".trimIndent()
    }

    private data class CapturedRequest(val soapAction: String, val body: String)

    private fun parseXml(xml: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(xml.byteInputStream())
    }

    private fun textOf(doc: org.w3c.dom.Document, tag: String): String {
        val nodes = doc.getElementsByTagName(tag)
        return if (nodes.length > 0) nodes.item(0).textContent else ""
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

        val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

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
