// The sample-buffering shape of this wrapper follows NuvioTV's
// DolbyVisionExtractorsFactory (https://github.com/NuvioMedia/NuvioTV),
// GPL-3.0, the same licence as this tree, reduced to the HDR10 base-layer
// fallback (no native libdovi conversion).
package com.lagradost.cloudstream3.ui.player.dolbyvision

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.io.IOException

/**
 * Wraps the app's [ExtractorsFactory] so a Dolby Vision profile 7 track is
 * presented to the renderer as its HDR10 base layer.
 *
 * The extractor still parses the file; this only rewrites the track [Format]
 * (`video/dolby-vision` + `dvhe.07` becomes `video/hevc` + an HEVC Main10
 * codec string) and drops the NAL units a non-Dolby decoder cannot use. On
 * phones nothing changes - the device may well decode Dolby Vision itself -
 * unless the profile 8 switch is on.
 */
@UnstableApi
@androidx.annotation.OptIn(UnstableApi::class)
internal class DolbyVisionHdr10ExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val profile7Auto: Boolean,
    private val profile8Enabled: Boolean,
) : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map(::wrap).toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders).map(::wrap).toTypedArray()

    private fun wrap(extractor: Extractor): Extractor {
        val name = extractor::class.java.name
        val nalFormat = when {
            // The Matroska extractor already converts length-prefixed NALs to
            // start-code framing before they reach the TrackOutput.
            name.endsWith("MatroskaExtractor") -> NalFormat.ANNEX_B
            name.endsWith("Mp4Extractor") -> NalFormat.LENGTH_DELIMITED
            name.endsWith("TsExtractor") -> NalFormat.ANNEX_B
            else -> return extractor
        }
        return DolbyVisionHdr10Extractor(
            delegate = extractor,
            nalFormat = nalFormat,
            profile7Auto = profile7Auto,
            profile8Enabled = profile8Enabled,
        )
    }

    companion object {
        fun wrapIfActive(
            delegate: ExtractorsFactory,
            profile7Auto: Boolean,
            profile8Enabled: Boolean,
        ): ExtractorsFactory =
            if (profile7Auto || profile8Enabled) {
                DolbyVisionHdr10ExtractorsFactory(delegate, profile7Auto, profile8Enabled)
            } else {
                delegate
            }
    }
}

internal enum class NalFormat { ANNEX_B, LENGTH_DELIMITED }

@UnstableApi
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyVisionHdr10Extractor(
    private val delegate: Extractor,
    private val nalFormat: NalFormat,
    private val profile7Auto: Boolean,
    private val profile8Enabled: Boolean,
) : Extractor {

    override fun init(output: ExtractorOutput) {
        delegate.init(
            DolbyVisionHdr10ExtractorOutput(
                delegate = output,
                nalFormat = nalFormat,
                profile7Auto = profile7Auto,
                profile8Enabled = profile8Enabled,
            )
        )
    }

    @Throws(IOException::class)
    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

    override fun release() = delegate.release()

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
}

@UnstableApi
@androidx.annotation.OptIn(UnstableApi::class)
private class DolbyVisionHdr10ExtractorOutput(
    private val delegate: ExtractorOutput,
    private val nalFormat: NalFormat,
    private val profile7Auto: Boolean,
    private val profile8Enabled: Boolean,
) : ExtractorOutput {

    override fun track(id: Int, type: Int): TrackOutput {
        val track = delegate.track(id, type)
        return if (type == C.TRACK_TYPE_VIDEO) {
            DolbyVisionHdr10TrackOutput(
                delegate = track,
                nalFormat = nalFormat,
                profile7Auto = profile7Auto,
                profile8Enabled = profile8Enabled,
            )
        } else {
            track
        }
    }

    override fun endTracks() = delegate.endTracks()

    override fun seekMap(seekMap: androidx.media3.extractor.SeekMap) = delegate.seekMap(seekMap)
}

/**
 * Buffers one video sample, rewrites its format on the way in and its bytes on
 * the way out. Samples are small (one frame) and the buffers are reused, so a
 * 4K frame costs one copy per sample while the fallback is active.
 */
