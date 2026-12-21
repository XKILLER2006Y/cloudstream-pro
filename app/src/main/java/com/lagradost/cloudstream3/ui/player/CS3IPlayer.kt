@file:Suppress("DEPRECATION")

package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.CommonActivity

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.content.DialogInterface
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.C.TIME_UNSET
import androidx.media3.common.C.TRACK_TYPE_AUDIO
import androidx.media3.common.C.TRACK_TYPE_TEXT
import androidx.media3.common.C.TRACK_TYPE_VIDEO
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer.STATE_ENABLED
import androidx.media3.exoplayer.Renderer.STATE_STARTED
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ConcatenatingMediaSource
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.ui.SubtitleView
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.player.CustomDecoder.Companion.fixSubtitleAlignment
import com.lagradost.cloudstream3.ui.player.dolbyvision.DolbyVisionHdr10ExtractorsFactory
import com.lagradost.cloudstream3.ui.player.live.LiveHelper
import com.lagradost.cloudstream3.ui.player.live.PREFERRED_LIVE_OFFSET
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.subtitles.SaveCaptionStyle
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment.Companion.applyStyle
import com.lagradost.cloudstream3.utils.AppContextUtils.isUsingMobileData
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.CLEARKEY_DRM_UUID
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.runOnMainThread
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkPlayList
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.PLAYREADY_DRM_UUID
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToLanguageName
import com.lagradost.cloudstream3.utils.WIDEVINE_DRM_UUID
import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import com.lagradost.cloudstream4.AppSettings
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import kotlinx.coroutines.delay
import okhttp3.Interceptor
import org.chromium.net.CronetEngine
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.toJavaUuid
import androidx.core.content.edit
import androidx.core.net.toUri

const val TAG = "CS3ExoPlayer"
const val PREFERRED_AUDIO_LANGUAGE_KEY = "preferred_audio_language"

/** toleranceBeforeUs – The maximum time that the actual position seeked to may precede the
 * requested seek position, in microseconds. Must be non-negative. */
const val toleranceBeforeUs = 300_000L

/**
 * toleranceAfterUs – The maximum time that the actual position seeked to may exceed the requested
 * seek position, in microseconds. Must be non-negative.
 */
const val toleranceAfterUs = 300_000L
private val TRACK_ID_PREFIX_REGEX = Regex("""^\d+:""")

@OptIn(UnstableApi::class)
class CS3IPlayer : IPlayer {
    private var playerListener: Player.Listener? = null
    private var isPlaying = false
    private var forceOkHttp = false
    private var currentContext: Context? = null
    private var exoPlayer: ExoPlayer? = null
        set(value) {
            // If the old value is not null then the player has not been properly released.
            debugAssert(
                { field != null && value != null },
                { "Previous player instance should be released!" })
            field = value
        }

    private var currentSubtitleDecoder: CustomSubtitleDecoderFactory? = null
    private var currentTextRenderer: TextRenderer? = null
    private var activeAssHandler: AssHandler? = null
    private var torrentLoadJob: kotlinx.coroutines.Job? = null
    private val pendingSeekListeners = mutableListOf<Player.Listener>()
    private var errorRecoveryRetries = 0
    private var decoderFallbackState = SmartDecoderPolicy.FallbackState()

    var cacheSize = 0L
    var simpleCacheSize = 0L
    var videoBufferMs = 0L

    val imageGenerator = IPreviewGenerator.new()

