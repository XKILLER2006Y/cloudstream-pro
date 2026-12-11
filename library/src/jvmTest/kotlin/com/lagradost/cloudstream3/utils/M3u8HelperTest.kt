package com.lagradost.cloudstream3.utils

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.Collections
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class M3u8HelperTest {
    private lateinit var server: HttpServer
    private lateinit var host: String
    private val requestedPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val segment = ByteArray(256) { (it or 0x80).toByte() }
    private val initSegment = ByteArray(128) { it.toByte() }

    @BeforeTest
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        host = "127.0.0.1:${server.address.port}"
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requestedPaths += path
            val body = when (path) {
                "/a/b/index.m3u8" -> playlist(key = null).encodeToByteArray()
                "/a/b/encrypted.m3u8" -> playlist(key = "/keys/k.bin").encodeToByteArray()
                "/a/b/seg0.ts", "/root/seg1.ts", "/proto/seg2.ts" -> segment
                "/keys/k.bin" -> ByteArray(16)
                "/fmp4/index.m3u8" -> fmp4Playlist(uri = "init.mp4").encodeToByteArray()
                "/fmp4-ranged/index.m3u8" -> fmp4Playlist(uri = "init.mp4", byteRange = "64@32").encodeToByteArray()
                "/fmp4/init.mp4", "/fmp4-ranged/init.mp4" -> initSegment
                "/fmp4/seg0.m4s", "/fmp4/seg1.m4s",
                "/fmp4-ranged/seg0.m4s", "/fmp4-ranged/seg1.m4s" -> segment
                else -> null
            }
            val bytes = body ?: "404 not found".encodeToByteArray()
            exchange.sendResponseHeaders(if (body == null) 404 else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
    }

    private fun playlist(key: String?): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        if (key != null) appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"$key\"")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.ts")
        appendLine("#EXTINF:10.0,")
        appendLine("/root/seg1.ts")
        appendLine("#EXTINF:10.0,")
        appendLine("//$host/proto/seg2.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * A media playlist in the fMP4 layout: the .m4s fragments carry only movie
     * fragments (moof/mdat) and are undecodable without the #EXT-X-MAP header,
     * which holds ftyp and moov.
     */
    private fun fmp4Playlist(uri: String, byteRange: String? = null): String = buildString {
        val range = if (byteRange != null) ",BYTERANGE=\"$byteRange\"" else ""
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-MAP:URI=\"$uri\"$range")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.m4s")
        appendLine("#EXTINF:10.0,")
        appendLine("seg1.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    @Test
    fun hslLazyResolvesSegmentUrlsAgainstPlaylistUrl() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/a/b/index.m3u8?token=abc"),
            requireAudio = false,
        )

        assertEquals(
            listOf(
                "http://$host/a/b/seg0.ts",
                "http://$host/root/seg1.ts",
                "http://$host/proto/seg2.ts",
            ),
            data.allTsLinks.map { it.url },
        )
        for (index in 0 until data.size) {
            assertContentEquals(segment, data.resolveLink(index))
        }
    }

    @Test
    fun hslLazyResolvesKeyUrlAgainstPlaylistUrl() = runBlocking {
        M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/a/b/encrypted.m3u8"),
            requireAudio = false,
        )

        assertTrue("/keys/k.bin" in requestedPaths, "requested: $requestedPaths")
    }

    @Test
    fun hslLazyExposesTheInitSegmentOfAnFmp4Playlist() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/fmp4/index.m3u8"),
            requireAudio = false,
        )

        assertEquals(M3u8Helper2.HlsSegmentFormat.FMP4, data.segmentFormat)
        assertEquals("mp4", data.segmentFormat.extension)
        assertEquals("http://$host/fmp4/init.mp4", data.initializationSegment?.url)
        // The concatenation of the fragments is not a file until this header is
        // in front of it; without it the download opens nowhere.
        assertContentEquals(initSegment, data.resolveInitialization())
    }

    @Test
    fun hslLazyAppliesTheInitSegmentByteRange() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/fmp4-ranged/index.m3u8"),
            requireAudio = false,
        )

        assertContentEquals(initSegment.copyOfRange(32, 96), data.resolveInitialization())
    }

    @Test
    fun hslLazyReportsMpegTsWhenThePlaylistHasNoInitSegment() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/a/b/index.m3u8"),
            requireAudio = false,
        )

        assertEquals(M3u8Helper2.HlsSegmentFormat.MPEG_TS, data.segmentFormat)
        assertEquals("ts", data.segmentFormat.extension)
        assertNull(data.initializationSegment)
        assertNull(data.resolveInitialization())
    }
}
