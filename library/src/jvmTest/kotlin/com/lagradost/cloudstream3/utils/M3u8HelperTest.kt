package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.ErrorLoadingException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.Collections
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class M3u8HelperTest {
    private lateinit var server: HttpServer
    private lateinit var host: String
    private var crossOriginHost: String? = null
    private val requestedPaths: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val requestedHeaders: MutableMap<String, Map<String, String>> =
        Collections.synchronizedMap(mutableMapOf())
    private val segment = ByteArray(256) { (it or 0x80).toByte() }
    private val errorHtml =
        "<html><body><h1>503 Service Unavailable</h1><p>upstream failure</p></body></html>"
            .repeat(3)
            .encodeToByteArray()
    private val rangedMedia = ByteArray(200) { (it or 0x80).toByte() }
    private val initSegment = ByteArray(128) { it.toByte() }
    private val rotationKey1 = ByteArray(16) { (it + 1).toByte() }
    private val rotationKey2 = ByteArray(16) { (it + 33).toByte() }
    private val rotationIv1 = ByteArray(16) { (0xA0 + it).toByte() }
    private val rotationPlain0 = ByteArray(180) { (it or 0x40).toByte() }
    private val rotationPlain1 = ByteArray(180) { (it or 0x20).toByte() }
    private val rotationEncrypted0 = encrypt(rotationKey1, rotationIv1, rotationPlain0)
    private val rotationEncrypted1 = encrypt(rotationKey2, bigEndianIv(4), rotationPlain1)
    private val rotationEncryptedInit = encrypt(rotationKey1, rotationIv1, initSegment)
    private val gapEncrypted0 = encrypt(rotationKey1, bigEndianIv(3), rotationPlain0)
    private val gapEncrypted2 = encrypt(rotationKey1, bigEndianIv(5), rotationPlain1)
    private val shortIvEncrypted = encrypt(rotationKey1, bigEndianIv(1), rotationPlain0)

    // ---- cbcs (SAMPLE-AES fMP4) fixtures ----------------------------------

    private val cbcsKey = ByteArray(16)
    private val cbcsSampleIv0 = ByteArray(16) { (0x30 + it).toByte() }
    private val cbcsSampleIv1 = ByteArray(16) { (0x60 + it).toByte() }
    private val cbcsPlain0 = ByteArray(112) { (it * 3 + 1).toByte() }
    private val cbcsPlain1 = ByteArray(96) { (it * 5 + 2).toByte() }
    private val cbcsSubsamples = listOf(
        listOf(16 to 64, 8 to 24),
        listOf(0 to 96),
    )
    private val cbcsInitFixture = cbcsInit(crypt = 1, skip = 9, ivSize = 16)
    private val cbcsSegmentFixture = cbcsFragment(
        plainSamples = listOf(cbcsPlain0, cbcsPlain1),
        ivs = listOf(cbcsSampleIv0, cbcsSampleIv1),
        subsamples = cbcsSubsamples,
    )

    private val cbcsConstantIv = ByteArray(16) { (0x90 + it).toByte() }
    private val cbcsConstantPlain = ByteArray(64) { (it * 7 + 3).toByte() }
    private val cbcsConstantInit =
        cbcsInit(crypt = 1, skip = 0, ivSize = 0, constantIv = cbcsConstantIv)
    private val cbcsConstantSegment = cbcsFragment(
        plainSamples = listOf(cbcsConstantPlain),
        ivs = listOf(cbcsConstantIv),
        subsamples = listOf(null),
        ivSize = 0,
        crypt = 1,
        skip = 0,
        includeSenc = false,
    )

    private val cbcsCencInit = cbcsInit(scheme = "cenc")
    private val cbcsCencSegment = cbcsFragment(
        plainSamples = listOf(cbcsConstantPlain),
        ivs = listOf(cbcsSampleIv0),
        subsamples = listOf(null),
    )

    // 1:1 pattern over a 64-byte protected range gives two separate crypt runs
    // inside one subsample, which must share one CBC chain.
    private val cbcsPatternPlain = ByteArray(80) { (it * 11 + 5).toByte() }
    private val cbcsPatternInit = cbcsInit(crypt = 1, skip = 1, ivSize = 16)
    private val cbcsPatternSegment = cbcsFragment(
        plainSamples = listOf(cbcsPatternPlain),
        ivs = listOf(cbcsSampleIv0),
        subsamples = listOf(listOf(0 to 64, 4 to 12)),
        crypt = 1,
        skip = 1,
    )

    @BeforeTest
    fun setUp() {
        requestedPaths.clear()
        requestedHeaders.clear()
        crossOriginHost = null
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        host = "127.0.0.1:${server.address.port}"
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requestedPaths += path
            if (path.startsWith("/auth/")) {
                requestedHeaders[path] = exchange.requestHeaders.entries.associate { entry ->
                    entry.key.lowercase() to entry.value.firstOrNull().orEmpty()
                }
            }
            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (rangeHeader != null &&
                (path == "/ranged-206/media.bin" || path == "/fmp4-ranged-206/init.mp4")
            ) {
                // A server that honours Range, unlike the 200-only endpoints
                // below. resolveLink must not slice a 206 body twice.
                val source = if (path.endsWith("init.mp4")) initSegment else rangedMedia
                val start = rangeHeader.removePrefix("bytes=").substringBefore('-').toInt()
                val end = rangeHeader.substringAfter('-').toInt()
                val slice = source.copyOfRange(start, end + 1)
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${source.size}")
                exchange.sendResponseHeaders(206, slice.size.toLong())
                exchange.responseBody.use { it.write(slice) }
                return@createContext
            }
            val statusBody = when (path) {
                "/badstatus/media503.ts" -> 503 to errorHtml
                "/badstatus/media404.ts" -> 404 to errorHtml
                "/badstatus-init/init503.mp4" -> 503 to errorHtml
                else -> null
            }
            if (statusBody != null) {
                exchange.sendResponseHeaders(statusBody.first, statusBody.second.size.toLong())
                exchange.responseBody.use { it.write(statusBody.second) }
                return@createContext
            }
            if (path == "/badrange/media.bin") {
                val payload = rangedMedia.copyOfRange(0, 50)
                exchange.responseHeaders.add("Content-Range", "bytes 0-49/${rangedMedia.size}")
                exchange.sendResponseHeaders(206, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
                return@createContext
            }
            val body = when (path) {
                "/a/b/index.m3u8" -> playlist(key = null).encodeToByteArray()
                "/a/b/encrypted.m3u8" -> playlist(key = "/keys/k.bin").encodeToByteArray()
                "/a/b/sample-aes.m3u8" -> playlist(key = "/keys/k.bin", method = "SAMPLE-AES").encodeToByteArray()
                "/comma-key/index.m3u8" -> playlist(key = "/keys/k,comma.bin").encodeToByteArray()
                "/comma-key/seg0.ts" -> segment
                "/comma-map/index.m3u8" -> fmp4Playlist(uri = "init,comma.mp4").encodeToByteArray()
                "/comma-map/init,comma.mp4" -> initSegment
                "/comma-map/seg0.m4s", "/comma-map/seg1.m4s" -> segment
                "/a/b/seg0.ts", "/root/seg1.ts", "/proto/seg2.ts" -> segment
                "/keys/k.bin", "/keys/k,comma.bin" -> ByteArray(16)
                "/fmp4/index.m3u8" -> fmp4Playlist(uri = "init.mp4").encodeToByteArray()
                "/fmp4-ranged/index.m3u8" -> fmp4Playlist(uri = "init.mp4", byteRange = "64@32").encodeToByteArray()
                "/fmp4/init.mp4", "/fmp4-ranged/init.mp4", "/fmp4-ranged-206/init.mp4" -> initSegment
                "/fmp4/seg0.m4s", "/fmp4/seg1.m4s",
                "/fmp4-ranged/seg0.m4s", "/fmp4-ranged/seg1.m4s" -> segment
                "/ranged/index.m3u8", "/ranged-206/index.m3u8" -> rangedPlaylist().encodeToByteArray()
                "/ranged/media.bin", "/ranged-206/media.bin" -> rangedMedia
                "/fmp4-ranged-206/index.m3u8" -> fmp4Playlist(uri = "init.mp4", byteRange = "64@32").encodeToByteArray()
                "/rot/rotation.m3u8" -> rotationPlaylist().encodeToByteArray()
                "/rot/none.m3u8" -> methodNonePlaylist().encodeToByteArray()
                "/rot/gap.m3u8" -> gapPlaylist().encodeToByteArray()
                "/rot/all-gap.m3u8" -> allGapPlaylist().encodeToByteArray()
                "/rankgap/index.m3u8" -> rangedGapPlaylist().encodeToByteArray()
                "/rankgap/media.bin" -> rangedMedia
                "/rot/keyformat.m3u8" -> nonIdentityKeyFormatPlaylist().encodeToByteArray()
                "/rot/bad-iv.m3u8" -> malformedIvPlaylist().encodeToByteArray()
                "/rot/short-iv.m3u8" -> shortIvPlaylist().encodeToByteArray()
                "/rot/short-iv.ts" -> shortIvEncrypted
                "/rot-fmp4/index.m3u8" -> encryptedMapPlaylist().encodeToByteArray()
                "/rot-fmp4/changed-map.m3u8" -> changedMapPlaylist().encodeToByteArray()
                "/fmp4-repeated/index.m3u8" -> repeatedMapPlaylist().encodeToByteArray()
                "/rot-fmp4/init.mp4" -> rotationEncryptedInit
                "/rot-fmp4/seg0.m4s" -> rotationEncrypted0
                "/rot/seg0.ts" -> rotationEncrypted0
                "/rot/seg1.ts" -> rotationEncrypted1
                "/rot/gap0.ts" -> gapEncrypted0
                "/rot/gap2.ts" -> gapEncrypted2
                "/rot/none0.ts" -> rotationEncrypted0
                "/rot/none1.ts" -> rotationPlain1
                "/keys/k1.bin" -> rotationKey1
                "/keys/k2.bin" -> rotationKey2
                "/ll/parts-only.m3u8" -> partsOnlyPlaylist().encodeToByteArray()
                "/ll/parts-map.m3u8" -> partsOnlyMapPlaylist().encodeToByteArray()
                "/ll/mixed.m3u8" -> mixedLowLatencyPlaylist().encodeToByteArray()
                "/ll/seg0.ts" -> segment
                "/ll/init.mp4" -> initSegment
                "/event/index.m3u8" -> eventPlaylist().encodeToByteArray()
                "/event/three.m3u8" -> eventPlaylist(segmentCount = 3).encodeToByteArray()
                "/event/short.m3u8" -> eventPlaylist(segmentCount = 1).encodeToByteArray()
                "/event/rewritten.m3u8" ->
                    eventPlaylist(firstSegment = "rewritten.ts").encodeToByteArray()
                "/event/finished.m3u8" -> eventPlaylist(endlist = true).encodeToByteArray()
                "/event/seg0.ts", "/event/seg1.ts", "/event/seg2.ts" -> segment
                "/live/index.m3u8" -> livePlaylist().encodeToByteArray()
                "/live/no-target.m3u8" -> livePlaylist(targetDuration = null).encodeToByteArray()
                "/live/fast.m3u8" -> livePlaylist(targetDuration = "0.5").encodeToByteArray()
                "/live/slow.m3u8" -> livePlaylist(targetDuration = "600").encodeToByteArray()
                "/live/seg0.ts" -> segment
                "/vod-type/index.m3u8" -> vodTypePlaylist().encodeToByteArray()
                "/fmp4/other-map.m3u8" ->
                    fmp4Playlist(uri = "other-init.mp4").encodeToByteArray()
                "/cbcs/index.m3u8" ->
                    sampleAesPlaylist("init.mp4", "seg0.m4s").encodeToByteArray()
                "/cbcs/init.mp4" -> cbcsInitFixture
                "/cbcs/seg0.m4s" -> cbcsSegmentFixture
                "/cbcs-const/index.m3u8" ->
                    sampleAesPlaylist("init.mp4", "seg0.m4s").encodeToByteArray()
                "/cbcs-const/init.mp4" -> cbcsConstantInit
                "/cbcs-const/seg0.m4s" -> cbcsConstantSegment
                "/cbcs-cenc/index.m3u8" ->
                    sampleAesPlaylist("init.mp4", "seg0.m4s").encodeToByteArray()
                "/cbcs-cenc/init.mp4" -> cbcsCencInit
                "/cbcs-cenc/seg0.m4s" -> cbcsCencSegment
                "/cbcs-pattern/index.m3u8" ->
                    sampleAesPlaylist("init.mp4", "seg0.m4s").encodeToByteArray()
                "/cbcs-pattern/init.mp4" -> cbcsPatternInit
                "/cbcs-pattern/seg0.m4s" -> cbcsPatternSegment
                "/badstatus/index.m3u8" ->
                    singleSegmentPlaylist("media503.ts").encodeToByteArray()
                "/badstatus/terminal.m3u8" ->
                    singleSegmentPlaylist("media404.ts").encodeToByteArray()
                "/badstatus-init/index.m3u8" ->
                    fmp4Playlist(uri = "init503.mp4").encodeToByteArray()
                "/badrange/index.m3u8" ->
                    singleRangedPlaylist().encodeToByteArray()
                "/badrange/explicit-nan.m3u8" ->
                    byteRangePlaylist("100@abc").encodeToByteArray()
                "/badrange/overflow-offset.m3u8" ->
                    byteRangePlaylist("100@999999999999999999999999").encodeToByteArray()
                "/badrange/overflow-window.m3u8" ->
                    byteRangePlaylist("9223372036854775800@10").encodeToByteArray()
                "/badrange/empty-offset.m3u8" ->
                    byteRangePlaylist("100@").encodeToByteArray()
                "/badrange/map.m3u8" ->
                    fmp4Playlist(uri = "init.mp4", byteRange = "64@abc").encodeToByteArray()
                "/auth/same.m3u8" -> absoluteFmp4Playlist(
                    initUrl = "http://$host/auth/init.mp4",
                    segmentUrl = "http://$host/auth/seg0.m4s",
                ).encodeToByteArray()
                "/auth/cross.m3u8" -> absoluteFmp4Playlist(
                    initUrl = "http://$crossOriginHost/auth/init.mp4",
                    segmentUrl = "http://$crossOriginHost/auth/seg0.m4s",
                ).encodeToByteArray()
                "/auth/key.m3u8" -> absoluteKeyPlaylist(
                    keyUrl = "http://$crossOriginHost/auth/key.bin",
                    segmentUrl = "http://$host/auth/seg0.m4s",
                ).encodeToByteArray()
                "/auth/init.mp4" -> initSegment
                "/auth/seg0.m4s" -> segment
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

    private fun playlist(key: String?, method: String = "AES-128"): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        if (key != null) appendLine("#EXT-X-KEY:METHOD=$method,URI=\"$key\"")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.ts")
        appendLine("#EXTINF:10.0,")
        appendLine("/root/seg1.ts")
        appendLine("#EXTINF:10.0,")
        appendLine("//$host/proto/seg2.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /** A single media segment, used for HTTP status handling tests. */
    private fun singleSegmentPlaylist(segmentName: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXTINF:10.0,")
        appendLine(segmentName)
        appendLine("#EXT-X-ENDLIST")
    }

    /** A single 50-byte window at offset 10, used for Content-Range validation. */
    private fun singleRangedPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:50@10")
        appendLine("media.bin")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * Two media segments that share one resource. The second omits @offset, so
     * it continues where the first sub-range ended (RFC 8216 4.4.4.2).
     */
    private fun rangedPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:100@0")
        appendLine("media.bin")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:100")
        appendLine("media.bin")
        appendLine("#EXT-X-ENDLIST")
    }

    private fun byteRangePlaylist(range: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:$range")
        appendLine("media.bin")
        appendLine("#EXT-X-ENDLIST")
    }

    private fun absoluteFmp4Playlist(initUrl: String, segmentUrl: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-MAP:URI=\"$initUrl\"")
        appendLine("#EXTINF:10.0,")
        appendLine(segmentUrl)
        appendLine("#EXT-X-ENDLIST")
    }

    private fun absoluteKeyPlaylist(keyUrl: String, segmentUrl: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"$keyUrl\"")
        appendLine("#EXTINF:10.0,")
        appendLine(segmentUrl)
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

    /** Two segments under two different keys, one explicit IV and one media-sequence IV. */
    private fun rotationPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MEDIA-SEQUENCE:3")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",IV=0x${rotationIv1.toHex()}")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.ts")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k2.bin\"")
        appendLine("#EXTINF:10.0,")
        appendLine("seg1.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /** An encrypted first segment followed by a clear one. */
    private fun methodNonePlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",IV=0x${rotationIv1.toHex()}")
        appendLine("#EXTINF:10.0,")
        appendLine("none0.ts")
        appendLine("#EXT-X-KEY:METHOD=NONE")
        appendLine("#EXTINF:10.0,")
        appendLine("none1.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * Segment 1 is a gap: listed but with no media. It must be skipped without
     * shifting the media sequence used as the default IV of segment 2.
     */
    private fun gapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MEDIA-SEQUENCE:3")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\"")
        appendLine("#EXTINF:10.0,")
        appendLine("gap0.ts")
        appendLine("#EXT-X-GAP")
        appendLine("#EXTINF:10.0,")
        appendLine("gap1.ts")
        appendLine("#EXTINF:10.0,")
        appendLine("gap2.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    private fun allGapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-GAP")
        appendLine("#EXTINF:10.0,")
        appendLine("gap1.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * A gap segment can still occupy a window of a shared resource; the next
     * segment without an explicit offset must continue after that window.
     */
    private fun rangedGapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-GAP")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:100@0")
        appendLine("media.bin")
        appendLine("#EXTINF:10.0,")
        appendLine("#EXT-X-BYTERANGE:100")
        appendLine("media.bin")
        appendLine("#EXT-X-ENDLIST")
    }

    private fun nonIdentityKeyFormatPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",KEYFORMAT=\"com.apple.streamingkeydelivery\"")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * 16 characters, so the old ASCII fallback produced a 16-byte IV and the
     * segment decrypted to garbage instead of failing at the tag.
     */
    private fun malformedIvPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",IV=0xdeadbeefzzzzzzzz")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /** A short hex IV is legal and is left-padded to 128 bits. */
    private fun shortIvPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",IV=0x1")
        appendLine("#EXTINF:10.0,")
        appendLine("short-iv.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * Apple commonly places the key after the map, while the map is encrypted
     * with the key of the segments that reference it.
     */
    private fun encryptedMapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
        appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"/keys/k1.bin\",IV=0x${rotationIv1.toHex()}")
        appendLine("#EXTINF:10.0,")
        appendLine("seg0.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    private fun changedMapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MAP:URI=\"/fmp4/init.mp4\"")
        appendLine("#EXTINF:10.0,")
        appendLine("/fmp4/seg0.m4s")
        appendLine("#EXT-X-MAP:URI=\"/rot-fmp4/init.mp4\"")
        appendLine("#EXTINF:10.0,")
        appendLine("/fmp4/seg1.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    /** Repeating the same map is legal and must not look like a layout change. */
    private fun repeatedMapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-MAP:URI=\"/fmp4/init.mp4\"")
        appendLine("#EXTINF:10.0,")
        appendLine("/fmp4/seg0.m4s")
        appendLine("#EXT-X-MAP:URI=\"/fmp4/init.mp4\"")
        appendLine("#EXTINF:10.0,")
        appendLine("/fmp4/seg1.m4s")
        appendLine("#EXT-X-ENDLIST")
    }

    /** A live low-latency playlist that has parts but no complete segment yet. */
    private fun partsOnlyPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:9")
        appendLine("#EXT-X-TARGETDURATION:4")
        appendLine("#EXT-X-PART-INF:PART-TARGET=1.0")
        appendLine("#EXT-X-PART:DURATION=1.0,URI=\"part0.m4s\"")
        appendLine("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"part1.m4s\"")
    }

    /** Parts are listed, but the completed segment is also present. */
    private fun mixedLowLatencyPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:9")
        appendLine("#EXT-X-TARGETDURATION:4")
        appendLine("#EXT-X-PART-INF:PART-TARGET=1.0")
        appendLine("#EXT-X-PART:DURATION=1.0,URI=\"part0.m4s\"")
        appendLine("#EXTINF:4.0,")
        appendLine("seg0.ts")
        appendLine("#EXT-X-ENDLIST")
    }

    /**
     * An fMP4 low-latency edge: the map is already declared, the first
     * complete segment is not. The recorder has to write the header before it
     * waits, or the first fragment that appears is undecodable.
     */
    private fun partsOnlyMapPlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:9")
        appendLine("#EXT-X-TARGETDURATION:4")
        appendLine("#EXT-X-PART-INF:PART-TARGET=1.0")
        appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
        appendLine("#EXT-X-PART:DURATION=1.0,URI=\"part0.m4s\"")
        appendLine("#EXT-X-PRELOAD-HINT:TYPE=PART,URI=\"part1.m4s\"")
    }

    /** An append-only event stream; segments are added but never removed. */
    private fun eventPlaylist(
        segmentCount: Int = 2,
        endlist: Boolean = false,
        firstSegment: String = "seg0.ts",
    ): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        appendLine("#EXT-X-TARGETDURATION:4")
        appendLine("#EXT-X-PLAYLIST-TYPE:EVENT")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        val names = listOf(firstSegment) + (1 until segmentCount).map { "seg$it.ts" }
        for (name in names) {
            appendLine("#EXTINF:4.0,")
            appendLine(name)
        }
        if (endlist) appendLine("#EXT-X-ENDLIST")
    }

    /** A sliding live window: no type, no end, segments leave the front. */
    private fun livePlaylist(targetDuration: String? = "6"): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        if (targetDuration != null) appendLine("#EXT-X-TARGETDURATION:$targetDuration")
        appendLine("#EXT-X-MEDIA-SEQUENCE:7")
        appendLine("#EXTINF:6.0,")
        appendLine("seg0.ts")
    }

    /** VOD by declaration: RFC 8216 4.3.3.4 says it cannot change. */
    private fun vodTypePlaylist(): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:3")
        appendLine("#EXT-X-TARGETDURATION:10")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXTINF:10.0,")
        appendLine("/event/seg0.ts")
    }

    /** SAMPLE-AES fMP4: identity key, init map, one fragment. */
    private fun sampleAesPlaylist(init: String, segment: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-VERSION:7")
        appendLine("#EXT-X-TARGETDURATION:4")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"/keys/k.bin\"")
        appendLine("#EXT-X-MAP:URI=\"$init\"")
        appendLine("#EXTINF:4.0,")
        appendLine(segment)
        appendLine("#EXT-X-ENDLIST")
    }

    // ---- minimal ISO-BMFF builders for the cbcs fixtures -------------------

    private fun u16be(value: Int): ByteArray =
        byteArrayOf((value ushr 8).toByte(), value.toByte())

    private fun u32be(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun box(type: String, vararg payload: ByteArray): ByteArray {
        val body = payload.fold(ByteArray(0)) { acc, part -> acc + part }
        return u32be(8 + body.size) + type.encodeToByteArray() + body
    }

    private fun fullBox(type: String, version: Int, flags: Int, vararg payload: ByteArray): ByteArray =
        box(
            type,
            byteArrayOf(version.toByte(), (flags ushr 16).toByte(), (flags ushr 8).toByte(), flags.toByte()),
            *payload,
        )

    private fun tkhd(trackId: Int): ByteArray = fullBox(
        "tkhd", 0, 7,
        u32be(0), u32be(0), u32be(trackId), u32be(0), u32be(0),
    )

    private fun tenc(crypt: Int, skip: Int, ivSize: Int, constantIv: ByteArray?): ByteArray {
        val pattern = ((crypt shl 4) or skip).toByte()
        // FullBox header, reserved byte, pattern byte, isProtected, ivSize, KID.
        val body = byteArrayOf(0, pattern, 1, ivSize.toByte()) + ByteArray(16) +
            if (ivSize == 0) {
                byteArrayOf((constantIv?.size ?: 0).toByte()) + (constantIv ?: ByteArray(0))
            } else {
                ByteArray(0)
            }
        return fullBox("tenc", 1, 0, body)
    }

    private fun schm(scheme: String): ByteArray =
        fullBox("schm", 0, 0, scheme.encodeToByteArray(), u32be(0x00010000))

    private fun cbcsInit(
        scheme: String = "cbcs",
        crypt: Int = 1,
        skip: Int = 9,
        ivSize: Int = 16,
        constantIv: ByteArray? = null,
        trackId: Int = 1,
    ): ByteArray {
        val sinf = box(
            "sinf",
            box("frma", "avc1".encodeToByteArray()),
            schm(scheme),
            box("schi", tenc(crypt, skip, ivSize, constantIv)),
        )
        val encv = box("encv", ByteArray(78), sinf)
        val stsd = fullBox("stsd", 0, 0, u32be(1), encv)
        val trak = box("trak", tkhd(trackId), box("mdia", box("minf", box("stbl", stsd))))
        val ftyp = box("ftyp", "iso6".encodeToByteArray(), u32be(0), "iso6".encodeToByteArray())
        return ftyp + box("moov", trak)
    }

    /**
     * A `moof`+`mdat` pair whose samples are actually encrypted with the
     * cbcs pattern, so decryption is proven against ciphertext.
     */
    private fun cbcsFragment(
        plainSamples: List<ByteArray>,
        ivs: List<ByteArray>,
        subsamples: List<List<Pair<Int, Int>>?>,
        ivSize: Int = 16,
        crypt: Int = 1,
        skip: Int = 9,
        includeSenc: Boolean = true,
        trackId: Int = 1,
    ): ByteArray {
        val encrypted = plainSamples.mapIndexed { i, plain ->
            encryptCbcs(plain, ivs[i], cbcsKey, crypt, skip, subsamples[i])
        }
        val sampleSizes = encrypted.map { it.size }

        fun buildMoof(dataOffset: Int): ByteArray {
            val tfhd = fullBox("tfhd", 0, 0x020000, u32be(trackId))
            val sizes = sampleSizes.fold(ByteArray(0)) { acc, s -> acc + u32be(s) }
            val trun = fullBox("trun", 0, 0x000201, u32be(encrypted.size), u32be(dataOffset), sizes)
            val hasSubsamples = subsamples.any { it != null }
            val senc = if (!includeSenc) {
                ByteArray(0)
            } else {
                var body = u32be(encrypted.size)
                for (i in plainSamples.indices) {
                    if (ivSize > 0) body += ivs[i]
                    if (hasSubsamples) {
                        val map = subsamples[i]
                        body += u16be(map?.size ?: 0)
                        map?.forEach { (clear, enc) -> body += u16be(clear) + u32be(enc) }
                    }
                }
                fullBox("senc", 0, if (hasSubsamples) 0x2 else 0, body)
            }
            return box("moof", box("traf", tfhd, trun, senc))
        }

        val probe = buildMoof(0)
        val moof = buildMoof(probe.size + 8)
        val mdat = box("mdat", *encrypted.toTypedArray())
        return moof + mdat
    }

    private fun encryptCbcs(
        plain: ByteArray,
        iv: ByteArray,
        key: ByteArray,
        crypt: Int,
        skip: Int,
        subsamples: List<Pair<Int, Int>>?,
    ): ByteArray {
        val out = plain.copyOf()
        fun pattern(offset: Int, length: Int) {
            if (length < 16) return
            val blocks = length / 16
            if (skip <= 0) {
                encryptInto(out, offset, blocks * 16, iv, key)
                return
            }
            if (crypt <= 0) return
            // The CBC chain continues across skipped blocks within a subsample.
            var encryptedBlocks = 0
            var block = 0
            while (block < blocks) {
                encryptedBlocks += minOf(crypt, blocks - block)
                block += crypt + skip
            }
            val plaintext = ByteArray(encryptedBlocks * 16)
            var source = 0
            block = 0
            while (block < blocks) {
                val run = minOf(crypt, blocks - block)
                out.copyInto(plaintext, source, offset + block * 16, offset + (block + run) * 16)
                source += run * 16
                block += crypt + skip
            }
            val encrypted = encryptBytes(plaintext, iv, key)
            var destination = 0
            block = 0
            while (block < blocks) {
                val run = minOf(crypt, blocks - block)
                encrypted.copyInto(out, offset + block * 16, destination, destination + run * 16)
                destination += run * 16
                block += crypt + skip
            }
        }
        if (subsamples == null) {
            pattern(0, plain.size)
        } else {
            var offset = 0
            for ((clear, encrypted) in subsamples) {
                offset += clear
                pattern(offset, encrypted)
                offset += encrypted
            }
        }
        return out
    }

    private fun encryptInto(target: ByteArray, offset: Int, length: Int, iv: ByteArray, key: ByteArray) {
        val block = encryptBytes(target.copyOfRange(offset, offset + length), iv, key)
        block.copyInto(target, offset)
    }

    private fun encryptBytes(plain: ByteArray, iv: ByteArray, key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key, "AES"),
            IvParameterSpec(iv.copyOf(16)),
        )
        return cipher.doFinal(plain)
    }

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }

    /**
     * 16-byte big-endian number, the HLS default IV shape.
     *
     * Built from the low byte up on purpose: `value ushr (64)` is not zero on
     * the JVM, the shift count is masked to six bits, so the naive
     * `ushr ((15 - index) * 8)` duplicates low bytes into high positions.
     */
    private fun bigEndianIv(value: Long): ByteArray {
        val bytes = ByteArray(16)
        var remaining = value
        for (index in 15 downTo 0) {
            bytes[index] = remaining.toByte()
            remaining = remaining ushr 8
        }
        return bytes
    }

    private fun encrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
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
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/a/b/encrypted.m3u8"),
            requireAudio = false,
        )

        // Keys are fetched lazily when a segment is resolved, not while
        // parsing the listing.
        assertFalse("/keys/k.bin" in requestedPaths, "key fetched while parsing: $requestedPaths")
        runCatching { data.resolveLink(0) }
        assertTrue("/keys/k.bin" in requestedPaths, "requested: $requestedPaths")
    }

    @Test
    fun headersForTargetUsesFullOriginAndFailsClosedForMalformedUrls() {
        val headers = mapOf(
            "Authorization" to "Bearer token",
            "Cookie" to "sid=secret",
            "Proxy-Authorization" to "Basic abc",
            "X-Keep" to "1",
        )
        assertEquals(
            headers,
            M3u8Helper2.headersForTarget(
                headers,
                originalUrl = "https://cdn.example.com/a/index.m3u8",
                targetUrl = "https://cdn.example.com/b/seg.ts",
            ),
        )
        val stripped = mapOf("X-Keep" to "1")
        assertEquals(
            stripped,
            M3u8Helper2.headersForTarget(
                headers,
                originalUrl = "https://cdn.example.com/a/index.m3u8",
                targetUrl = "https://cdn.example.com:8443/b/seg.ts",
            ),
        )
        assertEquals(
            stripped,
            M3u8Helper2.headersForTarget(
                headers,
                originalUrl = "https://cdn.example.com/a/index.m3u8",
                targetUrl = "http://cdn.example.com/b/seg.ts",
            ),
        )
        assertEquals(
            stripped,
            M3u8Helper2.headersForTarget(
                headers,
                originalUrl = "https://cdn.example.com/a/index.m3u8",
                targetUrl = "https://other.example/b/seg.ts",
            ),
        )
        assertEquals(
            stripped,
            M3u8Helper2.headersForTarget(
                headers,
                originalUrl = "not a url",
                targetUrl = "https://cdn.example.com/b/seg.ts",
            ),
        )
    }

    @Test
    fun hslLazyStripsCredentialsFromCrossOriginSegmentInitAndKeyRequests() = runBlocking {
        val secondaryHeaders = Collections.synchronizedMap(
            mutableMapOf<String, Map<String, String>>()
        )
        val secondary = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        secondary.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            secondaryHeaders[path] = exchange.requestHeaders.entries.associate { entry ->
                entry.key.lowercase() to entry.value.firstOrNull().orEmpty()
            }
            val body = when (path) {
                "/auth/init.mp4" -> initSegment
                "/auth/seg0.m4s" -> segment
                "/auth/key.bin" -> ByteArray(16)
                else -> null
            }
            val bytes = body ?: "not found".encodeToByteArray()
            exchange.sendResponseHeaders(if (body == null) 404 else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        secondary.start()
        try {
            crossOriginHost = "127.0.0.1:${secondary.address.port}"
            val headers = mapOf(
                "Cookie" to "sid=secret",
                "Authorization" to "Bearer token",
                "Proxy-Authorization" to "Basic abc",
                "X-Keep" to "1",
            )
            val data = M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream(
                    "http://$host/auth/cross.m3u8",
                    headers = headers,
                ),
                requireAudio = false,
            )
            val playlistSeen = requestedHeaders["/auth/cross.m3u8"]
                ?: error("playlist request was not captured")
            assertEquals("sid=secret", playlistSeen["cookie"])
            assertEquals("Bearer token", playlistSeen["authorization"])
            assertEquals("Basic abc", playlistSeen["proxy-authorization"])
            assertEquals("1", playlistSeen["x-keep"])

            assertContentEquals(initSegment, data.resolveInitialization())
            assertContentEquals(segment, data.resolveLink(0))
            for (path in listOf("/auth/init.mp4", "/auth/seg0.m4s")) {
                val seen = secondaryHeaders[path] ?: error("$path was not captured")
                assertEquals("1", seen["x-keep"], path)
                assertNull(seen["cookie"], path)
                assertNull(seen["authorization"], path)
                assertNull(seen["proxy-authorization"], path)
            }

            val keyed = M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream(
                    "http://$host/auth/key.m3u8",
                    headers = headers,
                ),
                requireAudio = false,
            )
            runCatching { keyed.resolveLink(0) }
            val keySeen = secondaryHeaders["/auth/key.bin"]
                ?: error("cross-origin key request was not captured")
            assertEquals("1", keySeen["x-keep"])
            assertNull(keySeen["cookie"])
            assertNull(keySeen["authorization"])
            assertNull(keySeen["proxy-authorization"])
        } finally {
            secondary.stop(0)
        }
    }

    @Test
    fun hslLazyKeepsCredentialsOnSameOriginSegmentAndInitRequests() = runBlocking {
        val headers = mapOf(
            "Cookie" to "sid=secret",
            "Authorization" to "Bearer token",
            "X-Keep" to "1",
        )
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/auth/same.m3u8", headers = headers),
            requireAudio = false,
        )
        assertContentEquals(initSegment, data.resolveInitialization())
        assertContentEquals(segment, data.resolveLink(0))
        for (path in listOf("/auth/same.m3u8", "/auth/init.mp4", "/auth/seg0.m4s")) {
            val seen = requestedHeaders[path] ?: error("$path was not captured")
            assertEquals("sid=secret", seen["cookie"], path)
            assertEquals("Bearer token", seen["authorization"], path)
            assertEquals("1", seen["x-keep"], path)
        }
    }

    @Test
    fun hslLazyRejectsMalformedExplicitByteRangeOffsets() = runBlocking {
        val paths = listOf(
            "/badrange/explicit-nan.m3u8",
            "/badrange/overflow-offset.m3u8",
            "/badrange/overflow-window.m3u8",
            "/badrange/empty-offset.m3u8",
            "/badrange/map.m3u8",
        )
        for (path in paths) {
            val failure = runCatching {
                M3u8Helper2.hslLazy(
                    M3u8Helper.M3u8Stream("http://$host$path"),
                    requireAudio = false,
                )
            }.exceptionOrNull()
            assertTrue(
                failure is ErrorLoadingException,
                "expected strict BYTERANGE rejection for $path, got $failure",
            )
        }
    }

    @Test
    fun defaultIvIsTheMediaSequenceInBigEndian() {
        // RFC 8216 4.3.2.4: without an IV attribute the media sequence number
        // is the IV, written big-endian across all 16 bytes. A shift-based
        // helper silently duplicates the low byte when the shift count is 64,
        // because the JVM masks it, so the shape is pinned here.
        val expected = ByteArray(16).apply { this[15] = 4 }
        assertContentEquals(expected, M3u8Helper2.toBytes16Big(4))

        val singleByte = ByteArray(16).apply { this[15] = 1 }
        assertContentEquals(singleByte, M3u8Helper2.toBytes16Big(1))

        val twoByte = ByteArray(16).apply { this[14] = 1 }
        assertContentEquals(twoByte, M3u8Helper2.toBytes16Big(256))
    }

    @Test
    fun hslLazyDecryptsSegmentsWithRotatingKeys() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rot/rotation.m3u8"),
            requireAudio = false,
        )

        // Segment 0 uses the key's explicit IV, segment 1 the media sequence
        // number (3 + 1 = 4). Both must decrypt to their plaintext.
        assertContentEquals(rotationPlain0, data.resolveLink(0))
        assertContentEquals(rotationPlain1, data.resolveLink(1))
        assertTrue("/keys/k1.bin" in requestedPaths, "requested: $requestedPaths")
        assertTrue("/keys/k2.bin" in requestedPaths, "requested: $requestedPaths")
    }

    @Test
    fun hslLazyHonoursMethodNoneBetweenEncryptedSegments() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rot/none.m3u8"),
            requireAudio = false,
        )

        assertContentEquals(rotationPlain0, data.resolveLink(0))
        // METHOD=NONE clears the key; the second segment must not be decrypted
        // with the previous one's bytes.
        assertContentEquals(rotationPlain1, data.resolveLink(1))
    }

    @Test
    fun hslLazyRejectsANonIdentityKeyFormat() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/rot/keyformat.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        assertTrue(
            failure is UnsupportedOperationException,
            "expected a KEYFORMAT rejection, got $failure",
        )
    }

    @Test
    fun hslLazyRejectsAnIvThatIsNotHex() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/rot/bad-iv.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        // The tag has 16 characters, which the old ASCII fallback turned into a
        // 16-byte IV; the wrong IV then decrypted the segment into garbage.
        assertTrue(
            failure is ErrorLoadingException,
            "expected an IV rejection, got $failure",
        )
    }

    @Test
    fun hslLazyLeftPadsAShortHexIv() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rot/short-iv.m3u8"),
            requireAudio = false,
        )

        // IV=0x1 is a 128-bit value with one significant digit; rejecting it
        // because it is not 32 characters would break legal playlists.
        assertContentEquals(rotationPlain0, data.resolveLink(0))
    }

    @Test
    fun hslLazyDecryptsAnInitSegmentWhoseKeyFollowsTheMap() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rot-fmp4/index.m3u8"),
            requireAudio = false,
        )

        // The map is encrypted with the key of the media segment that
        // references it, even though the key tag comes after the map tag.
        assertContentEquals(initSegment, data.resolveInitialization())
    }

    @Test
    fun hslLazyRejectsAPlaylistThatChangesTheMapMidStream() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/rot-fmp4/changed-map.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        // One output file can only carry one header; a second, different map
        // means the fragments do not share an initialization section.
        assertTrue(
            failure is UnsupportedOperationException,
            "expected a mid-stream map rejection, got $failure",
        )
    }

    @Test
    fun hslLazyAcceptsARepeatedIdenticalMap() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/fmp4-repeated/index.m3u8"),
            requireAudio = false,
        )

        // Repeating the same map tag is legal; it must not be read as a layout
        // change, and the header is still written once, before segment 0.
        assertEquals(M3u8Helper2.HlsSegmentFormat.FMP4, data.segmentFormat())
        assertContentEquals(initSegment, data.resolveInitialization())
    }

    @Test
    fun hslLazyExposesTheInitSegmentOfAnFmp4Playlist() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/fmp4/index.m3u8"),
            requireAudio = false,
        )

        assertEquals(M3u8Helper2.HlsSegmentFormat.FMP4, data.segmentFormat())
        assertEquals("mp4", data.segmentFormat().extension)
        assertEquals("http://$host/fmp4/init.mp4", data.initializationSegment()?.url)
        // The concatenation of the fragments is not a file until this header is
        // in front of it; without it the download opens nowhere.
        assertContentEquals(initSegment, data.resolveInitialization())
    }

    @Test
    fun hslLazyKeepsCommasInsideQuotedKeyAndMapUris() = runBlocking {
        val encrypted = hsl("/comma-key/index.m3u8")
        // The served media bytes are plaintext, so decryption is expected to
        // fail; the request log still proves the comma-containing key URI was
        // fetched intact.
        runCatching { encrypted.resolveLink(0) }
        assertTrue(
            "/keys/k,comma.bin" in requestedPaths,
            "comma key URI was truncated; requested: $requestedPaths",
        )

        val fmp4 = hsl("/comma-map/index.m3u8")
        assertEquals("http://$host/comma-map/init,comma.mp4", fmp4.initializationSegment()?.url)
        assertContentEquals(initSegment, fmp4.resolveInitialization())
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

        assertEquals(M3u8Helper2.HlsSegmentFormat.MPEG_TS, data.segmentFormat())
        assertEquals("ts", data.segmentFormat().extension)
        assertNull(data.initializationSegment())
        assertNull(data.resolveInitialization())
    }

    @Test
    fun hslLazyResolvesMediaByteRangeSegments() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/ranged/index.m3u8"),
            requireAudio = false,
        )

        assertEquals(2, data.size)
        assertContentEquals(rangedMedia.copyOfRange(0, 100), data.resolveLink(0))
        assertContentEquals(rangedMedia.copyOfRange(100, 200), data.resolveLink(1))
    }

    @Test
    fun hslLazyUsesA206MediaBodyWithoutSlicingItAgain() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/ranged-206/index.m3u8"),
            requireAudio = false,
        )

        assertEquals(2, data.size)
        assertContentEquals(rangedMedia.copyOfRange(0, 100), data.resolveLink(0))
        assertContentEquals(rangedMedia.copyOfRange(100, 200), data.resolveLink(1))
    }

    @Test
    fun hslLazyUsesA206InitBodyWithoutSlicingItAgain() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/fmp4-ranged-206/index.m3u8"),
            requireAudio = false,
        )

        // A 64-byte body of all-positive bytes is still a valid binary header;
        // only the 200 (full resource) case runs the printable-ASCII guard.
        assertContentEquals(initSegment.copyOfRange(32, 96), data.resolveInitialization())
    }

    @Test
    fun hslLazyRejectsSampleAesInsteadOfWritingCorruptData() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/a/b/sample-aes.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        assertTrue(
            failure is UnsupportedOperationException,
            "expected an unsupported-encryption failure, got $failure",
        )
    }

    @Test
    fun hslLazyRejectsAPartOnlyLowLatencyPlaylist() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/ll/parts-only.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        assertTrue(
            failure is UnsupportedOperationException,
            "expected a low-latency rejection, got $failure",
        )
    }

    @Test
    fun hslLazyIgnoresPartsWhenTheCompletedSegmentExists() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/ll/mixed.m3u8"),
            requireAudio = false,
        )

        // The part is the in-progress copy of the same media; only the full
        // segment belongs in the file.
        assertEquals(1, data.size)
        assertEquals("http://$host/ll/seg0.ts", data.allTsLinks[0].url)
        assertContentEquals(segment, data.resolveLink(0))
    }

    @Test
    fun hslLazySkipsGapSegmentsWithoutShiftingTheIv() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rot/gap.m3u8"),
            requireAudio = false,
        )

        // Segment 1 is a gap: not written, but it still occupies media
        // sequence 4, so segment 2 must decrypt with IV 5, not 4.
        assertEquals(2, data.size)
        assertEquals(
            listOf("http://$host/rot/gap0.ts", "http://$host/rot/gap2.ts"),
            data.allTsLinks.map { it.url },
        )
        assertContentEquals(rotationPlain0, data.resolveLink(0))
        assertContentEquals(rotationPlain1, data.resolveLink(1))
        assertFalse("/rot/gap1.ts" in requestedPaths, "gap segment was fetched: $requestedPaths")
    }

    @Test
    fun hslLazyRejectsAPlaylistThatOnlyHasGaps() = runBlocking {
        val failure = runCatching {
            M3u8Helper2.hslLazy(
                M3u8Helper.M3u8Stream("http://$host/rot/all-gap.m3u8"),
                requireAudio = false,
            )
        }.exceptionOrNull()

        assertTrue(
            failure is UnsupportedOperationException,
            "expected a gap-only rejection, got $failure",
        )
    }

    @Test
    fun gapSegmentAdvancesTheImplicitByteRangeOffset() = runBlocking {
        val data = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/rankgap/index.m3u8"),
            requireAudio = false,
        )

        // The gap covers bytes 0-99 of the resource; the real segment starts
        // at 100 even though its own tag carries no offset.
        assertEquals(1, data.size)
        assertEquals("http://$host/rankgap/media.bin@100:100", data.segmentIdentity(0))
        assertContentEquals(rangedMedia.copyOfRange(100, 200), data.resolveLink(0))
    }

    @Test
    fun segmentIdentityCarriesTheByteRange() = runBlocking {
        // A ranged playlist points many segments at one URL; the identity has
        // to include the window or every resume key would collide.
        val ranged = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/ranged/index.m3u8"),
            requireAudio = false,
        )
        assertEquals("http://$host/ranged/media.bin@0:100", ranged.segmentIdentity(0))
        assertEquals("http://$host/ranged/media.bin@100:100", ranged.segmentIdentity(1))

        val plain = M3u8Helper2.hslLazy(
            M3u8Helper.M3u8Stream("http://$host/a/b/index.m3u8"),
            requireAudio = false,
        )
        assertEquals("http://$host/a/b/seg0.ts", plain.segmentIdentity(0))
    }

    @Test
    fun hslLazyRejectsA503HtmlMediaSegment() = runBlocking {
        val data = hsl("/badstatus/index.m3u8")

        val failure = runCatching { data.resolveLink(0) }.exceptionOrNull()
        assertTrue(
            failure is ErrorLoadingException,
            "expected an HTTP failure instead of HTML media, got $failure",
        )
    }

    @Test
    fun hslLazyRetries5xxMediaButStopsOnTerminalStatus() = runBlocking {
        val retryable = hsl("/badstatus/index.m3u8")
        val beforeRetry = requestedPaths.count { it == "/badstatus/media503.ts" }
        assertNull(retryable.resolveLinkSafe(0, tries = 2, failDelay = 1))
        assertEquals(
            2,
            requestedPaths.count { it == "/badstatus/media503.ts" } - beforeRetry,
            "a 503 media segment should be retried",
        )

        val terminal = hsl("/badstatus/terminal.m3u8")
        val beforeTerminal = requestedPaths.count { it == "/badstatus/media404.ts" }
        assertNull(terminal.resolveLinkSafe(0, tries = 3, failDelay = 1))
        assertEquals(
            1,
            requestedPaths.count { it == "/badstatus/media404.ts" } - beforeTerminal,
            "a 404 media segment should not be retried",
        )
    }

    @Test
    fun hslLazyRejectsA503HtmlInitSegment() = runBlocking {
        val data = hsl("/badstatus-init/index.m3u8")

        val failure = runCatching { data.resolveInitialization() }.exceptionOrNull()
        assertTrue(
            failure is ErrorLoadingException,
            "expected an HTTP failure instead of HTML init data, got $failure",
        )
    }

    @Test
    fun hslLazyRejectsA206BodyWithMismatchedContentRange() = runBlocking {
        val data = hsl("/badrange/index.m3u8")

        val failure = runCatching { data.resolveLink(0) }.exceptionOrNull()
        assertTrue(
            failure is ErrorLoadingException &&
                failure.message.orEmpty().contains("Content-Range"),
            "expected a Content-Range refusal, got $failure",
        )
    }

    private suspend fun hsl(path: String) = M3u8Helper2.hslLazy(
        M3u8Helper.M3u8Stream("http://$host$path"),
        requireAudio = false,
    )

    @Test
    fun hslLazyExposesTheSnapshotCompletionFlags() = runBlocking {
        val vod = hsl("/a/b/index.m3u8")
        assertTrue(vod.hasEndlist(), "ENDLIST tag not reported")
        assertNull(vod.playlistType(), "untyped VOD playlist reported a type")
        assertEquals(10.0, vod.targetDurationSeconds(), 0.0001)
        assertEquals("http://$host/a/b/index.m3u8", vod.mediaPlaylistUrl())

        val event = hsl("/event/index.m3u8")
        assertFalse(event.hasEndlist(), "an unfinished event has no ENDLIST")
        assertEquals(M3u8Helper2.HlsPlaylistType.EVENT, event.playlistType())
        assertEquals(4.0, event.targetDurationSeconds(), 0.0001)
    }

    @Test
    fun feedKindSeparatesFinalFromGrowingPlaylists() = runBlocking {
        assertEquals(M3u8Helper2.HlsFeedKind.FINAL, M3u8Helper2.feedKind(hsl("/a/b/index.m3u8")))
        // VOD by declaration cannot change, ENDLIST or not.
        assertEquals(M3u8Helper2.HlsFeedKind.FINAL, M3u8Helper2.feedKind(hsl("/vod-type/index.m3u8")))
        assertEquals(
            M3u8Helper2.HlsFeedKind.APPEND_ONLY,
            M3u8Helper2.feedKind(hsl("/event/index.m3u8")),
        )
        assertEquals(M3u8Helper2.HlsFeedKind.LIVE, M3u8Helper2.feedKind(hsl("/live/index.m3u8")))
    }

    @Test
    fun pollDelayFollowsTheTargetDurationWithClamps() = runBlocking {
        // One target duration is the spec's minimum wait between reloads.
        assertEquals(4_000L, M3u8Helper2.pollDelayMillis(hsl("/event/index.m3u8")))
        assertEquals(10_000L, M3u8Helper2.pollDelayMillis(hsl("/a/b/index.m3u8")))
        // A missing target duration falls back to a sane default.
        assertEquals(6_000L, M3u8Helper2.pollDelayMillis(hsl("/live/no-target.m3u8")))
        // Neither a lying small value nor an absurd large one may skew polling.
        assertEquals(1_000L, M3u8Helper2.pollDelayMillis(hsl("/live/fast.m3u8")))
        assertEquals(30_000L, M3u8Helper2.pollDelayMillis(hsl("/live/slow.m3u8")))
    }

    @Test
    fun hslLazyReturnsAWaitableEmptySnapshotForAnFmp4LiveEdge() = runBlocking {
        val data = M3u8Helper2.hslLazyForRecording(
            M3u8Helper.M3u8Stream("http://$host/ll/parts-map.m3u8"),
            requireAudio = false,
        )

        // No complete segment yet, but the map is already known: the recorder
        // writes the header now and appends fragments as they appear.
        assertEquals(0, data.size)
        assertFalse(data.hasEndlist())
        assertEquals(M3u8Helper2.HlsSegmentFormat.FMP4, data.segmentFormat())
        assertEquals("http://$host/ll/init.mp4", data.initializationSegment()?.url)
        assertEquals("http://$host/ll/parts-map.m3u8", data.mediaPlaylistUrl())
        assertContentEquals(initSegment, data.resolveInitialization())
    }

    @Test
    fun verifyAppendOnlyAcceptsGrowth() = runBlocking {
        val previous = hsl("/event/index.m3u8")
        val refreshed = hsl("/event/three.m3u8")

        M3u8Helper2.verifyAppendOnly(previous, refreshed)

        assertEquals(3, refreshed.size)
        assertEquals(2, previous.size)
    }

    @Test
    fun verifyAppendOnlyRejectsARewrittenSegment() = runBlocking {
        val previous = hsl("/event/index.m3u8")
        val rewritten = hsl("/event/rewritten.m3u8")

        val failure = assertFailsWith<IllegalStateException> {
            M3u8Helper2.verifyAppendOnly(previous, rewritten)
        }
        assertTrue("rewrote segment 0" in failure.message.orEmpty(), failure.message.orEmpty())
    }

    @Test
    fun verifyAppendOnlyRejectsALostSegment() = runBlocking {
        val previous = hsl("/event/index.m3u8")
        val short = hsl("/event/short.m3u8")

        val failure = assertFailsWith<IllegalStateException> {
            M3u8Helper2.verifyAppendOnly(previous, short)
        }
        assertTrue("lost 1 segments" in failure.message.orEmpty(), failure.message.orEmpty())
    }

    @Test
    fun verifyAppendOnlyRejectsAChangedMap() = runBlocking {
        val previous = hsl("/fmp4/index.m3u8")
        val changed = hsl("/fmp4/other-map.m3u8")

        val failure = assertFailsWith<IllegalStateException> {
            M3u8Helper2.verifyAppendOnly(previous, changed)
        }
        assertTrue("#EXT-X-MAP" in failure.message.orEmpty(), failure.message.orEmpty())
    }

    @Test
    fun hslLazyDecryptsCbcsSamplesWithPerSampleIvs() = runBlocking {
        val data = hsl("/cbcs/index.m3u8")
        assertEquals(1, data.size)
        assertEquals(M3u8Helper2.HlsSegmentFormat.FMP4, data.segmentFormat())

        // The fixture stores the plaintext samples encrypted with the cbcs
        // pattern, so equality proves the whole path: tenc, trun offsets,
        // senc IVs, subsample maps, and no-padding CBC. The mdat payload is
        // the tail of the segment; the moof box ahead of it is not media.
        val decrypted = data.resolveLink(0)
        val samplesLength = cbcsPlain0.size + cbcsPlain1.size
        assertEquals(cbcsSegmentFixture.size, decrypted.size)
        assertContentEquals(
            cbcsPlain0 + cbcsPlain1,
            decrypted.copyOfRange(decrypted.size - samplesLength, decrypted.size),
        )
        // An init section under SAMPLE-AES is not sample-encrypted.
        assertContentEquals(cbcsInitFixture, data.resolveInitialization())
    }

    @Test
    fun hslLazyDecryptsCbcsSamplesWithAConstantIv() = runBlocking {
        val data = hsl("/cbcs-const/index.m3u8")

        // per_sample_iv_size is 0, so tenc carries the constant IV and the
        // fragment lists no senc at all.
        val decrypted = data.resolveLink(0)
        assertContentEquals(
            cbcsConstantPlain,
            decrypted.copyOfRange(decrypted.size - cbcsConstantPlain.size, decrypted.size),
        )
    }

    @Test
    fun hslLazyDecryptsCbcsWithCbcChainingAcrossPatternRuns() = runBlocking {
        val data = hsl("/cbcs-pattern/index.m3u8")

        val decrypted = data.resolveLink(0)
        assertContentEquals(
            cbcsPatternPlain,
            decrypted.copyOfRange(decrypted.size - cbcsPatternPlain.size, decrypted.size),
        )
    }

    @Test
    fun hslLazyFetchesTheSampleAesInitSectionOnce() = runBlocking {
        val data = hsl("/cbcs/index.m3u8")
        data.resolveInitialization()
        data.resolveInitialization()
        data.resolveLink(0)
        data.resolveLink(0)

        assertEquals(1, requestedPaths.count { it == "/cbcs/init.mp4" })
    }

    @Test
    fun hslLazyRejectsANonCbcsSampleAesScheme() = runBlocking {
        val data = hsl("/cbcs-cenc/index.m3u8")

        val failure = runCatching { data.resolveLink(0) }.exceptionOrNull()
        assertTrue(
            failure is UnsupportedOperationException,
            "expected a scheme refusal, got $failure",
        )
    }
}
