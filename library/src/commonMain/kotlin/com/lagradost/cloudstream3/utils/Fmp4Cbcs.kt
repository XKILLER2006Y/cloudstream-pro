package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.ErrorLoadingException
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES

/**
 * SAMPLE-AES decryption for fragmented MP4 segments under the `cbcs` scheme of
 * ISO/IEC 23001-7, which RFC 8216 4.3.2.4 names for SAMPLE-AES fMP4 HLS.
 *
 * The initialization section supplies `tenc` (per-sample IV size, optional
 * constant IV, and the crypt/skip pattern); each fragment supplies `senc`
 * sample IVs and subsample maps. The playlist supplies the key. Only
 * identity-key content reaches this point: DRM key formats are refused while
 * the playlist is parsed.
 *
 * Decryption is length-preserving (CBC runs on full 16-byte blocks and never
 * crosses protected blocks), so the caller can write the result in place of
 * the fetched segment.
 */
internal object Fmp4Cbcs {
    internal const val MAX_SAMPLE_COUNT: Int = 1_000_000
    internal const val MAX_TOTAL_SUBSAMPLES: Int = 1_000_000

    private val aesCbc = CryptographyProvider.Default.get(AES.CBC)

    private class Box(
        val type: String,
        val start: Int,
        val body: Int,
        val end: Int,
    )

    private class TrackKeys(
        val cryptBlocks: Int,
        val skipBlocks: Int,
        val ivSize: Int,
        val constantIv: ByteArray?,
    )

    fun decrypt(segment: ByteArray, init: ByteArray, key: ByteArray): ByteArray {
        val tracks = parseInit(init)
        if (tracks.isEmpty()) return segment
        val out = segment.copyOf()
        var protectedFragments = 0
        for (box in boxes(out, 0, out.size)) {
            if (box.type != "moof") continue
            for (traf in children(out, box)) {
                if (traf.type != "traf") continue
                val tfhd = children(out, traf).firstOrNull { it.type == "tfhd" }
                    ?: throw ErrorLoadingException("traf without tfhd")
                if (tfhd.body + 8 > tfhd.end) throw ErrorLoadingException("tfhd is truncated")
                val trackId = u32(out, tfhd.body + 4).toInt()
                val keys = tracks[trackId] ?: continue
                val truns = children(out, traf).filter { it.type == "trun" }
                if (truns.size != 1) {
                    throw UnsupportedOperationException(
                        "SAMPLE-AES cbcs fragments with ${truns.size} track runs are not supported"
                    )
                }
                decryptTraf(out, box, tfhd, truns[0], children(out, traf), keys, key)
                protectedFragments += 1
            }
        }
        if (protectedFragments == 0) {
            throw ErrorLoadingException(
                "SAMPLE-AES segment lists no track fragment for an encrypted track"
            )
        }
        return out
    }

    // ---- initialization section -------------------------------------------

    private fun parseInit(init: ByteArray): Map<Int, TrackKeys> {
        val moov = boxes(init, 0, init.size).firstOrNull { it.type == "moov" } ?: return emptyMap()
        val out = LinkedHashMap<Int, TrackKeys>()
        for (trak in children(init, moov)) {
            if (trak.type != "trak") continue
            val stsd = path(init, trak, "mdia", "minf", "stbl", "stsd") ?: continue
            if (stsd.body + 8 > stsd.end) throw ErrorLoadingException("stsd is truncated")
            val entryCount = u32(init, stsd.body + 4).toInt()
            if (entryCount < 1) continue
            for (entry in boxes(init, stsd.body + 8, stsd.end)) {
                if (entry.type != "encv" && entry.type != "enca") continue
                val trackId = parseTrackId(init, trak)
                    ?: throw ErrorLoadingException("encrypted track has no readable tkhd")
                // Sample entry headers are fixed-size before their child boxes:
                // visual 78 bytes, audio 28 bytes (ISO/IEC 14496-12).
                val fixed = if (entry.type == "encv") 78 else 28
                val sinf = children(init, entry, entry.body + fixed)
                    .firstOrNull { it.type == "sinf" }
                    ?: throw ErrorLoadingException("encrypted sample entry has no sinf box")
                val schm = children(init, sinf).firstOrNull { it.type == "schm" }
                val scheme = if (schm != null && schm.body + 8 <= schm.end) {
                    fourCc(init, schm.body + 4)
                } else {
                    "cbcs"
                }
                if (scheme != "cbcs") {
                    throw UnsupportedOperationException(
                        "SAMPLE-AES fMP4 scheme '$scheme' is not supported; only cbcs can be decrypted"
                    )
                }
                val schi = children(init, sinf).firstOrNull { it.type == "schi" }
                    ?: throw ErrorLoadingException("encrypted sample entry has no schi box")
                val tenc = children(init, schi).firstOrNull { it.type == "tenc" }
                    ?: throw ErrorLoadingException("encrypted sample entry has no tenc box")
                val keys = parseTenc(init, tenc) ?: continue
                out[trackId] = keys
            }
        }
        return out
    }