@UnstableApi
@androidx.annotation.OptIn(UnstableApi::class)
internal class DolbyVisionHdr10TrackOutput(
    private val delegate: TrackOutput,
    private val nalFormat: NalFormat,
    private val profile7Auto: Boolean,
    private val profile8Enabled: Boolean,
) : TrackOutput {

    private var pending = ByteArray(0)
    private var pendingLen = 0
    private var inputScratch = ByteArray(0)
    private val scratch = ParsableByteArray()

    private var process = false

    // 0 until the first sample tells us which length width the file uses.
    private var nalLengthFieldLength = 0

    // Reused across samples so a 4K frame costs no buffer allocation.
    private val stripOut = ReusableByteArrayOutputStream(256 * 1024)

    override fun durationUs(durationUs: Long) = delegate.durationUs(durationUs)

    override fun format(format: Format) {
        process = format.drmInitData == null && DolbyVisionHdr10.shouldFallback(
            sampleMimeType = format.sampleMimeType,
            codecs = format.codecs,
            profile7Auto = profile7Auto,
            profile8Enabled = profile8Enabled,
        )
        if (!process) {
            delegate.format(format)
            return
        }
        nalLengthFieldLength = 0
        val outFormat = format.buildUpon()
            .setSampleMimeType(MimeTypes.VIDEO_H265)
            .setCodecs(DolbyVisionHdr10.HEVC_MAIN10_CODECS)
            .build()
        delegate.format(outFormat)
    }

    @Throws(IOException::class)
    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        if (!process || length <= 0) {
            return delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        ensureInputScratch(length)
        val read = input.read(inputScratch, 0, length)
        if (read == C.RESULT_END_OF_INPUT) {
            if (allowEndOfInput) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        if (read <= 0) return read
        if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
            appendPending(inputScratch, read)
        } else {
            scratch.reset(inputScratch, read)
            delegate.sampleData(scratch, read, sampleDataPart)
        }
        return read
    }

    override fun sampleData(
        data: ParsableByteArray,
        length: Int,
        sampleDataPart: Int,
    ) {
        if (!process || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN || length <= 0) {
            delegate.sampleData(data, length, sampleDataPart)
            return
        }
        ensurePendingCapacity(pendingLen + length)
        data.readBytes(pending, pendingLen, length)
        pendingLen += length
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if (!process || pendingLen == 0) {
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }

        // The last `offset` bytes belong to the next sample.
        val carrySize = offset.coerceIn(0, pendingLen)
        val sampleEnd = pendingLen - carrySize
        val changed = when (nalFormat) {
            NalFormat.ANNEX_B ->
                DolbyVisionHdr10.stripAnnexBInto(pending, sampleEnd, stripOut)
            NalFormat.LENGTH_DELIMITED ->
                stripLengthDelimited(pending, sampleEnd) == StripResult.STRIPPED
        }

        // An empty result means the sample held nothing but Dolby NALs (a
        // separate enhancement-layer track). Forwarding it unchanged is the
        // least surprising thing to do.
        val useStripped = changed && stripOut.size() > 0
        val output = if (useStripped) stripOut.backingArray() else pending
        val outputLen = if (useStripped) stripOut.size() else sampleEnd
        scratch.reset(output, outputLen)
        delegate.sampleData(scratch, outputLen)
        delegate.sampleMetadata(timeUs, flags, outputLen, 0, cryptoData)

        if (carrySize > 0) {
            System.arraycopy(pending, sampleEnd, pending, 0, carrySize)
        }
        pendingLen = carrySize
    }

    /**
     * Strips a length-delimited sample and learns the NAL length field width
     * from the first sample that parses cleanly. media3 does not expose the
     * hvcC `lengthSizeMinusOne`, so 4 is tried first (what remuxers write) and
     * the other legal widths follow.
     */
    private fun stripLengthDelimited(sample: ByteArray, sampleLen: Int): StripResult {
        if (nalLengthFieldLength > 0) {
            return DolbyVisionHdr10.stripLengthDelimitedInto(
                sample, sampleLen, nalLengthFieldLength, stripOut
            )
        }
        for (candidate in LENGTH_FIELD_CANDIDATES) {
            val result = DolbyVisionHdr10.stripLengthDelimitedInto(
                sample, sampleLen, candidate, stripOut
            )
            if (result != StripResult.MALFORMED) {
                nalLengthFieldLength = candidate
                return result
            }
        }
        return StripResult.MALFORMED
    }

    private fun appendPending(source: ByteArray, length: Int) {
        ensurePendingCapacity(pendingLen + length)
        System.arraycopy(source, 0, pending, pendingLen, length)
        pendingLen += length
    }

    private fun ensurePendingCapacity(needed: Int) {
        if (pending.size >= needed) return
        var size = if (pending.isEmpty()) 16 * 1024 else pending.size
        while (size < needed) size = size shl 1
        pending = pending.copyOf(size)
    }

    private fun ensureInputScratch(size: Int) {
        if (inputScratch.size >= size) return
        var scratchSize = if (inputScratch.isEmpty()) 16 * 1024 else inputScratch.size
        while (scratchSize < size) scratchSize = scratchSize shl 1
        inputScratch = ByteArray(scratchSize)
    }

    private companion object {
        /** Legal HEVC NAL length field widths, most common first. */
        val LENGTH_FIELD_CANDIDATES = intArrayOf(4, 2, 1, 3)
    }
}
