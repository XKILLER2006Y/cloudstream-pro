package com.lagradost.cloudstream3.ui.player.dolbyvision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class DolbyVisionHdr10Test {

    // ---- synthetic HEVC NAL helpers ----

    private fun nal(type: Int, layerId: Int = 0, payload: Int = 0xAB): ByteArray {
        val b0 = ((type and 0x3F) shl 1) or ((layerId ushr 5) and 0x01)
        val b1 = (layerId and 0x1F) shl 3
        return byteArrayOf(b0.toByte(), b1.toByte(), payload.toByte())
    }

    private fun annexB(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write(byteArrayOf(0, 0, 0, 1))
            out.write(nal)
        }
        return out.toByteArray()
    }

    private fun lengthDelimited(fieldLength: Int, vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            for (shift in (fieldLength - 1) downTo 0) {
                out.write((nal.size ushr (shift * 8)) and 0xFF)
            }
            out.write(nal)
        }
        return out.toByteArray()
    }

    private fun hvcC(levelIdc: Int = 153, lengthSizeMinusOne: Int = 3): ByteArray {
        val csd = ByteArray(23)
        csd[0] = 1
        csd[1] = 0x22 // Main10, profile space 0
        csd[12] = levelIdc.toByte()
        csd[21] = lengthSizeMinusOne.toByte()
        return csd
    }

    // ---- profile / decision ----

    @Test
    fun `profile is parsed only from hevc dolby vision codec strings`() {
        assertEquals(7, DolbyVisionHdr10.profile("dvhe.07.06"))
        assertEquals(8, DolbyVisionHdr10.profile("dvh1.08.06"))
        assertEquals(5, DolbyVisionHdr10.profile("dvhe.05.06"))
        assertEquals(8, DolbyVisionHdr10.profile(" DVH1.08.06 "))
        assertNull(DolbyVisionHdr10.profile("hvc1.2.4.L153.B0"))
        assertNull(DolbyVisionHdr10.profile("dav1.10.08"))
        assertNull(DolbyVisionHdr10.profile(null))
        assertTrue(DolbyVisionHdr10.isHevcDolbyVision("dvhe.07.06"))
        assertFalse(DolbyVisionHdr10.isHevcDolbyVision("dav1.10.08"))
    }

    @Test
    fun `profile 7 falls back automatically while profile 8 needs the switch`() {
        val dv = DolbyVisionHdr10.MIME_DOLBY_VISION

        assertTrue(DolbyVisionHdr10.shouldFallback(dv, "dvhe.07.06", profile7Auto = true, profile8Enabled = false))
        assertFalse(DolbyVisionHdr10.shouldFallback(dv, "dvhe.07.06", profile7Auto = false, profile8Enabled = false))

        assertFalse(DolbyVisionHdr10.shouldFallback(dv, "dvhe.08.06", profile7Auto = true, profile8Enabled = false))
        assertTrue(DolbyVisionHdr10.shouldFallback(dv, "dvhe.08.06", profile7Auto = false, profile8Enabled = true))

        // Profile 5 has no viewable base layer and must stay Dolby Vision.
        assertFalse(DolbyVisionHdr10.shouldFallback(dv, "dvhe.05.06", profile7Auto = true, profile8Enabled = true))

        // No Dolby Vision codec string: nothing to decide.
        assertFalse(DolbyVisionHdr10.shouldFallback("video/hevc", "hvc1.2.4.L153.B0", true, true))
    }

    @Test
    fun `hevc codec string uses the hvcC level and falls back to 5_1`() {
        assertEquals("hvc1.2.4.L153.B0", DolbyVisionHdr10.hevcCodecString(153))
        assertEquals("hvc1.2.4.L120.B0", DolbyVisionHdr10.hevcCodecString(120))
        assertEquals("hvc1.2.4.L153.B0", DolbyVisionHdr10.hevcCodecString(null))
        assertEquals("hvc1.2.4.L153.B0", DolbyVisionHdr10.hevcCodecString(0))
        assertEquals("hvc1.2.4.L153.B0", DolbyVisionHdr10.hevcCodecString(255))
    }

    @Test
    fun `hvcC parsing reads level and nal length field`() {
        assertEquals(153, DolbyVisionHdr10.levelIdcFromHvcC(hvcC(153)))
        assertEquals(120, DolbyVisionHdr10.levelIdcFromHvcC(hvcC(120)))
        assertEquals(4, DolbyVisionHdr10.nalUnitLengthFieldLengthFromHvcC(hvcC(lengthSizeMinusOne = 3)))
        assertEquals(2, DolbyVisionHdr10.nalUnitLengthFieldLengthFromHvcC(hvcC(lengthSizeMinusOne = 1)))

        assertNull(DolbyVisionHdr10.levelIdcFromHvcC(null))
        assertNull(DolbyVisionHdr10.levelIdcFromHvcC(ByteArray(12)))
        assertEquals(4, DolbyVisionHdr10.nalUnitLengthFieldLengthFromHvcC(ByteArray(12)))

        val invalidVersion = hvcC().also { it[0] = 2 }
        assertNull(DolbyVisionHdr10.levelIdcFromHvcC(invalidVersion))
        assertEquals(4, DolbyVisionHdr10.nalUnitLengthFieldLengthFromHvcC(invalidVersion))
    }

    // ---- Annex-B ----

    @Test
    fun `annex b strips rpu and enhancement layer but keeps the base layer`() {
        val vps = nal(type = 32)
        val rpu = nal(type = 62, payload = 0x11)
        val enhancement = nal(type = 63, payload = 0x22)
        val slice = nal(type = 1, payload = 0x33)
        val sample = annexB(vps, rpu, enhancement, slice)

        val stripped = DolbyVisionHdr10.stripAnnexB(sample, sample.size)

        assertArrayEquals(annexB(vps, slice), stripped)
    }

    @Test
    fun `annex b drops nals carrying a non zero layer id`() {
        val vps = nal(type = 32)
        val enhancementOnLayerOne = nal(type = 1, layerId = 1, payload = 0x44)
        val slice = nal(type = 1, payload = 0x55)
        val sample = annexB(vps, enhancementOnLayerOne, slice)

        assertArrayEquals(annexB(vps, slice), DolbyVisionHdr10.stripAnnexB(sample, sample.size))
    }

    @Test
    fun `annex b returns null when there is nothing dolby specific`() {
        val sample = annexB(nal(type = 32), nal(type = 1))
        assertNull(DolbyVisionHdr10.stripAnnexB(sample, sample.size))
        assertNull(DolbyVisionHdr10.stripAnnexB(ByteArray(0), 0))
    }

    @Test
    fun `annex b keeps three byte start codes intact`() {
        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val slice = nal(type = 1, payload = 0x66)
        val sample = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 1)); write(vps)
            write(byteArrayOf(0, 0, 1)); write(rpu)
            write(byteArrayOf(0, 0, 1)); write(slice)
        }.toByteArray()

        val stripped = DolbyVisionHdr10.stripAnnexB(sample, sample.size)
        val expected = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 1)); write(vps)
            write(byteArrayOf(0, 0, 1)); write(slice)
        }.toByteArray()
        assertArrayEquals(expected, stripped)
    }

    // ---- length delimited (MP4) ----

    @Test
    fun `length delimited strips dolby nals and re-writes kept lengths`() {
        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val enhancement = nal(type = 63)
        val slice = nal(type = 1, payload = 0x77)
        val sample = lengthDelimited(4, vps, rpu, enhancement, slice)

        val stripped = DolbyVisionHdr10.stripLengthDelimited(sample, sample.size, 4)

        assertArrayEquals(lengthDelimited(4, vps, slice), stripped)
    }

    @Test
    fun `length delimited supports two byte lengths`() {
        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val sample = lengthDelimited(2, vps, rpu)

        assertArrayEquals(lengthDelimited(2, vps), DolbyVisionHdr10.stripLengthDelimited(sample, sample.size, 2))
    }

    @Test
    fun `length delimited returns null without dolby nals or on bad framing`() {
        val plain = lengthDelimited(4, nal(type = 32), nal(type = 1))
        assertNull(DolbyVisionHdr10.stripLengthDelimited(plain, plain.size, 4))

        // A NAL length that runs past the sample is not something to guess at.
        val truncated = lengthDelimited(4, nal(type = 62)).also { it[3] = 0xFF.toByte() }
        assertNull(DolbyVisionHdr10.stripLengthDelimited(truncated, truncated.size, 4))
        assertNull(DolbyVisionHdr10.stripLengthDelimited(ByteArray(2), 2, 4))
    }

    @Test
    fun `a sample of only dolby nals strips to empty so callers can fall back`() {
        val sample = lengthDelimited(4, nal(type = 62), nal(type = 63))
        val stripped = DolbyVisionHdr10.stripLengthDelimited(sample, sample.size, 4)
        assertEquals(0, stripped?.size ?: -1)
    }
}