    private fun parseTrackId(data: ByteArray, trak: Box): Int? {
        val tkhd = children(data, trak).firstOrNull { it.type == "tkhd" } ?: return null
        if (tkhd.body + 4 > tkhd.end) return null
        val version = data[tkhd.body].toInt() and 0xFF
        val offset = if (version == 1) 20 else 12
        if (tkhd.body + offset + 4 > tkhd.end) return null
        return u32(data, tkhd.body + offset).toInt()
    }

    private fun parseTenc(data: ByteArray, tenc: Box): TrackKeys? {
        // FullBox header, reserved byte, pattern byte, isProtected, ivSize,
        // and the 16-byte default KID.
        if (tenc.body + 24 > tenc.end) throw ErrorLoadingException("tenc box is truncated")
        val version = data[tenc.body].toInt() and 0xFF
        val patternByte = data[tenc.body + 5].toInt() and 0xFF
        val crypt = if (version >= 1) patternByte ushr 4 else 0
        val skip = if (version >= 1) patternByte and 0x0F else 0
        val isProtected = data[tenc.body + 6].toInt() and 0xFF
        val ivSize = data[tenc.body + 7].toInt() and 0xFF
        // An encrypted sample entry can still declare its track unprotected;
        // those samples pass through untouched.
        if (isProtected == 0) return null
        if (ivSize != 0 && ivSize != 8 && ivSize != 16) {
            throw UnsupportedOperationException(
                "SAMPLE-AES cbcs per-sample IV size $ivSize is not supported"
            )
        }
        var constantIv: ByteArray? = null
        if (ivSize == 0) {
            if (tenc.body + 25 > tenc.end) throw ErrorLoadingException("tenc constant IV is truncated")
            val size = data[tenc.body + 24].toInt() and 0xFF
            if (size != 8 && size != 16 && size != 0) {
                throw UnsupportedOperationException(
                    "SAMPLE-AES cbcs constant IV size $size is not supported"
                )
            }
            if (tenc.body + 25 + size > tenc.end) {
                throw ErrorLoadingException("tenc constant IV is truncated")
            }
            if (size > 0) constantIv = data.copyOfRange(tenc.body + 25, tenc.body + 25 + size)
        }
        return TrackKeys(crypt, skip, ivSize, constantIv)
    }

    // ---- movie fragments ---------------------------------------------------