    private val seekActionTime = 30000L
    private val isMediaSeekable
        get() = exoPlayer?.let {
            it.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) && it.isCurrentMediaItemSeekable
        } ?: false

    private var playBackSpeed: Float = 1.0f
    private var currentMediaMetadata: androidx.media3.common.MediaMetadata? = null

    override fun setMediaMetadata(metadata: androidx.media3.common.MediaMetadata?) {
        currentMediaMetadata = metadata
        if (metadata != null) {
            exoPlayer?.playlistMetadata = metadata
        }
    }

    /**
     * Shared compressor instance — only created when the setting is enabled.
     * When disabled, this stays null and the audio pipeline is completely
     * unmodified (no custom AudioProcessor, no custom AudioSink at all).
     */
    var compressor: DynamicRangeCompressor? = null
        private set

    private var lastMuteVolume: Float = 1.0f

    private var currentLink: ExtractorLink? = null
    private var formatRecoveryTriedDash: Boolean = false
    private var currentDownloadedFile: ExtractorUri? = null
    @Volatile
    private var isCurrentStreamLive: Boolean = false
    private var hasUsedFirstRender = false

    private var currentWindow: Int = 0
    private var playbackPosition: Long = 0

    private val subtitleHelper = PlayerSubtitleHelper()

    /** If we want to play the audio only in the background when the app is not open */
    private var isAudioOnlyBackground = false

    /**
     * This is a way to combine the MediaItem and its duration for the concatenating MediaSource.
     * @param durationUs does not matter if only one slice is present, since it will not concatenate
     * */
    data class MediaItemSlice(
        val mediaItem: MediaItem,
        val durationUs: Long,
        val drm: DrmMetadata? = null
    )

    data class DrmMetadata(
        val kid: String? = null,
        val key: String? = null,
        val uuid: UUID,
        val kty: String? = null,
        val licenseUrl: String? = null,
        val keyRequestParameters: HashMap<String, String>,
    )

    override fun getDuration(): Long? = exoPlayer?.duration
    override fun getPosition(): Long? = exoPlayer?.currentPosition
    override fun getIsPlaying(): Boolean = isPlaying
    override fun getPlaybackSpeed(): Float = playBackSpeed

    /**
     * Tracks reported to be used by exoplayer, since sometimes it has a mind of it's own when selecting subs.
     * String = id (without exoplayer track number)
     * Boolean = if it's active
     * */
    private var playerSelectedSubtitleTracks = listOf<Pair<String, Boolean>>()
    private var requestedListeningPercentages: List<Int>? = null

    private var eventHandler: ((PlayerEvent) -> Unit)? = null

    @AnyThread
    fun event(event: PlayerEvent) {
        // Ensure that all work is done on the main thread.
        if (Looper.getMainLooper().isCurrentThread) {
            eventHandler?.invoke(event)
        } else runOnMainThread {
            eventHandler?.invoke(event)
        }
    }

    /**
     * As initCallbacks and releaseCallbacks must always be done,
     * we use this to say that the player is in use.
     * */
    @Volatile
    var isPlayerActive: Boolean = false

    override fun releaseCallbacks() {
        eventHandler = null
        currentContext = null
        LibAssHelper.detachAssOverlays(subtitleHelper.subtitleView)
        subtitleHelper.subtitleView = null
        if (isPlayerActive) {
            isPlayerActive = false
            activePlayers.updateAndGet { maxOf(0, it - 1) }
            releaseCronetEngine()
        }
    }

    @AnyThread
    override fun initCallbacks(
        @MainThread eventHandler: ((PlayerEvent) -> Unit),
        requestedListeningPercentages: List<Int>?,
    ) {
        this.requestedListeningPercentages = requestedListeningPercentages
        this.eventHandler = eventHandler
        if (!isPlayerActive) {
            isPlayerActive = true
            activePlayers.incrementAndGet()
        }
    }

    fun String.stripTrackId(): String {
        return this.replace(TRACK_ID_PREFIX_REGEX, "")
    }

    fun initSubtitles(subView: SubtitleView?, subHolder: FrameLayout?, style: SaveCaptionStyle?) {
        subtitleHelper.initSubtitles(subView, subHolder, style)
    }

    fun applySubStyle(style: SaveCaptionStyle) {
        subtitleHelper.setSubStyle(style)
    }

    override fun getPreview(fraction: Float): Bitmap? {
        return imageGenerator.getPreviewImage(fraction)
    }

    override fun hasPreview(): Boolean {
        // No previews on livestreams because the previews get outdated
        if (exoPlayer?.isCurrentMediaItemDynamic == true) {
            return false
        }
        return imageGenerator.hasPreview()
    }

    override fun loadPlayer(
        context: Context,
        sameEpisode: Boolean,
        link: ExtractorLink?,
        data: ExtractorUri?,
        startPosition: Long?,
        subtitles: Set<SubtitleData>,
        subtitle: SubtitleData?,
        autoPlay: Boolean?,
        preview: Boolean,
    ) {
        Log.i(TAG, "loadPlayer")
        currentContext = context
        decoderFallbackState = SmartDecoderPolicy.FallbackState()
        if (sameEpisode) {
            saveData()
        } else {
            currentSubtitles = subtitle
            currentWindow = 0
            playbackPosition = 0
        }

        startPosition?.let {
            playbackPosition = it
        }

        // Default to autoplay for new titles; loadExo still honors the startPaused setting.
        isPlaying = autoPlay ?: if (sameEpisode) isPlaying else true

        // release the current exoplayer and cache
        releasePlayer()

        // A new load owns the active source. Clear the previous one before either loader sets
        // its own; otherwise a failed load leaves reloadPlayer() pointing at stale media.
        currentLink = null
        currentDownloadedFile = null

        if (link != null) {
            // only video support atm
            (imageGenerator as? PreviewGenerator)?.let { gen ->
                if (preview) {
                    gen.load(link, sameEpisode)
                } else {
                    gen.clear(sameEpisode)
                }
            }

            loadOnlinePlayer(context, link)
        } else if (data != null) {
            (imageGenerator as? PreviewGenerator)?.let { gen ->
                if (preview) {
                    gen.load(context, data, sameEpisode)
                } else {
                    gen.clear(sameEpisode)
                }
            }
            loadOfflinePlayer(context, data)
        } else {
            throw IllegalArgumentException("Requires link or uri")
        }

    }

    override fun setActiveSubtitles(subtitles: Set<SubtitleData>) {
        Log.i(TAG, "setActiveSubtitles ${subtitles.size}")
        subtitleHelper.setAllSubtitles(subtitles)
    }

    private var currentSubtitles: SubtitleData? = null

    private fun List<Tracks.Group>.getTrack(id: String?): Pair<TrackGroup, Int>? {
        if (id == null) return null
        // This beast of an expression does:
        // 1. Filter all audio tracks
        // 2. Get all formats in said audio tacks
        // 3. Gets all ids of the formats
        // 4. Filters to find the first audio track with the same id as the audio track we are looking for
        // 5. Returns the media group and the index of the audio track in the group
        return this.firstNotNullOfOrNull { group ->
            (0 until group.mediaTrackGroup.length).map {
                group.getTrackFormat(it) to it
            }.firstOrNull {
                // The format id system is "trackNumber:trackID"
                // The track number is not generated by us so we filter it out
                it.first.id?.stripTrackId() == id
            }
                ?.let { group.mediaTrackGroup to it.second }
        }
    }

    override fun setMaxVideoSize(width: Int, height: Int, id: String?) {
        val videoTrack = if (id != null) {
            exoPlayer?.currentTracks?.groups?.filter { it.type == TRACK_TYPE_VIDEO }?.getTrack(id)
        } else {
            null
        }

        when (VideoTrackSelectionPolicy.modeFor(id, videoTrack != null)) {
            VideoTrackSelectionMode.APPLY_EXPLICIT_TRACK -> {
                val track = videoTrack ?: return
                exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
                    ?.buildUpon()
                    ?.setOverrideForType(
                        TrackSelectionOverride(
                            track.first,
                            track.second
                        )
                    )
                    ?.build()
                    ?: return
            }

            // A missing explicit track must keep the current selection instead of silently
            // falling through to a different track via the max-size cap.
            VideoTrackSelectionMode.KEEP_CURRENT_SELECTION -> return

            VideoTrackSelectionMode.APPLY_SIZE_CAP -> {
                exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
                    ?.buildUpon()
                    ?.setMaxVideoSize(width, height)
                    ?.build()
                    ?: return
            }
        }
    }

    override fun setPreferredAudioTrack(
        trackLanguage: String?,
        id: String?,
        formatIndex: Int?,
        groupIndex: Int?,
    ) {
        preferredAudioTrackLanguage = trackLanguage
        val audioGroups = exoPlayer?.currentTracks?.groups?.filter { it.type == TRACK_TYPE_AUDIO } ?: emptyList()
        val targetGroup = if (groupIndex != null && groupIndex in audioGroups.indices) {
            audioGroups[groupIndex]
        } else if (id != null) {
            audioGroups.find { group ->
                group.getFormats().any { (format, _) -> format.id == id }
            }
        } else if (trackLanguage != null) {
            audioGroups.find { group ->
                group.getFormats().any { (format, _) ->
                    PlayerSubtitleHelper.languagesMatch(format.language, trackLanguage)
                }
            }
        } else null

        val trackFormatIndex = formatIndex ?: 0
        if (targetGroup != null) {
            val trackGroup = targetGroup.mediaTrackGroup
            val safeFormatIndex = if (trackFormatIndex in 0 until trackGroup.length) trackFormatIndex else 0
            val override = TrackSelectionOverride(trackGroup, safeFormatIndex)
            val newParams = exoPlayer?.trackSelectionParameters
                ?.buildUpon()
                ?.clearOverridesOfType(TRACK_TYPE_AUDIO)
                ?.setOverrideForType(override)
                ?.apply {
                    if (!trackLanguage.isNullOrBlank()) {
                        setPreferredAudioLanguage(trackLanguage)
                    }
                }
                ?.build()
            if (newParams != null) {
                exoPlayer?.trackSelectionParameters = newParams
                return
            }
        }

        // Fallback to language-based selection
        exoPlayer?.trackSelectionParameters = exoPlayer?.trackSelectionParameters
            ?.buildUpon()
            ?.clearOverridesOfType(TRACK_TYPE_AUDIO)
            ?.setPreferredAudioLanguage(trackLanguage)
            ?.build() ?: return
    }

    /**
     * Gets all supported formats in a list
     * */
    private fun List<Tracks.Group>.getFormats(): List<Pair<Format, Int>> {
        return this.flatMap {
            it.getFormats()
        }
    }

    private fun Tracks.Group.getFormats(): List<Pair<Format, Int>> {
        return (0 until this.mediaTrackGroup.length).mapNotNull { i ->
            if (this.isSupported)
                this.mediaTrackGroup.getFormat(i) to i
            else null
        }
    }

    private fun Format.toAudioTrack(formatIndex: Int?, groupIndex: Int? = null): AudioTrack {
        return AudioTrack(
            this.id,
            this.label,
            this.language,
            this.sampleMimeType,
            this.channelCount,
            formatIndex ?: 0,
            groupIndex,
        )
    }

    private fun Format.toSubtitleTrack(): TextTrack {
        return TextTrack(
            this.id?.stripTrackId(),
            this.label,
            this.language,
            this.sampleMimeType,
        )
    }

    private fun Format.toVideoTrack(): VideoTrack {
        return VideoTrack(
            this.id?.stripTrackId(),
            this.label,
            this.language,
            this.width,
            this.height,
            this.sampleMimeType
        )
    }

    override fun getVideoTracks(): CurrentTracks {
        val allTrackGroups = exoPlayer?.currentTracks?.groups ?: emptyList()
        val videoTracks = ArrayList<VideoTrack>()
        val audioTracks = ArrayList<AudioTrack>()
        val textTracks = ArrayList<TextTrack>()
        var currentAudioTrack: AudioTrack? = null
        var audioGroupIndex = 0

        allTrackGroups.forEach { group ->
            when (group.type) {
                TRACK_TYPE_VIDEO -> {
                    group.getFormats().forEach { (format, _) ->
                        videoTracks.add(format.toVideoTrack())
                    }
                }

                TRACK_TYPE_AUDIO -> {
                    val idx = audioGroupIndex++
                    group.getFormats().forEach { (format, formatIndex) ->
                        val audioTrack = format.toAudioTrack(formatIndex, idx)
                        if (group.isTrackSelected(formatIndex)) {
                            currentAudioTrack = audioTrack
                        }
                        audioTracks.add(audioTrack)
                    }
                }

                TRACK_TYPE_TEXT -> {
                    group.getFormats().forEach { (format, _) ->
                        textTracks.add(format.toSubtitleTrack())
                    }
                }
            }
        }

        val activeSubIds = playerSelectedSubtitleTracks
            .mapNotNullTo(HashSet()) { if (it.second) it.first else null }
        val currentTextTracks = if (activeSubIds.isEmpty()) {
            emptyList()
        } else {
            textTracks.filter { it.id in activeSubIds }
        }
        return CurrentTracks(
            exoPlayer?.videoFormat?.toVideoTrack(),
            currentAudioTrack,
            currentTextTracks,
            videoTracks,
            audioTracks,
            textTracks
        )
    }

    /**
     * @return True if the player should be reloaded
     * */
    override fun setPreferredSubtitles(subtitle: SubtitleData?): Boolean {
        Log.i(
            TAG,
            "setPreferredSubtitles init " +
                PlayerLogRedaction.describeLink(subtitle?.originalName, subtitle?.languageCode, null)
        )
        currentSubtitles = subtitle
        val trackSelector = exoPlayer?.trackSelector as? DefaultTrackSelector ?: return false
        // Disable subtitles if null
        if (subtitle == null) {
            trackSelector.setParameters(
                trackSelector.buildUponParameters()
                    .setTrackTypeDisabled(TRACK_TYPE_TEXT, true)
                    .clearOverridesOfType(TRACK_TYPE_TEXT)
            )
            return false
        }
        // Handle subtitle based on status
        when (subtitleHelper.subtitleStatus(subtitle)) {
            SubtitleStatus.REQUIRES_RELOAD -> {
                Log.i(TAG, "setPreferredSubtitles REQUIRES_RELOAD")
                return true
            }

            SubtitleStatus.NOT_FOUND -> {
                Log.i(TAG, "setPreferredSubtitles NOT_FOUND")
                return true
            }

            SubtitleStatus.IS_ACTIVE -> {
                Log.i(TAG, "setPreferredSubtitles IS_ACTIVE")
                exoPlayer?.currentTracks?.groups
                    ?.filter { it.type == TRACK_TYPE_TEXT }
                    ?.getTrack(subtitle.getId())
                    ?.let { (trackGroup, trackIndex) ->
                        trackSelector.setParameters(
                            trackSelector.buildUponParameters()
                                .setTrackTypeDisabled(TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(trackGroup, trackIndex))
                        )
                    }
                return false
            }
        }
    }

    private var currentSubtitleOffset: Long = 0

    override fun setSubtitleOffset(offset: Long) {
        currentSubtitleOffset = offset
        CustomDecoder.subtitleOffset = offset
        exoPlayer?.let { exo ->
            if (isMediaSeekable) {
                exo.seekTo(exo.currentPosition)
            }
        }
    }

    override fun getSubtitleOffset(): Long {
        return currentSubtitleOffset
    }

    override fun getSubtitleCues(): List<SubtitleCue> {
        return currentSubtitleDecoder?.getSubtitleCues() ?: emptyList()
    }

    override fun getCurrentPreferredSubtitle(): SubtitleData? {
        return subtitleHelper.getAllSubtitles().firstOrNull { sub ->
            playerSelectedSubtitleTracks.any { (id, isSelected) ->
                isSelected && sub.getId() == id
            }
        }
    }

    override fun getAspectRatio(): Rational? {
        return exoPlayer?.videoFormat?.let { format ->
            if (format.width > 0 && format.height > 0) {
                Rational(format.width, format.height)
            } else {
                null
            }
        }
    }

    override fun updateSubtitleStyle(style: SaveCaptionStyle) {
        subtitleHelper.setSubStyle(style)
    }

    override fun saveData() {
        Log.i(TAG, "saveData")
        updatedTime()

        exoPlayer?.let { exo ->
            playbackPosition = exo.currentPosition
            currentWindow = exo.currentMediaItemIndex
            isPlaying = exo.playWhenReady
        }
    }

    private fun releasePlayer(
        saveTime: Boolean = true,
        clearSubtitleView: Boolean = false,
        clearContext: Boolean = false
    ) {
        Log.i(TAG, "releasePlayer")
        torrentLoadJob?.cancel()
        torrentLoadJob = null
        eventLooperIndex.incrementAndGet()
        if (saveTime)
            updatedTime()

        currentTextRenderer = null
        currentSubtitleDecoder = null
        isCurrentStreamLive = false
        val assToRelease = activeAssHandler
        activeAssHandler = null
        LibAssHelper.detachAssOverlays(subtitleHelper.subtitleView)
        analyticsTracker.reset()
        errorRecoveryRetries = 0

        exoPlayer?.let { exo ->
            LiveHelper.unregisterPlayer(exo)
            pendingSeekListeners.forEach { listener ->
                try {
                    exo.removeListener(listener)
                } catch (_: Throwable) {}
            }
            pendingSeekListeners.clear()
            exo.playWhenReady = false

            // This may look weird, however on some TV devices the audio does not stop playing
            // so this may fix it?
            try {
                exo.pause()
            } catch (t: Throwable) {
                // No documented exception, but just to be extra safe
                logError(t)
            }
            playerListener?.let {
                exo.removeListener(it)
                playerListener = null
            }
            exo.stop()
            exo.release()
        }
        assToRelease?.let { handler ->
            try {
                handler.release()
            } catch (t: Throwable) {
                logError(t)
            }
        }

        exoPlayer = null
        if (clearContext) {
            currentContext = null
        }
        if (clearSubtitleView) {
            subtitleHelper.subtitleView = null
        }
        event(PlayerAttachedEvent(null))
    }

    override fun onStop() {
        Log.i(TAG, "onStop")

        saveData()
        if (!isAudioOnlyBackground) {
            handleEvent(CSPlayerEvent.Pause, PlayerEventSource.Player)
        }
    }

    override fun onPause() {
        Log.i(TAG, "onPause")
        saveData()
        if (!isAudioOnlyBackground) {
            handleEvent(CSPlayerEvent.Pause, PlayerEventSource.Player)
        }
    }

    override fun onResume(context: Context) {
        isAudioOnlyBackground = false
        if (exoPlayer == null)
            reloadPlayer(context)
    }

    override fun release() {
        AutoFrameRateHelper.resetFrameRate(CommonActivity.activity)
        imageGenerator.release()
        releasePlayer(saveTime = true, clearSubtitleView = false, clearContext = false)
        // reloadPlayer() intentionally reads these fields after releasePlayer(); a full release
        // must drop them so a later resume cannot resurrect the last stream.
        currentLink = null
        currentDownloadedFile = null
    }

    override fun setPlaybackSpeed(speed: Float) {
        exoPlayer?.setPlaybackSpeed(speed)
        playBackSpeed = speed
        if (isLayout(TV)) {
            setTunnelingEnabled(canUseTvTunneling(speed = speed))
        }
    }

    internal fun isTvTunnelingPreferenceEnabled(context: Context?): Boolean {
        if (context == null) return true
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(
            context.getString(R.string.tunneled_playback_key),
            true
        )
    }

    internal fun canUseTvTunneling(
        speed: Float = playBackSpeed,
        compressorActive: Boolean = compressor != null,
        volumeBoost: Float = getKey<Float>(PlayerGestureHelper.PLAYER_VOLUME_BOOST_KEY) ?: 1.0f,
        preferenceEnabled: Boolean = isTvTunnelingPreferenceEnabled(currentContext),
    ): Boolean = isLayout(TV) && preferenceEnabled && !compressorActive && speed == 1.0f && volumeBoost <= 1.0f

    fun setTunnelingEnabled(enabled: Boolean) {
        val selector = exoPlayer?.trackSelector as? DefaultTrackSelector ?: return
        val currentlyEnabled = selector.parameters.tunnelingEnabled
        if (currentlyEnabled != enabled) {
            selector.parameters = selector.buildUponParameters()
                .setTunnelingEnabled(enabled)
                .build()
        }
    }

    companion object {
        private val activePlayers = AtomicInteger(0)

        fun releaseCronetEngine() =
            PlayerDataSourceFactory.releaseCronetEngine { activePlayers.get() > 0 }

        /**
         * Setting this variable is permanent across app sessions.
         **/
        var preferredAudioTrackLanguage: String? = null
            get() {
                val accountVal = field ?: getKey<String>(
                    "$currentAccount/$PREFERRED_AUDIO_LANGUAGE_KEY",
                    field
                )?.also {
                    field = it
                }
                if (!accountVal.isNullOrBlank()) return accountVal

                val globalPref = safe {
                    val ctx = CloudStreamApp.context ?: CommonActivity.activity
                    ctx?.let {
                        PreferenceManager.getDefaultSharedPreferences(it)
                            .getString(PREFERRED_AUDIO_LANGUAGE_KEY, null)
                    }
                }
                if (!globalPref.isNullOrBlank()) {
                    field = globalPref
                    return globalPref
                }
                return accountVal
            }
            set(value) {
                setKey("$currentAccount/$PREFERRED_AUDIO_LANGUAGE_KEY", value)
                safe {
                    val ctx = CloudStreamApp.context ?: CommonActivity.activity
                    ctx?.let {
                        PreferenceManager.getDefaultSharedPreferences(it)
                            .edit {
                                putString(PREFERRED_AUDIO_LANGUAGE_KEY, value)
                            }
                    }
                }
                field = value
            }

        private var simpleCache: SimpleCache? = null

        fun tryCreateEngine(context: Context, diskCacheSize: Long): CronetEngine? =
            PlayerDataSourceFactory.tryCreateEngine(context, diskCacheSize)
    }

    private fun getCurrentTimestamp(writePosition: Long? = null): VideoSkipStamp? {
        val position = writePosition ?: this@CS3IPlayer.getPosition() ?: return null
        for (lastTimeStamp in lastTimeStamps) {
            if (lastTimeStamp.timestamp.startMs <= position && (position + (toleranceBeforeUs / 1000L) + 1) < lastTimeStamp.timestamp.endMs) {
                return lastTimeStamp
            }
        }
        return null
    }

    fun updatedTime(
        writePosition: Long? = null,
        source: PlayerEventSource = PlayerEventSource.Player
    ) {
        val position = writePosition ?: exoPlayer?.currentPosition

        getCurrentTimestamp(position)?.let { timestamp ->
            event(TimestampInvokedEvent(timestamp, source))
        }

        val duration = exoPlayer?.contentDuration
        if (duration != null && position != null) {
            event(
                PositionEvent(
                    source,
                    fromMs = exoPlayer?.currentPosition ?: 0,
                    position,
                    duration
                )
            )
        }
    }

    override fun seekTime(time: Long, source: PlayerEventSource) {
        exoPlayer?.seekTime(time, source)
    }

    override fun seekTo(time: Long, source: PlayerEventSource) {
        if (isMediaSeekable) {
            updatedTime(time, source)
            exoPlayer?.seekTo(time)
        } else {
            Log.i(TAG, "Media is not seekable, we can not seek to $time")
        }
    }

    private fun ExoPlayer.seekTime(time: Long, source: PlayerEventSource) {
        if (isMediaSeekable) {
            updatedTime(currentPosition + time, source)
            seekTo(currentPosition + time)
        } else {
            Log.i(TAG, "Media is not seekable, we can not seek to $time")
        }
    }

    override fun handleEvent(event: CSPlayerEvent, source: PlayerEventSource) {
        Log.i(TAG, "handleEvent ${event.name}")
        try {
            exoPlayer?.apply {
                when (event) {
                    CSPlayerEvent.Play -> {
                        event(PlayEvent(source))
                        // If the player was stopped (e.g. notification dismissed) it lands in
                        // STATE_IDLE. A bare play() call is a no-op in that state, re-prepare and
                        // then resume to the current position once we are in STATE_READY again.
                        if (playbackState == Player.STATE_IDLE) {
                            val seekPosition = currentPosition
                            val seekListener = object : Player.Listener {
                                private var seekApplied = false
                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (seekApplied || playbackState != Player.STATE_READY) return
                                    seekApplied = true
                                    exoPlayer?.seekTo(currentWindow, seekPosition)
                                    exoPlayer?.removeListener(this)
                                    pendingSeekListeners.remove(this)
                                }
                            }
                            pendingSeekListeners.add(seekListener)
                            exoPlayer?.addListener(seekListener)
                            prepare()
                        }
                        play()
                    }

                    CSPlayerEvent.Pause -> {
                        event(PauseEvent(source))
                        pause()
                    }

                    CSPlayerEvent.ToggleMute -> {
                        if (volume <= 0) {
                            //is muted
                            volume = lastMuteVolume
                        } else {
                            // is not muted
                            lastMuteVolume = volume
                            volume = 0f
                        }
                    }

                    CSPlayerEvent.PlayPauseToggle -> {
                        if (isPlaying) {
                            handleEvent(CSPlayerEvent.Pause, source)
                        } else {
                            handleEvent(CSPlayerEvent.Play, source)
                        }
                    }

                    CSPlayerEvent.SeekForward -> seekTime(seekActionTime, source)

                    CSPlayerEvent.SeekBack -> seekTime(-seekActionTime, source)

                    CSPlayerEvent.Restart -> seekTo(0, source)

                    CSPlayerEvent.NextEpisode -> event(
                        EpisodeSeekEvent(
                            offset = 1,
                            source = source
                        )
                    )

                    CSPlayerEvent.PrevEpisode -> event(
                        EpisodeSeekEvent(
                            offset = -1,
                            source = source
                        )
                    )

                    CSPlayerEvent.SkipCurrentChapter -> {
                        getCurrentTimestamp()?.let { lastTimeStamp ->
                            if (lastTimeStamp.skipToNextEpisode) {
                                handleEvent(CSPlayerEvent.NextEpisode, source)
                            } else {
                                seekTo(lastTimeStamp.timestamp.endMs + 1L)
                            }
                            event(TimestampSkippedEvent(timestamp = lastTimeStamp, source = source))
                        }
                    }

                    CSPlayerEvent.PlayAsAudio -> {
                        isAudioOnlyBackground = true
                        activity?.moveTaskToBack(false)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "handleEvent error", t)
            event(ErrorEvent(t))
        }
    }

    // we want to push metadata when loading torrents, so we just set up a looper that loops until
    // the index changes, this way only 1 looper is active at a time, and modifying eventLooperIndex
    // will kill any active loopers
    private val eventLooperIndex = java.util.concurrent.atomic.AtomicInteger(0)
    private fun torrentEventLooper(hash: String) = ioSafe {
        val currentIndex = eventLooperIndex.incrementAndGet()
        while (eventLooperIndex.get() == currentIndex && eventHandler != null) {
            try {
                val status = Torrent.get(hash)
                event(
                    DownloadEvent(
                        connections = status.activePeers,
                        downloadSpeed = status.downloadSpeed?.toLong()!!,
                        totalBytes = status.torrentSize!!,
                        downloadedBytes = status.bytesRead!!,
                    )
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: NullPointerException) {
            } catch (t: Throwable) {
                logError(t)
            }
            delay(1000)
        }
    }

    private fun buildExoPlayer(
        context: Context,
        mediaItemSlices: List<MediaItemSlice>,
        subSources: List<SingleSampleMediaSource>,
        currentWindow: Int,
        playbackPosition: Long,
        playBackSpeed: Float,
        subtitleOffset: Long,
        cacheSize: Long,
        videoBufferMs: Long,
        onlineSource: HttpDataSource.Factory? = null,
        playWhenReady: Boolean = true,
        trackSelector: TrackSelector? = null,
        /**
         * Sets the m3u8 preferred video quality, will not force stop anything with higher quality.
         * Does not work if trackSelector is defined.
         **/
        maxVideoHeight: Int? = null,
        /** External audio tracks to merge with the video */
        audioSources: List<MediaSource> = emptyList()
    ): ExoPlayer {
        val connManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val isMetered = connManager?.isActiveNetworkMetered == true
        val initialBitrateEstimate = if (isMetered) 4_000_000L else 20_000_000L
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(initialBitrateEstimate)
            .setResetOnNetworkTypeChange(true)
            .build()
        val memBudget = DeviceMemoryProfile.inspect(context, isLayout(TV), isMetered)

        val assRenderType = LibAssHelper.resolveRenderType(
            enabled = LibAssHelper.isEnabled(context),
            memoryTier = memBudget.tier,
            isTvLayout = isLayout(TV),
        )
        var assHandler = if (assRenderType != null) {
            try {
                AssHandler(assRenderType, LibAssHelper.buildConfig(memBudget.tier))
            } catch (t: Throwable) {
                Log.w(TAG, "libass initialization unavailable; falling back to standard subtitle decoder", t)
                null
            }
        } else null
        val assParserFactory = assHandler?.let { handler ->
            try {
                AssSubtitleParserFactory(handler)
            } catch (t: Throwable) {
                Log.w(TAG, "AssSubtitleParserFactory unavailable; falling back", t)
                runCatching { handler.release() }
                assHandler = null
                null
            }
        }

        try {

        val settingsManagerForBuild = PreferenceManager.getDefaultSharedPreferences(context)
        val isCompressorEnabledForBuild = settingsManagerForBuild.getBoolean(
            context.getString(R.string.compressor_enabled_key),
            false
        )
        val isTvTunnelingPrefEnabled = settingsManagerForBuild.getBoolean(
            context.getString(R.string.tunneled_playback_key),
            true
        )
        val enableTvTunneling = canUseTvTunneling(
            speed = playBackSpeed,
            compressorActive = isCompressorEnabledForBuild,
            preferenceEnabled = isTvTunnelingPrefEnabled,
        )

        val exoPlayerBuilder =
            ExoPlayer.Builder(context)
                .setBandwidthMeter(bandwidthMeter)
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(context).setLiveTargetOffsetMs(
                        PREFERRED_LIVE_OFFSET
                    )
                )
                .setLivePlaybackSpeedControl(
                    DefaultLivePlaybackSpeedControl.Builder()
                        .setFallbackMaxPlaybackSpeed(1.03f)
                        .setFallbackMinPlaybackSpeed(0.97f)
                        .build()
                )
                .setRenderersFactory { eventHandler, videoRendererEventListener, audioRendererEventListener, _, metadataRendererOutput ->
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
                    val current = settingsManager.getInt(
                        context.getString(R.string.software_decoding_key),
                        SmartDecoderPolicy.MODE_SMART_AUTO
                    )
                    val decoderConfig = SmartDecoderPolicy.resolve(
                        prefValue = current,
                        isTvLayout = isLayout(TV),
                        state = decoderFallbackState
                    )

                    // Only create the compressor when the setting is actually enabled.
                    // When it's off, `compressor` stays null and nothing about the audio
                    // pipeline is touched — same behaviour as before this feature existed.
                    val isCompressorEnabled = settingsManager.getBoolean(
                        context.getString(R.string.compressor_enabled_key),
                        false
                    )
                    compressor =
                        if (isCompressorEnabled) DynamicRangeCompressor().apply { restoreSavedSettings() } else null

                    val factory =
                        if (decoderConfig.videoMode != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF ||
                            decoderConfig.audioMode != DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
                        ) {
                            SmartRenderersFactory(
                                context = context,
                                compressor = compressor,
                                videoDecoding = decoderConfig.videoMode,
                                audioDecoding = decoderConfig.audioMode
                            ).apply {
                                setEnableDecoderFallback(true)
                            }
                        } else {
                            val activeCompressor = compressor
                            if (activeCompressor == null) {
                                // no nextlib = EXTENSION_RENDERER_MODE_OFF, no compressor = fully default sink
                                object : DefaultRenderersFactory(context) {
                                    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
                                    override fun buildAudioSink(
                                        ctx: Context,
                                        enableFloatOutput: Boolean,
                                        enableAudioTrackPlaybackParams: Boolean
                                    ) = DefaultAudioSink.Builder(ctx)
                                        .setEnableFloatOutput(enableFloatOutput)
                                        .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                                        .setAudioCapabilities(androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(ctx))
                                        .build()
                                }.apply {
                                    setEnableDecoderFallback(true)
                                    forceEnableMediaCodecAsynchronousQueueing()
                                }
                            } else {
                                object : DefaultRenderersFactory(context) {
                                    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
                                    override fun buildAudioSink(
                                        ctx: Context,
                                        enableFloatOutput: Boolean,
                                        enableAudioTrackPlaybackParams: Boolean
                                    ) = DefaultAudioSink.Builder(ctx)
                                        .setEnableFloatOutput(enableFloatOutput)
                                        .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                                        .setAudioCapabilities(androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(ctx))
                                        .setAudioProcessors(arrayOf<AudioProcessor>(activeCompressor))
                                        .build()
                                }.apply {
                                    setEnableDecoderFallback(true)
                                    forceEnableMediaCodecAsynchronousQueueing()
                                }
                            }
                        }

                    // Custom TextOutput to apply cue styling and rules to all subtitles
                    val customTextOutput = TextOutput { cue ->
                        val style = CustomDecoder.style
                        // Do not remove filterNotNull as Java typesystem is fucked
                        val (bitmapCues, textCues) = cue.cues.toList()
                            .partition { it.bitmap != null }

                        val styledBitmapCues = bitmapCues.map { bitmapCue ->
                            bitmapCue
                                .buildUpon()
                                .fixSubtitleAlignment()
                                .applyStyle(style)
                                .build()
                        }

                        // Reuse memory, to avoid many allocations
                        val set = HashSet<CharSequence>()
                        val buffer = StringBuilder()

                        // Move cues into one single one
                        // This is to prevent text overlap in vtt (and potentially other) subtitle files
                        val styledTextCues = textCues.groupBy {
                            // Groups cues which share the same positon
                            it.lineAnchor to it.position.times(1000.0f).toInt()
                        }.mapNotNull { (_, entries) ->
                            set.clear()
                            buffer.clear()
                            var count = 0
                            for (x in entries) {
                                // Only allow non null text, otherwise we might have "a\n\nb"
                                val text = x.text ?: continue

                                // Prevent duplicate entries, this often happens when the subtitle file
                                // uses multiple text lines as outlines. Most commonly found in fansubs
                                // with fancy subtitle styling.
                                if (!set.add(text)) {
                                    continue
                                }
                                if (++count > 1) buffer.append('\n')

                                // Trim to avoid weird formatting if the last line ends with a newline
                                buffer.append(text.trim())
                            }

                            val combinedCueText = buffer.toString()

                            // Use the style of the first entry as the base
                            entries
                                .firstOrNull()
                                ?.buildUpon()
                                ?.setText(combinedCueText)
                                ?.fixSubtitleAlignment()
                                ?.applyStyle(style)
                                ?.build()
                        }

                        val combinedCues = styledBitmapCues + styledTextCues

                        subtitleHelper.subtitleView?.setCues(combinedCues)
                    }

                    val baseRenderers = factory.createRenderers(
                        eventHandler,
                        videoRendererEventListener,
                        audioRendererEventListener,
                        customTextOutput,
                        metadataRendererOutput
                    ).map {
                        if (it is TextRenderer) {
                            CustomDecoder.subtitleOffset = subtitleOffset
                            val decoder = CustomSubtitleDecoderFactory(allowSsa = assHandler == null)

                            // @OptIn(ExperimentalApi::class)
                            val currentTextRenderer = TextRenderer(
                                customTextOutput,
                                eventHandler.looper,
                                decoder
                            ).apply {
                                // Required to make the decoder work with old subtitles
                                // Upgrade CustomSubtitleDecoderFactory when media3 supports it
                                @Suppress("DEPRECATION")
                                experimentalSetLegacyDecodingEnabled(true)
                            }.also { renderer ->
                                this@CS3IPlayer.currentTextRenderer = renderer
                                this@CS3IPlayer.currentSubtitleDecoder = decoder
                            }
                            currentTextRenderer
                        } else
                            it
                    }.toTypedArray()

                    if (assHandler != null) {
                        val assFactory = object : androidx.media3.exoplayer.RenderersFactory {
                            override fun createRenderers(
                                eh: Handler,
                                vl: androidx.media3.exoplayer.video.VideoRendererEventListener,
                                al: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                                to: TextOutput,
                                mo: androidx.media3.exoplayer.metadata.MetadataOutput,
                            ) = baseRenderers
                        }.withAssSupport(assHandler)
                        assFactory.createRenderers(
                            eventHandler,
                            videoRendererEventListener,
                            audioRendererEventListener,
                            customTextOutput,
                            metadataRendererOutput,
                        )
                    } else {
                        baseRenderers
                    }
                }
                .setTrackSelector(
                    trackSelector ?: PlayerDataSourceFactory.getTrackSelector(
                        context,
                        maxVideoHeight,
                        enableTunneling = enableTvTunneling,
                    )
                )
                // Allows any seeking to be +- 0.3s to allow for faster seeking
                .setSeekParameters(SeekParameters(toleranceBeforeUs, toleranceAfterUs))
                .setLoadControl(
                    run {
                        val isLowRam = memBudget.tier == DeviceMemoryProfile.MemoryTier.CRITICAL_LOW_RAM ||
                            memBudget.tier == DeviceMemoryProfile.MemoryTier.CONSTRAINED_RAM
                        val isAdaptive = currentLink?.isM3u8 == true || currentLink?.isDash == true

                        val targetBytes = if (cacheSize <= 0) {
                            memBudget.playerBufferBytes
                        } else {
                            if (cacheSize > Int.MAX_VALUE) Int.MAX_VALUE else cacheSize.toInt()
                        }

                        val maxBuffer = if (videoBufferMs <= 0) {
                            memBudget.playerMaxBufferMs
                        } else {
                            videoBufferMs.toInt()
                        }

                        val minBuffer = when {
                            isLowRam -> minOf(12000, maxBuffer)
                            isMetered -> minOf(20000, maxBuffer)
                            else -> minOf(35000, maxBuffer)
                        }

                        val backBuffer = when {
                            isLowRam -> 5000
                            isMetered -> 15000
                            else -> 45000
                        }

                        val startBuffer = when {
                            isAdaptive -> 300
                            isLayout(TV) -> 1500
                            else -> 600
                        }
                        val rebufferMs = when {
                            isLowRam -> 1500
                            isLayout(TV) -> 2500
                            else -> 1500
                        }

                        DefaultLoadControl.Builder()
                            .setTargetBufferBytes(targetBytes)
                            .setBackBuffer(backBuffer, true)
                            .setPrioritizeTimeOverSizeThresholds(!isLowRam)
                            .setBufferDurationsMs(
                                minBuffer,
                                maxBuffer,
                                startBuffer,
                                rebufferMs
                            ).build()
                    }
                )

        // Because "Java rules" the media3 team hates to do open classes so we have to copy paste the entire thing to add a custom extractor
        // This includes the updated MKV extractor that enabled seeking in formats where the seek information is at the back of the file
        val baseExtractorFactory = UpdatedDefaultExtractorsFactory()
            .setFragmentedMp4ExtractorFlags(FragmentedMp4Extractor.FLAG_MERGE_FRAGMENTED_SIDX)
        // Profile 7 is the dual-layer UHD Blu-ray format; Android TV decoders
        // implement profiles 5 and 8, so the HDR10 base layer is what they can
        // play. Phones keep native Dolby Vision. Profile 8 is only offered as
        // HDR10 on request (its base layer is already viewable).
        val dolbyVisionFactory = DolbyVisionHdr10ExtractorsFactory.wrapIfActive(
            delegate = baseExtractorFactory,
            profile7Auto = isLayout(TV or EMULATOR),
            profile8Enabled = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean(context.getString(R.string.dolby_vision_as_hdr10_key), false),
        )
        val extractorFactor: androidx.media3.extractor.ExtractorsFactory =
            if (assHandler != null && assParserFactory != null) {
                LibAssHelper.wrapExtractorsFactory(dolbyVisionFactory, assParserFactory, assHandler)
            } else {
                dolbyVisionFactory
            }

        // Create an online connection with cache for all online sources
        val dataSourceFactory = if (onlineSource == null) {
            null
        } else {
            if (simpleCache == null && simpleCacheSize > 0L)
                simpleCache = PlayerDataSourceFactory.getCache(context, simpleCacheSize)

            if (simpleCache == null) {
                onlineSource
            } else {
                val cacheFactory = CacheDataSource.Factory().apply {
                    setCache(simpleCache!!)
                    setUpstreamDataSourceFactory(onlineSource)
                    setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                }
                androidx.media3.datasource.DataSource.Factory {
                    object : androidx.media3.datasource.DataSource {
                        private val listeners = mutableListOf<androidx.media3.datasource.TransferListener>()
                        private var cachedDs: androidx.media3.datasource.DataSource? = null
                        private var directDs: androidx.media3.datasource.DataSource? = null
                        private var activeDs: androidx.media3.datasource.DataSource? = null

                        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                            listeners += transferListener
                            cachedDs?.addTransferListener(transferListener)
                            directDs?.addTransferListener(transferListener)
                        }

                        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                            val path = dataSpec.uri.path?.lowercase().orEmpty()
                            val isLiveManifest = path.endsWith(".m3u8") || path.endsWith(".mpd") ||
                                path.endsWith(".ism") || path.endsWith(".isml")
                            // Large tail-file HTTP range seeks (e.g. MKV EOF SeekHead/Cues or late scrubbing)
                            // and oversized TV streams bypass SimpleCache so flash I/O or lock stalls never break playback.
                            val isRemoteSeekJump = simpleCacheSize > 0L && dataSpec.position >= simpleCacheSize
                            val isOversizedTvStream = isLayout(TV) && simpleCacheSize > 0L &&
                                (dataSpec.length == androidx.media3.common.C.LENGTH_UNSET.toLong() || dataSpec.length > simpleCacheSize)
                            val bypassCache =
                                dataSpec.httpMethod != androidx.media3.datasource.DataSpec.HTTP_METHOD_GET ||
                                    isCurrentStreamLive ||
                                    isLiveManifest ||
                                    isRemoteSeekJump ||
                                    isOversizedTvStream
                            val ds = if (bypassCache) {
                                directDs ?: onlineSource.createDataSource().also { created ->
                                    listeners.forEach { created.addTransferListener(it) }
                                    directDs = created
                                }
                            } else {
                                cachedDs ?: cacheFactory.createDataSource().also { created ->
                                    listeners.forEach { created.addTransferListener(it) }
                                    cachedDs = created
                                }
                            }
                            activeDs = ds
                            return ds.open(dataSpec)
                        }

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                            activeDs?.read(buffer, offset, length) ?: androidx.media3.common.C.RESULT_END_OF_INPUT

                        override fun getUri(): android.net.Uri? = activeDs?.uri

                        override fun getResponseHeaders(): Map<String, List<String>> =
                            activeDs?.responseHeaders ?: emptyMap()

                        override fun close() {
                            activeDs?.close()
                            activeDs = null
                        }
                    }
                }
            }
        }

        val defaultMediaSourceFactory = if (dataSourceFactory != null) {
            DefaultMediaSourceFactory(dataSourceFactory, extractorFactor)
        } else {
            DefaultMediaSourceFactory(context, extractorFactor)
        }.apply {
            if (assParserFactory != null) {
                setSubtitleParserFactory(assParserFactory)
            }
        }

        // If there is only one item then treat it as normal, if multiple: concatenate the items.
        val videoMediaSource = if (mediaItemSlices.size == 1) {
            val item = mediaItemSlices.first()

            item.drm?.let { drm ->
                when (drm.uuid) {
                    CLEARKEY_DRM_UUID.toJavaUuid() -> {
                        // Use headers from DrmMetadata for media requests
                        val client = dataSourceFactory
                            ?: throw IllegalArgumentException("Must supply onlineSource")
                        val drmCallback =
                            LocalMediaDrmCallback("{\"keys\":[{\"kty\":\"${drm.kty}\",\"k\":\"${drm.key}\",\"kid\":\"${drm.kid}\"}],\"type\":\"temporary\"}".toByteArray())
                        val manager = DefaultDrmSessionManager.Builder()
                            .setPlayClearSamplesWithoutKeys(true)
                            .setMultiSession(false)
                            .setKeyRequestParameters(drm.keyRequestParameters)
                            .setUuidAndExoMediaDrmProvider(
                                drm.uuid,
                                FrameworkMediaDrm.DEFAULT_PROVIDER
                            )
                            .build(drmCallback)

                        DashMediaSource.Factory(client)
                            .setDrmSessionManagerProvider { manager }
                            .createMediaSource(item.mediaItem)
                    }

                    WIDEVINE_DRM_UUID.toJavaUuid(),
                    PLAYREADY_DRM_UUID.toJavaUuid() -> {
                        // Use headers from DrmMetadata for media requests
                        val client = dataSourceFactory
                            ?: throw IllegalArgumentException("Must supply onlineSource")
                        val drmCallback = HttpMediaDrmCallback(drm.licenseUrl, client)
                        val manager = DefaultDrmSessionManager.Builder()
                            .setPlayClearSamplesWithoutKeys(true)
                            .setMultiSession(true)
                            .setKeyRequestParameters(drm.keyRequestParameters)
                            .setUuidAndExoMediaDrmProvider(
                                drm.uuid,
                                FrameworkMediaDrm.DEFAULT_PROVIDER
                            )
                            .build(drmCallback)

                        DashMediaSource.Factory(client)
                            .setDrmSessionManagerProvider { manager }
                            .createMediaSource(item.mediaItem)
                    }

                    else -> {
                        Log.e(
                            TAG,
                            "DRM Metadata class is not supported: ${drm::class.simpleName}"
                        )
                        null
                    }
                }
            } ?: run {
                defaultMediaSourceFactory.createMediaSource(item.mediaItem)
            }
        } else if (mediaItemSlices.isEmpty()) {
            @Suppress("DEPRECATION")
            ConcatenatingMediaSource()
        } else {
            val createSliceSource: (MediaItemSlice) -> MediaSource = { item ->
                val baseSource = defaultMediaSourceFactory.createMediaSource(item.mediaItem)
                if (item.durationUs > 0 && item.durationUs != TIME_UNSET) {
                    try {
                        ClippingMediaSource(baseSource, item.durationUs)
                    } catch (e: Exception) {
                        logError(e)
                        baseSource
                    }
                } else {
                    baseSource
                }
            }
            try {
                val source = ConcatenatingMediaSource2.Builder()
                mediaItemSlices.forEach { item ->
                    val mediaSource = createSliceSource(item)
                    if (item.durationUs > 0 && item.durationUs != TIME_UNSET) {
                        source.add(mediaSource, item.durationUs)
                    } else {
                        source.add(mediaSource)
                    }
                }
                source.build()
            } catch (e: Exception) {
                logError(e)
                @Suppress("DEPRECATION")
                val source = ConcatenatingMediaSource()
                mediaItemSlices.forEach { item ->
                    source.addMediaSource(createSliceSource(item))
                }
                source
            }
        }
        val builtPlayer = exoPlayerBuilder.build()
        return try {
            builtPlayer.apply {
                if (assHandler != null) {
                    activeAssHandler = assHandler
                    LibAssHelper.attachAssOverlay(subtitleHelper.subtitleView, assHandler)
                    assHandler.init(this)
                }
                setPlayWhenReady(playWhenReady)
                currentMediaMetadata?.let { playlistMetadata = it }
                // Merge video, subtitles and external audio tracks
                val allSources = listOf(videoMediaSource) + subSources + audioSources
                if (currentWindow > 0) {
                    setMediaSource(
                        MergingMediaSource(*allSources.toTypedArray()),
                        false
                    )
                    seekTo(currentWindow, playbackPosition)
                } else {
                    setMediaSource(
                        MergingMediaSource(*allSources.toTypedArray()),
                        playbackPosition
                    )
                }
                setHandleAudioBecomingNoisy(true)
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    true
                )
                setPlaybackSpeed(playBackSpeed)
                this.addAnalyticsListener(analyticsTracker)
            }
        } catch (t: Throwable) {
            runCatching { builtPlayer.release() }
            throw t
        }
        } catch (t: Throwable) {
            if (activeAssHandler === assHandler) {
                activeAssHandler = null
            }
            runCatching { assHandler?.release() }
            throw t
        }
    }

    private fun loadExo(
        context: Context,
        mediaSlices: List<MediaItemSlice>,
        subSources: List<SingleSampleMediaSource>,
        audioSources: List<MediaSource> = emptyList(),
        onlineSource: HttpDataSource.Factory? = null,
    ) {
        Log.i(TAG, "loadExo")
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
        val maxVideoHeight = settingsManager.getInt(
            context.getString(if (context.isUsingMobileData()) R.string.quality_pref_mobile_data_key else R.string.quality_pref_key),
            Int.MAX_VALUE
        )
        val settings = AppSettings(context)

        try {
            hasUsedFirstRender = false

            val playWhenReady = if (settings.player.startPaused.get()) {
                false
            } else {
                isPlaying // this keep the current state of the player
            }

            // ye this has to be a val for whatever reason
            // this makes no sense
            exoPlayer = buildExoPlayer(
                context,
                mediaSlices,
                subSources,
                currentWindow,
                playbackPosition,
                playBackSpeed,
                cacheSize = cacheSize,
                videoBufferMs = videoBufferMs,
                playWhenReady = playWhenReady,
                subtitleOffset = currentSubtitleOffset,
                maxVideoHeight = maxVideoHeight,
                audioSources = audioSources,
                onlineSource = onlineSource,
            )

            event(PlayerAttachedEvent(exoPlayer))
            exoPlayer?.prepare()

            // For offline fragmented MP4s, FLAG_MERGE_FRAGMENTED_SIDX builds the SIDX seek map
            // incrementally as data is buffered. The initial seek resolves to the nearest merged
            // entry (~first fragment, 3 s). On STATE_READY, re-seek to the actual saved position.
            // This may only be reproducible on large and fairly long fragmented MP4 files with
            // multiple sidx boxes.
            if (onlineSource == null && playbackPosition > 0L) {
                val seekListener = object : Player.Listener {
                    private var seekApplied = false
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (seekApplied || playbackState != Player.STATE_READY) return
                        seekApplied = true
                        exoPlayer?.seekTo(currentWindow, playbackPosition)
                        exoPlayer?.removeListener(this)
                        pendingSeekListeners.remove(this)
                    }
                }
                pendingSeekListeners.add(seekListener)
                exoPlayer?.addListener(seekListener)
            }

            exoPlayer?.let { exo ->
                event(StatusEvent(CSPlayerLoading.IsBuffering, CSPlayerLoading.IsBuffering))
                isPlaying = exo.playWhenReady
            }

            // we want to avoid an empty exoplayer from sending events
            // this is because we need PlayerAttachedEvent to be called to render the UI
            // but don't really want the rest like Player.STATE_ENDED calling next episode
            if (mediaSlices.isEmpty() && subSources.isEmpty()) {
                return
            }

            LiveHelper.registerPlayer(exoPlayer)

            exoPlayer?.addListener(object : Player.Listener {
                override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                    isCurrentStreamLive = exoPlayer?.isCurrentMediaItemLive == true
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    isCurrentStreamLive = exoPlayer?.isCurrentMediaItemLive == true
                }

                override fun onTracksChanged(tracks: Tracks) {
                    safe {
                        val textTracks = tracks.groups.filter { it.type == TRACK_TYPE_TEXT }

                        playerSelectedSubtitleTracks =
                            textTracks.map { group ->
                                group.getFormats().mapNotNull { (format, _) ->
                                    (format.id?.stripTrackId()
                                        ?: return@mapNotNull null) to group.isSelected
                                }
                            }.flatten()

                        val exoPlayerReportedTracks =
                            tracks.groups.filter { it.type == TRACK_TYPE_TEXT }.getFormats()
                                .mapNotNull { (format, _) ->
                                    // Filter out non subs, already used subs and subs without languages
                                    if (format.id == null ||
                                        format.language == null ||
                                        PlayerSubtitleHelper.isExternalSubtitleLanguage(format.language)
                                    ) return@mapNotNull null

                                    return@mapNotNull SubtitleData(
                                        // Nicer looking displayed names
                                        fromTagToLanguageName(format.language)
                                            ?: format.language!!,
                                        format.label ?: "",
                                        // See setPreferredTextLanguage
                                        format.id!!.stripTrackId(),
                                        SubtitleOrigin.EMBEDDED_IN_VIDEO,
                                        format.sampleMimeType ?: MimeTypes.APPLICATION_SUBRIP,
                                        emptyMap(),
                                        format.language,
                                    )
                                }

                        event(EmbeddedSubtitlesFetchedEvent(tracks = exoPlayerReportedTracks))
                        event(TracksChangedEvent())
                        event(SubtitlesUpdatedEvent())
                    }
                }

                // fixme: Use onPlaybackStateChanged(int) and onPlayWhenReadyChanged(boolean, int) instead.
                @Suppress("OVERRIDE_DEPRECATION")
                override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) {
                    exoPlayer?.let { exo ->
                        event(
                            StatusEvent(
                                wasPlaying = if (isPlaying) CSPlayerLoading.IsPlaying else CSPlayerLoading.IsPaused,
                                isPlaying =
                                    when (playbackState) {
                                        Player.STATE_ENDED -> CSPlayerLoading.IsEnded
                                        Player.STATE_BUFFERING -> CSPlayerLoading.IsBuffering
                                        else -> if (exo.isPlaying) CSPlayerLoading.IsPlaying else CSPlayerLoading.IsPaused
                                    }
                            )
                        )
                        isPlaying = exo.playWhenReady
                    }

                    when (playbackState) {
                        Player.STATE_READY -> {
                            onRenderFirst()
                        }

                        else -> {}
                    }

                    if (playWhenReady) {
                        when (playbackState) {
                            Player.STATE_READY -> {

                            }

                            Player.STATE_ENDED -> {
                                event(VideoEndedEvent())
                            }

                            Player.STATE_BUFFERING -> {
                                updatedTime(source = PlayerEventSource.Player)
                            }

                            Player.STATE_IDLE -> {

                            }

                            else -> Unit
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val isNetworkIoError = error.errorCode in 2000..2999
                    val ctx = currentContext
                    if (isNetworkIoError && !forceOkHttp && currentLink != null && ctx != null) {
                        Log.w(TAG, "Cronet/IO error ${error.errorCode}, falling back to OkHttpDataSource")
                        forceOkHttp = true
                        val linkToRetry = currentLink!!
                        val resumePos = exoPlayer?.currentPosition?.takeIf { it > 0 }
                        releasePlayer(saveTime = false)
                        if (resumePos != null) {
                            playbackPosition = resumePos
                        }
                        loadOnlinePlayer(ctx, linkToRetry, retry = true)
                        return
                    }

                    // Self-healing for format misclassification:
                    // When ExoPlayer's progressive extractors fail to parse a stream (UnrecognizedInputFormatException),
                    // the stream is usually an HLS m3u8 playlist or DASH manifest served under an opaque URL.
                    // Automatically re-attempt with a copied link (M3U8 first, then DASH once) so the
                    // shared ExtractorLink stays untouched and a healthy mirror is not dropped.
                    val isUnrecognizedFormat = error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                    if (isUnrecognizedFormat && currentLink != null && ctx != null) {
                        val activeLink = currentLink!!
                        val recoveryType = when {
                            activeLink.type == ExtractorLinkType.VIDEO -> ExtractorLinkType.M3U8
                            activeLink.type == ExtractorLinkType.M3U8 && !formatRecoveryTriedDash -> {
                                formatRecoveryTriedDash = true
                                ExtractorLinkType.DASH
                            }
                            else -> null
                        }
                        if (recoveryType != null) {
                            Log.w(
                                TAG,
                                "UnrecognizedInputFormatException on ${activeLink.type} link, " +
                                    "auto-recovering as $recoveryType: " +
                                    PlayerLogRedaction.redactUrl(activeLink.url)
                            )
                            val recoveryLink = activeLink.copyWithPlaybackType(recoveryType)
                            val resumePos = exoPlayer?.currentPosition?.takeIf { it > 0 }
                            releasePlayer(saveTime = false)
                            if (resumePos != null) {
                                playbackPosition = resumePos
                            }
                            loadOnlinePlayer(ctx, recoveryLink, retry = true)
                            return
                        }
                    }

                    // Self-healing runtime decoder escalation:
                    // Catch hardware MediaCodec init/runtime failures on unencrypted streams and
                    // transparently escalate ONLY the failing track (video vs audio) at the exact position.
                    if (SmartDecoderPolicy.isDecoderError(error.errorCode, error.cause) && ctx != null) {
                        val prefValue = PreferenceManager.getDefaultSharedPreferences(ctx).getInt(
                            ctx.getString(R.string.software_decoding_key),
                            SmartDecoderPolicy.MODE_SMART_AUTO
                        )
                        val rendererMime = (error as? ExoPlaybackException)?.rendererFormat?.sampleMimeType
                        val isDrm = currentLink is DrmExtractorLink ||
                            exoPlayer?.currentMediaItem?.localConfiguration?.drmConfiguration != null
                        val failedTrack = SmartDecoderPolicy.classifyFailedTrack(rendererMime, error.cause)
                        val nextState = SmartDecoderPolicy.nextFallbackState(
                            prefValue = prefValue,
                            isTvLayout = isLayout(TV),
                            current = decoderFallbackState,
                            failedTrack = failedTrack,
                            isDrm = isDrm
                        )
                        if (nextState != null && (currentLink != null || currentDownloadedFile != null)) {
                            Log.w(
                                TAG,
                                "Decoder error ${error.errorCode} ($failedTrack), auto-escalating $decoderFallbackState -> $nextState"
                            )
                            decoderFallbackState = nextState
                            val resumePos = exoPlayer?.currentPosition?.takeIf { it > 0 }
                            val linkToRetry = currentLink
                            val offlineToRetry = currentDownloadedFile
                            releasePlayer(saveTime = false)
                            if (resumePos != null) {
                                playbackPosition = resumePos
                            }
                            CommonActivity.showToast(
                                R.string.decoder_auto_fallback_toast,
                                Toast.LENGTH_SHORT
                            )
                            if (linkToRetry != null) {
                                loadOnlinePlayer(ctx, linkToRetry, retry = true)
                            } else if (offlineToRetry != null) {
                                loadOfflinePlayer(ctx, offlineToRetry)
                            }
                            return
                        }
                    }

                    // If the Network fails then ignore the exception if the duration is set.
                    // This is to switch mirrors automatically if the stream has not been fetched, but
                    // allow playing the buffer without internet as then the duration is fetched.
                    when {
                        (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                         error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                                && exoPlayer?.duration != TIME_UNSET -> {
                            if (errorRecoveryRetries < 3) {
                                errorRecoveryRetries++
                                val currentPos = exoPlayer?.currentPosition ?: TIME_UNSET
                                if (currentPos != TIME_UNSET && currentPos > 2000L) {
                                    exoPlayer?.seekTo(currentPos - 1500L)
                                }
                                exoPlayer?.prepare()
                            } else {
                                event(ErrorEvent(error))
                            }
                        }

                        error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                            // Re-initialize player at the current live window default position (bounded retries).
                            if (errorRecoveryRetries < 3) {
                                errorRecoveryRetries++
                                exoPlayer?.seekToDefaultPosition()
                                exoPlayer?.prepare()
                            } else {
                                event(ErrorEvent(error))
                            }
                        }

                        // PlaylistStuckException usually happens when the player position is ahead of the live window.
                        // Seek to the default location in that case
                        error.cause is HlsPlaylistTracker.PlaylistStuckException -> {
                            if (errorRecoveryRetries < 3) {
                                errorRecoveryRetries++
                                val position = exoPlayer?.currentPosition ?: exoPlayer?.duration ?: 0

                                // Seek to live head
                                val aheadOfLive =
                                    LiveHelper.getLiveManager(exoPlayer)?.getTimeAheadOfLive(position)
                                        ?: 0

                                if (aheadOfLive > 100) {
                                    exoPlayer?.seekTo(position - aheadOfLive)
                                } else {
                                    exoPlayer?.seekToDefaultPosition()
                                }
                                exoPlayer?.prepare()
                            } else {
                                event(ErrorEvent(error))
                            }
                        }

                        // HDMI CEC source toggle or AVR/TV sleep state changes throw AudioTrack write/init errors (e.g. ERROR_DEAD_OBJECT).
                        // Re-prepare at current position to transparently acquire the new audio sink without full teardown.
                        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                                || error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED -> {
                            if (errorRecoveryRetries < 3) {
                                errorRecoveryRetries++
                                val currentPos = exoPlayer?.currentPosition ?: TIME_UNSET
                                if (currentPos != TIME_UNSET) {
                                    exoPlayer?.seekTo(currentPos)
                                }
                                exoPlayer?.prepare()
                            } else {
                                event(ErrorEvent(error))
                            }
                        }

                        else -> {
                            event(ErrorEvent(error))
                        }
                    }

                    super.onPlayerError(error)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    super.onIsPlayingChanged(isPlaying)
                    if (isPlaying) {
                        event(RequestAudioFocusEvent())
                        onRenderFirst()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    super.onPlaybackStateChanged(playbackState)
                    when (playbackState) {
                        Player.STATE_READY -> {

                        }

                        Player.STATE_ENDED -> {
                            // Autoplay next episode is handled exclusively via VideoEndedEvent in PlayerView
                        }

                        Player.STATE_BUFFERING -> {
                            updatedTime(source = PlayerEventSource.Player)
                        }

                        Player.STATE_IDLE -> {
                            // IDLE
                        }

                        else -> Unit
                    }
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    super.onVideoSizeChanged(videoSize)
                    event(ResizedEvent(height = videoSize.height, width = videoSize.width))
                }

                override fun onRenderedFirstFrame() {
                    super.onRenderedFirstFrame()
                    onRenderFirst()
                    updatedTime(source = PlayerEventSource.Player)
                }
            }.also { playerListener = it })
        } catch (t: Throwable) {
            Log.e(TAG, "loadExo error", t)
            event(ErrorEvent(t))
        }
    }

    private var lastTimeStamps: List<VideoSkipStamp> = emptyList()

    override fun addTimeStamps(timeStamps: List<VideoSkipStamp>) {
        lastTimeStamps = timeStamps
        timeStamps.forEach { timestamp ->
            exoPlayer?.createMessage { _, _ ->
                updatedTime(source = PlayerEventSource.Player)
            }
                ?.setLooper(Looper.getMainLooper())
                ?.setPosition(timestamp.timestamp.startMs)
                ?.setDeleteAfterDelivery(false)
                ?.send()
        }
        updatedTime(source = PlayerEventSource.Player)
    }

    fun onRenderFirst() {
        if (hasUsedFirstRender) { // this insures that we only call this once per player load
            return
        }
        Log.i(TAG, "Rendered first frame")
        hasUsedFirstRender = true
        errorRecoveryRetries = 0

        setPreferredSubtitles(currentSubtitles)
        val format = exoPlayer?.videoFormat
        val width = format?.width
        val height = format?.height
        if (height != null && width != null) {
            event(ResizedEvent(width = width, height = height))
            updatedTime()
            exoPlayer?.apply {
                if (contentDuration > 0 && contentDuration != TIME_UNSET) {
                    requestedListeningPercentages?.forEach { percentage ->
                        createMessage { _, _ ->
                            updatedTime()
                        }
                            .setLooper(Looper.getMainLooper())
                            .setPosition(contentDuration * percentage / 100)
                            .setDeleteAfterDelivery(false)
                            .send()
                    }
                    // Ensure auto-binge window (duration - 12s..1s) reliably fires on any episode length
                    if (contentDuration > 12_000L) {
                        createMessage { _, _ ->
                            updatedTime()
                        }
                            .setLooper(Looper.getMainLooper())
                            .setPosition(contentDuration - 10_000L)
                            .setDeleteAfterDelivery(false)
                            .send()
                    }
                }
            }
        }
    }

    private fun loadOfflinePlayer(context: Context, data: ExtractorUri) {
        Log.i(TAG, "loadOfflinePlayer")
        currentContext = context
        try {
            // Downloaded media and an online source are mutually exclusive.
            currentLink = null
            currentDownloadedFile = data

            val mediaItem = PlayerDataSourceFactory.getMediaItem(MimeTypes.VIDEO_MP4, data.uri, currentMediaMetadata)
            val offlineSourceFactory = PlayerDataSourceFactory.createOfflineSource(context)

            val (subSources, activeSubtitles) = PlayerDataSourceFactory.createSubtitleSources(
                offlineSourceFactory = offlineSourceFactory,
                subHelper = subtitleHelper,
                interceptor = null,
            )

            subtitleHelper.setActiveSubtitles(activeSubtitles.toSet())
            loadExo(context, listOf(MediaItemSlice(mediaItem, Long.MIN_VALUE)), subSources)
        } catch (t: Throwable) {
            Log.e(TAG, "loadOfflinePlayer error", t)
            event(ErrorEvent(t))
        }
    }

    override fun isActive(): Boolean {
        return exoPlayer != null
    }

    @MainThread
    private fun loadTorrent(context: Context, link: ExtractorLink) {
        torrentLoadJob?.cancel()
        torrentLoadJob = ioSafe {
            // we check exoPlayer a lot here, and that is because we don't want to load exo after
            // the user has left the player, in the case that the user click back when this is
            // happening
            try {
                if (exoPlayer == null || currentLink !== link) return@ioSafe
                val (newLink, status) = Torrent.transformLink(link)
                val hash = status.hash
                if (exoPlayer == null || currentLink !== link) return@ioSafe
                runOnMainThread {
                    if (exoPlayer == null || currentLink !== link) return@runOnMainThread
                    releasePlayer()
                    if (hash != null) {
                        torrentEventLooper(hash)
                    }
                    loadOnlinePlayer(context, newLink)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                event(ErrorEvent(t))
            }
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    @MainThread
    private fun promoteLinkType(link: ExtractorLink): ExtractorLink {
        val promotedType = PlayerLinkTypePolicy.promotedType(link.type, link.url)
        if (promotedType == link.type) return link
        Log.i(
            TAG,
            "Auto-promoting VIDEO link to $promotedType: " + PlayerLogRedaction.redactUrl(link.url)
        )
        return link.copyWithPlaybackType(promotedType)
    }

    private fun loadOnlinePlayer(context: Context, sourceLink: ExtractorLink, retry: Boolean = false) {
        val link = promoteLinkType(sourceLink)
        Log.i(TAG, "loadOnlinePlayer ${PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)}")
        currentContext = context
        isCurrentStreamLive = false
        if (!retry) {
            formatRecoveryTriedDash = false
        }
        try {
            // An online load always supersedes a downloaded file. Set the active source before
            // any torrent work: loadTorrent()/the consent dialog verify that the link they are
            // about to load still owns the player.
            currentDownloadedFile = null
            currentLink = link

            val mime = when (link.type) {
                ExtractorLinkType.M3U8 -> MimeTypes.APPLICATION_M3U8
                ExtractorLinkType.DASH -> MimeTypes.APPLICATION_MPD
                ExtractorLinkType.VIDEO -> {
                    val urlLower = link.url.lowercase()
                    when {
                        urlLower.endsWith(".mkv") -> MimeTypes.VIDEO_MATROSKA
                        urlLower.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
                        urlLower.endsWith(".mp4") -> MimeTypes.VIDEO_MP4
                        else -> MimeTypes.VIDEO_MP4
                    }
                }
                ExtractorLinkType.TORRENT, ExtractorLinkType.MAGNET -> {
                    // we check settings first, todo cleanup
                    val default = TvType.entries.toTypedArray()
                        .sorted()
                        .filter { it != TvType.NSFW }
                        .map { it.ordinal }

                    val defaultSet = default.map { it.toString() }.toSet()
                    val currentPrefMedia = try {
                        PreferenceManager.getDefaultSharedPreferences(context)
                            .getStringSet(
                                context.getString(R.string.prefer_media_type_key),
                                defaultSet
                            )
                            ?.mapNotNull { it.toIntOrNull() ?: return@mapNotNull null }
                    } catch (_: Throwable) {
                        null
                    } ?: default

                    if (!currentPrefMedia.contains(TvType.Torrent.ordinal)) {
                        val errorMessage = context.getString(R.string.torrent_preferred_media)
                        event(ErrorEvent(ErrorLoadingException(errorMessage)))
                        return
                    }

                    if (Torrent.hasAcceptedTorrentForThisSession == false) {
                        val errorMessage = context.getString(R.string.torrent_not_accepted)
                        event(ErrorEvent(ErrorLoadingException(errorMessage)))
                        return
                    }
                    // load the initial UI, we require an exoPlayer to be alive
                    if (!retry) {
                        // this causes a *bug* that restarts all torrents from 0
                        // but I would call this a feature
                        releasePlayer()
                        loadExo(context, listOf(), listOf())
                    }
                    event(
                        StatusEvent(
                            wasPlaying = CSPlayerLoading.IsPlaying,
                            isPlaying = CSPlayerLoading.IsBuffering
                        )
                    )

                    if (Torrent.hasAcceptedTorrentForThisSession == true) {
                        loadTorrent(context, link)
                        return
                    }

                    val builder: AlertDialog.Builder = AlertDialog.Builder(context)

                    val dialogClickListener =
                        DialogInterface.OnClickListener { _, which ->
                            when (which) {
                                DialogInterface.BUTTON_POSITIVE -> {
                                    Torrent.hasAcceptedTorrentForThisSession = true
                                    loadTorrent(context, link)
                                }

                                DialogInterface.BUTTON_NEGATIVE -> {
                                    Torrent.hasAcceptedTorrentForThisSession = false
                                    val errorMessage =
                                        context.getString(R.string.torrent_not_accepted)
                                    event(ErrorEvent(ErrorLoadingException(errorMessage)))
                                }
                            }
                        }

                    builder.setTitle(R.string.play_torrent_button)
                        .setMessage(R.string.torrent_info)
                        // Ensure that the user will not accidentally start a torrent session.
                        .setCancelable(false).setOnCancelListener {
                            val errorMessage = context.getString(R.string.torrent_not_accepted)
                            event(ErrorEvent(ErrorLoadingException(errorMessage)))
                        }
                        .setPositiveButton(R.string.ok, dialogClickListener)
                        .setNegativeButton(R.string.go_back, dialogClickListener)
                        .show().setDefaultFocus()

                    return
                }
            }

            val mediaItems = when (link) {
                is ExtractorLinkPlayList -> link.playlist.map {
                    MediaItemSlice(PlayerDataSourceFactory.getMediaItem(mime, it.url, currentMediaMetadata), it.durationUs)
                }

                is DrmExtractorLink -> {
                    listOf(
                        // Single sliced list with unset length
                        MediaItemSlice(
                            PlayerDataSourceFactory.getMediaItem(mime, link.url, currentMediaMetadata), Long.MIN_VALUE,
                            drm = DrmMetadata(
                                kid = link.kid,
                                key = link.key,
                                uuid = link.uuid.toJavaUuid(),
                                kty = link.kty,
                                licenseUrl = link.licenseUrl,
                                keyRequestParameters = link.keyRequestParameters,
                            )
                        )
                    )
                }

                else -> listOf(
                    // Single sliced list with unset length
                    MediaItemSlice(PlayerDataSourceFactory.getMediaItem(mime, link.url, currentMediaMetadata), Long.MIN_VALUE)
                )
            }

            // For DASH or HLS single streams (non-playlist), prefer the player's default
            // live position instead of starting at 0. Use TIME_UNSET to let ExoPlayer pick
            // the live/default position when no explicit start position was provided.
            if (playbackPosition == 0L && (link.type == ExtractorLinkType.M3U8 || link.type == ExtractorLinkType.DASH)) {
                playbackPosition = TIME_UNSET
            }

            val provider = getApiFromNameNull(link.source)
            val interceptor: Interceptor? = provider?.getVideoInterceptor(link)

            if (!retry) {
                forceOkHttp = false
            }
            val engine = if (forceOkHttp) null else tryCreateEngine(context, simpleCacheSize)

            val onlineSourceFactory =
                PlayerDataSourceFactory.createVideoSource(
                    link = link,
                    engine = engine,
                    interceptor = interceptor
                )

            val offlineSourceFactory = PlayerDataSourceFactory.createOfflineSource(context)

            val (subSources, activeSubtitles) = PlayerDataSourceFactory.createSubtitleSources(
                offlineSourceFactory = offlineSourceFactory,
                subHelper = subtitleHelper,
                interceptor = interceptor, // Backwards compatibility, needs a new api to work properly
            )

            // Create audio sources from ExtractorLink's audioTracks
            val audioSources = PlayerDataSourceFactory.createAudioSources(
                audioTracks = link.audioTracks,
                interceptor = interceptor, // Backwards compatibility, needs a new api to work properly
            )

            subtitleHelper.setActiveSubtitles(activeSubtitles.toSet())

            loadExo(
                context = context,
                mediaSlices = mediaItems,
                subSources = subSources,
                audioSources = audioSources,
                onlineSource = onlineSourceFactory
            )
        } catch (t: Throwable) {
            Log.e(TAG, "loadOnlinePlayer error", t)
            event(ErrorEvent(t))
        }
    }

    override fun reloadPlayer(context: Context) {
        Log.i(TAG, "reloadPlayer")

        releasePlayer(false)
        currentLink?.let {
            loadOnlinePlayer(context, it)
        } ?: currentDownloadedFile?.let {
            loadOfflinePlayer(context, it)
        }
    }

    private val analyticsTracker = PlayerAnalyticsTracker { event(TracksChangedEvent()) }

    override fun getPlayerStats(): PlayerStatsInfo? = analyticsTracker.getPlayerStats(exoPlayer)
}
