package com.lagradost.cloudstream3.ui.result

import android.annotation.SuppressLint
import android.app.Dialog
import android.os.Bundle
import android.util.LruCache
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import coil3.dispose
import coil3.size.Size
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.result.EpisodeAdapter.Companion.getPlayerAction
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiDubstatusSettings
import com.lagradost.cloudstream3.utils.AppUtils.toJson
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.getVideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.Event
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialogInstant
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UiImage
import com.lagradost.cloudstream3.utils.setText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val START_ACTION_RESUME_LATEST = 6
const val START_ACTION_LOAD_EP = 7

/**
 * Future proofed way to mark episodes as watched
 **/
enum class VideoWatchState {
    /** Default value when no key is set */
    None,
    Watched
}

@Serializable
data class ResultEpisode(
    @SerialName("headerName") val headerName: String,
    @SerialName("name") val name: String?,
    @SerialName("poster") val poster: String?,
    @SerialName("episode") val episode: Int,
    @SerialName("seasonIndex") val seasonIndex: Int?, // this is the "season" index used season names
    @SerialName("season") val season: Int?, // this is the display
    @SerialName("data") val data: String,
    @SerialName("apiName") val apiName: String,
    @SerialName("id") val id: Int,
    @SerialName("index") val index: Int,
    @SerialName("position") val position: Long, // time in MS
    @SerialName("duration") val duration: Long, // duration in MS
    @SerialName("score") val score: Score?,
    @SerialName("description") val description: String?,
    @SerialName("isFiller") val isFiller: Boolean?,
    @SerialName("tvType") val tvType: TvType,
    @SerialName("parentId") val parentId: Int,
    /** Conveys if the episode itself is marked as watched. */
    @SerialName("videoWatchState") val videoWatchState: VideoWatchState,
    /** Sum of all previous season episode counts + episode. */
    @SerialName("totalEpisodeIndex") val totalEpisodeIndex: Int? = null,
    @SerialName("airDate") val airDate: Long? = null,
    @SerialName("runTime") val runTime: Int? = null,
    @SerialName("seasonData") val seasonData: SeasonData? = null,
)

fun ResultEpisode.getRealPosition(): Long {
    if (duration <= 0) return 0
    val percentage = position * 100 / duration
    if (percentage <= 5 || percentage >= 95) return 0
    return position
}

fun ResultEpisode.getDisplayPosition(): Long {
    if (duration <= 0) return 0
    val percentage = position * 100 / duration
    if (percentage <= 1) return 0
    if (percentage <= 5) return 5 * duration / 100
    if (percentage >= 95) return duration
    return position
}

fun buildResultEpisode(
    headerName: String,
    name: String? = null,
    poster: String? = null,
    episode: Int,
    seasonIndex: Int? = null,
    season: Int? = null,
    data: String,
    apiName: String,
    id: Int,
    index: Int,
    rating: Score? = null,
    description: String? = null,
    isFiller: Boolean? = null,
    tvType: TvType,
    parentId: Int,
    totalEpisodeIndex: Int? = null,
    airDate: Long? = null,
    runTime: Int? = null,
    seasonData: SeasonData? = null,
): ResultEpisode {
    val posDur = getViewPos(id)
    val videoWatchState = getVideoWatchState(id) ?: VideoWatchState.None
    return ResultEpisode(
        headerName = headerName,
        name = name,
        poster = poster,
        episode = episode,
        seasonIndex = seasonIndex,
        season = season,
        data = data,
        apiName = apiName,
        id = id,
        index = index,
        position = posDur?.position ?: 0,
        duration = posDur?.duration ?: 0,
        score = rating,
        description = description,
        isFiller = isFiller,
        tvType = tvType,
        parentId = parentId,
        videoWatchState = videoWatchState,
        totalEpisodeIndex = totalEpisodeIndex,
        airDate = airDate,
        runTime = runTime,
        seasonData = seasonData
    )
}

/** 0f-1f */
fun ResultEpisode.getWatchProgress(): Float {
    if (duration <= 0L) return 0f
    return (getDisplayPosition() / 1000).toFloat() / (duration / 1000).toFloat()
}

