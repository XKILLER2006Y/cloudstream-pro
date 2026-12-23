package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream3.ErrorLoadingException
import kotlin.test.Test
import kotlin.test.assertFailsWith

class Fmp4CbcsBoundsTest {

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
            byteArrayOf(
                version.toByte(),
                (flags ushr 16).toByte(),
                (flags ushr 8).toByte(),
                flags.toByte(),
            ),
            *payload,
        )

    private fun tkhd(trackId: Int): ByteArray = fullBox(
        "tkhd", 0, 7,
        u32be(0), u32be(0), u32be(trackId), u32be(0), u32be(0),
    )

    private fun tenc(crypt: Int, skip: Int, ivSize: Int): ByteArray {
        val pattern = ((crypt shl 4) or skip).toByte()
        return fullBox("tenc", 1, 0, byteArrayOf(0, pattern, 1, ivSize.toByte()) + ByteArray(16))
    }

    private fun schm(scheme: String): ByteArray =
        fullBox("schm", 0, 0, scheme.encodeToByteArray(), u32be(0x00010000))

    private fun cbcsInit(trackId: Int = 1): ByteArray {
        val sinf = box(
            "sinf",
            box("frma", "avc1".encodeToByteArray()),
            schm("cbcs"),
            box("schi", tenc(crypt = 1, skip = 9, ivSize = 16)),
        )
        val encv = box("encv", ByteArray(78), sinf)
        val stsd = fullBox("stsd", 0, 0, u32be(1), encv)
        val trak = box("trak", tkhd(trackId), box("mdia", box("minf", box("stbl", stsd))))
        val ftyp = box("ftyp", "iso6".encodeToByteArray(), u32be(0), "iso6".encodeToByteArray())
        return ftyp + box("moov", trak)
    }

    private fun tfhd(trackId: Int = 1): ByteArray =
        fullBox("tfhd", 0, 0x020000, u32be(trackId))

    @Test
    fun oversizedSampleCountIsRejectedBeforeAllocation() {
        val trun = fullBox(
            "trun", 0, 0x000001,
            u32be(Fmp4Cbcs.MAX_SAMPLE_COUNT + 1), u32be(0),
        )
        val segment = box("moof", box("traf", tfhd(), trun))

        assertFailsWith<ErrorLoadingException> {
            Fmp4Cbcs.decrypt(segment, cbcsInit(), ByteArray(16))
        }
    }

    @Test
    fun sampleCountIsCheckedAgainstRemainingTrunBytesBeforeAllocation() {
        val trun = fullBox(
            "trun", 0, 0x000201,
            u32be(Fmp4Cbcs.MAX_SAMPLE_COUNT), u32be(0),
        )
        val segment = box("moof", box("traf", tfhd(), trun))

        assertFailsWith<ErrorLoadingException> {
            Fmp4Cbcs.decrypt(segment, cbcsInit(), ByteArray(16))
        }
    }

    @Test
    fun truncatedSubsampleTableIsRejectedBeforeSubsampleAllocation() {
        val trun = fullBox(
            "trun", 0, 0x000201,
            u32be(1), u32be(0), u32be(16),
        )
        // One 16-byte IV, then a count claiming 65535 six-byte subsample entries
        // that are not present in the box.
        val senc = fullBox(
            "senc", 0, 0x00000002,
            u32be(1), ByteArray(16), u16be(0xFFFF),
        )
        val segment = box("moof", box("traf", tfhd(), trun, senc))

        assertFailsWith<ErrorLoadingException> {
            Fmp4Cbcs.decrypt(segment, cbcsInit(), ByteArray(16))
        }
    }
}
