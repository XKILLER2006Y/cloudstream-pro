package com.lagradost.cloudstream3.ui.player

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Spanned
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewPropertyAnimator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.content.withStyledAttributes
import androidx.core.text.toSpanned
import androidx.core.view.doOnNextLayout
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Format.NO_VALUE
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerNotificationManager
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.getAniListId
import com.lagradost.cloudstream3.LoadResponse.Companion.getImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.getMalId
import com.lagradost.cloudstream3.LoadResponse.Companion.getTMDbId
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.databinding.DialogAllExtensionsBinding
import com.lagradost.cloudstream3.databinding.DialogOnlineSubtitlesBinding
import com.lagradost.cloudstream3.databinding.FragmentPlayerBinding
import com.lagradost.cloudstream3.databinding.PlayerCustomLayoutBinding
import com.lagradost.cloudstream3.databinding.PlayerSelectSourceAndSubsBinding
import com.lagradost.cloudstream3.databinding.PlayerSelectTracksBinding
import com.lagradost.cloudstream3.isAnimeOp
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream3.isLiveStream
import com.lagradost.cloudstream3.isMovieType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities
import com.lagradost.cloudstream3.subtitles.AbstractSubtitleEntities.SubtitleSearch
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.subtitleProviders
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup
import com.lagradost.cloudstream3.ui.player.CS3IPlayer.Companion.preferredAudioTrackLanguage
import com.lagradost.cloudstream3.ui.player.CustomDecoder.Companion.updateForcedEncoding
import com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper.Companion.toSubtitleMimeType
import com.lagradost.cloudstream3.ui.player.source_priority.LinkSource
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper
import com.lagradost.cloudstream3.ui.player.source_priority.QualityDataHelper.getLinkPriority
import com.lagradost.cloudstream3.ui.player.source_priority.ProfileSettings
import com.lagradost.cloudstream3.ui.player.source_priority.QualityProfileDialog
import com.lagradost.cloudstream3.ui.result.ACTION_CLICK_DEFAULT
import com.lagradost.cloudstream3.ui.result.ACTION_SHOW_OPTIONS
import com.lagradost.cloudstream3.ui.result.ACTION_SHOW_TOAST
import com.lagradost.cloudstream3.ui.result.EpisodeAdapter
import com.lagradost.cloudstream3.ui.result.EpisodeClickEvent
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.result.SyncViewModel
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen.launchSafe
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragment.Companion.getAutoSelectLanguageTagIETF
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiSettings
import com.lagradost.cloudstream3.ui.subtitles.SubtitlesFragmentDialog2
import com.lagradost.cloudstream3.utils.AppContextUtils.getShortSeasonText
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.AppContextUtils.isUsingMobileData
import com.lagradost.cloudstream3.utils.AppContextUtils.sortSubs
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.runOnMainThread
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.DataStoreHelper.LiveRecent
import com.lagradost.cloudstream3.utils.DeviceMemoryProfile
import com.lagradost.cloudstream3.utils.toResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromCodeToLangTagIETF
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToLanguageName
import com.lagradost.cloudstream3.utils.SubtitleHelper.languages
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideProgress
import com.lagradost.cloudstream3.utils.UIHelper.hideSystemUI
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.showProgress
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.videoskip.AutoSkipController
import com.lagradost.cloudstream3.utils.videoskip.AutoSkipSettings
import com.lagradost.cloudstream3.utils.videoskip.SkipUiState
import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import com.lagradost.cloudstream3.utils.videoskip.countdownSecondsLeft
import com.lagradost.cloudstream3.utils.videoskip.SkipType
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.safefile.SafeFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Serializable
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(UnstableApi::class)
class GeneratorPlayer : FullScreenPlayer() {
    companion object {
        const val NOTIFICATION_ID = 2326
        const val CHANNEL_ID = 7340
        const val STOP_ACTION = "stopcs3"

        /** Bounded automatic reconnects for expired live links. */
        private const val MAX_LIVE_RETRIES = 2

        /** Frame attempts used to move TV focus into the overlay list while it lays out. */
        private const val OVERLAY_FOCUS_ATTEMPTS = 5

        /** How often the auto-skip button label is refreshed while the countdown runs. */
        private const val AUTO_SKIP_TICK_MS = 250L

        /** Skip pill reveal: transform-only so a playing video never relayouts for an overlay. */
        private const val SKIP_REVEAL_MS = 220L
        private const val SKIP_HIDE_MS = 160L
        private const val SKIP_HIDDEN_SCALE = 0.92f
        private const val SKIP_SLIDE_DP = 12

        /**
         * Returns true when subtitle auto-select has been explicitly turned off (empty string or
         * "None" / localized equivalent) so we never fall back to English or downloaded subs.
         */
        internal fun isAutoSelectSubtitlesDisabled(
            langCode: String?,
            localizedNone: String? = null
        ): Boolean {
            if (langCode == null) return false
            val trimmed = langCode.trim()
            return trimmed.isEmpty() ||
                trimmed.equals("None", ignoreCase = true) ||
                (!localizedNone.isNullOrBlank() && trimmed.equals(localizedNone.trim(), ignoreCase = true))
        }

        internal fun buildUniqueSubtitleLabels(groupSubtitles: List<SubtitleData>): List<String> {
            val baseLabels = groupSubtitles.map { subtitle ->
                val rawName = subtitle.originalName.trim()
                val suffix = subtitle.nameSuffix.trim()
                if (suffix.isNotBlank() && !suffix.all { it.isDigit() }) {
                    "$rawName $suffix"
                } else {
                    rawName
                }
            }
            val duplicateCounts = baseLabels.groupingBy { it }.eachCount().filterValues { it > 1 }
            val seenIndex = mutableMapOf<String, Int>()
            return baseLabels.map { base ->
                if (base in duplicateCounts) {
                    val next = (seenIndex[base] ?: 0) + 1
                    seenIndex[base] = next
                    if (base.isEmpty()) next.toString() else "$base $next"
                } else {
                    base
                }
            }
        }

        private val generators = ConcurrentHashMap<String, VideoGenerator<*>>()
        fun newInstance(
            generator: VideoGenerator<*>,
            index: Int,
            syncData: HashMap<String, String>? = null
        ): Bundle {
            Log.i(TAG, "newInstance = $syncData")
            val uuid = UUID.randomUUID().toString()
            generators[uuid] = generator
            return Bundle().apply {
                putString("uuid", uuid)
                putInt("index", index)
                if (syncData != null) putSerializable("syncData", syncData)
            }
        }

        val subsProviders = subtitleProviders
        val subsProvidersIsActive
            get() = subsProviders.isNotEmpty()
    }

    private var limitTitle = 0
    private var showTitle = false
    private var showName = false
    private var showResolution = false
    private var showMediaInfo = false
    private var isDiagnosticHudActive = false

    private lateinit var viewModel: PlayerGeneratorViewModel //by activityViewModels()
    private lateinit var sync: SyncViewModel

    private var currentSelectedLink: Pair<ExtractorLink?, ExtractorUri?>? = null
    private var currentSelectedSubtitles: SubtitleData? = null
    private var nextEpisodeSelection: EpisodePlaybackSelection? = null
    private val currentMeta: Any? get() = viewModel.state.generatorState?.meta
    private val nextMeta: Any? get() = viewModel.state.generatorState?.nextMeta

    private var isPlayerActive: AtomicBoolean = AtomicBoolean(false)
    private var hasUpgradedQuality: Boolean = false
    private var isNextEpisode: Boolean = false // this is used to reset the watch time
    private var delayedStartPlayerJob: Job? = null

    /** Prevents recording the same live channel on every player status tick. */
    private var lastRecordedLiveKey: String? = null

    /** Bounded automatic reconnects for expired live links. */
    private var liveRetryCount = 0

    private var preferredAutoSelectSubtitles: String? = null // null means do nothing, "" means none
    private var subtitlesDisabledByUser = false

    private data class EpisodePlaybackSelection(
        val source: EpisodeSourceSelection?,
        val subtitle: EpisodeSubtitleSelection?,
    )

    private fun rememberEpisodePlaybackSelection() {
        val subtitle = player.getCurrentPreferredSubtitle() ?: currentSelectedSubtitles
        nextEpisodeSelection = EpisodePlaybackSelection(
            source = currentSelectedLink?.toEpisodeSourceSelection(),
            subtitle = createEpisodeSubtitleSelection(
                subtitle,
                subtitlesDisabled = subtitlesDisabledByUser,
            ),
        )
    }
    private val allMeta: List<ResultEpisode>?
        get() = viewModel.state.generatorState?.allMeta?.filterIsInstance<ResultEpisode>()
            ?.map { episode ->
                // Refresh all the episodes watch duration
                getViewPos(episode.id)?.let { data ->
                    episode.copy(position = data.position, duration = data.duration)
                } ?: episode
            }

    private fun setSubtitles(subtitle: SubtitleData?, userInitiated: Boolean): Boolean {
        if (userInitiated) {
            nextEpisodeSelection = null
            subtitlesDisabledByUser = subtitle == null
        }
        if (subtitle != null) {
            subtitlesDisabledByUser = false
        }

        currentSelectedSubtitles = subtitle
        //Log.i(TAG, "setSubtitles = $subtitle")
        return player.setPreferredSubtitles(subtitle)
    }

    override fun embeddedSubtitlesFetched(subtitles: List<SubtitleData>) {
        viewModel.addSubtitles(subtitles.toSet())
        if (currentSelectedSubtitles == null && !subtitlesDisabledByUser) {
            autoSelectSubtitles()
        }
    }

    override fun onTracksInfoChanged() {
        val tracks = player.getVideoTracks()
        // Always make Audio & Tracks button available so users can access Audio Gain Booster (100%-200%),
        // audio channel/codec info, and audio/video track selection on any video.
        playerBinding?.playerTracksBtt?.isVisible = true
        // Only set the preferred language if it is available.
        // Otherwise, it may give some users audio track init failed!
        val prefAudio = preferredAudioTrackLanguage
        if (!prefAudio.isNullOrBlank()) {
            val matchedTrack = tracks.allAudioTracks.firstOrNull {
                PlayerSubtitleHelper.languagesMatch(it.language, prefAudio)
            }
            if (matchedTrack != null && matchedTrack.id != tracks.currentAudioTrack?.id) {
                player.setPreferredAudioTrack(
                    matchedTrack.language ?: prefAudio,
                    matchedTrack.id,
                    matchedTrack.formatIndex,
                    matchedTrack.groupIndex
                )
            }
        }
        updatePlayerInfo()
    }

    private var bufferWatchdogJob: Job? = null
    private val recentBufferEvents = ArrayDeque<Long>()
    private var isSeamlessFailingOver = false
    private var hasStartedPlaying = false
    private var wasPreviouslyBuffering = false
    private var linkLoadStartElapsedMs: Long = 0L
    private var hasRecordedCurrentLinkTelemetry = false

    override fun playerStatusChanged() {
        super.playerStatusChanged()
        val isPlaying = player.getIsPlaying()
        val isBuffering = playerHostView?.currentPlayerStatus == CSPlayerLoading.IsBuffering

        if (isPlaying) {
            hasStartedPlaying = true
            wasPreviouslyBuffering = false
            viewModel.forceClearCache = false
            liveRetryCount = 0
            recordCurrentLiveIfNeeded()
            onPlaybackRecovered()
        } else if (isBuffering) {
            if (!wasPreviouslyBuffering) {
                wasPreviouslyBuffering = true
                onPlaybackBufferingTransition()
            }
            ensureBufferWatchdogRunning()
        } else {
            wasPreviouslyBuffering = false
        }

        if (playerHostView?.currentPlayerStatus == CSPlayerLoading.IsPaused) {
            onSkipCountdownPaused()
        }
    }

    private fun onPlaybackBufferingTransition() {
        // Only count churn/stutters after playback has actively started (rebuffering events).
        // Initial connection buffering should never be counted as a playback stutter!
        if (hasStartedPlaying) {
            val now = System.currentTimeMillis()
            recentBufferEvents.addLast(now)
            while (recentBufferEvents.isNotEmpty() && now - recentBufferEvents.first() > 30_000L) {
                recentBufferEvents.removeFirst()
            }

            // 4 distinct mid-stream rebuffering events within 30 seconds means severe throttling
            if (recentBufferEvents.size >= 4 && hasNextMirror() && !isSeamlessFailingOver) {
                Log.w(TAG, "Frequent buffer stutters detected (${recentBufferEvents.size} in 30s) - triggering seamless link fallback")
                triggerSeamlessLinkFallback("Buffering frequently — switching to faster mirror...")
                return
            }
        }
    }

    private fun ensureBufferWatchdogRunning() {
        // Ignore user-initiated pause or local/torrent progressive seeding streams
        if (playerHostView?.currentPlayerStatus == CSPlayerLoading.IsPaused) {
            resetBufferWatchdog()
            return
        }
        val activeType = currentSelectedLink?.first?.type
        if (activeType == ExtractorLinkType.TORRENT || activeType == ExtractorLinkType.MAGNET) {
            return
        }

        // Stall detection: prolonged freeze while attempting to buffer.
        // Initial stream connection gets a generous 20s budget for heavy 4K/REMUX/cold CDNs;
        // mid-playback stalls get 12s.
        if (bufferWatchdogJob?.isActive != true && !isSeamlessFailingOver) {
            val stallTimeoutMs = if (hasStartedPlaying) 12_000L else 20_000L
            bufferWatchdogJob = ioSafe {
                delay(stallTimeoutMs)
                runOnMainThread {
                    val status = playerHostView?.currentPlayerStatus
                    if (status == CSPlayerLoading.IsBuffering && !player.getIsPlaying() && hasNextMirror() && !isSeamlessFailingOver) {
                        Log.w(TAG, "Stream stalled in buffering for >${stallTimeoutMs}ms - triggering seamless link fallback")
                        triggerSeamlessLinkFallback("Stream stalled — switching to next mirror...")
                    }
                }
            }
        }
    }

    private fun onPlaybackRecovered() {
        resetBufferWatchdog()
        isSeamlessFailingOver = false
    }

    private fun resetBufferWatchdog() {
        bufferWatchdogJob?.cancel()
        bufferWatchdogJob = null
    }

    private fun triggerSeamlessLinkFallback(userNotice: String) {
        if (isSeamlessFailingOver) return
        isSeamlessFailingOver = true
        resetBufferWatchdog()
        recentBufferEvents.clear()

        currentSelectedLink?.let { link ->
            viewModel.modifyState { this.addError(link) }
            link.first?.let { extractorLink ->
                val url = extractorLink.url
                com.lagradost.cloudstream3.network.GhostScanner.putProbeResult(
                    extractorLink,
                    com.lagradost.cloudstream3.network.StreamProbeResult(
                        url = url,
                        rttMs = 9999L,
                        httpCode = 408,
                        isDead = true, // Playback buffer stalled repeatedly on this URL - mark dead
                        failurePenalty = com.lagradost.cloudstream3.network.GhostScanner.HTTP_FAILURE_PENALTY,
                        score = -50_000
                    )
                )
            }
        }

        // Wire buffer watchdog timeout failure into provider telemetry
        val apiName = (viewModel.generator as? RepoLinkGenerator)?.page?.apiName
            ?: currentSelectedLink?.first?.source
        if (!apiName.isNullOrBlank()) {
            com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(apiName, success = false, isPlayback = true)
            com.lagradost.cloudstream3.network.GhostScanner.recordPlaybackTelemetry(
                providerName = apiName,
                ttffMs = 15_000L,
                resolvedHeight = 0,
                success = false,
            )
        }

        showToast(userNotice, Toast.LENGTH_SHORT)
        nextMirror()
    }

    private fun liveKey(episode: ResultEpisode): String = "${episode.apiName}_${episode.id}"

    /**
     * Only records a live channel once playback actually started, so failed or
     * expired links never pollute the recents list.
     */
    private fun recordCurrentLiveIfNeeded() {
        val meta = currentMeta as? ResultEpisode ?: return
        if (!meta.tvType.isLiveStream()) return

        val key = liveKey(meta)
        if (key == lastRecordedLiveKey) return

        lastRecordedLiveKey = key
        DataStoreHelper.addLiveRecent(
            meta,
            pageUrl = viewModel.state.generatorState?.response?.url
        )
    }

    private fun noSubtitles(): Boolean {
        return setSubtitles(null, true)
    }

    private fun getPos(): Long {
        val durPos = getViewPos(viewModel.state.generatorState?.id) ?: return 0L
        if (durPos.duration == 0L) return 0L
        if (durPos.position * 100L / durPos.duration > 95L) {
            return 0L
        }
        return durPos.position
    }

    private var currentVerifyLink: Job? = null

    private fun loadExtractorJob(extractorLink: ExtractorLink?) {
        currentVerifyLink?.cancel()

        extractorLink?.let { link ->
            currentVerifyLink = ioSafe {
                if (link.extractorData != null) {
                    getApiFromNameNull(link.source)?.extractorVerifierJob(link.extractorData)
                }
            }
        }
    }

    private var cachedPlayerNotificationManager: PlayerNotificationManager? = null

    /**
     * The underlying ExoPlayer handed over by [PlayerView] through [playerUpdated]. The fragment's
     * [player] property is the [IPlayer] wrapper, so it can never satisfy an `is ExoPlayer` check.
     */
    private var attachedPlayer: Any? = null

    private fun getMediaNotification(context: Context): PlayerNotificationManager {
        cachedPlayerNotificationManager?.let { return it }
        return PlayerNotificationFactory.create(
            context = context,
            notificationId = NOTIFICATION_ID,
            channelId = CHANNEL_ID,
            stopAction = STOP_ACTION,
            currentMetaProvider = { currentMeta },
            previewProvider = { position -> player.getPreview(position) },
            onStop = ::exitPlayer,
        ).also { cachedPlayerNotificationManager = it }
    }

    override fun playerUpdated(player: Any?) {
        super.playerUpdated(player)
        attachedPlayer = player

        // Cancel the notification when released
        if (player == null) {
            cachedPlayerNotificationManager?.setPlayer(null)
            cachedPlayerNotificationManager = null
            return
        }

        // setup the notification when starting the player
        if (player is ExoPlayer) {
            val ctx = context ?: return
            getMediaNotification(ctx).apply {
                setPlayer(player)
                mMediaSession?.platformToken?.let {
                    setMediaSessionToken(it)
                }
            }
        }
    }

    override fun onDownload(event: DownloadEvent) {
        super.onDownload(event)
        showDownloadProgress(event)
    }