    private fun decryptTraf(
        data: ByteArray,
        moof: Box,
        tfhd: Box,
        trun: Box,
        trafChildren: List<Box>,
        keys: TrackKeys,
        key: ByteArray,
    ) {
        val tfhdFlags = (u32(data, tfhd.body) and 0xFFFFFF).toInt()
        var p = tfhd.body + 8 // version/flags + track_ID
        var base = moof.start.toLong()
        if (tfhdFlags and 0x000001 != 0) {
            if (p + 8 > tfhd.end) throw ErrorLoadingException("tfhd base offset is truncated")
            base = u64(data, p)
            p += 8
        }
        if (tfhdFlags and 0x000002 != 0) p += 4
        var defaultSize = 0
        if (tfhdFlags and 0x000008 != 0) p += 4
        if (tfhdFlags and 0x000010 != 0) {
            if (p + 4 > tfhd.end) throw ErrorLoadingException("tfhd default size is truncated")
            defaultSize = u32(data, p).toInt()
            p += 4
        }
        if (tfhdFlags and 0x000020 != 0) p += 4

        val trunFlags = (u32(data, trun.body) and 0xFFFFFF).toInt()
        var q = trun.body + 4
        if (q + 4 > trun.end) throw ErrorLoadingException("trun is truncated")
        val sampleCount = u32(data, q).toInt()
        q += 4
        var dataOffset = 0L
        if (trunFlags and 0x000001 != 0) {
            if (q + 4 > trun.end) throw ErrorLoadingException("trun offset is truncated")
            dataOffset = u32(data, q).toInt().toLong()
            q += 4
        }
        if (trunFlags and 0x000004 != 0) {
            if (q + 4 > trun.end) throw ErrorLoadingException("trun first sample flags are truncated")
            q += 4
        }
        if (sampleCount < 0) throw ErrorLoadingException("trun sample count is invalid")
        if (sampleCount > MAX_SAMPLE_COUNT) {
            throw ErrorLoadingException("trun sample count $sampleCount exceeds the $MAX_SAMPLE_COUNT sample limit")
        }
        var perSampleBytes = 0
        if (trunFlags and 0x000100 != 0) perSampleBytes += 4
        if (trunFlags and 0x000200 != 0) perSampleBytes += 4
        if (trunFlags and 0x000400 != 0) perSampleBytes += 4
        if (trunFlags and 0x000800 != 0) perSampleBytes += 4
        if (perSampleBytes > 0 &&
            sampleCount.toLong() > (trun.end - q).toLong() / perSampleBytes.toLong()
        ) {
            throw ErrorLoadingException(
                "trun sample count $sampleCount exceeds the remaining ${trun.end - q} bytes"
            )
        }

        val sizes = IntArray(sampleCount)
        for (i in 0 until sampleCount) {
            if (trunFlags and 0x000100 != 0) q += 4
            sizes[i] = if (trunFlags and 0x000200 != 0) {
                if (q + 4 > trun.end) throw ErrorLoadingException("trun sizes are truncated")
                val size = u32(data, q).toInt()
                q += 4
                size
            } else {
                defaultSize
            }
            if (trunFlags and 0x000400 != 0) q += 4
            if (trunFlags and 0x000800 != 0) q += 4
            if (sizes[i] <= 0) throw ErrorLoadingException("trun lists a non-positive sample size")
        }
        if (q > trun.end) throw ErrorLoadingException("trun is truncated")

        val senc = trafChildren.firstOrNull { it.type == "senc" }
        val ivs = arrayOfNulls<ByteArray>(sampleCount)
        val subsamples = arrayOfNulls<List<IntArray>>(sampleCount)
        if (senc != null) {
            val sencFlags = (u32(data, senc.body) and 0xFFFFFF).toInt()
            var r = senc.body + 4
            if (r + 4 > senc.end) throw ErrorLoadingException("senc is truncated")
            val count = u32(data, r).toInt()
            r += 4
            if (count != sampleCount) {
                throw ErrorLoadingException("senc sample count $count does not match trun $sampleCount")
            }
            var totalSubsamples = 0
            for (i in 0 until sampleCount) {
                if (keys.ivSize > 0) {
                    if (r + keys.ivSize > senc.end) throw ErrorLoadingException("senc IVs are truncated")
                    ivs[i] = data.copyOfRange(r, r + keys.ivSize)
                    r += keys.ivSize
                }
                if (sencFlags and 0x2 != 0) {
                    if (r + 2 > senc.end) throw ErrorLoadingException("senc subsamples are truncated")
                    val countSubs = u16(data, r)
                    r += 2
                    if (countSubs > (senc.end - r) / 6) {
                        throw ErrorLoadingException("senc subsamples are truncated")
                    }
                    totalSubsamples += countSubs
                    if (totalSubsamples > MAX_TOTAL_SUBSAMPLES) {
                        throw ErrorLoadingException(
                            "senc subsample count $totalSubsamples exceeds the $MAX_TOTAL_SUBSAMPLES subsample limit"
                        )
                    }
                    val list = ArrayList<IntArray>(countSubs)
                    var total = 0L
                    for (s in 0 until countSubs) {
                        if (r + 6 > senc.end) throw ErrorLoadingException("senc subsamples are truncated")
                        val clear = u16(data, r)
                        val encrypted = u32(data, r + 2).toInt()
                        r += 6
                        if (encrypted < 0) throw ErrorLoadingException("senc subsample size is invalid")
                        list.add(intArrayOf(clear, encrypted))
                        total += clear + encrypted
                    }
                    if (total != sizes[i].toLong()) {
                        throw ErrorLoadingException(
                            "senc subsamples cover $total bytes of a ${sizes[i]}-byte sample"
                        )
                    }
                    subsamples[i] = list
                }
            }
        } else if (keys.ivSize > 0) {
            throw UnsupportedOperationException(
                "SAMPLE-AES cbcs fragment has per-sample IVs but no senc box"
            )
        }

        var cursor = base + dataOffset
        for (i in 0 until sampleCount) {
            val start = cursor
            val end = start + sizes[i]
            if (start < 0 || end > data.size) {
                throw ErrorLoadingException("SAMPLE-AES sample $i lies outside the segment")
            }
            val iv = when {
                ivs[i] != null -> ivs[i]!!
                keys.constantIv != null -> keys.constantIv
                keys.ivSize == 0 -> throw ErrorLoadingException(
                    "SAMPLE-AES cbcs sample $i has no IV and tenc declares no constant IV"
                )
                else -> throw ErrorLoadingException("SAMPLE-AES cbcs sample $i has no IV")
            }
            val map = subsamples[i]
            if (map == null) {
                decryptRegion(data, start.toInt(), sizes[i], iv, key, keys)
            } else {
                var offset = start
                for (entry in map) {
                    val clear = entry[0]
                    val encrypted = entry[1]
                    offset += clear
                    decryptRegion(data, offset.toInt(), encrypted, iv, key, keys)
                    offset += encrypted
                }
            }
            cursor = end
        }
    }