object ResultFragment {
    private const val URL_BUNDLE = "url"
    private const val NAME_BUNDLE = "name"
    private const val API_NAME_BUNDLE = "apiName"
    private const val SEASON_BUNDLE = "season"
    private const val EPISODE_BUNDLE = "episode"
    private const val START_ACTION_BUNDLE = "startAction"
    private const val START_VALUE_BUNDLE = "startValue"
    private const val RESTART_BUNDLE = "restart"
    const val POSTER_URL_BUNDLE = "posterUrl"
    const val POSTER_HEADERS_BUNDLE = "posterHeaders"
    const val TRANSITION_NAME_BUNDLE = "transitionName"

    private val logoTitleToggleCache = LruCache<String, Boolean>(100)

    fun newInstance(
        card: SearchResponse, startAction: Int = 0, startValue: Int? = null
    ): Bundle {
        return Bundle().apply {
            putString(URL_BUNDLE, card.url)
            putString(API_NAME_BUNDLE, card.apiName)
            putString(NAME_BUNDLE, card.name)
            putString(POSTER_URL_BUNDLE, card.posterUrl)
            val pHeaders = card.posterHeaders
            if (!pHeaders.isNullOrEmpty()) {
                putString(POSTER_HEADERS_BUNDLE, pHeaders.toJson())
            }
            if (card is DataStoreHelper.ResumeWatchingResult) {
                if (card.season != null)
                    putInt(SEASON_BUNDLE, card.season)
                if (card.episode != null)
                    putInt(EPISODE_BUNDLE, card.episode)
            }
            putInt(START_ACTION_BUNDLE, startAction)
            if (startValue != null)
                putInt(START_VALUE_BUNDLE, startValue)

            putBoolean(RESTART_BUNDLE, true)
        }
    }

    fun newInstance(
        url: String,
        apiName: String,
        name: String,
        startAction: Int = 0,
        startValue: Int = 0
    ): Bundle {
        return Bundle().apply {
            putString(URL_BUNDLE, url)
            putString(API_NAME_BUNDLE, apiName)
            putString(NAME_BUNDLE, name)
            putInt(START_ACTION_BUNDLE, startAction)
            putInt(START_VALUE_BUNDLE, startValue)
            putBoolean(RESTART_BUNDLE, true)
        }
    }

    fun updateUI(id: Int? = null) {
        updateUIEvent.invoke(id)
    }

    val updateUIEvent = Event<Int?>()

    data class StoredData(
        val url: String,
        val apiName: String,
        val name: String,
        val showFillers: Boolean,
        val dubStatus: DubStatus,
        val start: AutoResume?,
        val playerAction: Int,
        val restart: Boolean,
        val posterUrl: String? = null,
        val posterHeaders: Map<String, String>? = null,
        val transitionName: String? = null,
    )

