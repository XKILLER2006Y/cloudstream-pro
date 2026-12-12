package com.lagradost.cloudstream3.utils.downloader

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

/**
 * DASH download support.
 *
 * A DASH link is a manifest, not video bytes: video and audio live in
 * separate streams, so copying the URL would save a playlist. The export runs
 * media3 Transformer - the same stack that plays the link - against the
 * manifest with the link's own headers, and writes one progressive MP4 with
 * the selected video and audio tracks. The caller copies that file into the
 * download folder afterwards, which keeps the SAF destination out of media3.
 *
 * Limits, on purpose:
 * - exports cannot resume and cannot pause; Stop cancels
 * - a manifest whose size cannot be estimated shows no progress until bytes
 *   land (the estimate is duration x top bandwidth, x[SIZE_OVERHEAD])
 */
@OptIn(UnstableApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
internal object DashExport {
    /** Headroom for container overhead and the audio track. */
    private const val SIZE_OVERHEAD = 1.15

    /** A manifest larger than this is not a manifest worth parsing. */
    private const val MAX_MANIFEST_CHARS = 4_000_000

    /**
     * How long the muxer may go without a sample before the export is
     * considered stuck. Remote segments can buffer for a while, but a gap of
     * two minutes means a dead connection or a stalled codec, not jitter.
     */
    private const val MAX_MUXER_GAP_MS = 120_000L

    /** `PT1H2M3.5S`, and the day part some manifests include. */
    private val ISO_DURATION = Regex(
        """^P(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$""",
        RegexOption.IGNORE_CASE,
    )

    private val DURATION_ATTR = Regex("""mediaPresentationDuration\s*=\s*["']([^"']+)["']""")
    private val BANDWIDTH_ATTR = Regex("""bandwidth\s*=\s*["'](\d+)["']""")

    /**
     * Only a URL that names a manifest can be probed for a size estimate. The
     * fetch must never happen for a direct media URL, which would download the
     * whole stream twice.
     */
    internal fun isManifestUrl(url: String): Boolean =
        url.substringBefore('?').substringBefore('#').endsWith(".mpd", ignoreCase = true)

    /** Cache file for an export; per episode, so two downloads cannot collide. */
    internal fun tempFileName(episodeId: Int?, urlHash: Int): String =
        "dash_export_${episodeId ?: urlHash}.mp4"

    /**
     * ISO-8601 duration as seconds. Returns null for anything that is not a
     * complete duration, including a bare `P` or a truncated `PT1H2`.
     */
    internal fun parseIso8601DurationSeconds(text: String): Double? {
        val match = ISO_DURATION.matchEntire(text.trim()) ?: return null
        if (match.groupValues.drop(1).all { it.isEmpty() }) return null
        val days = match.groupValues[1].toDoubleOrNull() ?: 0.0
        val hours = match.groupValues[2].toDoubleOrNull() ?: 0.0
        val minutes = match.groupValues[3].toDoubleOrNull() ?: 0.0
        val seconds = match.groupValues[4].toDoubleOrNull() ?: 0.0
        return days * 86_400.0 + hours * 3_600.0 + minutes * 60.0 + seconds
    }

    /**
     * Rough final size of an export from its MPD: presentation duration times
     * the highest declared bandwidth. Null when either is missing, so callers
     * keep the progress row honest instead of inventing a number.
     */
    internal fun estimateTotalBytes(mpd: String): Long? {
        if (mpd.length > MAX_MANIFEST_CHARS) return null
        val durationText = DURATION_ATTR.find(mpd)?.groupValues?.get(1) ?: return null
        val seconds = parseIso8601DurationSeconds(durationText) ?: return null
        if (seconds <= 0.0) return null
        val topBandwidth = BANDWIDTH_ATTR.findAll(mpd)
            .mapNotNull { it.groupValues[1].toLongOrNull() }
            .maxOrNull() ?: return null
        if (topBandwidth <= 0L) return null
        val bytes = (topBandwidth.toDouble() / 8.0 * seconds * SIZE_OVERHEAD).roundToLong()
        return bytes.takeIf { it > 0L }
    }

    /**
     * Runs one Transformer export of [link] into [outputFile].
     *
     * [registerCancel] hands the caller a thread-safe cancel action; Stop in
     * the notification calls it. Transformer only notifies its listener for an
     * export that was not cancelled, so the cancelled path resumes the
     * continuation itself - otherwise the download job would hang forever.
     *
     * Returns null on success, or a short reason on failure.
     */
    suspend fun export(
        context: Context,
        link: ExtractorLink,
        outputFile: File,
        userAgent: String,
        registerCancel: (() -> Unit) -> Unit,
    ): String? = withContext(Dispatchers.Main) {
        // A deferred, not a continuation: the Transformer callbacks and the
        // notification's Stop can both finish the export, and complete() is
        // the one idempotent way to accept whichever lands first. The internal
        // tryResume() continuation API is off-limits outside kotlinx.
        val result = CompletableDeferred<String?>()
        val mainHandler = Handler(Looper.getMainLooper())
        val transformerRef = AtomicReference<Transformer?>(null)
        registerCancel {
            mainHandler.post { runCatching { transformerRef.get()?.cancel() } }
            result.complete("cancelled")
        }
        try {
            // The export uses the app's HTTP stack with the link's own
            // headers; the platform default data source gets 403s from
            // provider CDNs that play the same link fine.
            val dataSourceFactory = OkHttpDataSource.Factory(app.baseClient)
                .setUserAgent(userAgent)
                .setDefaultRequestProperties(link.getAllHeaders())
            val mediaItem = MediaItem.Builder()
                .setUri(link.url)
                .setMimeType(MimeTypes.APPLICATION_MPD)
                .build()
            val built = Transformer.Builder(context)
                .setAssetLoaderFactory(
                    ExoPlayerAssetLoader.Factory(
                        context,
                        DefaultDecoderFactory(context),
                        Clock.DEFAULT,
                        DefaultMediaSourceFactory(dataSourceFactory),
                    )
                )
                .setMaxDelayBetweenMuxerSamplesMs(MAX_MUXER_GAP_MS)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(
                        composition: Composition,
                        exportResult: ExportResult,
                    ) {
                        result.complete(null)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        logError(exportException)
                        result.complete(
                            "export ${exportException.errorCode}: " +
                                (exportException.message ?: "failed")
                        )
                    }
                })
                .build()
            transformerRef.set(built)
            built.start(
                EditedMediaItem.Builder(mediaItem).build(),
                outputFile.absolutePath,
            )
            result.await()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logError(t)
            "export: ${t.message ?: t.javaClass.simpleName}"
        } finally {
            // Cancelling the download must stop the exporter too; otherwise it
            // keeps buffering into a temp file nobody will read.
            if (!result.isCompleted) {
                mainHandler.post { runCatching { transformerRef.get()?.cancel() } }
            }
        }
    }
}