    private fun showDownloadProgress(event: DownloadEvent) {
        activity?.runOnUiThread {
            playerBinding?.downloadedProgress?.apply {
                val indeterminate = event.totalBytes <= 0 || event.downloadedBytes <= 0
                isIndeterminate = indeterminate
                if (!indeterminate) {
                    max = (event.totalBytes / 1000).toInt()
                    progress = (event.downloadedBytes / 1000).toInt()
                }
            }
            playerBinding?.downloadedProgressText.setText(
                txt(
                    R.string.download_size_format,
                    android.text.format.Formatter.formatShortFileSize(
                        context,
                        event.downloadedBytes
                    ),
                    android.text.format.Formatter.formatShortFileSize(context, event.totalBytes)
                )
            )
            val downloadSpeed =
                android.text.format.Formatter.formatShortFileSize(context, event.downloadSpeed)
            playerBinding?.downloadedProgressSpeedText?.text =
                    // todo string fmt
                event.connections?.let { connections ->
                    "%s/s - %d Connections".format(downloadSpeed, connections)
                } ?: downloadSpeed

            // don't display when done
            playerBinding?.downloadedProgressSpeedText?.isGone =
                event.downloadedBytes != 0L && event.downloadedBytes - 1024 >= event.totalBytes
        }
    }

    private fun loadLink(link: VideoLink?, sameEpisode: Boolean) {
        if (link == null) return
        hasStartedPlaying = false
        wasPreviouslyBuffering = false
        linkLoadStartElapsedMs = SystemClock.elapsedRealtime()
        hasRecordedCurrentLinkTelemetry = false
        resetBufferWatchdog()
        recentBufferEvents.clear()
        isSeamlessFailingOver = false
        isPlayerActive.set(true)
        // manage UI
        binding?.playerLoadingOverlay?.isVisible = false
        val isTorrent =
            link.first?.type == ExtractorLinkType.MAGNET || link.first?.type == ExtractorLinkType.TORRENT

        playerBinding?.downloadHeader?.isVisible = false
        playerBinding?.downloadHeaderToggle?.isVisible = isTorrent
        if (!isLayout(PHONE)) {
            playerBinding?.downloadBothHeader?.isVisible = isTorrent
        }

        showDownloadProgress(DownloadEvent(0, 0, 0, null))

        // uiReset() // Removed due to UX

        currentSelectedLink = link
        //  setEpisodes(viewModel.getAllMeta() ?: emptyList())
        setPlayerDimen(null)
        setTitle()
        if (!sameEpisode) {
            hasRequestedStamps = false
            hasAutoBingeFiredForEpisode = false
            hasPreloadedNextEpisode = false
            hasUpgradedQuality = false
            cancelAutoSkipTick()
            autoSkipController.reset()
        }

        loadExtractorJob(link.first)
        // load player
        context?.let { ctx ->
            val (url, uri) = link
            val subtitles = viewModel.state.subtitles
            val subtitleSelection = nextEpisodeSelection?.subtitle
            val subtitleResolution = resolveEpisodeSubtitle(subtitles, subtitleSelection) {
                getAutoSelectSubtitle(subtitles, settings = true, downloads = true)
            }
            val preferredSubtitle =
                if (sameEpisode) currentSelectedSubtitles else subtitleResolution.subtitle
            if (!sameEpisode) {
                subtitlesDisabledByUser = subtitleResolution.subtitlesDisabled
            }
            currentSelectedSubtitles = preferredSubtitle
            if (!sameEpisode &&
                (subtitleSelection !is EpisodeSubtitleSelection.Selected ||
                        subtitleResolution.selectionMatched)
            ) {
                nextEpisodeSelection = null
            }
            player.setMediaMetadata(
                PlayerNotificationFactory.buildMediaMetadata(currentMeta ?: uri, url)
            )
            player.loadPlayer(
                ctx,
                sameEpisode,
                url,
                uri,
                startPosition = if (sameEpisode) null else {
                    if (isNextEpisode) {
                        isNextEpisode = false
                        0L
                    } else getPos()
                },
                subtitles,
                preferredSubtitle,
                preview = true
            )
        }

        if (!sameEpisode) {
            player.addTimeStamps(emptyList()) // clear stamps
            // Resets subtitle delay, as we watch some other content
            player.setSubtitleOffset(0)
            // A new channel/episode starts, so it may be recorded again once it plays.
            lastRecordedLiveKey = null
            liveRetryCount = 0
        }
    }

    data class TempMetaData(
        var episode: Int? = null,
        var season: Int? = null,
        var name: String? = null,
        var imdbId: String? = null,
    )

    private fun getMetaData(): TempMetaData {
        val meta = TempMetaData()

        when (val newMeta = currentMeta) {
            is ResultEpisode -> {
                if (!newMeta.tvType.isMovieType()) {
                    meta.episode = newMeta.episode
                    meta.season = newMeta.season
                }
                meta.name = newMeta.headerName
            }

            is ExtractorUri -> {
                if (newMeta.tvType?.isMovieType() == false) {
                    meta.episode = newMeta.episode
                    meta.season = newMeta.season
                }
                meta.name = newMeta.headerName
            }
        }
        return meta
    }

    fun getName(entry: AbstractSubtitleEntities.SubtitleEntity, withLanguage: Boolean): String {
        if (entry.lang.isBlank() || !withLanguage) {
            return entry.name
        }
        val language = fromTagToLanguageName(entry.lang.trim()) ?: entry.lang
        return "$language ${entry.name}"
    }

    override fun openOnlineSubPicker(
        context: Context, loadResponse: LoadResponse?, dismissCallback: (() -> Unit)
    ) {
        val providers = subsProviders.toList()
        val isSingleProvider = subsProviders.size == 1

        selectSubtitlesDialog?.dismissSafe()
        val dialog = Dialog(context, R.style.DialogFullscreenPlayer)
        selectSubtitlesDialog = dialog
        val binding =
            DialogOnlineSubtitlesBinding.inflate(LayoutInflater.from(context), null, false)
        dialog.setContentView(binding.root)
        fixSystemBarsPadding(binding.root)

        var currentSubtitles: List<AbstractSubtitleEntities.SubtitleEntity> = emptyList()
        var currentSubtitle: AbstractSubtitleEntities.SubtitleEntity? = null

        val layout = R.layout.sort_bottom_single_choice_double_text
        val arrayAdapter =
            object : ArrayAdapter<AbstractSubtitleEntities.SubtitleEntity>(dialog.context, layout) {
                fun setHearingImpairedIcon(
                    imageViewEnd: ImageView?, position: Int
                ) {
                    if (imageViewEnd == null) return
                    val isHearingImpaired =
                        currentSubtitles.getOrNull(position)?.isHearingImpaired ?: false

                    val drawableEnd = if (isHearingImpaired) {
                        ContextCompat.getDrawable(
                            context, R.drawable.ic_baseline_hearing_24
                        )?.apply {
                            setTint(
                                ContextCompat.getColor(
                                    context, R.color.textColor
                                )
                            )
                        }
                    } else null

                    imageViewEnd.setImageDrawable(drawableEnd)
                }

                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView ?: LayoutInflater.from(context).inflate(layout, null)

                    val item = getItem(position)

                    val mainTextView = view.findViewById<TextView>(R.id.main_text)
                    val secondaryTextView = view.findViewById<TextView>(R.id.secondary_text)
                    val drawableEnd = view.findViewById<ImageView>(R.id.drawable_end)

                    mainTextView?.text = item?.let { getName(it, false) }

                    val language =
                        item?.let { fromTagToLanguageName(it.lang) ?: it.lang } ?: ""
                    val providerSuffix =
                        if (isSingleProvider || item == null) "" else " · ${item.source}"
                    @SuppressLint("SetTextI18n")
                    secondaryTextView?.text = language + providerSuffix

                    setHearingImpairedIcon(drawableEnd, position)
                    return view
                }
            }

        binding.cancelBtt.setOnClickListener {
            dialog.dismissSafe()
        }

        binding.subtitleAdapter.choiceMode = AbsListView.CHOICE_MODE_SINGLE
        binding.subtitleAdapter.adapter = arrayAdapter

        binding.subtitleAdapter.setOnItemClickListener { _, _, position, _ ->
            currentSubtitle = currentSubtitles.getOrNull(position) ?: return@setOnItemClickListener
        }

        var currentLanguageTagIETF: String = getAutoSelectLanguageTagIETF()

        fun setSubtitlesList(list: List<AbstractSubtitleEntities.SubtitleEntity>) {
            currentSubtitles = list
            arrayAdapter.clear()
            arrayAdapter.addAll(currentSubtitles)
        }

        val currentTempMeta = getMetaData()

        // bruh idk why it is not correct
        val color =
            ColorStateList.valueOf(context.colorFromAttribute(androidx.appcompat.R.attr.colorAccent))
        binding.searchLoadingBar.progressTintList = color
        binding.searchLoadingBar.indeterminateTintList = color

        var yearObserver: androidx.lifecycle.Observer<Int?>? = null
        yearObserver = androidx.lifecycle.Observer {
            // When year is changed search again
            binding.subtitlesSearch.setQuery(binding.subtitlesSearch.query, true)
            binding.yearBtt.text = it?.toString() ?: txt(R.string.none).asString(context)
        }
        viewModel.currentSubtitleYear.observe(viewLifecycleOwner, yearObserver)

        binding.yearBtt.setOnClickListener {
            val none = txt(R.string.none).asString(context)
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val earliestYear = 1900

            val years = (currentYear downTo earliestYear).toList()
            val options = listOf(none) + years.map {
                it.toString()
            }

            val selectedIndex = viewModel.currentSubtitleYear.value
                ?.let {
                    // + 1 since none also takes a space
                    years.indexOf(it) + 1
                }
                ?.takeIf { it >= 0 } ?: 0

            activity?.showDialog(
                options,
                selectedIndex,
                txt(R.string.year).asString(context),
                true, {
                }, { index ->
                    viewModel.setSubtitleYear(years.getOrNull(index - 1))
                }
            )
        }