    fun bindLogo(
        url: String?,
        headers: Map<String, String>?,
        logoView: ImageView,
        titleView: TextView
    ) {
        val logoKey = url?.takeIf { it.isNotBlank() }
        if (logoKey != null &&
            logoView.getTag(R.id.logo_url_tag) == logoKey &&
            logoView.drawable != null
        ) {
            return
        }
        logoView.setTag(R.id.logo_url_tag, logoKey)

        // Cancel any pending image load to avoid race conditions when scrolling fast
        logoView.dispose()
        logoView.setImageDrawable(null)

        // Clean up the views completely before we do anything.
        // This stops weird state bleeding when RecyclerView recycles these views.
        logoView.clearAnimation()
        titleView.clearAnimation()
        logoView.setOnClickListener(null)
        titleView.setOnClickListener(null)
        logoView.isEnabled = true
        titleView.isEnabled = true
        logoView.alpha = 1f
        titleView.alpha = 1f

        // CloudStream convention for TV touch focus
        logoView.isFocusable = true
        logoView.isFocusableInTouchMode = isLayout(TV)
        titleView.isFocusable = true
        titleView.isFocusableInTouchMode = isLayout(TV)

        if (url.isNullOrBlank()) {
            logoView.isVisible = false
            titleView.isVisible = true
            return
        }

        // Grab the toggle state from our session cache (in case they've clicked it before)
        val isShowingTitle = logoTitleToggleCache.get(url) == true

        // Keep title text visible while the logo PNG downloads so the hero never flashes blank.
        logoView.isVisible = false
        titleView.isVisible = true

        // Hiding logo, showing title
        logoView.setOnClickListener {
            val wasFocused = logoView.isFocused
            logoTitleToggleCache.put(url, true)
            logoView.isVisible = false
            titleView.isVisible = true
            if (wasFocused) titleView.requestFocus()
        }

        // Hiding title, showing logo
        titleView.setOnClickListener {
            val wasFocused = titleView.isFocused
            logoTitleToggleCache.put(url, false)
            logoView.isVisible = true
            titleView.isVisible = false
            if (wasFocused) logoView.requestFocus()
        }

        logoView.loadImage(
            imageData = UiImage.Image(url, headers = headers),
            builder = {
                size(Size.ORIGINAL)
                listener(
                    onSuccess = { _, _ ->
                        // Only show the logo if the user hasn't already toggled to the title while we were loading
                        if (logoTitleToggleCache.get(url) != true) {
                            logoView.isVisible = true
                            titleView.isVisible = false
                        }
                    },
                    onError = { _, _ ->
                        // If the logo is broken or missing, force the title text and disable the toggle so they aren't stuck with a blank image
                        val wasFocused = logoView.isFocused
                        logoView.isVisible = false
                        titleView.isVisible = true
                        titleView.setOnClickListener(null)
                        if (wasFocused) titleView.requestFocus()
                    },
                    onCancel = {
                        // If we manually cancelled it (like when scrolling away), just do nothing
                    }
                )
            }
        )
    }
    fun Fragment.getStoredData(): StoredData? {
        val context = this.context ?: this.activity ?: return null
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(context)
        val url = arguments?.getString(URL_BUNDLE) ?: return null
        val apiName = arguments?.getString(API_NAME_BUNDLE) ?: return null
        val name = arguments?.getString(NAME_BUNDLE) ?: return null
        val showFillers =
            settingsManager.getBoolean(context.getString(R.string.show_fillers_key), false)
        val dubStatus = if (context.getApiDubstatusSettings()
                .contains(DubStatus.Dubbed)
        ) DubStatus.Dubbed else DubStatus.Subbed
        val startAction = arguments?.takeIf { it.containsKey(START_ACTION_BUNDLE) }
            ?.getInt(START_ACTION_BUNDLE)

        val playerAction = getPlayerAction(context)

        val restart = arguments?.getBoolean(RESTART_BUNDLE) ?: false

        val startValue = arguments?.takeIf { it.containsKey(START_VALUE_BUNDLE) }?.getInt(START_VALUE_BUNDLE)
        val resumeEpisode = arguments?.takeIf { it.containsKey(EPISODE_BUNDLE) }?.getInt(EPISODE_BUNDLE)
        val resumeSeason = arguments?.takeIf { it.containsKey(SEASON_BUNDLE) }?.getInt(SEASON_BUNDLE)

        // Read-only: the arguments bundle is the only copy of a one-shot start action after
        // process death. Consumption is owned by ResultViewModel2 instead.
        val start = startAction?.takeIf { it != 0 }?.let { action ->
            AutoResume(
                startAction = action,
                id = startValue,
                episode = resumeEpisode,
                season = resumeSeason
            )
        }
        val posterUrl = arguments?.getString(POSTER_URL_BUNDLE)
        val posterHeadersJson = arguments?.getString(POSTER_HEADERS_BUNDLE)
        val posterHeaders = tryParseJson<Map<String, String>>(posterHeadersJson)
        val transitionName = arguments?.getString(TRANSITION_NAME_BUNDLE)
        return StoredData(url, apiName, name, showFillers, dubStatus, start, playerAction, restart, posterUrl, posterHeaders, transitionName)
    }

