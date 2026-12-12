// The NAL stripping rules below follow NuvioTV's HevcDvRpuStripper
// (https://github.com/NuvioMedia/NuvioTV), GPL-3.0, the same licence as this
// tree.
package com.lagradost.cloudstream3.ui.player.dolbyvision

import java.io.ByteArrayOutputStream

/** A [ByteArrayOutputStream] whose backing array can be read without a copy. */
internal class ReusableByteArrayOutputStream(size: Int) : ByteArrayOutputStream(size) {
    fun backingArray(): ByteArray = buf
}

/**
 * Pure decisions and bitstream surgery for playing a Dolby Vision profile 7
 * file as its HDR10 base layer.
 *
 * Profile 7 is the dual-layer UHD Blu-ray format: a 10-bit HDR10 base layer
 * plus an enhancement layer and an RPU that only a Dolby Vision decoder
 * understands. Android TV decoders implement profiles 5 and 8, not 7, so a
 * profile 7 track handed to them comes out with the wrong brightness and
 * colours. The base layer is a valid HDR10 stream once the Dolby-only NAL
 * units are removed: type 62 (RPU), type 63 (enhancement layer), and any NAL
 * whose `nuh_layer_id` is not zero.
 *
 * Everything here is JVM-only so the decisions can be unit tested.
 */
internal object DolbyVisionHdr10 {
    const val MIME_DOLBY_VISION = "video/dolby-vision"

    private const val NAL_TYPE_DV_RPU = 62
    private const val NAL_TYPE_DV_ENHANCEMENT = 63
    private const val HEVC_MAIN10_LEVEL_IDC_FALLBACK = 153

    private val DV_CODEC_REGEX = Regex("""^(dvhe|dvh1)\.(\d+)""", RegexOption.IGNORE_CASE)

    /** Dolby Vision profile from a codec string such as `dvhe.07.06`, or null. */
    fun profile(codecs: String?): Int? {
        for (codec in codecs?.split(',') ?: return null) {
            val match = DV_CODEC_REGEX.find(codec.trim()) ?: continue
            return match.groupValues[2].toIntOrNull()
        }
        return null
    }

    /** True when the track is HEVC Dolby Vision, as opposed to DV over AV1. */
    fun isHevcDolbyVision(codecs: String?): Boolean = profile(codecs) != null

    /**
     * Whether this track should be offered as HEVC HDR10.
     *
     * Profile 7 is the one Android TV cannot decode; it falls back whenever
     * [profile7Auto] is set (the TV layout). Profile 8 already has a usable
     * base layer and only falls back when the user asks, because a device that
     * decodes Dolby Vision should be allowed to keep it.
     */
    fun shouldFallback(
        sampleMimeType: String?,
        codecs: String?,
        profile7Auto: Boolean,
        profile8Enabled: Boolean,
    ): Boolean {
        val profileValue = profile(codecs) ?: return false
        val isDolbyVision = isHevcDolbyVision(codecs) ||
            sampleMimeType.equals(MIME_DOLBY_VISION, ignoreCase = true)
        if (!isDolbyVision) return false
        return when (profileValue) {
            7 -> profile7Auto
            8 -> profile8Enabled
            else -> false
        }
    }

    /**
     * An HEVC Main10 codec string for the base layer. The platform picks the
     * decoder from this string, so it must not mention Dolby Vision any more.
     * The level comes from the hvcC record; 153 (level 5.1) is the usual UHD
     * Blu-ray level and the fallback when the record is missing.
     */
    fun hevcCodecString(levelIdc: Int?): String {
        val level = levelIdc?.takeIf { it in 30..186 } ?: HEVC_MAIN10_LEVEL_IDC_FALLBACK
        return "hvc1.2.4.L$level.B0"
    }

    /** `general_level_idc` (byte 12) from an HEVC configuration record. */
    fun levelIdcFromHvcC(csd: ByteArray?): Int? {
        if (csd == null || csd.size < 13 || csd[0].toInt() != 1) return null
        return csd[12].toInt() and 0xFF
    }

    /** `lengthSizeMinusOne` (byte 21) from an HEVC configuration record. */
    fun nalUnitLengthFieldLengthFromHvcC(csd: ByteArray?): Int {
        if (csd == null || csd.size <= 21 || csd[0].toInt() != 1) return 4
        return (csd[21].toInt() and 0x03) + 1
    }