        binding.subtitlesSearch.setOnQueryTextListener(object :
            androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                if (query == null) {
                    binding.searchLoadingBar.hide()
                    return true
                }
                binding.searchLoadingBar.show()
                ioSafe {
                    val search =
                        SubtitleSearch(
                            query = query,
                            imdbId = loadResponse?.getImdbId(),
                            tmdbId = loadResponse?.getTMDbId()?.toIntOrNull(),
                            malId = loadResponse?.getMalId()?.toIntOrNull(),
                            aniListId = loadResponse?.getAniListId()?.toIntOrNull(),
                            epNumber = currentTempMeta.episode,
                            seasonNumber = currentTempMeta.season,
                            lang = currentLanguageTagIETF.ifBlank { null },
                            year = viewModel.currentSubtitleYear.value
                        )

                    // TODO Make ui a lot better, like search with tabs
                    val results = providers.amap {
                        when (val response = Resource.fromResult(it.search(search))) {
                            is Resource.Success -> {
                                response.value
                            }

                            is Resource.Loading -> {
                                emptyList()
                            }

                            is Resource.Failure -> {
                                showToast(response.errorString)
                                emptyList()
                            }
                        }
                    }
                    val max = results.maxOfOrNull { it.size } ?: 0

                    // very ugly
                    val items = ArrayList<AbstractSubtitleEntities.SubtitleEntity>()
                    val arrays = results.size
                    for (index in 0 until max) {
                        for (i in 0 until arrays) {
                            items.add(results[i].getOrNull(index) ?: continue)
                        }
                    }

                    // ugly ik
                    activity?.runOnUiThread {
                        setSubtitlesList(items)
                        binding.searchLoadingBar.hide()
                    }
                }

                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                return true
            }
        })

        binding.searchFilter.setOnClickListener { view ->
            val languagesTagName =
                languages
                    .map { Pair(it.IETF_tag, it.nameNextToFlagEmoji()) }
                    .sortedBy {
                        it.second.substringAfter("\u00a0").lowercase()
                    } // name ignoring flag emoji
            val (langTagsIETF, langNames) = languagesTagName.unzip()

            activity?.showDialog(
                langNames,
                langTagsIETF.indexOf(currentLanguageTagIETF),
                view?.context?.getString(R.string.subs_subtitle_languages)
                    ?: return@setOnClickListener,
                true,
                { }) { index ->
                currentLanguageTagIETF = langTagsIETF[index]
                binding.subtitlesSearch.setQuery(binding.subtitlesSearch.query, true)
            }
        }

        binding.applyBtt.setOnClickListener {
            val currentSubtitle = currentSubtitle
            if (currentSubtitle == null) {
                dialog.dismissSafe()
                return@setOnClickListener
            }

            val api = providers.firstOrNull { it.idPrefix == currentSubtitle.idPrefix }
            if (api == null) {
                dialog.dismissSafe()
                return@setOnClickListener
            }

            binding.applyBtt.showProgress()
            ioSafe {
                val apiResource =
                    Resource.fromResult(api.resource(currentSubtitle))
                runOnMainThread {
                    binding.applyBtt.hideProgress()
                }
                when (apiResource) {
                    is Resource.Success -> {
                        val subtitles = apiResource.value.getSubtitles().map { resource ->
                            SubtitleData(
                                originalName = resource.name ?: getName(
                                    currentSubtitle,
                                    true
                                ),
                                nameSuffix = "",
                                url = resource.url,
                                origin = resource.origin,
                                mimeType = resource.url.toSubtitleMimeType(),
                                headers = currentSubtitle.headers,
                                languageCode = currentSubtitle.lang
                            )
                        }
                        if (subtitles.isEmpty()) {
                            showToast(R.string.no_subtitles)
                            return@ioSafe
                        }
                        runOnMainThread {
                            dialog.dismissSafe()
                            addAndSelectSubtitles(*subtitles.toTypedArray())
                        }
                    }

                    is Resource.Failure -> {
                        showToast(apiResource.errorString)
                    }

                    is Resource.Loading -> {
                        // not possible
                    }
                }
            }
        }

        dialog.setOnDismissListener {
            viewModel.currentSubtitleYear.removeObserver(yearObserver)
            if (selectSubtitlesDialog === dialog) {
                selectSubtitlesDialog = null
            }
            dismissCallback.invoke()
        }

        loadResponse?.year?.let { initialYear ->
            if (viewModel.currentSubtitleYear.value == null) {
                viewModel.setSubtitleYear(initialYear)
            }
        }
        dialog.show()
        binding.subtitlesSearch.setQuery(currentTempMeta.name, true)
    }

    private fun openSubPicker() {
        subsPathPicker.launchSafe(
            arrayOf(
                "text/plain",
                "text/str",
                "application/octet-stream",
                MimeTypes.TEXT_UNKNOWN,
                MimeTypes.TEXT_VTT,
                MimeTypes.TEXT_SSA,
                MimeTypes.APPLICATION_TTML,
                MimeTypes.APPLICATION_MP4VTT,
                MimeTypes.APPLICATION_SUBRIP,
            )
        )
    }

    @MainThread
    private fun addAndSelectSubtitles(
        vararg subtitleData: SubtitleData
    ) {
        if (subtitleData.isEmpty()) return
        val ctx = context ?: return
        val selectedSubtitle = subtitleData.first()
        viewModel.addSubtitles(subtitleData.toSet())

        // this is used instead of observe(viewModel._currentSubs), because observe is too slow
        player.setActiveSubtitles(viewModel.state.subtitles)

        // Apply selected subtitle before reloading player
        setSubtitles(selectedSubtitle, false)

        // Save current time as to not reset player to 00:00
        player.saveData()
        player.reloadPlayer(ctx)

        selectSourceDialog?.dismissSafe()
        selectSourceDialog = null

        showToast(
            String.format(ctx.getString(R.string.player_loaded_subtitles), selectedSubtitle.name),
            Toast.LENGTH_LONG
        )
    }

    // Open file picker
    private val subsPathPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            safe {
                // It lies, it can be null if file manager quits.
                if (uri == null) return@safe
                val ctx = context ?: CloudStreamApp.context ?: return@safe
                // Read-only persistable grant when supported by document provider
                safe {
                    ctx.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }

                val file = SafeFile.fromUri(ctx, uri)
                val fileName = file?.name()
                Log.d(TAG, "Loaded subtitle file. Selected URI path: $uri - Name: $fileName")
                // DO NOT REMOVE THE FILE EXTENSION FROM NAME, IT'S NEEDED FOR MIME TYPES
                val name = fileName ?: uri.toString()

                val subtitleData = SubtitleData(
                    name,
                    "",
                    uri.toString(),
                    SubtitleOrigin.DOWNLOADED_FILE,
                    name.toSubtitleMimeType(),
                    emptyMap(),
                    null
                )

                addAndSelectSubtitles(subtitleData)
            }
        }

    /** Will toast both when an error is found and when a subtitle is selected,
     * so only use from a user click and not a background process */
    private fun addFirstSub(query: SubtitleSearch) =
        viewModel.viewModelScope.launch {
            // async should not have a race condition if they are on the same group
            var hasSelectASubtitle = false

            // first come first served with these subtitles
            // we might want to change it to prefer different sources when used multiple times,
            // however caching might make this random after the first click too
            subsProviders.toList().amap { provider ->
                val success = when (val result = Resource.fromResult(
                    provider.search(
                        query = query
                    )
                )) {
                    is Resource.Failure -> {
                        // scope might cancel, so we do an extra check
                        if (this.isActive) {
                            showToast("${provider.idPrefix}${result.errorString}")
                        }
                        return@amap
                    }

                    is Resource.Loading -> {
                        // unreachable
                        return@amap
                    }

                    is Resource.Success -> {
                        result.value
                    }
                }

                // try to add every subtitle until we have added a new subtitle file
                for (subtitleEntry in success) {
                    if (hasSelectASubtitle || !this.isActive) {
                        break
                    }

                    val subtitleResources = provider.resource(subtitleEntry).getOrNull() ?: continue

                    val subtitles = subtitleResources.getSubtitles().map { resource ->
                        SubtitleData(
                            originalName = resource.name ?: getName(subtitleEntry, true),
                            nameSuffix = "",
                            url = resource.url,
                            origin = resource.origin,
                            mimeType = resource.url.toSubtitleMimeType(),
                            headers = subtitleEntry.headers,
                            languageCode = subtitleEntry.lang,
                        )
                    }

                    // checks for both a race condition and if any of the subs generated is new
                    if (this.isActive && !viewModel.state.subtitles.containsAll(subtitles) && !hasSelectASubtitle) {
                        hasSelectASubtitle = true
                        runOnMainThread {
                            addAndSelectSubtitles(*subtitles.toTypedArray())
                        }
                        break
                    }
                }
            }
            // maybe better error here?
            if (!hasSelectASubtitle && this.isActive) {
                showToast(R.string.no_subtitles)
            }
        }

    private fun showAllExtensionsDialog(
        ctx: Context,
        onTargetQualityChanged: () -> Unit,
        onStreamSelected: (ExtractorLink) -> Unit,
    ) {
        try {
            val dialog = Dialog(ctx, R.style.DialogFullscreenPlayer)
            val binding =
                DialogAllExtensionsBinding.inflate(LayoutInflater.from(ctx), null, false)
            dialog.setContentView(binding.root)
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            fixSystemBarsPadding(binding.root)

            allExtensionsDialog?.dismissSafe()
            allExtensionsJob?.cancel()
            allExtensionsJob = null
            allExtensionsDialog = dialog

            val metadata = getMetaData()
            val currentLoad = viewModel.state.generatorState?.response
            val currentProviderApiName =
                currentLoad?.apiName
                    ?: (viewModel.generator as? RepoLinkGenerator)?.page?.apiName
            val title = metadata.name ?: currentLoad?.name ?: ""
            val seasonNum = metadata.season
            val episodeNum = metadata.episode

            binding.allExtensionsTitleText.text = title
            val subtitleParts = mutableListOf<String>()
            if (episodeNum != null) {
                if (seasonNum != null) {
                    subtitleParts.add(
                        "${ctx.getString(R.string.season_short)}${seasonNum}:" +
                            "${ctx.getString(R.string.episode_short)}${episodeNum}"
                    )
                } else {
                    subtitleParts.add(
                        "${ctx.getString(R.string.episode_short)}${episodeNum}"
                    )
                }
            }
            currentProviderApiName?.let { subtitleParts.add(it) }
            binding.allExtensionsSubtitle.text = subtitleParts.joinToString("  •  ")

            val preferredLangs = StreamRankingPolicy.resolvePreferredLanguages(
                getApiFromNameNull(viewModel.state.generatorState?.response?.apiName)?.lang,
                CS3IPlayer.preferredAudioTrackLanguage,
            )
            val hideNegativeSources = QualityDataHelper.getProfileSetting(
                currentQualityProfile,
                ProfileSettings.HideNegativeSources,
            )
            val hideErrorSources = QualityDataHelper.getProfileSetting(
                currentQualityProfile,
                ProfileSettings.HideErrorSources,
            )
            val maxFileSizeMb = QualityDataHelper.getProfileSetting(
                currentQualityProfile,
                ProfileSettings.MaxFileSizeMb,
            )
            val sourceRegexSetting = QualityDataHelper.getProfileSetting(
                currentQualityProfile,
                ProfileSettings.SourceRegex,
            )
            val regexPriority = QualityDataHelper.getProfileSetting(
                currentQualityProfile,
                ProfileSettings.SourceRegexPriority,
            )
            val sourceRegex = StreamRankingPolicy.parseSourceRegex(sourceRegexSetting)

            val adapter = AllExtensionsAdapter(ctx)
            binding.allExtensionsList.adapter = adapter

            val allCandidates = mutableListOf<AllExtensionsHelper.StreamCandidate>()
            val probedKeys = mutableSetOf<String>()
            var displayedStreams: List<AllExtensionsHelper.AggregatedStream> = emptyList()
            var totalProviders = 0
            var finishedProviders = 0
            var failedProviders = 0
            var aggregationRunning = false
            var refreshInProgress = false
            var aggregationGeneration = 0L
            var refreshGeneration = 0L
            var dialogActive = true

            fun streamKey(link: ExtractorLink): String {
                return "${link.url.trim()}|${link.quality}"
            }

            fun rankStreams(
                streams: List<AllExtensionsHelper.AggregatedStream>
            ): List<AllExtensionsHelper.AggregatedStream> {
                if (streams.isEmpty()) return streams
                val config = StreamRankConfig(
                    targetQuality = QualityDataHelper.getTargetQuality(currentQualityProfile),
                    preferredLangs = preferredLangs,
                    sourceRegex = sourceRegex,
                    regexPriority = regexPriority,
                )
                val erroredLinks = viewModel.state.erroredLinks
                return StreamRankingPolicy.sort(streams, config) { stream ->
                    val link = stream.link
                    val probe = GhostScanner.getProbeResult(link)
                    val isDead = probe?.isDead == true
                    val isErrored = erroredLinks.any { errored ->
                        errored.first?.let { erroredLink ->
                            erroredLink.url == link.url && erroredLink.quality == link.quality
                        } == true
                    }
                    val isOverSize = StreamRankingPolicy.isOverMaxFileSize(link.name, maxFileSizeMb)
                    val priority = StreamRankingPolicy.adjustedPriority(
                        getLinkPriority(currentQualityProfile, link),
                        isOverSize,
                    )
                    val shouldHideLink = StreamRankingPolicy.shouldHideLink(
                        priority = priority,
                        isErrored = isErrored,
                        isDead = isDead,
                        isOverSize = isOverSize,
                        hideNegativeSources = hideNegativeSources,
                        hideErrorSources = hideErrorSources,
                    )
                    val isAdaptive = link.isM3u8 || link.isDash
                    StreamRankSignals(
                        link = link,
                        priority = priority,
                        probe = probe,
                        isErrored = isErrored,
                        shouldUseLink = !shouldHideLink,
                        adaptiveBonus = if (isAdaptive) 500 else 0,
                        compatibilityAdjustment = SmartStreamCompatibility.adjustmentForDevice(
                            link.name,
                            link.url,
                        ),
                        baseContentAdjustment =
                            StreamRankingPolicy.computeBaseContentAdjustment(link),
                        probeFallbackScore = if (probe == null) {
                            GhostScanner.calculateScore(link.quality, 500L, false, 200)
                        } else {
                            0
                        },
                        isCurrentProvider = stream.isCurrentProvider,
                    )
                }
            }

            fun updateUiState() {
                if (!dialogActive) return
                binding.allExtensionsRefreshProgress.isVisible = refreshInProgress
                binding.allExtensionsRefreshBtt.isVisible = !refreshInProgress
                val hasRows = displayedStreams.isNotEmpty()
                binding.allExtensionsList.isVisible = hasRows
                binding.allExtensionsEmptyState.isVisible = !hasRows && !aggregationRunning
                if (aggregationRunning) {
                    binding.allExtensionsStatus.isVisible = true
                    binding.allExtensionsStatus.text = if (totalProviders > 0) {
                        ctx.getString(
                            R.string.all_extensions_progress,
                            finishedProviders.coerceAtMost(totalProviders),
                            totalProviders,
                        )
                    } else {
                        ctx.getString(R.string.all_extensions_searching)
                    }
                } else {
                    binding.allExtensionsStatus.isVisible = false
                    if (!hasRows) {
                        binding.allExtensionsEmptyText.text = when {
                            totalProviders == 0 ->
                                ctx.getString(R.string.all_extensions_no_enabled_providers)
                            failedProviders > 0 && failedProviders == totalProviders ->
                                ctx.getString(R.string.all_extensions_error)
                            else -> ctx.getString(R.string.all_extensions_empty)
                        }
                    }
                }
            }

            fun renderRows() {
                if (!dialogActive) return
                val refreshedCandidates = allCandidates.map { candidate ->
                    candidate.copy(probe = GhostScanner.getProbeResult(candidate.link))
                }
                val deduped = AllExtensionsHelper.dedupeStreams(refreshedCandidates)
                val ranked = rankStreams(deduped)
                displayedStreams = ranked
                adapter.updateItems(ranked)
                updateUiState()
                ranked.forEach { stream ->
                    val link = stream.link
                    if (link.url.isBlank()) return@forEach
                    val key = streamKey(link)
                    if (!probedKeys.add(key)) return@forEach
                    val providerName = stream.providerApiName
                    GhostScanner.probeLinkAsync(link, forceRefresh = false) { result ->
                        GhostScanner.recordStreamProbeSample(
                            providerName = providerName,
                            streamRttMs = result.rttMs,
                            qualityHeight = link.quality,
                            isLive = !result.isDead && result.httpCode in 200..399,
                        )
                        runOnMainThread {
                            if (!dialogActive) return@runOnMainThread
                            renderRows()
                        }
                    }
                }
            }

            fun refreshProbes() {
                if (!dialogActive || refreshInProgress) return
                val targets = displayedStreams.filter { it.link.url.isNotBlank() }
                if (targets.isEmpty()) return
                refreshInProgress = true
                val refreshRun = ++refreshGeneration
                targets.forEach { stream ->
                    probedKeys.add(streamKey(stream.link))
                    GhostScanner.clearProbeResult(stream.link.url)
                }
                renderRows()
                var remaining = targets.size
                targets.forEach { stream ->
                    val link = stream.link
                    val providerName = stream.providerApiName
                    GhostScanner.probeLinkAsync(link, forceRefresh = true) { result ->
                        GhostScanner.recordStreamProbeSample(
                            providerName = providerName,
                            streamRttMs = result.rttMs,
                            qualityHeight = link.quality,
                            isLive = !result.isDead && result.httpCode in 200..399,
                        )
                        runOnMainThread {
                            if (!dialogActive || refreshRun != refreshGeneration) {
                                return@runOnMainThread
                            }
                            remaining -= 1
                            if (remaining <= 0) {
                                refreshInProgress = false
                            }
                            renderRows()
                        }
                    }
                }
            }

            fun startAggregation() {
                if (!dialogActive) return
                allExtensionsJob?.cancel()
                allExtensionsJob = null
                val runGeneration = ++aggregationGeneration
                aggregationRunning = true
                totalProviders = 0
                finishedProviders = 0
                failedProviders = 0
                // A retry restarts provider aggregation from scratch: drop stale candidates and
                // their cached probes so they cannot leak into the new run or block re-probing.
                val stale = allCandidates.filter { !it.isCurrentProvider }
                if (stale.isNotEmpty()) {
                    allCandidates.removeAll(stale)
                    stale.forEach { candidate ->
                        GhostScanner.clearProbeResult(candidate.link.url)
                        probedKeys.remove(streamKey(candidate.link))
                    }
                }
                renderRows()

                val job = viewModel.viewModelScope.launch(Dispatchers.IO) {
                    val requiredType = currentLoad?.type
                    val searchTitle = title
                    val candidateApis = if (requiredType == null || searchTitle.isBlank()) {
                        emptyList()
                    } else {
                        try {
                            val enabledNames = ctx.getApiSettings()
                            val scopedApis = ctx.filterProviderByPreferredMedia(false)
                                .filter { it.name in enabledNames }
                            AllExtensionsHelper.candidateProviders(
                                apis = scopedApis,
                                currentApiName = currentProviderApiName,
                                requiredType = requiredType,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            logError(t)
                            emptyList()
                        }
                    }

                    withContext(Dispatchers.Main) {
                        if (!dialogActive || runGeneration != aggregationGeneration) {
                            return@withContext
                        }
                        totalProviders = candidateApis.size
                        if (totalProviders == 0) {
                            aggregationRunning = false
                        }
                        updateUiState()
                    }
                    if (candidateApis.isEmpty()) return@launch

                    val isMetered = runCatching { ctx.isUsingMobileData() }.getOrDefault(false)
                    val providerConcurrencyLimit = AllExtensionsHelper.resolveProviderConcurrency(
                        DeviceMemoryProfile.inspect(
                            context = ctx,
                            isTv = isLayout(TV or EMULATOR),
                            isMetered = isMetered,
                        ).searchConcurrency
                    )
                    val providerSemaphore = Semaphore(providerConcurrencyLimit)
                    coroutineScope {
                        candidateApis.forEach { api ->
                            launch {
                                providerSemaphore.withPermit {
                                    ensureActive()
                                    var failed = false
                                    val acceptLinks = AtomicBoolean(true)
                                    try {
                                        // Same 7s bound as CrossProviderResolver.DEFAULT_PROVIDER_TIMEOUT_MS.
                                        val completed = withTimeoutOrNull(7_000L) {
                                            val resolved =
                                                CrossProviderResolver.resolveProviderEpisode(
                                                    api = api,
                                                    title = searchTitle,
                                                    targetYear = currentLoad?.year,
                                                    targetType = requiredType,
                                                    seasonNum = seasonNum,
                                                    episodeNum = episodeNum,
                                                    // The outer withTimeoutOrNull covers resolve + link
                                                    // generation under a single deadline.
                                                    timeoutMs = null,
                                                )
                                            if (resolved == null) return@withTimeoutOrNull true
                                            val providerHealthy =
                                                ProviderHealthHelper.isHealthy(api.name)
                                            resolved.createGenerator().generateLinks(
                                                clearCache = false,
                                                sourceTypes = LOADTYPE_INAPP,
                                                callback = { pair ->
                                                    if (!acceptLinks.get()) {
                                                        return@generateLinks
                                                    }
                                                    val link =
                                                        pair.first ?: return@generateLinks
                                                    val candidate =
                                                        AllExtensionsHelper.StreamCandidate(
                                                            link = link,
                                                            providerApiName = api.name,
                                                            providerDisplayName = api.name,
                                                            isCurrentProvider = false,
                                                            providerHealthy = providerHealthy,
                                                            probe =
                                                                GhostScanner.getProbeResult(link),
                                                        )
                                                    runOnMainThread {
                                                        if (!dialogActive ||
                                                            !acceptLinks.get() ||
                                                            runGeneration != aggregationGeneration
                                                        ) {
                                                            return@runOnMainThread
                                                        }
                                                        allCandidates.add(candidate)
                                                        renderRows()
                                                    }
                                                },
                                                subtitleCallback = { },
                                                offset = resolved.episodeIndex,
                                                isCasting = false,
                                            )
                                            true
                                        }
                                        if (completed == null) {
                                            failed = true
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (t: Throwable) {
                                        failed = true
                                        logError(t)
                                    } finally {
                                        acceptLinks.set(false)
                                    }

                                    withContext(Dispatchers.Main) {
                                        if (!dialogActive ||
                                            runGeneration != aggregationGeneration
                                        ) {
                                            return@withContext
                                        }
                                        finishedProviders += 1
                                        if (failed) failedProviders += 1
                                        updateUiState()
                                    }
                                }
                            }
                        }
                    }

                    withContext(Dispatchers.Main) {
                        if (dialogActive && runGeneration == aggregationGeneration) {
                            aggregationRunning = false
                            updateUiState()
                        }
                    }
                }
                allExtensionsJob = job
            }

            dialog.setOnDismissListener {
                dialogActive = false
                aggregationGeneration++
                refreshGeneration++
                allExtensionsJob?.cancel()
                allExtensionsJob = null
                if (allExtensionsDialog === dialog) {
                    allExtensionsDialog = null
                }
            }

            binding.allExtensionsCloseBtt.setOnClickListener {
                dialog.dismissSafe(activity)
            }
            binding.allExtensionsRefreshBtt.setOnClickListener {
                refreshProbes()
            }
            binding.allExtensionsRetryBtt.setOnClickListener {
                startAggregation()
            }
            binding.allExtensionsList.setOnItemClickListener { _, _, position, _ ->
                val stream = adapter.getItem(position)
                dialog.dismissSafe(activity)
                onStreamSelected(stream.link)
            }
            val firstQualityChipId = TargetQualitySelector.bind(
                ctx,
                binding.allExtensionsTargetQualityChips,
                currentQualityProfile,
                focusUpId = binding.allExtensionsRefreshBtt.id,
                focusDownId = binding.allExtensionsList.id,
            ) {
                viewModel.clearSortedLinksCache()
                renderRows()
                onTargetQualityChanged()
            }
            // D-pad path: header buttons -> quality chips -> stream list -> header buttons.
            if (firstQualityChipId != View.NO_ID) {
                binding.allExtensionsRefreshBtt.nextFocusDownId = firstQualityChipId
                binding.allExtensionsCloseBtt.nextFocusDownId = firstQualityChipId
                binding.allExtensionsList.nextFocusUpId = firstQualityChipId
                binding.allExtensionsRetryBtt.nextFocusUpId = firstQualityChipId
            }

            val currentLinks = viewModel.state.links.mapNotNull { it.first }
            currentLinks.forEach { link ->
                val providerName = currentProviderApiName ?: link.source
                allCandidates.add(
                    AllExtensionsHelper.StreamCandidate(
                        link = link,
                        providerApiName = providerName,
                        providerDisplayName = providerName,
                        isCurrentProvider = true,
                        providerHealthy = true,
                        probe = GhostScanner.getProbeResult(link),
                    )
                )
            }

            dialog.show()
            GlassHelper.applyDialogSurface(dialog, binding.root)
            startAggregation()
            if (displayedStreams.isNotEmpty()) {
                binding.allExtensionsList.requestFocus()
            } else {
                binding.allExtensionsRefreshBtt.requestFocus()
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    override fun showMirrorsDialogue() {
        try {
            currentSelectedSubtitles = player.getCurrentPreferredSubtitle()
            //println("CURRENT SELECTED :$currentSelectedSubtitles of $currentSubs")
            context?.let { ctx ->
                val isPlaying = player.getIsPlaying()
                player.handleEvent(CSPlayerEvent.Pause, PlayerEventSource.UI)
                val currentSubtitles = sortSubs(viewModel.state.subtitles)

                val sourceDialog = Dialog(ctx, R.style.DialogFullscreenPlayer)
                val binding =
                    PlayerSelectSourceAndSubsBinding.inflate(LayoutInflater.from(ctx), null, false)
                sourceDialog.setContentView(binding.root)
                sourceDialog.window?.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )

                fixSystemBarsPadding(binding.root)
                selectSourceDialog = sourceDialog

                sourceDialog.show()
                GlassHelper.applyDialogSurface(sourceDialog, binding.root)
                val providerList = binding.sortProviders
                val subtitleList = binding.sortSubtitles
                val subtitleOptionList = binding.sortSubtitlesOptions

                val loadFromFileFooter: TextView =
                    layoutInflater.inflate(R.layout.sort_bottom_footer_add_choice, null) as TextView

                loadFromFileFooter.text = ctx.getString(R.string.player_load_subtitles)
                loadFromFileFooter.setOnClickListener {
                    openSubPicker()
                }
                subtitleList.addFooterView(loadFromFileFooter)

                var shouldDismiss = true

                binding.subtitleSettingsBtt.setOnClickListener {
                    safe {
                        val subtitlesFragment = SubtitlesFragmentDialog2()
                        subtitlesFragment.systemBarsAddPadding = true
                        subtitlesFragment.show(this.parentFragmentManager, "SubtitleSettings")
                    }
                }

                fun dismiss() {
                    if (isPlaying) {
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                    activity?.hideSystemUI()
                }

                if (subsProvidersIsActive) {
                    val currentLoadResponse = viewModel.state.generatorState?.response

                    val loadFromOpenSubsFooter: TextView = layoutInflater.inflate(
                        R.layout.sort_bottom_footer_add_choice, null
                    ) as TextView

                    loadFromOpenSubsFooter.text =
                        ctx.getString(R.string.player_load_subtitles_online)

                    loadFromOpenSubsFooter.setOnClickListener {
                        shouldDismiss = false
                        sourceDialog.dismissSafe(activity)
                        selectSourceDialog = null
                        openOnlineSubPicker(it.context, currentLoadResponse) {
                            dismiss()
                        }
                    }
                    subtitleList.addFooterView(loadFromOpenSubsFooter)

                    // subs from 1 button here
                    val metadata = getMetaData()
                    val queryName = metadata.name ?: currentLoadResponse?.name
                    if (queryName != null) {
                        val currentLanguageTagIETF: String = getAutoSelectLanguageTagIETF()
                        val loadFromFirstSubsFooter: TextView = layoutInflater.inflate(
                            R.layout.sort_bottom_footer_add_choice, null
                        ) as TextView

                        loadFromFirstSubsFooter.text =
                            ctx.getString(R.string.player_load_one_subtitle_online)

                        loadFromFirstSubsFooter.setOnClickListener {
                            sourceDialog.dismissSafe(activity)
                            selectSourceDialog = null
                            showToast(R.string.loading)
                            addFirstSub(
                                SubtitleSearch(
                                    query = queryName,
                                    imdbId = currentLoadResponse?.getImdbId(),
                                    tmdbId = currentLoadResponse?.getTMDbId()?.toIntOrNull(),
                                    malId = currentLoadResponse?.getMalId()?.toIntOrNull(),
                                    aniListId = currentLoadResponse?.getAniListId()?.toIntOrNull(),
                                    epNumber = metadata.episode,
                                    seasonNumber = metadata.season,
                                    lang = currentLanguageTagIETF.ifBlank { null },
                                    year = viewModel.currentSubtitleYear.value
                                )
                            )
                        }
                        subtitleList.addFooterView(loadFromFirstSubsFooter)
                    }
                }

                var sourceIndex = 0
                var startSource = 0
                // Filtered and sorted links
                var currentHiddenFooter: View? = null
                var filteredLinks: List<DisplayLink> = emptyList()
                var pendingSourceRefreshRunnable: Runnable? = null
                var sourceRefreshGeneration = 0L
                var sourceRefreshInProgress = false
                var triggerSourceRefresh: (() -> Unit)? = null

                binding.sourceRefreshBtt.setOnClickListener {
                    triggerSourceRefresh?.invoke()
                }

                fun refreshLinks(qualityProfile: Int) {
                    pendingSourceRefreshRunnable?.let { providerList.removeCallbacks(it) }
                    pendingSourceRefreshRunnable = null
                    val refreshGeneration = ++sourceRefreshGeneration
                    sourceRefreshInProgress = false
                    triggerSourceRefresh = null
                    binding.sourceRefreshProgress.isVisible = false
                    binding.sourceRefreshBtt.isVisible = true
                    val currentLinkUsed = currentSelectedLink
                    // Always display current linkFooter
                    val sortedLinks = viewModel.state.sortLinks(qualityProfile)

                    filteredLinks =
                        sortedLinks.filter { it.shouldUseLink || it.link == currentLinkUsed }

                    if (sortedLinks.isEmpty()) {
                        sourceDialog.findViewById<LinearLayout>(R.id.sort_sources_holder)?.isGone =
                            true
                    } else {
                        startSource = filteredLinks.indexOfFirst { it.link == currentLinkUsed }
                        sourceIndex = startSource

                        val sourcesAdapter = PlayerSourceAdapter(ctx)

                        fun updateSourceItems() {
                            if (!sourceDialog.isShowing) return
                            sourcesAdapter.updateItems(filteredLinks.map { it.link })
                            providerList.setItemChecked(sourceIndex, true)
                        }

                        fun scheduleSourceItemsUpdate() {
                            if (pendingSourceRefreshRunnable != null) return
                            val runnable = Runnable {
                                pendingSourceRefreshRunnable = null
                                updateSourceItems()
                            }
                            pendingSourceRefreshRunnable = runnable
                            providerList.postDelayed(runnable, 120L)
                        }

                        fun probeSourceLink(
                            extractorLink: ExtractorLink,
                            forceRefresh: Boolean,
                            onComplete: (() -> Unit)? = null,
                        ) {
                            val apiName = (viewModel.generator as? RepoLinkGenerator)?.page?.apiName
                                ?: extractorLink.source
                            com.lagradost.cloudstream3.network.GhostScanner.probeLinkAsync(
                                extractorLink,
                                forceRefresh = forceRefresh,
                            ) { probeResult ->
                                if (sourceRefreshGeneration != refreshGeneration) return@probeLinkAsync
                                com.lagradost.cloudstream3.network.GhostScanner.recordStreamProbeSample(
                                    providerName = apiName,
                                    streamRttMs = probeResult.rttMs,
                                    qualityHeight = extractorLink.quality,
                                    isLive = !probeResult.isDead && probeResult.httpCode in 200..399
                                )
                                viewModel.clearSortedLinksCache()
                                runOnMainThread {
                                    if (sourceRefreshGeneration != refreshGeneration) {
                                        return@runOnMainThread
                                    }
                                    scheduleSourceItemsUpdate()
                                    onComplete?.invoke()
                                }
                            }
                        }

                        sourcesAdapter.updateItems(filteredLinks.map { it.link })

                        // Dispatch background probes for any unprobed links and refresh live
                        filteredLinks.forEach { displayLink ->
                            displayLink.link.first?.let { extractorLink ->
                                if (com.lagradost.cloudstream3.network.GhostScanner.getProbeResult(extractorLink) == null) {
                                    probeSourceLink(extractorLink, forceRefresh = false)
                                }
                            }
                        }

                        triggerSourceRefresh = {
                            if (!sourceRefreshInProgress) {
                                val targets = filteredLinks
                                    .mapNotNull { it.link.first }
                                    .filter { it.url.isNotBlank() }
                                if (targets.isNotEmpty()) {
                                    sourceRefreshInProgress = true
                                    binding.sourceRefreshBtt.isVisible = false
                                    binding.sourceRefreshProgress.isVisible = true

                                    // Clear the visible latency pills so every row shows its
                                    // probing state, then re-probe each listed source fresh.
                                    targets.forEach { extractorLink ->
                                        com.lagradost.cloudstream3.network.GhostScanner
                                            .clearProbeResult(extractorLink.url)
                                    }
                                    viewModel.clearSortedLinksCache()
                                    updateSourceItems()
                                    var remaining = targets.size
                                    targets.forEach { extractorLink ->
                                        probeSourceLink(extractorLink, forceRefresh = true) {
                                            remaining -= 1
                                            if (remaining <= 0) {
                                                sourceRefreshInProgress = false
                                                binding.sourceRefreshProgress.isVisible = false
                                                binding.sourceRefreshBtt.isVisible = true
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        providerList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                        providerList.adapter = sourcesAdapter
                        providerList.setSelection(sourceIndex)
                        providerList.setItemChecked(sourceIndex, true)

                        providerList.setOnItemClickListener { _, _, which, _ ->
                            sourceIndex = which
                            providerList.setItemChecked(which, true)
                        }

                        providerList.setOnItemLongClickListener { _, _, position, _ ->
                            filteredLinks.getOrNull(position)?.link?.first?.url?.let {
                                clipboardHelper(
                                    txt(R.string.video_source),
                                    it
                                )
                            }
                            true
                        }

                        val hiddenLinks = sortedLinks.size - filteredLinks.size
                        providerList.removeFooterView(currentHiddenFooter)

                        if (hiddenLinks > 0) {
                            val hiddenLinksFooter: TextView = layoutInflater.inflate(
                                R.layout.sort_bottom_footer_add_choice, null
                            ) as TextView

                            providerList.addFooterView(hiddenLinksFooter, null, false)
                            currentHiddenFooter = hiddenLinksFooter

                            val hiddenLinksText =
                                ctx.resources.getQuantityString(R.plurals.links_hidden, hiddenLinks)
                                    .format(hiddenLinks)
                            hiddenLinksFooter.text = hiddenLinksText
                            hiddenLinksFooter.setCompoundDrawables(null, null, null, null)
                            hiddenLinksFooter.setTypeface(null, Typeface.ITALIC)
                        }
                    }
                }

                refreshLinks(currentQualityProfile)

                fun bindTargetQualityChips() {
                    TargetQualitySelector.bind(
                        ctx,
                        binding.targetQualityChips,
                        currentQualityProfile,
                        focusUpId = binding.profilesClickSettings.id,
                        focusDownId = binding.sortProviders.id,
                    ) {
                        viewModel.clearSortedLinksCache()
                        refreshLinks(currentQualityProfile)
                    }
                }
                bindTargetQualityChips()

                binding.allExtensionsBtt.setOnClickListener {
                    showAllExtensionsDialog(
                        ctx = ctx,
                        onTargetQualityChanged = {
                            bindTargetQualityChips()
                            refreshLinks(currentQualityProfile)
                        },
                        onStreamSelected = { link ->
                            loadLink(Pair(link, null), true)
                            sourceDialog.dismissSafe(activity)
                            selectSourceDialog = null
                        },
                    )
                }

                sourceDialog.setOnDismissListener {
                    pendingSourceRefreshRunnable?.let { providerList.removeCallbacks(it) }
                    pendingSourceRefreshRunnable = null
                    if (shouldDismiss) dismiss()
                    selectSourceDialog = null
                }

                val subsArrayAdapter =
                    ArrayAdapter<Spanned>(ctx, R.layout.sort_bottom_single_choice)
                subsArrayAdapter.add(ctx.getString(R.string.no_subtitles).html())

                val unknownGroupName = ctx.getString(R.string.subtitles_group_unknown)
                val subtitlesWithGroup = currentSubtitles.map { sub ->
                    (fromTagToLanguageName(sub.getIETF_tag())?.takeIf { it.isNotBlank() }
                        ?: unknownGroupName) to sub
                }

                val subtitlesGrouped =
                    subtitlesWithGroup.groupBy({ it.first }, { it.second }).map { (key, value) ->
                        key to sortSubs(value)
                    }.sortedWith(compareBy<Pair<String, List<SubtitleData>>> { it.first == unknownGroupName }.thenBy { it.first })
                        .toMap()
                val subtitlesGroupedList = subtitlesGrouped.entries.toList()

                val subtitles = subtitlesGrouped.map { it.key.html() }

                val selectedGroup =
                    subtitlesWithGroup.firstOrNull { it.second == currentSelectedSubtitles }?.first

                val subtitleGroupIndexStart =
                    subtitlesGrouped.keys.indexOf(selectedGroup) + 1
                var subtitleGroupIndex = subtitleGroupIndexStart

                val subtitleOptionIndexStart =
                    subtitlesGrouped[selectedGroup]?.indexOfFirst { it == currentSelectedSubtitles }
                        ?: 0
                var subtitleOptionIndex = subtitleOptionIndexStart

                subsArrayAdapter.addAll(subtitles)

                subtitleList.adapter = subsArrayAdapter
                subtitleList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                subtitleList.setSelection(subtitleGroupIndex)
                subtitleList.setItemChecked(subtitleGroupIndex, true)

                val subsOptionsArrayAdapter =
                    ArrayAdapter<Spanned>(ctx, R.layout.sort_bottom_single_choice)

                subtitleOptionList.adapter = subsOptionsArrayAdapter
                subtitleOptionList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                fun updateSubtitleOptionList() {
                    subsOptionsArrayAdapter.clear()

                    val groupSubtitles = subtitlesGroupedList.getOrNull(subtitleGroupIndex - 1)?.value

                    val uniqueLabels = groupSubtitles?.let { buildUniqueSubtitleLabels(it) } ?: emptyList()

                    val subtitleOptions =
                        groupSubtitles?.mapIndexed { idx, subtitle ->
                            val label = uniqueLabels.getOrElse(idx) { subtitle.originalName }
                            label.html().ifBlank {
                                when (subtitle.origin) {
                                    SubtitleOrigin.URL -> txt(R.string.subtitles_from_online)
                                    SubtitleOrigin.DOWNLOADED_FILE -> txt(R.string.downloaded)
                                    SubtitleOrigin.EMBEDDED_IN_VIDEO -> txt(R.string.subtitles_from_embedded)
                                }.asString(ctx).toSpanned()
                            }
                        } ?: emptyList()

                    // Show nothing if there is nothing to select
                    val shouldHide = subtitleOptions.size < 2
                    subtitleOptionList.isGone = shouldHide // Make it easier to click
                    if (shouldHide) return

                    subsOptionsArrayAdapter.addAll(subtitleOptions)

                    subtitleOptionList.setSelection(subtitleOptionIndex)
                    subtitleOptionList.setItemChecked(subtitleOptionIndex, true)
                }

                updateSubtitleOptionList()

                subtitleList.setOnItemClickListener { _, _, which, _ ->
                    if (which > subtitlesGrouped.size) {
                        // Since android TV is funky the setOnItemClickListener will be triggered
                        // instead of setOnClickListener when selecting. To override this we programmatically
                        // click the view when selecting an item outside the list.
                        val adapter = subtitleList.adapter
                        if (adapter != null && which in 0 until adapter.count) {
                            val visibleIndex = which - subtitleList.firstVisiblePosition
                            val child = if (visibleIndex in 0 until subtitleList.childCount) {
                                subtitleList.getChildAt(visibleIndex)
                            } else {
                                adapter.getView(which, null, subtitleList)
                            }
                            child?.performClick()
                        }
                    } else {
                        if (subtitleGroupIndex != which) {
                            subtitleGroupIndex = which
                            subtitleOptionIndex =
                                if (subtitleGroupIndex == subtitleGroupIndexStart) {
                                    subtitleOptionIndexStart
                                } else {
                                    0
                                }
                        }
                        subtitleList.setItemChecked(which, true)
                        updateSubtitleOptionList()
                    }
                }

                subtitleOptionList.setOnItemClickListener { _, _, which, _ ->
                    val groupSize = subtitlesGroupedList.getOrNull(subtitleGroupIndex - 1)?.value?.size ?: -1
                    if (which >= groupSize) {
                        val adapter = subtitleOptionList.adapter
                        if (adapter != null && which in 0 until adapter.count) {
                            val visibleIndex = which - subtitleOptionList.firstVisiblePosition
                            val child = if (visibleIndex in 0 until subtitleOptionList.childCount) {
                                subtitleOptionList.getChildAt(visibleIndex)
                            } else {
                                adapter.getView(which, null, subtitleOptionList)
                            }
                            child?.performClick()
                        }
                    } else {
                        subtitleOptionIndex = which
                        subtitleOptionList.setItemChecked(which, true)
                    }
                }

                binding.cancelBtt.setOnClickListener {
                    sourceDialog.dismissSafe(activity)
                    this.selectSourceDialog = null
                }

                fun setProfileName(profile: Int) {
                    binding.sourceSettingsBtt.setText(
                        QualityDataHelper.getProfileName(
                            profile
                        )
                    )
                }
                setProfileName(currentQualityProfile)

                binding.profilesClickSettings.setOnClickListener {
                    val activity = activity ?: return@setOnClickListener
                    val dialog = QualityProfileDialog(
                        activity,
                        R.style.DialogFullscreenPlayer,
                        viewModel.state.links.mapNotNull {
                            it.first?.let { extractorLink ->
                                LinkSource(
                                    extractorLink
                                )
                            }
                        },
                        currentQualityProfile
                    ) { profile ->
                        currentQualityProfile = profile.id
                        setProfileName(profile.id)
                    }

                    dialog.setOnDismissListener {
                        viewModel.state.clearSortedLinksCache()
                        refreshLinks(currentQualityProfile)
                        bindTargetQualityChips()
                    }

                    dialog.show()
                }

                binding.subtitlesEncodingFormat.apply {
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                    val prefNames = ctx.resources.getStringArray(R.array.subtitles_encoding_list)
                    val prefValues = ctx.resources.getStringArray(R.array.subtitles_encoding_values)

                    val value = settingsManager.getString(
                        ctx.getString(R.string.subtitles_encoding_key), null
                    )
                    val index = prefValues.indexOf(value)
                    text = prefNames[if (index == -1) 0 else index]
                }

                binding.subtitlesEncodingFormat.setOnClickListener {
                    val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)

                    val prefNames = ctx.resources.getStringArray(R.array.subtitles_encoding_list)
                    val prefValues = ctx.resources.getStringArray(R.array.subtitles_encoding_values)

                    val currentPrefMedia = settingsManager.getString(
                        ctx.getString(R.string.subtitles_encoding_key), null
                    )

                    shouldDismiss = false
                    sourceDialog.dismissSafe(activity)
                    selectSourceDialog = null

                    val index = prefValues.indexOf(currentPrefMedia)
                    var dialogDismissed = false
                    val dismissOnce = {
                        if (!dialogDismissed) {
                            dialogDismissed = true
                            dismiss()
                        }
                    }
                    activity?.showDialog(
                        prefNames.toList(),
                        if (index == -1) 0 else index,
                        ctx.getString(R.string.subtitles_encoding),
                        true,
                        dismissOnce) {
                        settingsManager.edit {
                            putString(
                                ctx.getString(R.string.subtitles_encoding_key), prefValues[it]
                            )
                        }
                        updateForcedEncoding(ctx)
                        dismissOnce()
                        player.seekTime(-1) // to update subtitles, a dirty trick
                    }
                }

                binding.applyBtt.setOnClickListener {
                    var init = sourceIndex != startSource
                    if (subtitleGroupIndex != subtitleGroupIndexStart || subtitleOptionIndex != subtitleOptionIndexStart) {
                        init = init or if (subtitleGroupIndex <= 0) {
                            noSubtitles()
                        } else {
                            subtitlesGroupedList.getOrNull(subtitleGroupIndex - 1)?.value?.getOrNull(
                                subtitleOptionIndex
                            )?.let {
                                setSubtitles(it, true)
                            } ?: false
                        }
                    }
                    if (init) {
                        filteredLinks.getOrNull(sourceIndex)?.let {
                            loadLink(it.link, true)
                        }
                    }
                    sourceDialog.dismissSafe(activity)
                    selectSourceDialog = null
                }
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    @SuppressLint("ResourceType")
    override fun showTracksDialogue() {
        try {
            //println("CURRENT SELECTED :$currentSelectedSubtitles of $currentSubs")
            context?.let { ctx ->
                val tracks = player.getVideoTracks()

                val isPlaying = player.getIsPlaying()
                player.handleEvent(CSPlayerEvent.Pause)

                val currentVideoTracks = tracks.allVideoTracks.sortedBy {
                    it.height?.times(-1)
                }
                val currentAudioTracks = tracks.allAudioTracks
                val binding: PlayerSelectTracksBinding =
                    PlayerSelectTracksBinding.inflate(LayoutInflater.from(ctx), null, false)
                val trackDialog = Dialog(ctx, R.style.DialogFullscreenPlayer)
                this.selectTrackDialog = trackDialog
                trackDialog.setContentView(binding.root)
                trackDialog.show()
                GlassHelper.applyDialogSurface(trackDialog, binding.root)

                fixSystemBarsPadding(binding.root)

                // selectTracksDialog = tracksDialog

                val videosList = binding.videoTracksList
                val audioList = binding.audioTracksList

                binding.videoTracksHolder.isVisible = currentVideoTracks.isNotEmpty()
                binding.audioTracksHolder.isVisible = true

                fun dismiss() {
                    if (isPlaying) {
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                    activity?.hideSystemUI()
                }

                val videosArrayAdapter =
                    ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)

                videosArrayAdapter.addAll(currentVideoTracks.mapIndexed { index, format ->
                    format.label
                        ?: (if (format.height == NO_VALUE || format.width == NO_VALUE) index else "${format.width}x${format.height}").toString()
                })

                videosList.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                videosList.adapter = videosArrayAdapter

                // Sometimes the data is not the same because some data gets resolved at different stages i think
                var videoIndex = currentVideoTracks.indexOf(tracks.currentVideoTrack).takeIf {
                    it != -1
                } ?: currentVideoTracks.indexOfFirst {
                    tracks.currentVideoTrack?.id == it.id
                }

                videosList.setSelection(videoIndex)
                videosList.setItemChecked(videoIndex, true)

                videosList.setOnItemClickListener { _, _, which, _ ->
                    videoIndex = which
                    videosList.setItemChecked(which, true)
                }

                trackDialog.setOnDismissListener {
                    dismiss()
                    if (this.selectTrackDialog === trackDialog) {
                        this.selectTrackDialog = null
                    }
                }

                var audioIndexStart = currentAudioTracks.indexOfFirst { track ->
                    track.id == tracks.currentAudioTrack?.id &&
                            track.formatIndex == tracks.currentAudioTrack?.formatIndex &&
                            track.groupIndex == tracks.currentAudioTrack?.groupIndex
                }.coerceAtLeast(0)

                val audioArrayAdapter =
                    ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)

                if (currentAudioTracks.isEmpty()) {
                    audioArrayAdapter.add(ctx.getString(R.string.audio_tracks))
                } else {
                    audioArrayAdapter.addAll(
                        currentAudioTracks.mapIndexed { _, track ->

                            val language = (
                                    track.language?.trim()?.let { raw ->
                                        fromTagToLanguageName(raw)
                                            ?: fromTagToLanguageName(
                                                raw.replace('_', '-').substringBefore('-').lowercase()
                                            )
                                            ?: raw
                                    }
                                        ?: track.label
                                        ?: "Audio"
                                    ).replaceFirstChar { it.uppercaseChar() }

                            val codec = PlayerMediaFormatters.audioCodecName(track.sampleMimeType)
                            val channels = PlayerMediaFormatters.audioChannelLabel(track.channelCount)

                            listOfNotNull(
                                language.takeIf { it.isNotBlank() }
                                    ?.replaceFirstChar { it.uppercaseChar() },
                                channels.takeIf { it.isNotBlank() },
                                codec.takeIf { it.isNotBlank() }?.uppercase()
                            ).joinToString(" • ")

                        }
                    )
                }

                audioList.adapter = audioArrayAdapter
                audioList.choiceMode = AbsListView.CHOICE_MODE_SINGLE

                audioList.setSelection(audioIndexStart)
                audioList.setItemChecked(audioIndexStart, true)

                audioList.setOnItemClickListener { _, _, which, _ ->
                    audioIndexStart = which
                    audioList.setItemChecked(which, true)
                }

                // Volume Boost controls (works seamlessly on TV remote D-pad and mobile touch)
                var selectedBoost = playerHostView?.getVolumeBoost() ?: 1.0f
                val boostButtons = listOf(
                    1.0f to binding.boost100Btt,
                    1.25f to binding.boost125Btt,
                    1.50f to binding.boost150Btt,
                    2.00f to binding.boost200Btt
                )

                fun syncBoostButtons() {
                    boostButtons.forEach { (factor, btn) ->
                        val isActive = kotlin.math.abs(selectedBoost - factor) < 0.05f
                        val styleAttr = if (isActive) R.style.WhiteButton else R.style.BlackButton
                        ctx.withStyledAttributes(
                            styleAttr,
                            intArrayOf(
                                com.google.android.material.R.attr.backgroundTint,
                                android.R.attr.textColor
                            )
                        ) {
                            btn.backgroundTintList = getColorStateList(0)
                            getColorStateList(1)?.let { btn.setTextColor(it) }
                        }
                    }
                }

                syncBoostButtons()

                boostButtons.forEach { (factor, btn) ->
                    btn.setOnClickListener {
                        selectedBoost = factor
                        playerHostView?.setVolumeBoost(factor)
                        syncBoostButtons()
                    }
                }

                binding.cancelBtt.setOnClickListener {
                    trackDialog.dismissSafe(activity)
                    this.selectTrackDialog = null
                }

                binding.applyBtt.setOnClickListener {
                    playerHostView?.setVolumeBoost(selectedBoost)
                    val currentTrack = currentAudioTracks.getOrNull(audioIndexStart)
                    player.setPreferredAudioTrack(
                        currentTrack?.language,
                        currentTrack?.id,
                        currentTrack?.formatIndex,
                        currentTrack?.groupIndex,
                    )

                    val currentVideo = currentVideoTracks.getOrNull(videoIndex)
                    val width = currentVideo?.width ?: NO_VALUE
                    val height = currentVideo?.height ?: NO_VALUE
                    if (width != NO_VALUE && height != NO_VALUE) {
                        player.setMaxVideoSize(width, height, currentVideo?.id)
                    }
                    trackDialog.dismissSafe(activity)
                    this.selectTrackDialog = null
                }
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    override fun playerError(exception: Throwable) {
        val deviceSideError = PlaybackErrorClassifier.isDeviceSideError(exception)
        if (!deviceSideError) {
            currentSelectedLink?.let { link ->
                viewModel.modifyState { this.addError(link) }
                link.first?.let { extractorLink ->
                    val url = extractorLink.url
                    com.lagradost.cloudstream3.network.GhostScanner.putProbeResult(
                        extractorLink,
                        com.lagradost.cloudstream3.network.StreamProbeResult(
                            url = url,
                            rttMs = 1500L,
                            httpCode = 500,
                            isDead = true, // Playback error occurred - mark link dead for session
                            failurePenalty = com.lagradost.cloudstream3.network.GhostScanner.HTTP_FAILURE_PENALTY,
                            score = -100_000
                        )
                    )
                }
            }

            // Penalize provider health on actual playback failure only. Decoder, audio-sink and
            // DRM errors are device-side and must not blacklist a healthy mirror or provider.
            val apiName = (viewModel.generator as? RepoLinkGenerator)?.page?.apiName
                ?: currentSelectedLink?.first?.source
            if (!apiName.isNullOrBlank()) {
                com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(apiName, success = false, isPlayback = true)
                com.lagradost.cloudstream3.network.GhostScanner.recordPlaybackTelemetry(
                    providerName = apiName,
                    ttffMs = 15_000L,
                    resolvedHeight = 0,
                    success = false,
                )
            }
        }

        val rawUrl = currentSelectedLink?.let { it.first?.url ?: it.second?.uri?.toString() }
        val currentUrl = if (rawUrl == null) "unknown" else PlayerLogRedaction.redactUrl(rawUrl)
        val headers = PlayerLogRedaction.headerNames(currentSelectedLink?.first?.headers)
        val referer = PlayerLogRedaction.redactUrl(currentSelectedLink?.first?.referer)
        val linkInfo = currentSelectedLink?.let { pair ->
            val link = pair.first
            if (link != null) {
                PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)
            } else {
                PlayerLogRedaction.describeLink("uri", pair.second?.name, null)
            }
        } ?: "none"
        Log.e(
            TAG,
            "playerError: link=$linkInfo, deviceSide=$deviceSideError, " +
                    "type=${exception::class.qualifiedName}, " +
                    "message=${exception.message?.take(256)}, url=$currentUrl, " +
                    "headerNames=$headers, referer=$referer, " +
                    "position=${player.getPosition() ?: "unknown"}, " +
                    "duration=${player.getDuration() ?: "unknown"}, " +
                    "isPlaying=${player.getIsPlaying()}", exception
        )

        if (retryExpiredLiveChannel(exception)) return

        if (hasNextMirror()) {
            // Seamless automatic fallback to next mirror on hard playback error
            val next = getNextLink()
            val formatted = next?.let {
                com.lagradost.cloudstream3.network.GhostScanner.formatExtractorLink(it.link.first, it.link.second)
            }
            val notice = if (formatted != null) {
                context?.getString(R.string.player_switched_mirror, formatted)
                    ?: "Source error — switching to next mirror..."
            } else {
                "Source error — switching to next mirror..."
            }
            showToast(notice, Toast.LENGTH_SHORT)
            nextMirror()
            return
        }

        viewModel.forceClearCache = true
        super.playerError(exception)
    }

    /**
     * Retries the current live channel when its link expired. Returns true when a
     * retry was scheduled, so the caller must not surface the player error.
     */
    private fun retryExpiredLiveChannel(exception: Throwable): Boolean {
        val liveMeta = currentMeta as? ResultEpisode
        if (liveMeta?.tvType?.isLiveStream() != true) return false
        if (!isLiveExpiryError(exception)) return false
        if (hasNextMirror()) return false
        if (liveRetryCount >= MAX_LIVE_RETRIES) return false

        // The first retry re-extracts from the stored provider data; the second one
        // reloads the channel page to get a fresh provider reference.
        val usePageFallback = liveRetryCount > 0
        liveRetryCount++
        notifyLiveRetry(exception)
        releasePlayer()
        viewModel.reloadLiveChannel(usePageFallback)
        return true
    }

    /**
     * Keeps the standard playback error diagnostics visible (error name and code, e.g.
     * 2004) while an automatic live retry runs, followed by the reconnecting notice.
     * Both are shown in a single toast because [showToast] cancels the previous one.
     */
    private fun notifyLiveRetry(exception: Throwable) {
        val error = playerHostView?.playerErrorMessage(exception)
        val reconnect = context?.getString(R.string.reconnecting_live)
        val message = listOfNotNull(error, reconnect).joinToString("\n")
        if (message.isNotBlank()) {
            showToast(message, Toast.LENGTH_LONG)
        }
    }

    /**
     * Errors typically produced by an expired signed live URL or by a DRM
     * authorization that is no longer valid.
     */
    private fun isLiveExpiryError(exception: Throwable): Boolean {
        val playbackException = exception as? PlaybackException ?: return false
        return when (playbackException.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_REMOTE_ERROR,
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> true

            else -> {
                val message = playbackException.message?.lowercase().orEmpty()
                "403" in message || "410" in message ||
                        "expired" in message || "forbidden" in message
            }
        }
    }

    private var isFailingOver = false
    private var failoverJob: kotlinx.coroutines.Job? = null
    private val attemptedFailoverApis = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var failoverAttemptCount = 0
    private var allExtensionsDialog: Dialog? = null
    private var allExtensionsJob: Job? = null

    private fun terminateNoLinks() {
        viewModel.forceClearCache = true
        isFailingOver = false
        attemptedFailoverApis.clear()
        failoverAttemptCount = 0
        val hiddenLinks = viewModel.state.sortLinks(currentQualityProfile).count { !it.shouldUseLink }

        context?.let { ctx ->
            // Display that there are hidden links to the user.
            if (hiddenLinks > 0) {
                val noLinksString = ctx.getString(R.string.no_links_found_toast)
                val hiddenString =
                    ctx.resources.getQuantityString(R.plurals.links_hidden, hiddenLinks)
                        .format(hiddenLinks)
                val toastText = "$noLinksString\n($hiddenString)"
                showToast(toastText, Toast.LENGTH_SHORT)
            } else {
                showToast(R.string.no_links_found_toast, Toast.LENGTH_SHORT)
            }
        }

        activity?.popCurrentPage()
    }

    private fun attemptCrossProviderFailover(movieName: String, currentLoad: LoadResponse) {
        val curApiName = currentLoad.apiName
        showToast("No links on $curApiName. Searching alternative sources...", Toast.LENGTH_SHORT)

        failoverJob?.cancel()
        failoverJob = viewModel.viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val sourceLang = getApiFromNameNull(curApiName)?.lang?.lowercase()
            val candidateApis: List<com.lagradost.cloudstream3.MainAPI> = try {
                com.lagradost.cloudstream3.APIHolder.apis.withLock {
                    com.lagradost.cloudstream3.APIHolder.apis.filter { api ->
                        api.name != curApiName &&
                        api.name !in attemptedFailoverApis &&
                        api.supportedTypes.contains(currentLoad.type) &&
                        com.lagradost.cloudstream3.utils.ProviderHealthHelper.isHealthy(api.name)
                    }.sortedWith(
                        compareByDescending<com.lagradost.cloudstream3.MainAPI> { api ->
                            val apiLang = api.lang.lowercase()
                            sourceLang != null && (apiLang == sourceLang || apiLang == "en" || apiLang == "hi")
                        }.thenByDescending { api ->
                            com.lagradost.cloudstream3.network.GhostScanner.computePlaybackReadinessScore(api.name)
                        }
                    ).take(8)
                }
            } catch (_: Throwable) {
                emptyList()
            }

            if (candidateApis.isEmpty()) {
                runOnMainThread {
                    isFailingOver = false
                    if (!isAdded || view == null) return@runOnMainThread
                    terminateNoLinks()
                }
                return@launch
            }

            val targetYear = PlayerTitleMatcher.extractYear(movieName, currentLoad.year)
            val curMeta = viewModel.state.generatorState?.meta as? ResultEpisode
            val curEpNum = curMeta?.episode
            val curSeasonNum = curMeta?.season ?: curMeta?.seasonIndex

            var resolvedGenerator: RepoLinkGenerator? = null
            var resolvedApiName: String? = null
            var resolvedMovieTitle: String? = null
            var targetIndex = 0

            data class FailoverMatch(
                val generator: RepoLinkGenerator,
                val apiName: String,
                val movieTitle: String,
                val episodeIndex: Int,
            )

            val winnerLock = Any()
            var winner: FailoverMatch? = null
            val failoverSemaphore = kotlinx.coroutines.sync.Semaphore(3)
            kotlinx.coroutines.coroutineScope {
                val raceScope = this
                candidateApis.map { api ->
                    raceScope.launch {
                        failoverSemaphore.withPermit {
                            if (synchronized(winnerLock) { winner != null }) return@withPermit
                            val resolved = CrossProviderResolver.resolveProviderEpisode(
                                api = api,
                                title = movieName,
                                targetYear = targetYear,
                                targetType = currentLoad.type,
                                seasonNum = curSeasonNum,
                                episodeNum = curEpNum,
                            )
                            if (resolved != null) {
                                val match = FailoverMatch(
                                    generator = resolved.createGenerator(),
                                    apiName = resolved.api.name,
                                    movieTitle = resolved.matchedTitle,
                                    episodeIndex = resolved.episodeIndex,
                                )
                                val won = synchronized(winnerLock) {
                                    if (winner == null) {
                                        winner = match
                                        true
                                    } else {
                                        false
                                    }
                                }
                                if (won) {
                                    raceScope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
                                }
                            }
                        }
                    }
                }.forEach { job ->
                    try {
                        job.join()
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        if (synchronized(winnerLock) { winner == null }) throw c
                    } catch (t: Throwable) {
                        logError(t)
                    }
                }
            }

            winner?.let {
                resolvedGenerator = it.generator
                resolvedApiName = it.apiName
                resolvedMovieTitle = it.movieTitle
                targetIndex = it.episodeIndex
            }

            runOnMainThread {
                isFailingOver = false
                if (!isAdded || view == null) return@runOnMainThread
                if (resolvedGenerator != null && resolvedApiName != null) {
                    showToast("Switched to $resolvedApiName: ${resolvedMovieTitle ?: movieName}", Toast.LENGTH_SHORT)
                    isPlayerActive.set(false)
                    viewModel.attachGenerator(resolvedGenerator, targetIndex)
                    viewModel.loadLinks(preserveSubtitles = true)
                } else {
                    showToast("No verified source found for \"$movieName\"", Toast.LENGTH_SHORT)
                    terminateNoLinks()
                }
            }
        }
    }

    private fun noLinksFound() {
        viewModel.forceClearCache = true
        val currentLoad = viewModel.state.generatorState?.response
        val currentApi = currentLoad?.apiName

        val failoverEnabled = context?.let { ctx ->
            PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean("cross_provider_failover_key", true)
        } ?: true

        val movieName = currentLoad?.name
        currentApi?.let { attemptedFailoverApis.add(it) }
        if (failoverEnabled && !isFailingOver && !movieName.isNullOrBlank() && failoverAttemptCount < 2) {
            isFailingOver = true
            failoverAttemptCount++
            attemptCrossProviderFailover(movieName, currentLoad)
            return
        }

        terminateNoLinks()
    }

    private fun checkForSeamlessQualityUpgrade() {
        if (hasUpgradedQuality) return
        val currentLink = currentSelectedLink?.first ?: return
        val currentQuality = currentLink.quality
        if (currentQuality >= Qualities.P1080.value) return

        val livePos = player.getPosition() ?: 0L
        if (livePos > 12_000L) return

        val sortedLinks = viewModel.state.sortLinks(currentQualityProfile)
        val betterLink = sortedLinks.firstOrNull { candidate ->
            val ext = candidate.link.first ?: return@firstOrNull false
            candidate.shouldUseLink &&
                !com.lagradost.cloudstream3.network.GhostScanner.isDead(ext) &&
                ext.quality >= Qualities.P1080.value &&
                ext.quality > currentQuality
        }?.link

        if (betterLink != null) {
            hasUpgradedQuality = true
            Log.i("GeneratorPlayer", "Seamlessly upgrading playback quality from ${currentQuality}p to ${betterLink.first?.quality}p")
            loadLink(betterLink, true)
            activity?.let { act ->
                CommonActivity.showToast(
                    act,
                    "Upgraded to ${Qualities.getStringByInt(betterLink.first?.quality)} HD",
                    Toast.LENGTH_SHORT
                )
            }
        }
    }

    private fun startPlayer() {
        // We don't want double load when you skip loading
        if (isPlayerActive.get()) {
            return
        }

        val links = viewModel.state.sortLinks(currentQualityProfile)

        val firstAvailableLink = links.firstOrNull { it.shouldUseLink && !com.lagradost.cloudstream3.network.GhostScanner.isDead(it.link.first) }?.link
            ?: links.firstOrNull { it.shouldUseLink }?.link
            ?: links.firstOrNull { !viewModel.state.erroredLinks.contains(it.link) }?.link
            ?: links.firstOrNull()?.link
        if (firstAvailableLink == null) {
            if (viewModel.state.loading is Resource.Loading) {
                return
            }
            noLinksFound()
            return
        }
        // Atomic operation to prevent double loading
        if (!isPlayerActive.compareAndSet(false, true)) {
            return
        }

        val preferredSource = nextEpisodeSelection?.source
        val preferredLink = findEpisodeSource(links.map { it.link }, preferredSource)
        if (preferredSource != null &&
            preferredLink == null &&
            viewModel.state.loading is Resource.Loading
        ) {
            isPlayerActive.set(false)
            return
        }

        nextEpisodeSelection = nextEpisodeSelection?.copy(source = null)
        loadLink(preferredLink ?: firstAvailableLink, false)
        showPlayerMetadata()
    }

    private fun showPlayerMetadata() {
        val overlay = playerBinding?.playerMetadataScrim ?: return

        val titleView = overlay.findViewById<TextView>(R.id.player_movie_title)
        val logoView = overlay.findViewById<ImageView>(R.id.player_movie_logo)
        val metaView = overlay.findViewById<TextView>(R.id.player_movie_meta)
        val descView = overlay.findViewById<TextView>(R.id.player_movie_overview)

        val load = viewModel.state.generatorState?.response ?: return
        val episode = currentMeta as? ResultEpisode
        titleView.text = load.name

        bindLogo(
            url = load.logoUrl,
            headers = load.posterHeaders,
            titleView = titleView,
            logoView = logoView
        )

        val meta = arrayOf(
            load.tags?.takeIf { it.isNotEmpty() }?.take(6)?.joinToString(", "),
            load.year?.toString(),
            if (!load.type.isMovieType())
                context?.getShortSeasonText(
                    episode = episode?.episode,
                    season = episode?.season
                )
            else null,
            load.score?.let { "⭐ $it" }
        ).filterNotNull()
            .joinToString(" • ")

        metaView.text = meta
        metaView.isVisible = meta.isNotBlank()

        val description = load.plot

        if (!description.isNullOrBlank()) {
            descView.isVisible = true
            descView.text = description.html()
        } else {
            descView.isVisible = false

        }
    }

    override fun nextEpisode() {
        if (viewModel.hasNextEpisode() == true) {
            isNextEpisode = true
            hasAutoBingeFiredForEpisode = false
            hasPreloadedNextEpisode = false
            cancelBingeCountdown()
            rememberEpisodePlaybackSelection()
            releasePlayer()
            viewModel.loadLinksNext()
            notifyChannelZap()
            return
        }

        // Live channels with no playlist episodes fallback to opening recent channels overlay.
        openLiveRecentsOverlay()
    }

    override fun prevEpisode() {
        if (viewModel.hasPrevEpisode() == true) {
            isNextEpisode = true
            hasAutoBingeFiredForEpisode = false
            hasPreloadedNextEpisode = false
            cancelBingeCountdown()
            rememberEpisodePlaybackSelection()
            releasePlayer()
            viewModel.loadLinksPrev()
            notifyChannelZap()
            return
        }

        // Live channels with no playlist episodes fallback to opening recent channels overlay.
        openLiveRecentsOverlay()
    }

    private fun notifyChannelZap() {
        val isLive = (currentMeta as? ResultEpisode)?.tvType?.isLiveStream() == true
        if (!isLive && !isLayout(TV)) return

        val allMeta = viewModel.state.generatorState?.allMeta ?: return
        val targetIndex = viewModel.episodeIndex
        val targetEpisode = allMeta.getOrNull(targetIndex) as? ResultEpisode ?: return
        val channelName = targetEpisode.name ?: targetEpisode.headerName
        showToast(channelName, Toast.LENGTH_SHORT)
    }

    /**
     * Opens the recent channels overlay when a live channel is playing. Used by the
     * CH+/CH- keys, which have no next/previous episode to switch to on live streams.
     */
    private fun openLiveRecentsOverlay(): Boolean {
        if ((currentMeta as? ResultEpisode)?.tvType?.isLiveStream() != true) return false
        return openEpisodesOverlay()
    }

    /** Live streams keep playing while the recent channels overlay is open. */
    override fun shouldPauseForEpisodesOverlay(): Boolean {
        return (currentMeta as? ResultEpisode)?.tvType?.isLiveStream() != true
    }

    private fun getNextLink(): DisplayLink? {
        val state = viewModel.state
        val errored = state.erroredLinks
        val links = state.sortLinks(currentQualityProfile).filter { it.shouldUseLink }
        if (links.isEmpty()) return null
        val currentIndex = links.indexOfFirst {
            it.link == currentSelectedLink ||
                    (it.link.first?.url != null && it.link.first?.url == currentSelectedLink?.first?.url)
        }
        val candidates = links.indices.map { offset ->
            val idx = if (currentIndex >= 0) (currentIndex + 1 + offset) % links.size else offset
            links[idx]
        }.filter { candidate ->
            candidate.link != currentSelectedLink &&
                (candidate.link.first?.url == null || candidate.link.first?.url != currentSelectedLink?.first?.url) &&
                !errored.contains(candidate.link)
        }
        if (candidates.isEmpty()) return null

        // Prioritize next healthy (non-dead) non-errored mirror
        return candidates.firstOrNull { candidate ->
            !com.lagradost.cloudstream3.network.GhostScanner.isDead(candidate.link.first)
        } ?: candidates.first()
    }

    override fun hasNextMirror(): Boolean {
        return getNextLink() != null
    }

    override fun nextMirror() {
        val allSorted = viewModel.state.sortLinks(currentQualityProfile).filter { it.shouldUseLink }
        if (allSorted.isEmpty()) {
            noLinksFound()
            return
        }

        val nextLink = getNextLink()
        if (nextLink == null) {
            if (currentSelectedLink != null) {
                showToast(R.string.player_no_alternate_mirrors)
            } else {
                noLinksFound()
            }
            return
        }

        loadLink(nextLink.link, true)
        val formatted = com.lagradost.cloudstream3.network.GhostScanner.formatExtractorLink(nextLink.link.first, nextLink.link.second)
        context?.getString(R.string.player_switched_mirror, formatted)?.let { showToast(it) }
    }

    override fun onDestroy() {
        delayedStartPlayerJob?.cancel()
        delayedStartPlayerJob = null
        failoverJob?.cancel()
        failoverJob = null
        isFailingOver = false
        attemptedFailoverApis.clear()
        failoverAttemptCount = 0
        cancelBingeCountdown()
        resetBufferWatchdog()
        val btn = playerBinding?.skipChapterButton
        timestampHideRunnable?.let { btn?.removeCallbacks(it) }
        timestampHideRunnable = null
        ResultFragment.updateUI()
        currentVerifyLink?.cancel()
        val uuid = arguments?.getString("uuid")
        if (activity?.isChangingConfigurations != true) {
            if (uuid != null) {
                generators.remove(uuid)
            }
            ioSafe {
                Torrent.clearAll()
                Torrent.deleteAllFiles()
            }
        }
        super.onDestroy()
    }

    override fun onDestroyView() {
        delayedStartPlayerJob?.cancel()
        delayedStartPlayerJob = null
        failoverJob?.cancel()
        failoverJob = null
        allExtensionsJob?.cancel()
        allExtensionsJob = null
        allExtensionsDialog?.dismissSafe()
        allExtensionsDialog = null
        isFailingOver = false
        cancelBingeCountdown()
        resetBufferWatchdog()
        val btn = playerBinding?.skipChapterButton
        timestampHideRunnable?.let { btn?.removeCallbacks(it) }
        timestampHideRunnable = null
        cancelAutoSkipTick()
        super.onDestroyView()
    }

    var maxEpisodeSet: Int? = null
    var hasRequestedStamps: Boolean = false
    override fun playerPositionChanged(position: Long, duration: Long) {
        // Don't save livestream data
        if ((currentMeta as? ResultEpisode)?.tvType?.isLiveStream() == true) return

        // Don't save NSFW data
        if ((currentMeta as? ResultEpisode)?.tvType == TvType.NSFW) return

        if (autoSkipController.currentState().timestamp != null) {
            if (autoSkipController.onPosition(position).timestamp == null) {
                cancelAutoSkipTick()
                displayTimeStamp(false)
            }
        }

        if (duration <= 0L) return // idk how you achieved this, but div by zero crash
        if (duration - position in 1000L..12000L && !hasAutoBingeFiredForEpisode) {
            val ctx = context
            val settingsManager = ctx?.let { PreferenceManager.getDefaultSharedPreferences(it) }
            val autoBinge = settingsManager?.getBoolean("auto_binge_countdown_key", true) ?: true
            if (autoBinge && isThereEpisodes() && viewModel.hasNextEpisode() == true && bingeCountdownRunnable == null) {
                hasAutoBingeFiredForEpisode = true
                startAutoBingeCountdown(5)
            }
        }
        if (!hasRequestedStamps) {
            hasRequestedStamps = true
            val fetchStamps = context?.let { ctx ->
                val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
                settingsManager.getBoolean(
                    ctx.getString(R.string.enable_skip_op_from_database),
                    true
                )
            } ?: true
            if (fetchStamps)
                viewModel.loadStamps(duration)
        }

        val percentage = PlaybackWarmupPolicy.percentage(position, duration)

        DataStoreHelper.setViewPosAndResume(
            viewModel.state.generatorState?.id,
            position,
            duration,
            currentMeta,
            nextMeta
        )

        var isOpVisible = false
        when (val meta = currentMeta) {
            is ResultEpisode -> {
                val watchedSyncPercentage = context?.let { ctx ->
                    AppSettings(ctx).player.watchedSyncPercentage.get()
                } ?: 80
                if (percentage >= watchedSyncPercentage && (maxEpisodeSet
                        ?: -1) < meta.episode
                ) {
                    context?.let { ctx ->
                        val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
                        if (settingsManager.getBoolean(
                                ctx.getString(R.string.episode_sync_enabled_key), true
                            )
                        ) {
                            maxEpisodeSet = meta.episode
                            sync.modifyMaxEpisode(meta.totalEpisodeIndex ?: meta.episode)
                        }
                    }
                }

                if (meta.tvType.isAnimeOp()) isOpVisible = percentage < SKIP_OP_VIDEO_PERCENTAGE
            }
        }

        playerBinding?.playerSkipOp?.isVisible = isOpVisible

        when {
            isLayout(PHONE) ->
                playerBinding?.playerSkipEpisode?.isVisible =
                    !isOpVisible && viewModel.hasNextEpisode() == true

            else -> {
                val hasNextEpisode = viewModel.hasNextEpisode() == true
                playerBinding?.playerGoForward?.isVisible = hasNextEpisode
                playerBinding?.playerGoForwardRoot?.isVisible = hasNextEpisode
            }

        }

        val prebufferEnabled = context?.let { ctx ->
            PreferenceManager.getDefaultSharedPreferences(ctx)
                .getBoolean("next_episode_prebuffer_warmup_key", true)
        } ?: true

        val isTv = isLayout(TV)
        val shouldWarmup = PlaybackWarmupPolicy.shouldWarmup(
            position = position,
            duration = duration,
            isTv = isTv,
            percentage = percentage,
        )

        if (PlaybackWarmupPolicy.shouldTrigger(
                prebufferEnabled = prebufferEnabled,
                shouldWarmup = shouldWarmup,
                hasPreloadedNextEpisode = hasPreloadedNextEpisode,
                hasNextEpisode = viewModel.hasNextEpisode() == true,
            )
        ) {
            hasPreloadedNextEpisode = true
            viewModel.preLoadNextLinks(currentQualityProfile)
        }
    }

    private fun getAutoSelectSubtitle(
        subtitles: Set<SubtitleData>, settings: Boolean, downloads: Boolean
    ): SubtitleData? {
        if (isAutoSelectSubtitlesDisabled(preferredAutoSelectSubtitles, context?.getString(R.string.none))) {
            return null
        }
        val langCode = preferredAutoSelectSubtitles ?: "en"
        if (downloads) {
            sortSubs(subtitles).firstOrNull {
                it.origin == SubtitleOrigin.DOWNLOADED_FILE && (it.matchesLanguageCode(langCode) || it.matchesLanguageCode("en"))
            }?.let { return it }
        }

        if (!settings) return null

        return sortSubs(subtitles).firstOrNull { it.matchesLanguageCode(langCode) }
            ?: sortSubs(subtitles).firstOrNull { it.matchesLanguageCode("en") }
    }

    private fun autoSelectFromSettings(): Boolean {
        if (isAutoSelectSubtitlesDisabled(preferredAutoSelectSubtitles, context?.getString(R.string.none))) {
            return false
        }
        // auto select subtitle based on settings
        val langCode = preferredAutoSelectSubtitles ?: "en"
        val current = player.getCurrentPreferredSubtitle()
        Log.i(TAG, "autoSelectFromSettings = $current")
        context?.let { ctx ->
            // Only use the player preferred subtitle if it matches the available language
            if (current != null && (current.matchesLanguageCode(langCode) || current.matchesLanguageCode("en"))) {
                val requiresReload = setSubtitles(current, false)
                if (requiresReload) {
                    player.saveData()
                    player.reloadPlayer(ctx)
                    player.handleEvent(CSPlayerEvent.Play)
                }
                return true
            } else if (!langCode.isNullOrEmpty()) {
                getAutoSelectSubtitle(
                    viewModel.state.subtitles, settings = true, downloads = false
                )?.let { sub ->
                    val requiresReload = setSubtitles(sub, false)
                    if (requiresReload) {
                        player.saveData()
                        player.reloadPlayer(ctx)
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun autoSelectFromDownloads() {
        if (player.getCurrentPreferredSubtitle() != null) {
            return
        }
        val sub =
            getAutoSelectSubtitle(viewModel.state.subtitles, settings = false, downloads = true)
                ?: return
        val ctx = context ?: return
        if (!setSubtitles(sub, false)) {
            return
        }
        player.saveData()
        player.reloadPlayer(ctx)
        player.handleEvent(CSPlayerEvent.Play)
    }

    private fun autoSelectFromPreviousEpisode(): Boolean {
        if (!isPlayerActive.get()) return false
        val selection = nextEpisodeSelection ?: return false
        if (selection.subtitle == EpisodeSubtitleSelection.Disabled) {
            nextEpisodeSelection = null
            return true
        }
        val subtitle = findEpisodeSubtitle(
            viewModel.state.subtitles,
            selection.subtitle,
        ) ?: run {
            if (selection.subtitle == null) {
                nextEpisodeSelection = null
            }
            return false
        }
        nextEpisodeSelection = null
        context?.let { ctx ->
            if (setSubtitles(subtitle, false)) {
                player.saveData()
                player.reloadPlayer(ctx)
                player.handleEvent(CSPlayerEvent.Play)
            }
        }
        return true
    }

    private fun autoSelectSubtitles() {
        //Log.i(TAG, "autoSelectSubtitles")
        safe {
            if (!subtitlesDisabledByUser &&
                !autoSelectFromPreviousEpisode() &&
                !autoSelectFromSettings()
            ) {
                autoSelectFromDownloads()
            }
        }
    }

    private fun getHeaderName(): String? {
        return when (val meta = currentMeta) {
            is ResultEpisode -> meta.headerName
            is ExtractorUri -> meta.headerName
            else -> null
        }
    }

    private fun getPlayerVideoTitle(): String {
        var headerName: String? = null
        var subName: String? = null
        var episode: Int? = null
        var season: Int? = null
        var tvType: TvType? = null

        when (val meta = currentMeta) {
            is ResultEpisode -> {
                headerName = meta.headerName
                subName = meta.name
                episode = meta.episode
                season = meta.season
                tvType = meta.tvType
            }

            is ExtractorUri -> {
                headerName = meta.headerName
                subName = meta.name
                episode = meta.episode
                season = meta.season
                tvType = meta.tvType
            }
        }
        context?.let { ctx ->
            //Generate video title
            val playerVideoTitle = if (headerName != null) {
                (headerName + if (tvType.isEpisodeBased() && episode != null) if (season == null) " - ${
                    ctx.getString(
                        R.string.episode
                    )
                } $episode"
                else " \"${ctx.getString(R.string.season_short)}${season}:${
                    ctx.getString(
                        R.string.episode_short
                    )
                }${episode}\""
                else "") + if (subName.isNullOrBlank() || subName == headerName) "" else " - $subName"
            } else {
                ""
            }
            return playerVideoTitle
        }
        return ""
    }

    fun setTitle() {
        var playerVideoTitle = getPlayerVideoTitle()

        //Hide title, if set in setting
        if (limitTitle < 0) {
            playerBinding?.playerVideoTitle?.visibility = View.GONE
        } else {
            //Truncate video title if it exceeds limit
            val differenceInLength = playerVideoTitle.length - limitTitle
            val margin = 3 //If the difference is smaller than or equal to this value, ignore it
            if (limitTitle > 0 && differenceInLength > margin) {
                playerVideoTitle = playerVideoTitle.substring(0, limitTitle - 1) + "..."
            }
        }
        val isFiller: Boolean? = (currentMeta as? ResultEpisode)?.isFiller

        playerBinding?.playerEpisodeFillerHolder?.isVisible = isFiller ?: false
        playerBinding?.playerVideoTitle?.text = playerVideoTitle
        playerBinding?.offlinePin?.isVisible = viewModel.generator is DownloadFileGenerator
    }

    fun setPlayerDimen(widthHeight: Pair<Int, Int>?) {
        val resolution = widthHeight?.let { "${it.first}x${it.second}" }
        val name = currentSelectedLink?.first?.name ?: currentSelectedLink?.second?.name
        val source = currentSelectedLink?.first?.source
        val title = getHeaderName()

        val displayName = when {
            name.isNullOrBlank() -> source
            source.isNullOrBlank() || name.contains(source, ignoreCase = true) -> name
            else -> "$source • $name"
        }

        val result = listOfNotNull(
            title?.takeIf { showTitle && it.isNotBlank() },
            displayName?.takeIf { showName && it.isNotBlank() },
            resolution?.takeIf { showResolution && it.isNotBlank() },
        ).joinToString(" • ")

        playerBinding?.playerVideoTitleRez?.apply {
            text = result
            isVisible = result.isNotBlank()
        }
        updatePlayerInfo()
    }

    private fun updatePlayerInfo() {
        val tracks = player.getVideoTracks()
        val videoTrack = tracks.currentVideoTrack
        val audioTrack = tracks.currentAudioTrack

        val ctx = context ?: return
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        showMediaInfo = prefs.getBoolean(ctx.getString(R.string.show_media_info_key), false)
        val streamDiagnostics = prefs.getBoolean(ctx.getString(R.string.stream_diagnostics_key), false)
        val shouldShowDiagnostics = isDiagnosticHudActive || streamDiagnostics

        val diagnosticText = PlayerMediaFormatters.formatMediaInfo(
            videoCodec = PlayerMediaFormatters.videoCodecName(videoTrack?.sampleMimeType),
            audioCodec = PlayerMediaFormatters.audioCodecName(audioTrack?.sampleMimeType),
            languageName = fromTagToLanguageName(audioTrack?.language),
            label = audioTrack?.label,
            channelCount = audioTrack?.channelCount,
            statsInfo = if (shouldShowDiagnostics) player.getPlayerStats() else null,
            showDiagnostics = shouldShowDiagnostics,
        )

        playerBinding?.playerVideoInfo?.apply {
            text = diagnosticText
            isVisible = (showMediaInfo || shouldShowDiagnostics) && text.isNotBlank()
            setOnClickListener {
                isDiagnosticHudActive = !isDiagnosticHudActive
                updatePlayerInfo()
            }
        }
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        super.playerDimensionsLoaded(width, height)
        setPlayerDimen(width to height)

        // Verified active video decoding and surface rendering
        val apiName = (viewModel.generator as? RepoLinkGenerator)?.page?.apiName
            ?: currentSelectedLink?.first?.source
        if (!apiName.isNullOrBlank()) {
            com.lagradost.cloudstream3.utils.ProviderHealthHelper.recordResult(apiName, success = true, isPlayback = true)
            if (!hasRecordedCurrentLinkTelemetry && width > 0 && height > 0) {
                hasRecordedCurrentLinkTelemetry = true
                val ttffMs = if (linkLoadStartElapsedMs > 0L) {
                    (SystemClock.elapsedRealtime() - linkLoadStartElapsedMs).coerceAtLeast(1L)
                } else {
                    1_500L
                }
                val isCam = com.lagradost.cloudstream3.network.GhostScanner.isLowQualityCamLabel(
                    currentSelectedLink?.first?.name,
                    currentSelectedLink?.first?.url,
                )
                com.lagradost.cloudstream3.network.GhostScanner.recordPlaybackTelemetry(
                    providerName = apiName,
                    ttffMs = ttffMs,
                    resolvedHeight = height,
                    success = true,
                    isCamQuality = isCam,
                )
            }
        }
        currentSelectedLink?.first?.let { extractorLink ->
            val url = extractorLink.url
            val existing = com.lagradost.cloudstream3.network.GhostScanner.getProbeResult(extractorLink)
            val rtt = existing?.rttMs?.takeIf { it > 0 } ?: 150L
            com.lagradost.cloudstream3.network.GhostScanner.putProbeResult(
                extractorLink,
                com.lagradost.cloudstream3.network.StreamProbeResult(
                    url = url,
                    rttMs = rtt,
                    httpCode = 200,
                    isDead = false,
                    failurePenalty = 0,
                    score = com.lagradost.cloudstream3.network.GhostScanner.calculateScore(
                        extractorLink.quality,
                        rtt,
                        isDead = false,
                        httpCode = 200
                    )
                )
            )
        }
    }

    private fun unwrapBundle(savedInstanceState: Bundle?) {
        Log.i(TAG, "unwrapBundle = $savedInstanceState")
        savedInstanceState?.let { bundle ->
            sync.addSyncs(bundle.getSafeSerializable<HashMap<String, String>>("syncData"))
        }
    }

    /**
     * This is used instead of layout-television to follow the
     * settings and some TV devices are not classified as TV
     * for some reason.
     */
    override fun pickLayout(): Int =
        if (isLayout(TV or EMULATOR)) R.layout.fragment_player_tv else R.layout.fragment_player

    var skipAnimator: ViewPropertyAnimator? = null
    var skipIndex = 0

    private fun displayTimeStamp(show: Boolean) {
        if (timestampShowState == show) return
        skipIndex++
        timestampShowState = show
        val btn = playerBinding?.skipChapterButton ?: return

        skipAnimator?.cancel()
        val slide = SKIP_SLIDE_DP.toPx.toFloat()

        if (show) {
            btn.isVisible = true

            /** Focus instantly to make the focus color appear instantly */
            if (!isShowing) {
                // Automatically request focus if the menu is not opened
                btn.requestFocus()
            }

            btn.alpha = 0f
            btn.scaleX = SKIP_HIDDEN_SCALE
            btn.translationX = slide
            skipAnimator = btn.animate()
                .alpha(1f)
                .scaleX(1f)
                .translationX(0f)
                .setDuration(SKIP_REVEAL_MS)
                .setInterpolator(DecelerateInterpolator())
                .apply { start() }
        } else {
            skipAnimator = btn.animate()
                .alpha(0f)
                .scaleX(SKIP_HIDDEN_SCALE)
                .translationX(slide)
                .setDuration(SKIP_HIDE_MS)
                .setInterpolator(AccelerateInterpolator())
                .withEndAction {
                    // A reveal may have cancelled this hide; only collapse if still hidden.
                    if (!timestampShowState) {
                        btn.isVisible = false
                        btn.alpha = 1f
                        btn.scaleX = 1f
                        btn.translationX = 0f
                        if (!isShowing) {
                            // Automatically return focus to play pause
                            playerBinding?.playerPausePlay?.requestFocus()
                        }
                    }
                }
                .apply { start() }
        }
    }

    override fun onTimestampSkipped(timestamp: VideoSkipStamp) {
        cancelBingeCountdown()
        cancelAutoSkipTick()
        autoSkipController.onSkipped()
        displayTimeStamp(false)
    }

    /** Any deliberate tap on the player cancels the countdown and declines this window. */
    override fun onSingleTap() {
        onSkipCountdownInterrupted()
        super.onSingleTap()
    }

    private val autoSkipController = AutoSkipController()
    private var autoSkipTickRunnable: Runnable? = null
    private var lastRenderedSkip: VideoSkipStamp? = null
    private var lastRenderedSkipSeconds: Int? = null
    private var lastHapticSkip: VideoSkipStamp? = null

    private fun currentAutoSkipSettings(): AutoSkipSettings {
        val playerSettings = context?.let { AppSettings(it).player } ?: return AutoSkipSettings.DEFAULT
        return AutoSkipSettings(
            enabled = playerSettings.autoSkipOpEnabled.get(),
            types = playerSettings.autoSkipTypes.get(),
            countdownSeconds = playerSettings.autoSkipCountdown.get(),
        )
    }

    private fun cancelAutoSkipTick() {
        autoSkipTickRunnable?.let { playerBinding?.skipChapterButton?.removeCallbacks(it) }
        autoSkipTickRunnable = null
    }

    private fun ensureAutoSkipTick() {
        if (autoSkipTickRunnable != null) return
        val btn = playerBinding?.skipChapterButton ?: return
        val runnable = object : Runnable {
            override fun run() {
                if (autoSkipTickRunnable !== this) return
                val state = autoSkipController.onTick()
                renderSkipState(state)
                if (autoSkipTickRunnable === this) {
                    if (state.isCountingDown) {
                        btn.postDelayed(this, AUTO_SKIP_TICK_MS)
                    } else {
                        autoSkipTickRunnable = null
                    }
                }
            }
        }
        autoSkipTickRunnable = runnable
        btn.postDelayed(runnable, AUTO_SKIP_TICK_MS)
    }

    private fun renderSkipState(state: SkipUiState) {
        val timestamp = state.timestamp
        if (timestamp == null) {
            lastHapticSkip = null
            displayTimeStamp(false)
            return
        }
        if (state.shouldSkip) {
            performAutoSkip()
            return
        }
        val seconds = state.countdownSecondsLeft
        if (seconds == null) {
            lastHapticSkip = null
            lastRenderedSkip = null
            lastRenderedSkipSeconds = null
            showManualSkip(timestamp)
        } else {
            renderSkipCountdown(timestamp, seconds)
        }
    }

    /**
     * The label only changes once a second while the ticker runs four times a second, so skip the
     * relayout for identical text. The accessibility label stays stable instead of reading the
     * countdown aloud on every tick; the remaining time is exposed as a state description.
     */
    private fun renderSkipCountdown(timestamp: VideoSkipStamp, seconds: Int) {
        val btn = playerBinding?.skipChapterButton ?: return
        if (seconds != lastRenderedSkipSeconds || timestamp != lastRenderedSkip) {
            lastRenderedSkip = timestamp
            lastRenderedSkipSeconds = seconds
            btn.setText(txt(R.string.skip_chapter_countdown_format, timestamp.uiText, seconds))
            applySkipAccessibility(btn, timestamp, seconds)
        }
        if (lastHapticSkip != timestamp) {
            lastHapticSkip = timestamp
            btn.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        displayTimeStamp(true)
    }

    private fun applySkipAccessibility(btn: View, timestamp: VideoSkipStamp, seconds: Int?) {
        val label = timestamp.uiText.asStringNull(context)
        if (label != null && btn.contentDescription != label) {
            btn.contentDescription = label
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            btn.stateDescription = seconds?.let { left ->
                context?.resources?.getQuantityString(
                    R.plurals.skip_chapter_seconds_left,
                    left,
                    left,
                )
            }
        }
    }

    private fun showManualSkip(timestamp: VideoSkipStamp) {
        val btn = playerBinding?.skipChapterButton ?: return
        btn.setText(timestamp.uiText)
        applySkipAccessibility(btn, timestamp, null)
        displayTimeStamp(true)
        timestampHideRunnable?.let { btn.removeCallbacks(it) }
        val currentIndex = skipIndex
        val runnable = Runnable {
            if (skipIndex == currentIndex) displayTimeStamp(false)
        }
        timestampHideRunnable = runnable
        btn.postDelayed(runnable, 6000)
    }

    private fun performAutoSkip() {
        cancelAutoSkipTick()
        autoSkipController.onSkipped()
        playerBinding?.skipChapterButton
            ?.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        displayTimeStamp(false)
        player.handleEvent(CSPlayerEvent.SkipCurrentChapter)
    }

    private fun onSkipCountdownInterrupted() {
        if (!autoSkipController.currentState().isCountingDown) return
        cancelAutoSkipTick()
        renderSkipState(autoSkipController.onInteraction())
    }

    private fun onSkipCountdownPaused() {
        if (!autoSkipController.currentState().isCountingDown) return
        cancelAutoSkipTick()
        renderSkipState(autoSkipController.onPause())
    }

    private var timestampHideRunnable: Runnable? = null
    private var bingeCountdownRunnable: Runnable? = null
    private var bingeCountdownSeconds: Int = 0
    private var hasAutoBingeFiredForEpisode: Boolean = false
    private var hasPreloadedNextEpisode: Boolean = false

    private fun cancelBingeCountdown() {
        val root = playerBinding?.root
        val btn = playerBinding?.skipChapterButton
        val bingeCard = root?.findViewById<View>(R.id.player_binge_card)
        if (bingeCard != null && bingeCard.isVisible) {
            bingeCard.animate().alpha(0f).translationY(30f).setDuration(160).withEndAction {
                bingeCard.visibility = View.GONE
            }.start()
        }
        bingeCountdownRunnable?.let { btn?.removeCallbacks(it) }
        bingeCountdownRunnable = null
        bingeCountdownSeconds = 0
    }

    private fun startAutoBingeCountdown(totalSeconds: Int = 5) {
        if (bingeCountdownRunnable != null) return
        val root = playerBinding?.root ?: return
        val btn = playerBinding?.skipChapterButton
        val bingeCard = root.findViewById<View>(R.id.player_binge_card)
        val bingeTitle = root.findViewById<TextView>(R.id.player_binge_title)
        val bingeCountdownText = root.findViewById<TextView>(R.id.player_binge_countdown_text)
        val bingeProgress = root.findViewById<com.google.android.material.progressindicator.CircularProgressIndicator>(R.id.player_binge_progress)
        val bingePlayNow = root.findViewById<View>(R.id.player_binge_play_now)
        val bingeCancel = root.findViewById<View>(R.id.player_binge_cancel_button)

        bingeCountdownSeconds = totalSeconds

        val nextEp = nextMeta as? ResultEpisode
        val nextTitleStr = if (nextEp != null) {
            "S${nextEp.season ?: 1}:E${nextEp.episode} • ${nextEp.name ?: "Episode ${nextEp.episode}"}"
        } else {
            "Next Episode"
        }
        bingeTitle?.text = nextTitleStr

        bingePlayNow?.setOnClickListener {
            cancelBingeCountdown()
            displayTimeStamp(false)
            nextEpisode()
        }
        bingeCancel?.setOnClickListener {
            cancelBingeCountdown()
        }

        if (bingeCard != null) {
            bingeCard.alpha = 0f
            bingeCard.translationY = 30f
            bingeCard.visibility = View.VISIBLE
            bingeCard.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        } else {
            btn.setText(txt(R.string.auto_binge_countdown_format, totalSeconds))
            displayTimeStamp(true)
        }

        val countdownRunnable = object : Runnable {
            override fun run() {
                if (bingeCountdownSeconds <= 0) {
                    cancelBingeCountdown()
                    displayTimeStamp(false)
                    nextEpisode()
                } else {
                    bingeCountdownText.setText(
                        txt(R.string.auto_binge_countdown_format, bingeCountdownSeconds)
                    )
                    bingeProgress?.setProgressCompat(bingeCountdownSeconds, true)
                    if (bingeCard == null) {
                        btn.setText(
                            txt(R.string.auto_binge_countdown_format, bingeCountdownSeconds)
                        )
                    }
                    bingeCountdownSeconds--
                    btn?.postDelayed(this, 1000L)
                }
            }
        }
        bingeCountdownRunnable = countdownRunnable
        countdownRunnable.run()
    }

    override fun onTimestamp(timestamp: VideoSkipStamp?) {
        val btn = playerBinding?.skipChapterButton
        timestampHideRunnable?.let { btn?.removeCallbacks(it) }
        timestampHideRunnable = null
        cancelAutoSkipTick()
        cancelBingeCountdown()

        if (timestamp == null) {
            autoSkipController.reset()
            displayTimeStamp(false)
            return
        }

        val settingsManager = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }
        val autoBinge = settingsManager?.getBoolean("auto_binge_countdown_key", true) ?: true

        val isEnding = timestamp.timestamp.type == SkipType.Ending ||
                timestamp.timestamp.type == SkipType.MixedEnding ||
                timestamp.skipToNextEpisode

        if (autoBinge && isEnding && isThereEpisodes() && viewModel.hasNextEpisode() == true) {
            autoSkipController.onSkipped()
            startAutoBingeCountdown(5)
            return
        }

        val isPaused = playerHostView?.currentPlayerStatus == CSPlayerLoading.IsPaused
        val state = autoSkipController.onTimestamp(
            timestamp = timestamp,
            settings = currentAutoSkipSettings(),
            positionMs = player.getPosition() ?: 0L,
            isPaused = isPaused,
        )
        renderSkipState(state)
        if (state.isCountingDown) ensureAutoSkipTick()
    }

    override fun isThereEpisodes(): Boolean {
        val current = currentMeta as? ResultEpisode
        if (current?.tvType?.isLiveStream() == true) {
            // Do not show a list with only the channel that is already playing.
            return getOverlayEpisodes().size >= 2
        }

        // Checks if there is a second episode of type ResultEpisode
        // => There exists more than 1 episode, and they are all ResultEpisode
        return viewModel.state.generatorState?.allMeta?.getOrNull(1) as? ResultEpisode != null
    }

    /**
     * For VOD this is the generator's episode list. For live it is the global
     * recent-channel list, keeping the currently playing channel first.
     */
    private fun getOverlayEpisodes(): List<ResultEpisode> {
        val current = currentMeta as? ResultEpisode
        if (current?.tvType?.isLiveStream() != true) return allMeta ?: emptyList()

        val recents: List<LiveRecent> = DataStoreHelper.getAllLiveRecents()
        val episodes = recents.map { it.toResultEpisode() }
        val currentKey = liveKey(current)
        return if (episodes.any { liveKey(it) == currentKey }) {
            episodes
        } else {
            listOf(current) + episodes
        }
    }

    private fun refreshLiveRecentsOverlay() {
        val current = currentMeta as? ResultEpisode
        if (current?.tvType?.isLiveStream() != true) return

        val episodes = getOverlayEpisodes()
        (playerBinding?.playerEpisodeList?.adapter as? EpisodeAdapter)?.submitList(episodes)

        if (episodes.size < 2) {
            closeEpisodesOverlay()
        }
    }

    private fun showLiveRecentOptions(episode: ResultEpisode) {
        val ctx = context ?: return
        val current = currentMeta as? ResultEpisode
        val isCurrent = current != null && liveKey(current) == liveKey(episode)

        val options = buildList<Pair<String, () -> Unit>> {
            if (isCurrent) {
                add(ctx.getString(R.string.reconnect_channel) to ::reconnectCurrentChannel)
            } else {
                add(
                    ctx.getString(R.string.remove_from_recents) to {
                        DataStoreHelper.removeLiveRecent(episode.apiName, episode.id)
                        refreshLiveRecentsOverlay()
                    }
                )
            }
            add(ctx.getString(R.string.clear_live_recents) to ::clearLiveRecents)
        }

        AlertDialog.Builder(ctx)
            .setTitle(episode.name ?: episode.headerName)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun reconnectCurrentChannel() {
        closeEpisodesOverlay()
        releasePlayer()
        viewModel.reloadLiveChannel(false)
    }

    private fun clearLiveRecents() {
        DataStoreHelper.clearLiveRecents()
        refreshLiveRecentsOverlay()
    }

    override fun showEpisodesOverlay() {
        try {
            val binding = playerBinding ?: return
            val current = currentMeta as? ResultEpisode
            val isLive = current?.tvType?.isLiveStream() == true
            val episodes = getOverlayEpisodes()

            binding.playerEpisodeList.apply {
                setRecycledViewPool(EpisodeAdapter.sharedPool)
                adapter = createEpisodeAdapter(current, isLive)
                setLinearListLayout(
                    isHorizontal = false,
                    nextUp = FOCUS_SELF,
                    nextDown = FOCUS_SELF,
                    nextRight = FOCUS_SELF,
                )
                (adapter as? EpisodeAdapter)?.submitList(episodes)
            }

            val currentIndex = getOverlayCurrentIndex(episodes, current, isLive)
            updateOverlayTitle(binding, episodes, currentIndex, isLive)
            scrollToOverlayIndex(binding.playerEpisodeList, currentIndex)

            if (!isLive) {
                addSeasonTitleScrollListener(binding, episodes)
            }
        } catch (e: Exception) {
            logError(e)
        }
    }

    /** Builds the episode/channel list adapter used by the player overlay. */
    private fun createEpisodeAdapter(
        current: ResultEpisode?,
        isLive: Boolean,
    ): EpisodeAdapter = EpisodeAdapter(
        false,
        { episodeClick -> onEpisodeClick(episodeClick, current, isLive) },
        { downloadClickEvent -> DownloadButtonSetup.handleDownloadClick(downloadClickEvent) },
    )

    private fun onEpisodeClick(
        episodeClick: EpisodeClickEvent,
        current: ResultEpisode?,
        isLive: Boolean,
    ) {
        when {
            isLive && episodeClick.action == ACTION_CLICK_DEFAULT ->
                openLiveRecent(episodeClick.data, current)

            isLive && (episodeClick.action == ACTION_SHOW_OPTIONS ||
                    episodeClick.action == ACTION_SHOW_TOAST) ->
                showLiveRecentOptions(episodeClick.data)

            episodeClick.action == ACTION_CLICK_DEFAULT -> {
                isNextEpisode = false
                releasePlayer()
                playerBinding?.playerEpisodeOverlay?.isGone = true
                episodeClick.position?.let { viewModel.loadThisEpisode(it) }
            }
        }
    }

    /**
     * Switches to another recent live channel in the same player. Selecting the
     * channel that is already playing only closes the overlay.
     */
    private fun openLiveRecent(selected: ResultEpisode, current: ResultEpisode?) {
        if (playerBinding?.playerEpisodeOverlay == null) return

        if (current != null && liveKey(selected) == liveKey(current)) {
            closeEpisodesOverlay()
            return
        }

        val pageUrl = DataStoreHelper.getAllLiveRecents()
            .firstOrNull { it.apiName == selected.apiName && it.id == selected.id }
            ?.pageUrl

        if (!viewModel.loadLiveRecent(selected, pageUrl)) {
            showToast(R.string.live_recents_provider_missing, Toast.LENGTH_SHORT)
            return
        }

        isNextEpisode = false
        closeEpisodesOverlay()
        releasePlayer()
    }

    private fun getOverlayCurrentIndex(
        episodes: List<ResultEpisode>,
        current: ResultEpisode?,
        isLive: Boolean,
    ): Int {
        if (!isLive) return viewModel.state.generatorState?.index ?: -1

        val currentKey = current?.let { liveKey(it) } ?: return -1
        return episodes.indexOfFirst { liveKey(it) == currentKey }
    }

    private fun updateOverlayTitle(
        binding: PlayerCustomLayoutBinding,
        episodes: List<ResultEpisode>,
        currentIndex: Int,
        isLive: Boolean,
    ) {
        if (isLive) {
            binding.playerEpisodeOverlayTitle.setText(R.string.live_recents)
            return
        }

        episodes.getOrNull(currentIndex.coerceAtLeast(0))?.let { item ->
            binding.playerEpisodeOverlayTitle.setText(
                ResultViewModel2.seasonToTxt(item.seasonData, item.seasonIndex)
            )
        }
    }

    private fun scrollToOverlayIndex(list: RecyclerView, index: Int) {
        if (index < 0) return

        list.scrollToPosition(index)
        if (!isLayout(TV)) return

        // The overlay is still GONE here, so wait for the list to be laid out before
        // moving the TV focus into it.
        list.doOnNextLayout {
            focusOverlayItem(list, index, OVERLAY_FOCUS_ATTEMPTS)
        }
    }

    /**
     * Moves the TV focus to the overlay item. The list may still be populating after
     * [scrollToOverlayIndex], so retry a bounded number of frames before giving up.
     */
    private fun focusOverlayItem(list: RecyclerView, index: Int, attemptsLeft: Int) {
        list.post {
            val itemView = list.findViewHolderForAdapterPosition(index)?.itemView
            if (itemView != null && itemView.isShown) {
                itemView.isFocusableInTouchMode = true
                itemView.requestFocus()
            } else if (attemptsLeft > 0) {
                focusOverlayItem(list, index, attemptsLeft - 1)
            }
        }
    }

    /** Keeps the VOD season title in sync while the episode list scrolls. */
    private fun addSeasonTitleScrollListener(
        binding: PlayerCustomLayoutBinding,
        episodes: List<ResultEpisode>,
    ) {
        var lastTopIndex = -1
        binding.playerEpisodeList.clearOnScrollListeners()
        binding.playerEpisodeList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val topIndex = layoutManager.findFirstCompletelyVisibleItemPosition()
                if (topIndex == RecyclerView.NO_POSITION || topIndex == lastTopIndex) return

                @Suppress("AssignedValueIsNeverRead")
                lastTopIndex = topIndex
                episodes.getOrNull(topIndex)?.let { topItem ->
                    binding.playerEpisodeOverlayTitle.setText(
                        ResultViewModel2.seasonToTxt(topItem.seasonData, topItem.seasonIndex)
                    )
                }
            }
        })
    }

    @MainThread
    fun releasePlayer() {
        delayedStartPlayerJob?.cancel()
        delayedStartPlayerJob = null
        failoverJob?.cancel()
        failoverJob = null
        player.release()
        currentSelectedSubtitles = null
        currentSelectedLink = null
        isPlayerActive.set(false)
        hasUpgradedQuality = false
        binding?.overlayLoadingSkipButton?.isVisible = false
        binding?.playerLoadingOverlay?.isVisible = true
        viewModel.modifyState { setError(emptyList()) }
        uiReset()
    }

    fun exitPlayer() {
        playerHostView?.exitFullscreen()
        player.release()
        activity?.popCurrentPage()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::viewModel.isInitialized) {
            outState.putInt("index", viewModel.episodeIndex)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onBindingCreated(binding: FragmentPlayerBinding, savedInstanceState: Bundle?) {
        viewModel = ViewModelProvider(this)[PlayerGeneratorViewModel::class.java]
        sync = ViewModelProvider(this)[SyncViewModel::class.java]

        val uuid = savedInstanceState?.getString("uuid") ?: arguments?.getString("uuid")
        val index = savedInstanceState?.getInt("index") ?: arguments?.getInt("index")
        val generator = generators[uuid]

        unwrapBundle(savedInstanceState)
        unwrapBundle(arguments)

        super.onBindingCreated(binding, savedInstanceState)

        // Avoid showing no links found
        if (generator == null || index == null) {
            exitPlayer()
            return
        }
        viewModel.attachGenerator(generator, index)

        context?.let { ctx ->
            val settingsManager = PreferenceManager.getDefaultSharedPreferences(ctx)
            showName = settingsManager.getBoolean(ctx.getString(R.string.show_name_key), true)
            showResolution =
                settingsManager.getBoolean(ctx.getString(R.string.show_resolution_key), true)
            showMediaInfo =
                settingsManager.getBoolean(ctx.getString(R.string.show_media_info_key), false)
            limitTitle = settingsManager.getInt(ctx.getString(R.string.prefer_limit_title_key), 0)
            updateForcedEncoding(ctx)
            viewModel.filterSubByLang =
                settingsManager.getBoolean(getString(R.string.filter_sub_lang_key), false)
            if (viewModel.filterSubByLang) {
                viewModel.langFilterList = ctx.getApiProviderLangSettings().map { tag ->
                    if (tag == AllLanguagesName) tag
                    else fromCodeToLangTagIETF(tag)?.lowercase() ?: tag.lowercase()
                }
            }

            // Set up TV clock visibility
            if (isLayout(TV)) {
                val showTvClock =
                    settingsManager.getBoolean(ctx.getString(R.string.tv_layout_clock_key), false)
                playerBinding?.playerVideoClock?.isVisible = showTvClock
            } else {
                playerBinding?.playerVideoClock?.isVisible = false
            }
        }

        unwrapBundle(savedInstanceState)
        unwrapBundle(arguments)

        sync.updateUserData()

        preferredAutoSelectSubtitles = getAutoSelectLanguageTagIETF()

        val selectedLink = currentSelectedLink
        if (selectedLink == null) {
            viewModel.loadLinks()
        } else {
            // Recreated view, so we need to recreate the
            loadLink(selectedLink, true)
        }

        binding.overlayLoadingSkipButton.setOnClickListener {
            // Mark as "success" early
            viewModel.modifyState {
                copy(loading = Resource.Success(Unit))
            }
        }

        binding.playerLoadingGoBack.setOnClickListener {
            exitPlayer()
        }

        playerBinding?.downloadHeader?.setOnClickListener {
            it?.isVisible = false
        }

        playerBinding?.downloadHeaderToggle?.setOnClickListener {
            playerBinding?.downloadHeader?.let {
                it.isVisible = !it.isVisible
            }
        }

        playerBinding?.playerCastButton?.setOnClickListener {
            val act = activity ?: return@setOnClickListener
            val sortedLinks = viewModel.state.sortLinks(currentQualityProfile).mapNotNull { it.link.first }
            val localUri = currentSelectedLink?.second?.uri
            val isLocalPlayback = sortedLinks.isEmpty() && localUri != null
            if (sortedLinks.isEmpty() && !isLocalPlayback) {
                showToast(R.string.no_links_found_toast, Toast.LENGTH_SHORT)
                return@setOnClickListener
            }

            player.handleEvent(CSPlayerEvent.Pause)
            val currentPosMs = (player.getPosition() ?: 0L).coerceAtLeast(0L)
            val response = viewModel.state.generatorState?.response
            val episodes = viewModel.state.generatorState?.allMeta
                ?.filterIsInstance<ResultEpisode>()
                .orEmpty()
            val epIndex = viewModel.state.generatorState?.index ?: 0
            val fallbackEpisodes = if (episodes.isNotEmpty()) episodes else listOfNotNull(currentMeta as? ResultEpisode)
            val safeEpIndex = epIndex.coerceIn(0, (fallbackEpisodes.size - 1).coerceAtLeast(0))
            val currentLink = currentSelectedLink?.first
            val startIdx = currentLink?.let { sortedLinks.indexOf(it) }?.takeIf { it >= 0 } ?: 0
            val subs = viewModel.state.subtitles.toList()
            val selectedSubIndex = currentSelectedSubtitles?.let { selected ->
                subs.indexOfFirst { it.getId() == selected.getId() }
            } ?: -1
            val isLiveStream = player.isLiveStream()
            val localTitle = (currentMeta as? ExtractorUri)?.let { it.headerName ?: it.name }
                ?: getString(R.string.downloaded_file)

            // The cast runs on the TV, so the phone player has nothing left to show.
            val afterCastStarted: () -> Unit = {
                exitPlayer()
            }

            val triggerCast: () -> Unit = {
                val localFile = localUri
                if (localFile != null && sortedLinks.isEmpty()) {
                    val started = com.lagradost.cloudstream3.cast.TvCastManager.castLocalMedia(
                        activity = act,
                        uri = localFile,
                        title = localTitle,
                        poster = response?.posterUrl,
                        subtitles = subs,
                        startTimeMs = currentPosMs,
                        durationMs = player.getDuration(),
                        selectedSubtitleIndex = selectedSubIndex,
                    )
                    if (started) {
                        afterCastStarted()
                    } else {
                        if (com.lagradost.cloudstream3.cast.TvCastManager.state.value.errorMessage == null) {
                            showToast(R.string.cast_start_failed, Toast.LENGTH_SHORT)
                        }
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                } else if (sortedLinks.isNotEmpty()) {
                    // A bare link (DownloadedPlayerActivity, "open URL", BasicLink playback) has
                    // no ResultEpisode metadata; cast the current link list directly instead of
                    // silently doing nothing.
                    val castTitle = response?.name
                        ?: (currentMeta as? ResultEpisode)?.headerName
                        ?: currentLink?.url?.substringAfterLast('/')?.substringBefore('?')
                            ?.takeIf { it.isNotBlank() }
                    val started = com.lagradost.cloudstream3.cast.TvCastManager.castMedia(
                        activity = act,
                        apiName = response?.apiName ?: "",
                        isMovie = response?.type?.isMovieType() ?: true,
                        title = castTitle,
                        poster = response?.posterUrl,
                        currentEpisodeIndex = safeEpIndex,
                        episodes = fallbackEpisodes,
                        links = sortedLinks,
                        subtitles = subs,
                        startIndex = startIdx,
                        startTimeMs = currentPosMs,
                        durationMs = player.getDuration(),
                        selectedSubtitleIndex = selectedSubIndex,
                        isLive = isLiveStream,
                    )
                    if (started) {
                        afterCastStarted()
                    } else {
                        if (com.lagradost.cloudstream3.cast.TvCastManager.state.value.errorMessage == null) {
                            showToast(R.string.cast_start_failed, Toast.LENGTH_SHORT)
                        }
                        player.handleEvent(CSPlayerEvent.Play)
                    }
                }
            }

            // A TV with no Cast support can still play through its own browser via the LAN
            // page. Register the same stream the cast flow would use and hand off a QR code.
            val browserLocalUri = localUri?.takeIf { sortedLinks.isEmpty() }
            val browserLink = currentLink ?: sortedLinks.getOrNull(startIdx) ?: sortedLinks.firstOrNull()
            val showBrowserPlay: (com.lagradost.cloudstream3.cast.CastProxyServer.StreamEntry, String) -> Unit =
                { entry, browserTitle ->
                    val playUrl = com.lagradost.cloudstream3.cast.CastProxyServer.getPlayUrl(act, entry)
                    if (playUrl == null) {
                        com.lagradost.cloudstream3.cast.CastProxyServer.discardSession(entry.token)
                        showToast(R.string.cast_browser_unavailable, Toast.LENGTH_LONG)
                    } else {
                        // The phone has to keep the socket and Wi-Fi alive while the TV reads it.
                        com.lagradost.cloudstream3.cast.CastProxyService.start(act)
                        com.lagradost.cloudstream3.cast.RemotePlayQrDialog.show(
                            act,
                            playUrl,
                            browserTitle,
                        ) {
                            if (!com.lagradost.cloudstream3.cast.CastProxySessionPolicy
                                    .hasSeenRequest(entry.lastClientActivityMs)
                            ) {
                                com.lagradost.cloudstream3.cast.CastProxyServer.discardSession(entry.token)
                                com.lagradost.cloudstream3.cast.CastProxyService.stopIfIdle(act)
                            }
                        }
                    }
                }
            val onBrowserPlay: (() -> Unit)? = when {
                browserLocalUri != null -> {
                    {
                        val localUri = browserLocalUri
                        // ContentResolver queries for SAF content:// files must not run on the UI
                        // thread; describe once, register off-main, then show the QR on main.
                        viewLifecycleOwner.lifecycleScope.launch {
                            val media = com.lagradost.cloudstream3.cast.CastProxyServer
                                .describeLocalMedia(act, localUri)
                            val entry = media?.let {
                                withContext(Dispatchers.IO) {
                                    com.lagradost.cloudstream3.cast.CastProxyServer
                                        .registerLocalStream(act, localUri, subs, it, browser = true)
                                }
                            }
                            if (entry == null) {
                                val isPlaylist = media?.let {
                                    com.lagradost.cloudstream3.cast.CastProxyServer
                                        .isLocalPlaylist(it.extension)
                                } == true
                                showToast(
                                    if (isPlaylist) R.string.cast_error_local_playlist
                                    else R.string.cast_browser_unavailable,
                                    Toast.LENGTH_LONG,
                                )
                            } else {
                                showBrowserPlay(entry, localTitle)
                            }
                        }
                    }
                }
                browserLink != null -> {
                    {
                        val entry = com.lagradost.cloudstream3.cast.CastProxyServer
                            .registerStream(browserLink, subs, browser = true)
                        showBrowserPlay(entry, response?.name ?: browserLink.name)
                    }
                }
                else -> null
            }

            if (com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(act)) {
                triggerCast()
            } else {
                com.lagradost.cloudstream3.cast.TvCastPickerSheet.show(
                    act,
                    viewLifecycleOwner,
                    onBrowserPlay = onBrowserPlay,
                ) {
                    triggerCast()
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            com.lagradost.cloudstream3.cast.TvCastManager.state.collectLatest { _ ->
                val connected = com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(activity)
                val icon = if (connected) R.drawable.ic_cast_connected_24 else R.drawable.ic_cast_24
                playerBinding?.playerCastButton?.setImageResource(icon)
            }
        }

        observe(viewModel.currentStamps) { (stamps, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe
            player.addTimeStamps(stamps)
        }

        observe(viewModel.currentSubtitles) { (subtitles, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe
            player.setActiveSubtitles(subtitles)

            // If the file is downloaded then do not select auto select the subtitles
            // Downloaded subtitles cannot be selected immediately after loading since
            // player.getCurrentPreferredSubtitle() cannot fetch data from non-loaded subtitles
            // Resulting in unselecting the downloaded subtitle
            if (subtitles.lastOrNull()?.origin != SubtitleOrigin.DOWNLOADED_FILE) {
                autoSelectSubtitles()
            }
        }
        observe(viewModel.loadingLinks) { (loading, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe

            when (loading) {
                is Resource.Loading -> {
                    releasePlayer()
                }

                is Resource.Success -> {
                    startPlayer()
                }

                is Resource.Failure -> {
                    showToast(loading.errorString, Toast.LENGTH_LONG)
                    startPlayer()
                }
            }
        }

        observe(viewModel.currentLinks) { (_, instance) ->
            if (instance != viewModel.state.instance) return@observe // Outdated observe

            val sortedLinks = viewModel.state.sortLinks(currentQualityProfile)
            val usableLinks = sortedLinks.count { link -> link.shouldUseLink }

            val turnVisible = usableLinks > 0 && viewModel.generator?.canSkipLoading == true
            val wasGone = binding.overlayLoadingSkipButton.isGone

            binding.overlayLoadingSkipButton.apply {
                isVisible = turnVisible

                if (usableLinks == 0) {
                    setText(R.string.skip_loading)
                } else {
                    @SuppressLint("SetTextI18n")
                    text = "${context.getString(R.string.skip_loading)} (${usableLinks})"
                }
            }

            safe {
                if (!isPlayerActive.get() && usableLinks > 0) {
                    val hasHighPriority = viewModel.state.links.any { link ->
                        getLinkPriority(currentQualityProfile, link.first) >=
                                QualityDataHelper.AUTO_SKIP_PRIORITY
                    }
                    if (hasHighPriority || usableLinks >= 3) {
                        delayedStartPlayerJob?.cancel()
                        delayedStartPlayerJob = null
                        startPlayer()
                    } else {
                        delayedStartPlayerJob?.cancel()
                        val expectedInstance = instance
                        delayedStartPlayerJob = viewModel.viewModelScope.launch {
                            kotlinx.coroutines.delay(1200)
                            if (isAdded && viewModel.state.instance == expectedInstance && !isPlayerActive.get()) {
                                val currentUsable = viewModel.state.sortLinks(currentQualityProfile).count { it.shouldUseLink }
                                if (currentUsable > 0) {
                                    startPlayer()
                                }
                            }
                        }
                    }
                } else if (isPlayerActive.get() && usableLinks > 1) {
                    checkForSeamlessQualityUpgrade()
                }
            }

            if (turnVisible && wasGone) {
                binding.overlayLoadingSkipButton.requestFocus()
            }
        }
    }
}

@Suppress("DEPRECATION")
inline fun <reified T : Serializable> Bundle.getSafeSerializable(key: String): T? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) getSerializable(key) as? T else getSerializable(
        key,
        T::class.java
    )