    fun Fragment.loadResultData(viewModel: ResultViewModel2, storedData: StoredData) {
        viewModel.load(
            activity,
            storedData.url,
            storedData.apiName,
            storedData.showFillers,
            storedData.dubStatus,
            storedData.start
        )
    }

    fun Fragment.reloadResultViewModel(viewModel: ResultViewModel2, forceReload: Boolean) {
        if (!viewModel.hasLoaded() || forceReload) {
            val storedData = getStoredData() ?: return
            loadResultData(viewModel, storedData)
        }
    }

    fun Fragment.renderSelectPopup(
        popup: SelectPopup?,
        currentDialog: Dialog?,
        setDialog: (Dialog?) -> Unit
    ) {
        currentDialog?.setOnDismissListener(null)
        currentDialog?.dismissSafe(activity)
        if (popup == null) {
            setDialog(null)
            return
        }

        val dialog = activity?.let { act ->
            val options = popup.getOptions(act)
            val title = popup.getTitle(act)
            var handled = false

            act.showBottomDialogInstant(
                options, title, {
                    if (!handled) {
                        handled = true
                        setDialog(null)
                        popup.callback(null)
                    }
                }, {
                    if (!handled) {
                        handled = true
                        setDialog(null)
                        popup.callback(it)
                    }
                }
            )
        }
        setDialog(dialog)
    }

    fun Fragment.renderLoadedLinksDialog(
        load: LinkProgress?,
        viewModel: ResultViewModel2,
        currentDialog: Dialog?,
        setDialog: (Dialog?) -> Unit
    ) {
        if (load == null) {
            currentDialog?.setOnDismissListener(null)
            currentDialog?.dismissSafe(activity)
            setDialog(null)
            return
        }
        var dialog = currentDialog
        if (dialog?.isShowing != true) {
            dialog?.setOnDismissListener(null)
            dialog?.dismissSafe(activity)
            dialog = null
        }
        if (dialog == null) {
            dialog = context?.let { ctx ->
                BottomSheetDialog(ctx).apply {
                    setContentView(R.layout.bottom_loading)
                    findViewById<android.view.View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                        com.lagradost.cloudstream3.utils.GlassHelper.applyDialogSurface(this, sheet, 28)
                    }
                    setOnDismissListener {
                        setDialog(null)
                        viewModel.cancelLinks()
                    }
                    setCanceledOnTouchOutside(true)
                    show()
                }
            }
        }
        setDialog(dialog)
        dialog?.findViewById<MaterialButton>(R.id.overlay_loading_skip_button)?.apply {
            if (load.linksLoaded <= 0) {
                isInvisible = true
            } else {
                setOnClickListener {
                    viewModel.skipLoading()
                }
                isVisible = true
                @SuppressLint("SetTextI18n")
                text = "${context.getString(R.string.skip_loading)} (${load.linksLoaded})"
            }
        }
    }

    fun bindResultMetadataHeader(
        data: ResultData,
        vpnView: TextView,
        infoView: TextView,
        noEpisodesView: TextView,
        titleView: TextView,
        siteView: TextView,
        typeView: TextView,
        yearView: TextView,
        durationView: TextView,
        ratingView: TextView,
        statusView: TextView,
        contentRatingView: TextView,
        nextAiringView: TextView,
        nextAiringTimeView: TextView
    ) {
        vpnView.setText(data.vpnText)
        infoView.setText(data.metaText)
        noEpisodesView.setText(data.noEpisodesFoundText)
        titleView.setText(data.titleText)
        val rawApiName = data.apiName.asStringNull(siteView.context) ?: ""
        if (rawApiName.isNotBlank()) {
            siteView.text = ProviderHealthHelper.formatProviderLabel(rawApiName, detailed = false)
        } else {
            siteView.setText(data.apiName)
        }
        typeView.setText(data.typeText)
        yearView.setText(data.yearText)
        durationView.setText(data.durationText)
        ratingView.setText(data.ratingText)
        statusView.setText(data.onGoingText)
        contentRatingView.setText(data.contentRatingText)
        nextAiringView.setText(data.nextAiringEpisode)
        nextAiringTimeView.setText(data.nextAiringDate)
    }

}