    /**
     * Removes Dolby Vision NAL units from an Annex-B sample (Matroska and TS
     * samples reach the output this way) into [out]. Returns true when
     * something was removed; the caller can then read [out] without a copy.
     */
    fun stripAnnexBInto(
        sample: ByteArray,
        sampleLen: Int,
        out: ReusableByteArrayOutputStream,
    ): Boolean {
        out.reset()
        if (sampleLen <= 0) return false
        var scan = 0
        var changed = false
        while (scan < sampleLen) {
            val start = findStartCode(sample, scan, sampleLen)
            if (start < 0) {
                out.write(sample, scan, sampleLen - scan)
                break
            }
            val startCodeLen = startCodeLength(sample, start, sampleLen)
            val nalBegin = start + startCodeLen
            val nextStart = findStartCode(sample, nalBegin + 2, sampleLen)
            val nalEnd = if (nextStart < 0) sampleLen else nextStart
            if (start > scan) out.write(sample, scan, start - scan)
            if (nalBegin < nalEnd) {
                val nalType = (sample[nalBegin].toInt() ushr 1) and 0x3F
                val layerId = if (nalBegin + 1 < nalEnd) {
                    ((sample[nalBegin].toInt() and 0x01) shl 5) or
                        ((sample[nalBegin + 1].toInt() and 0xF8) ushr 3)
                } else {
                    0
                }
                if (isDolbyOnly(nalType, layerId)) {
                    changed = true
                } else {
                    out.write(sample, start, nalEnd - start)
                }
            } else {
                out.write(sample, start, nalEnd - start)
            }
            scan = nalEnd
        }
        return changed
    }

    /**
     * Removes Dolby Vision NAL units from an Annex-B sample. Returns null when
     * the sample has nothing to remove, so the caller can forward the original
     * bytes.
     */
    fun stripAnnexB(sample: ByteArray, sampleLen: Int): ByteArray? {
        val out = ReusableByteArrayOutputStream(sampleLen)
        return if (stripAnnexBInto(sample, sampleLen, out)) out.toByteArray() else null
    }

    /**
     * Removes Dolby Vision NAL units from a length-delimited sample (MP4 and
     * fragmented MP4) into [out]. Returns true when something was removed and
     * the framing was valid; the caller can then read [out] without a copy.
     */
    fun stripLengthDelimitedInto(
        sample: ByteArray,
        sampleLen: Int,
        nalLengthFieldLength: Int,
        out: ReusableByteArrayOutputStream,
    ): Boolean {
        out.reset()
        if (nalLengthFieldLength !in 1..4 || sampleLen < nalLengthFieldLength) return false
        var pos = 0
        var changed = false
        while (pos + nalLengthFieldLength <= sampleLen) {
            var nalSize = 0
            for (i in 0 until nalLengthFieldLength) {
                nalSize = (nalSize shl 8) or (sample[pos + i].toInt() and 0xFF)
            }
            val nalBegin = pos + nalLengthFieldLength
            if (nalSize <= 0 || nalBegin + nalSize > sampleLen) return false
            val nalType = (sample[nalBegin].toInt() ushr 1) and 0x3F
            val layerId = if (nalBegin + 1 < sampleLen) {
                ((sample[nalBegin].toInt() and 0x01) shl 5) or
                    ((sample[nalBegin + 1].toInt() and 0xF8) ushr 3)
            } else {
                0
            }
            if (isDolbyOnly(nalType, layerId)) {
                changed = true
            } else {
                for (i in nalLengthFieldLength - 1 downTo 0) {
                    out.write((nalSize ushr (i * 8)) and 0xFF)
                }
                out.write(sample, nalBegin, nalSize)
            }
            pos = nalBegin + nalSize
        }
        // A partial trailing NAL means the framing is not what we assumed.
        if (pos != sampleLen) return false
        return changed
    }

    /**
     * Removes Dolby Vision NAL units from a length-delimited sample. Returns
     * null when nothing was removed or the sample is malformed, so the caller
     * can forward the original bytes.
     */
    fun stripLengthDelimited(
        sample: ByteArray,
        sampleLen: Int,
        nalLengthFieldLength: Int,
    ): ByteArray? {
        val out = ReusableByteArrayOutputStream(sampleLen)
        return if (stripLengthDelimitedInto(sample, sampleLen, nalLengthFieldLength, out)) {
            out.toByteArray()
        } else {
            null
        }
    }

    private fun isDolbyOnly(nalType: Int, layerId: Int): Boolean =
        nalType == NAL_TYPE_DV_RPU ||
            nalType == NAL_TYPE_DV_ENHANCEMENT ||
            layerId > 0

    private fun findStartCode(data: ByteArray, from: Int, limit: Int): Int {
        var i = from
        while (i + 2 < limit) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) return i
                if (i + 3 < limit && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) return i
            }
            i++
        }
        return -1
    }

    private fun startCodeLength(data: ByteArray, offset: Int, limit: Int): Int =
        if (offset + 3 < limit &&
            data[offset].toInt() == 0 &&
            data[offset + 1].toInt() == 0 &&
            data[offset + 2].toInt() == 0 &&
            data[offset + 3].toInt() == 1
        ) {
            4
        } else {
            3
        }
}