    /**
     * `cbcs` protects `cryptBlocks` 16-byte blocks out of every
     * `cryptBlocks + skipBlocks`. CBC chaining restarts once per subsample and
     * continues across the protected runs inside it, so the protected blocks
     * are decrypted as one continuous stream. A trailing partial block is
     * never encrypted.
     */
    private fun decryptRegion(
        data: ByteArray,
        offset: Int,
        length: Int,
        iv: ByteArray,
        key: ByteArray,
        keys: TrackKeys,
    ) {
        if (length < 16) return
        val blocks = length / 16
        if (keys.skipBlocks <= 0) {
            val plain = aesDecrypt(key, iv, data.copyOfRange(offset, offset + blocks * 16))
            plain.copyInto(data, offset)
            return
        }
        if (keys.cryptBlocks <= 0) return
        var encryptedBlocks = 0
        var block = 0
        while (block < blocks) {
            val run = minOf(keys.cryptBlocks, blocks - block)
            encryptedBlocks += run
            block += keys.cryptBlocks + keys.skipBlocks
        }
        if (encryptedBlocks == 0) return

        // Gather only the protected blocks so one CBC call chains through the
        // skipped clear blocks exactly like the pattern requires.
        val ciphertext = ByteArray(encryptedBlocks * 16)
        var source = 0
        block = 0
        while (block < blocks) {
            val run = minOf(keys.cryptBlocks, blocks - block)
            data.copyInto(ciphertext, source, offset + block * 16, offset + (block + run) * 16)
            source += run * 16
            block += keys.cryptBlocks + keys.skipBlocks
        }
        val plain = aesDecrypt(key, iv, ciphertext)
        var destination = 0
        block = 0
        while (block < blocks) {
            val run = minOf(keys.cryptBlocks, blocks - block)
            plain.copyInto(data, offset + block * 16, destination, destination + run * 16)
            destination += run * 16
            block += keys.cryptBlocks + keys.skipBlocks
        }
    }

    @OptIn(DelicateCryptographyApi::class)
    private fun aesDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        if (data.isEmpty() || data.size % 16 != 0) {
            throw ErrorLoadingException("cbcs block is not 16-byte aligned")
        }
        if (iv.size > 16) throw ErrorLoadingException("cbcs IV is longer than 16 bytes")
        // An 8-byte per-sample IV is zero-padded to the 128-bit IV AES-CBC needs.
        val fullIv = if (iv.size == 16) iv else iv.copyOf(16)
        val aesKey = aesCbc.keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return aesKey.cipher(padding = false).decryptWithIvBlocking(fullIv, data)
    }

    // ---- box reading -------------------------------------------------------

    private fun boxes(data: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var i = from
        while (i + 8 <= to) {
            var size = u32(data, i)
            val type = fourCc(data, i + 4)
            var header = 8
            if (size == 1L) {
                if (i + 16 > to) break
                size = u64(data, i + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - i).toLong()
            }
            if (size < header || size > (to - i).toLong()) {
                throw ErrorLoadingException("invalid MP4 box '$type' at offset $i")
            }
            out.add(Box(type, i, i + header, (i + size).toInt()))
            i = (i + size).toInt()
        }
        return out
    }

    private fun children(data: ByteArray, box: Box, from: Int = box.body): List<Box> =
        boxes(data, from, box.end)

    private fun path(data: ByteArray, box: Box, vararg types: String): Box? {
        var current: Box = box
        for (type in types) {
            current = children(data, current).firstOrNull { it.type == type } ?: return null
        }
        return current
    }

    private fun fourCc(data: ByteArray, offset: Int): String {
        if (offset + 4 > data.size) return ""
        return byteArrayOf(data[offset], data[offset + 1], data[offset + 2], data[offset + 3])
            .decodeToString()
    }

    private fun u16(data: ByteArray, offset: Int): Int {
        if (offset + 2 > data.size) throw ErrorLoadingException("MP4 field is truncated")
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }

    private fun u32(data: ByteArray, offset: Int): Long {
        if (offset + 4 > data.size) throw ErrorLoadingException("MP4 field is truncated")
        return ((data[offset].toLong() and 0xFF) shl 24) or
            ((data[offset + 1].toLong() and 0xFF) shl 16) or
            ((data[offset + 2].toLong() and 0xFF) shl 8) or
            (data[offset + 3].toLong() and 0xFF)
    }

    private fun u64(data: ByteArray, offset: Int): Long {
        val high = u32(data, offset)
        val low = u32(data, offset + 4)
        return (high shl 32) or low
    }
}
