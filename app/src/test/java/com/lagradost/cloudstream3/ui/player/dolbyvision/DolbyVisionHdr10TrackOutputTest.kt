package com.lagradost.cloudstream3.ui.player.dolbyvision

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * End-to-end checks of the [DolbyVisionHdr10TrackOutput] seam with a recording
 * delegate: the format the renderer would see and the exact sample bytes that
 * would reach it.
 */
@UnstableApi
@androidx.annotation.OptIn(UnstableApi::class)
class DolbyVisionHdr10TrackOutputTest {

    private class RecordingTrackOutput : TrackOutput {
        var lastFormat: Format? = null
        val sampleBytes = ByteArrayOutputStream()
        var lastSampleSize = -1

        override fun format(format: Format) {
            lastFormat = format
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val buffer = ByteArray(length)
            val read = input.read(buffer, 0, length)
            if (read > 0 && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                sampleBytes.write(buffer, 0, read)
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buffer = ByteArray(length)
            data.readBytes(buffer, 0, length)
            if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                sampleBytes.write(buffer)
            }
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            lastSampleSize = size
        }
    }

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

    /**
     * media3's HevcConfig turns the hvcC record into start-code separated
     * VPS/SPS/PPS, so this is the shape the wrapper actually sees.
     */
    private fun csd(): ByteArray = annexB(nal(type = 32), nal(type = 33))

    private fun dvFormat(codecs: String): Format =
        Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
            .setCodecs(codecs)
            .setInitializationData(listOf(csd()))
            .build()

    @Test
    fun `profile 7 is relabelled as hevc and its dolby nals are stripped`() {
        val delegate = RecordingTrackOutput()
        val output = DolbyVisionHdr10TrackOutput(
            delegate = delegate,
            nalFormat = NalFormat.ANNEX_B,
            profile7Auto = true,
            profile8Enabled = false,
        )

        output.format(dvFormat("dvhe.07.06"))

        assertEquals(MimeTypes.VIDEO_H265, delegate.lastFormat?.sampleMimeType)
        assertEquals("hvc1.2.4.L153.B0", delegate.lastFormat?.codecs)

        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val enhancement = nal(type = 63)
        val slice = nal(type = 1, payload = 0x42)
        val sample = annexB(vps, rpu, enhancement, slice)

        output.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        output.sampleMetadata(1_000_000L, 0, sample.size, 0, null)

        val expected = annexB(vps, slice)
        assertArrayEquals(expected, delegate.sampleBytes.toByteArray())
        assertEquals(expected.size, delegate.lastSampleSize)
    }

    @Test
    fun `profile 7 on a phone is a strict pass through`() {
        val delegate = RecordingTrackOutput()
        val output = DolbyVisionHdr10TrackOutput(
            delegate = delegate,
            nalFormat = NalFormat.ANNEX_B,
            profile7Auto = false,
            profile8Enabled = false,
        )
        val format = dvFormat("dvhe.07.06")

        output.format(format)

        assertSame(format, delegate.lastFormat)

        val sample = annexB(nal(type = 32), nal(type = 62), nal(type = 1))
        output.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        output.sampleMetadata(1L, 0, sample.size, 0, null)

        assertArrayEquals(sample, delegate.sampleBytes.toByteArray())
        assertEquals(sample.size, delegate.lastSampleSize)
    }

    @Test
    fun `profile 8 is only relabelled when the switch is on`() {
        val enabledDelegate = RecordingTrackOutput()
        DolbyVisionHdr10TrackOutput(
            delegate = enabledDelegate,
            nalFormat = NalFormat.ANNEX_B,
            profile7Auto = false,
            profile8Enabled = true,
        ).format(dvFormat("dvhe.08.06"))
        assertEquals(MimeTypes.VIDEO_H265, enabledDelegate.lastFormat?.sampleMimeType)
        assertEquals("hvc1.2.4.L153.B0", enabledDelegate.lastFormat?.codecs)

        val disabledDelegate = RecordingTrackOutput()
        val format = dvFormat("dvhe.08.06")
        DolbyVisionHdr10TrackOutput(
            delegate = disabledDelegate,
            nalFormat = NalFormat.ANNEX_B,
            profile7Auto = true,
            profile8Enabled = false,
        ).format(format)
        assertSame(format, disabledDelegate.lastFormat)
    }

    @Test
    fun `profile 5 is never rewritten`() {
        val delegate = RecordingTrackOutput()
        val format = dvFormat("dvhe.05.06")
        DolbyVisionHdr10TrackOutput(
            delegate = delegate,
            nalFormat = NalFormat.ANNEX_B,
            profile7Auto = true,
            profile8Enabled = true,
        ).format(format)
        assertSame(format, delegate.lastFormat)
    }

    @Test
    fun `length delimited mp4 samples are stripped with the learned width`() {
        val delegate = RecordingTrackOutput()
        val output = DolbyVisionHdr10TrackOutput(
            delegate = delegate,
            nalFormat = NalFormat.LENGTH_DELIMITED,
            profile7Auto = true,
            profile8Enabled = false,
        )
        output.format(dvFormat("dvhe.07.06"))

        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val slice = nal(type = 1, payload = 0x42)
        val sample = lengthDelimited(4, vps, rpu, slice)

        output.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        output.sampleMetadata(2_000_000L, 0, sample.size, 0, null)

        assertArrayEquals(
            lengthDelimited(4, vps, slice),
            delegate.sampleBytes.toByteArray(),
        )
    }

    @Test
    fun `a file with two byte nal lengths is detected on the first sample`() {
        val delegate = RecordingTrackOutput()
        val output = DolbyVisionHdr10TrackOutput(
            delegate = delegate,
            nalFormat = NalFormat.LENGTH_DELIMITED,
            profile7Auto = true,
            profile8Enabled = false,
        )
        output.format(dvFormat("dvhe.07.06"))

        val vps = nal(type = 32)
        val rpu = nal(type = 62)
        val slice = nal(type = 1, payload = 0x42)
        val sample = lengthDelimited(2, vps, rpu, slice)

        output.sampleData(ParsableByteArray(sample), sample.size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        output.sampleMetadata(3_000_000L, 0, sample.size, 0, null)

        assertArrayEquals(
            lengthDelimited(2, vps, slice),
            delegate.sampleBytes.toByteArray(),
        )
    }
}
