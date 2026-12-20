package com.lagradost.cloudstream3.ui.result

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.widget.EditText
import android.view.View
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doOnTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import coil3.asDrawable
import com.discord.panels.OverlappingPanelsLayout
import com.discord.panels.PanelState
import com.discord.panels.PanelsChildGestureRegionObserver
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.material.button.MaterialButton
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.base64Encode
import com.lagradost.cloudstream3.databinding.FragmentResultBinding
import com.lagradost.cloudstream3.databinding.FragmentResultSwipeBinding
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream3.databinding.ResultRecommendationsBinding
import com.lagradost.cloudstream3.databinding.ResultSyncBinding
import com.lagradost.cloudstream3.databinding.TrailerCustomLayoutBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.mvvm.observeNullable
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.services.SubscriptionWorkManager
import com.lagradost.cloudstream3.syncproviders.AccountManager.Companion.APP_STRING_SHARE
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_DOWNLOAD
import com.lagradost.cloudstream3.ui.download.DOWNLOAD_ACTION_LONG_CLICK
import com.lagradost.cloudstream3.ui.download.DownloadButtonSetup
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.ui.player.CSPlayerEvent
import com.lagradost.cloudstream3.ui.player.IPlayer
import com.lagradost.cloudstream3.ui.player.PlayerView
import com.lagradost.cloudstream3.ui.player.source_priority.QualityProfileDialog
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindResultMetadataHeader
import com.lagradost.cloudstream3.ui.result.ResultFragment.getStoredData
import com.lagradost.cloudstream3.ui.result.ResultFragment.loadResultData
import com.lagradost.cloudstream3.ui.result.ResultFragment.reloadResultViewModel
import com.lagradost.cloudstream3.ui.result.ResultFragment.renderLoadedLinksDialog
import com.lagradost.cloudstream3.ui.result.ResultFragment.renderSelectPopup
import com.lagradost.cloudstream3.ui.result.ResultFragment.updateUIEvent
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.SettingsGeneral.Companion.pickDownloadPath
import com.lagradost.cloudstream3.ui.settings.utils.getChooseFolderLauncher
import com.lagradost.cloudstream3.utils.AppContextUtils.getNameFull
import com.lagradost.cloudstream3.utils.AppContextUtils.isCastApiAvailable
import com.lagradost.cloudstream3.utils.AppContextUtils.loadCache
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.AppContextUtils.updateHasTrailers
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.BatteryOptimizationChecker.openBatteryOptimizationSettings
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showDialog
import com.lagradost.cloudstream3.utils.UIHelper.clipboardHelper
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.populateChips
import com.lagradost.cloudstream3.utils.UIHelper.popupMenuNoIconsAndNoStringRes
import com.lagradost.cloudstream3.utils.UIHelper.setListViewHeightBasedOnItems
import com.lagradost.cloudstream3.utils.UIHelper.setNavigationBarColorCompat
import com.lagradost.cloudstream3.utils.downloader.DownloadFileManagement.getBasePath
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import com.lagradost.cloudstream3.utils.downloader.VideoDownloadManager
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.setText
import com.lagradost.cloudstream3.utils.setTextHtml
import com.lagradost.cloudstream3.utils.txt
import com.lagradost.cloudstream3.utils.UiText
import java.net.URLEncoder
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.roundToInt

open class ResultFragmentPhone : BaseFragment<FragmentResultSwipeBinding>(
    BindingCreator.Inflate(FragmentResultSwipeBinding::inflate)
), PlayerView.Callbacks {
    private val gestureRegionsListener =
        object : PanelsChildGestureRegionObserver.GestureRegionsListener {
            override fun onGestureRegionsUpdate(gestureRegions: List<Rect>) {
                binding?.resultOverlappingPanels?.setChildGestureRegions(gestureRegions)
            }
        }

    /** Queue of pending actions that is deferred to after a custom path is set */
    private val pendingPathActions = ConcurrentLinkedDeque<Pair<Int, ResultEpisode>>()

    /**
     * Appends all actions to a queue, and asks for a user to enter the download folder if not already set up.
     *
     * Then processes the queue in the given order, only after the user has selected a folder.
     * This is to defer the download to after a file path is set, due to perms.
     * */
    private fun requirePathForActions(list: Collection<Pair<Int, ResultEpisode>>) {
        val (_, path) = context?.getBasePath() ?: return
        pendingPathActions.addAll(list)
        if (path == null) {
            /** If we have not set any download path, then ask the user for it before we download it */
            try {
                /** Give the user some info of what we are doing and why, even if it may be missed */
                showToast(R.string.download_path_pref)
                pathPicker.launch(Uri.EMPTY)
            } catch (t: Throwable) {
                logError(t)
                /** Something went wrong, TV Device?
                 * Use the fallback behavior of just downloading it even if no path is selected,
                 * and hope it works */
                processPendingActions()
            }
        } else {
            /**
             * Otherwise dispatch everything, as we already have a valid download path
             * Even if this is "wrong", we do not care as the user has entered something
             * */
            processPendingActions()
        }
    }

    /** Clear all the items in the queue and dispatch them to the viewmodel in order */
    private fun processPendingActions() = viewModel.viewModelScope.launchSafe {
        val drained = mutableListOf<Pair<Int, ResultEpisode>>()
        while (true) {
            val next = pendingPathActions.pollFirst() ?: break
            drained.add(next)
        }
        val batchDownloadEpisodes = drained
            .filter { it.first == ACTION_DOWNLOAD_EPISODE }
            .map { it.second }
        if (batchDownloadEpisodes.size > 1) {
            viewModel.queueBatchDownloads(batchDownloadEpisodes)
            drained.filter { it.first != ACTION_DOWNLOAD_EPISODE }.forEach { (action, data) ->
                viewModel.handleAction(EpisodeClickEvent(action, data))
            }
        } else {
            drained.forEach { (action, data) ->
                viewModel.handleAction(EpisodeClickEvent(action, data))
            }
        }
    }

    private val pathPicker = getChooseFolderLauncher { uri, path ->
        if (uri == null) {
            /** No path selected, clear the list without acting on it, canceling */
            if (!pendingPathActions.isEmpty()) {
                /** Only show on non-empty, just in case */
                showToast(R.string.download_canceled)
                pendingPathActions.clear()
            }
        } else {
            /** Select the folder, and dispatch everything */
            pickDownloadPath(uri, path)
            processPendingActions()
        }
    }

    protected lateinit var viewModel: ResultViewModel2
    protected lateinit var syncModel: SyncViewModel

    protected var resultBinding: FragmentResultBinding? = null
    protected var recommendationBinding: ResultRecommendationsBinding? = null
    protected var syncBinding: ResultSyncBinding? = null

    var player: IPlayer = CS3IPlayer()
    protected open var hasPipModeSupport: Boolean = false
    protected open var isFullScreenPlayer: Boolean = true
    protected open var lockRotation: Boolean = true
    protected var playerBinding: TrailerCustomLayoutBinding? = null
    protected var isShowing: Boolean = false

    protected var playerHostView: PlayerView? = null

    open fun updateUIVisibility() {}

    protected fun uiReset() {
        isShowing = false
        updateUIVisibility()
    }

    open fun showMirrorsDialogue() {}
    open fun showTracksDialogue() {}
    open fun openOnlineSubPicker(
        context: android.content.Context,
        loadResponse: LoadResponse?,
        dismissCallback: () -> Unit
    ) {}

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedElementEnterTransition = android.transition.TransitionSet().apply {
            addTransition(android.transition.ChangeBounds())
            addTransition(android.transition.ChangeTransform())
            addTransition(android.transition.ChangeImageTransform())
            duration = 320L
            interpolator = android.view.animation.DecelerateInterpolator()
        }
        sharedElementReturnTransition = android.transition.TransitionSet().apply {
            addTransition(android.transition.ChangeBounds())
            addTransition(android.transition.ChangeTransform())
            addTransition(android.transition.ChangeImageTransform())
            duration = 280L
            interpolator = android.view.animation.DecelerateInterpolator()
        }
        PanelsChildGestureRegionObserver.Provider.get().apply {
            resultBinding?.resultCastItems?.let { register(it) }
        }
    }

    var currentTrailers: List<Pair<ExtractorLink, String>> = emptyList()
    var currentTrailerIndex = 0
    private var hasTrailerVideoReady = false

    override fun nextMirror() {
        currentTrailerIndex++
        loadTrailer()
    }

    override fun hasNextMirror(): Boolean {
        return currentTrailerIndex + 1 < currentTrailers.size
    }

    override fun playerError(exception: Throwable) {
        if (player.getIsPlaying()) { // because we don't want random toasts in player
            playerHostView?.playerError(exception)
        } else {
            hasTrailerVideoReady = false
            updateTrailerVisibility(showTrailer = false)
            nextMirror()
        }
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        super.playerDimensionsLoaded(width, height)
        if (width > 0 && height > 0 && currentTrailers.isNotEmpty() && LoadResponse.isTrailersEnabled) {
            hasTrailerVideoReady = true
            updateTrailerVisibility(showTrailer = true)
        }
    }

    private fun updateTrailerVisibility(showTrailer: Boolean) {
        val showPoster = !showTrailer && !isFullScreenPlayer
        resultBinding?.apply {
            if (showTrailer) {
                bindLogo(
                    url = null,
                    headers = null,
                    logoView = backgroundPosterWatermarkBadge,
                    titleView = resultTitle
                )
            }
            resultSmallscreenHolder.isVisible = showTrailer && !isFullScreenPlayer
            resultPosterBackgroundHolder.apply {
                if (showPoster && alpha < 1f) {
                    val fadeIn: Animation = AlphaAnimation(alpha, 1.0f).apply {
                        interpolator = DecelerateInterpolator()
                        duration = 200
                        fillAfter = true
                    }
                    clearAnimation()
                    startAnimation(fadeIn)
                } else if (!showPoster && alpha > 0f) {
                    val fadeOut: Animation = AlphaAnimation(alpha, 0.0f).apply {
                        interpolator = DecelerateInterpolator()
                        duration = 200
                        fillAfter = true
                    }
                    clearAnimation()
                    startAnimation(fadeOut)
                }
            }
            resultSmallscreenHolder.descendantFocusability = if (showTrailer) {
                ViewGroup.FOCUS_AFTER_DESCENDANTS
            } else {
                ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            binding?.resultFullscreenHolder?.isVisible = showTrailer && isFullScreenPlayer
        }
    }

    private fun loadTrailer(index: Int? = null) {
        hasTrailerVideoReady = false
        val isSuccess =
            currentTrailers.getOrNull(index ?: currentTrailerIndex)
                ?.let { (extractedTrailerLink, _) ->
                    context?.let { ctx ->
                        player.onPause()
                        player.loadPlayer(
                            ctx,
                            false,
                            extractedTrailerLink,
                            null,
                            startPosition = 0L,
                            subtitles = emptySet(),
                            subtitle = null,
                            autoPlay = false,
                            preview = false
                        )
                        true
                    } ?: run {
                        false
                    }
                } ?: run {
                false
            }
        // Keep the poster cleanly visible instead of flashing an empty black box until a trailer frame actually loads.
        updateTrailerVisibility(showTrailer = isSuccess && hasTrailerVideoReady)
    }

    private fun setTrailers(trailers: List<Pair<ExtractorLink, String>>?) {
        context?.updateHasTrailers()
        if (!LoadResponse.isTrailersEnabled) return
        currentTrailers = trailers?.sortedBy { -it.first.quality } ?: emptyList()
        loadTrailer()
    }

    private val onUpdateUICallback: (Int?) -> Unit = { updateUI(it) }
    private val onReloadViewModelCallback: (Boolean) -> Unit = { reloadViewModel(it) }

    override fun onDestroyView() {
        popupDialog?.dismissSafe(activity)
        popupDialog = null
        loadingDialog?.dismissSafe(activity)
        loadingDialog = null

        PanelsChildGestureRegionObserver.Provider.get().let { obs ->
            resultBinding?.resultCastItems?.let {
                obs.unregister(it)
            }

            obs.removeGestureRegionsUpdateListener(gestureRegionsListener)
        }

        updateUIEvent -= onUpdateUICallback
        if (::viewModel.isInitialized) viewModel.cancelSpeculativePrewarm()
        playerHostView?.release()
        player = playerHostView?.player ?: CS3IPlayer()
        playerHostView = null
        playerBinding = null
        resultBinding?.resultScroll?.setOnClickListener(null)
        resultBinding = null
        syncBinding = null
        recommendationBinding = null
        activity?.detachBackPressedCallback(this@ResultFragmentPhone.toString())
        super.onDestroyView()
    }

    override fun onDestroy() {
        playerHostView?.release()
        playerHostView = null
        super.onDestroy()
    }

    var loadingDialog: Dialog? = null
    var popupDialog: Dialog? = null

    /**
     * Sets next focus to allow navigation up and down between 2 views
     * if either of them is null nothing happens.
     **/
    private fun setFocusUpAndDown(upper: View?, down: View?) {
        if (upper == null || down == null) return
        upper.nextFocusDownId = down.id
        down.nextFocusUpId = upper.id
    }

    var selectSeason: String? = null
    var selectEpisodeRange: String? = null

    private fun setUrl(url: String?) {
        if (url == null) {
            binding?.resultOpenInBrowser?.isVisible = false
            return
        }

        val valid = url.startsWith("http")

        binding?.resultOpenInBrowser?.apply {
            isVisible = valid
            setOnClickListener {
                context?.openBrowser(url)
            }
        }

        resultBinding?.resultReloadConnectionOpenInBrowser?.setOnClickListener {
            view?.context?.openBrowser(url)
        }

        resultBinding?.resultMetaSite?.setOnClickListener {
            view?.context?.openBrowser(url)
        }
    }

    private fun reloadViewModel(forceReload: Boolean) =
        reloadResultViewModel(viewModel, forceReload)

    override fun onResume() {
        afterPluginsLoadedEvent += onReloadViewModelCallback
        activity?.setNavigationBarColorCompat(R.attr.primaryBlackBackground)
        context?.let { ctx ->
            playerHostView?.onResume(ctx)
            playerHostView?.setupKeyEventListener()
        }
        updateTrailerVisibility(showTrailer = hasTrailerVideoReady && currentTrailers.isNotEmpty() && LoadResponse.isTrailersEnabled)
        super.onResume()
        PanelsChildGestureRegionObserver.Provider.get()
            .addGestureRegionsUpdateListener(gestureRegionsListener)
    }

    override fun onStop() {
        afterPluginsLoadedEvent -= onReloadViewModelCallback
        playerHostView?.onStop()
        super.onStop()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun updateUI(id: Int?) {
        syncModel.updateUserData()
        viewModel.reloadEpisodes()
    }

    override fun onBindingCreated(binding: FragmentResultSwipeBinding, savedInstanceState: Bundle?) {
        // Set up sub-binding references
        viewModel = ViewModelProvider(this)[ResultViewModel2::class.java]
        syncModel = ViewModelProvider(this)[SyncViewModel::class.java]
        updateUIEvent += onUpdateUICallback

        resultBinding = binding.fragmentResult
        recommendationBinding = binding.resultRecommendations
        syncBinding = binding.resultSync

        com.lagradost.cloudstream3.cast.TvCastMiniControllerHelper.bind(
            binding.dlnaMiniController.root,
            requireActivity(),
            viewLifecycleOwner
        )

        // Set up trailer player
        val ctx = context ?: return
        playerHostView = PlayerView(ctx)
        playerHostView?.player = player
        playerHostView?.hasPipModeSupport = hasPipModeSupport
        playerHostView?.callbacks = this
        playerHostView?.bindViews(binding.root)
        playerBinding = binding.root.findViewById<View?>(R.id.player_holder)?.let {
            TrailerCustomLayoutBinding.bind(it)
        }
        playerHostView?.initialize()

        // ===== setup =====
        val storedData = getStoredData() ?: return

        storedData.transitionName?.let { tName ->
            resultBinding?.resultPosterBackground?.let { pBg ->
                androidx.core.view.ViewCompat.setTransitionName(pBg, tName)
            }
        }

        if (storedData.posterUrl != null || storedData.name.isNotBlank()) {
            resultBinding?.apply {
                resultFinishLoading.isVisible = true
                resultLoading.isVisible = false
                storedData.posterUrl?.let { pUrl ->
                    resultPosterBackground.loadImage(pUrl, headers = storedData.posterHeaders)
                }
                if (storedData.name.isNotBlank()) {
                    resultTitle.text = storedData.name
                }
            }
        }

        if (GlassHelper.isLiquidGlassEnabled(ctx)) {
            try {
                val isLight = GlassHelper.isLightTheme(ctx)
                val pillTextColor = (if (isLight) "#0F1117" else "#F5F6F8").toColorInt()
                val pillBgTint = android.content.res.ColorStateList.valueOf(
                    (if (isLight) "#FAFFFFFF" else "#D914151A").toColorInt()
                )
                val pillStrokeColor = android.content.res.ColorStateList.valueOf(
                    (if (isLight) "#240F172A" else "#24FFFFFF").toColorInt()
                )
                val pillTextCsl = ColorStateList.valueOf(pillTextColor)
                val strokeW = ((if (isLight) 0.85f else 0.75f) * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                val cornerR = 999.toPx

                resultBinding?.apply {
                    listOf(resultSeasonButton, resultEpisodeSelect, resultDubSelect, resultSortButton).forEach { btn ->
                        btn.cornerRadius = cornerR
                        btn.backgroundTintList = pillBgTint
                        btn.strokeColor = pillStrokeColor
                        btn.strokeWidth = strokeW
                        btn.setTextColor(pillTextColor)
                        btn.iconTint = pillTextCsl
                        TextViewCompat.setCompoundDrawableTintList(btn, pillTextCsl)
                    }
                    listOf(resultMetaSite, resultMetaContentRating).forEach { pill ->
                        pill.cornerRadius = cornerR
                        pill.backgroundTintList = pillBgTint
                        pill.strokeColor = pillStrokeColor
                        pill.strokeWidth = strokeW
                        pill.setTextColor(pillTextColor)
                    }
                    downloadButton.findViewById<MaterialButton>(R.id.download_movie_button)?.let { dlBtn ->
                        dlBtn.cornerRadius = cornerR
                        dlBtn.backgroundTintList = pillBgTint
                        dlBtn.strokeColor = pillStrokeColor
                        dlBtn.strokeWidth = strokeW
                    }
                    listOf(resultPlayMovie, resultResumeSeriesButton, resultNextSeriesButton, resultAddSync).forEach { cta ->
                        cta.cornerRadius = cornerR
                    }
                    if (isLight) {
                        val obsidianInk = ColorStateList.valueOf("#111318".toColorInt())
                        val pureWhite = ColorStateList.valueOf(android.graphics.Color.WHITE)
                        listOf(resultPlayMovie, resultResumeSeriesButton, resultNextSeriesButton).forEach { cta ->
                            cta.backgroundTintList = obsidianInk
                            cta.setTextColor(android.graphics.Color.WHITE)
                            cta.iconTint = pureWhite
                            TextViewCompat.setCompoundDrawableTintList(cta, pureWhite)
                        }
                        binding.resultBookmarkFab.apply {
                            backgroundTintList = obsidianInk
                            setTextColor(android.graphics.Color.WHITE)
                            iconTint = pureWhite
                        }
                        resultResumeSeriesTitle.setTextColor(android.graphics.Color.WHITE)
                        resultResumeSeriesProgressText.setTextColor(android.graphics.Color.WHITE)
                        androidx.core.widget.ImageViewCompat.setImageTintList(episodePlayIcon, pureWhite)
                        resultResumeSeriesProgress.setIndicatorColor(android.graphics.Color.WHITE)
                        resultResumeSeriesProgress.trackColor = "#3DFFFFFF".toColorInt()
                    }
                    resultBatchDownloadButton.setBackgroundResource(
                        if (isLight) R.drawable.search_mic_glass_bg_light else R.drawable.search_mic_glass_bg
                    )
                    resultScroll.getChildAt(0)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                }
            } catch (_: Throwable) {}
            try {
                if (savedInstanceState == null &&
                    storedData.transitionName == null &&
                    android.provider.Settings.Global.getFloat(
                        ctx.contentResolver,
                        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                        1f,
                    ) > 0f
                ) {
                    binding.root.alpha = 0f
                    binding.root.scaleX = 0.97f
                    binding.root.scaleY = 0.97f
                    binding.root.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(210L)
                        .setInterpolator(DecelerateInterpolator(1.8f))
                        .start()
                }
            } catch (_: Throwable) {}
        }

        activity?.window?.decorView?.clearFocus()
        activity?.loadCache()
        context?.updateHasTrailers()
        hideKeyboard(binding.root)
        if (storedData.restart || !viewModel.hasLoaded())
            viewModel.load(
                activity,
                storedData.url,
                storedData.apiName,
                storedData.showFillers,
                storedData.dubStatus,
                storedData.start
            )

        setUrl(storedData.url)
        syncModel.addFromUrl(storedData.url)
        val api = APIHolder.getApiFromNameNull(storedData.apiName)

        // This may not be 100% reliable, and may delay for small period
        // before resultCastItems will be scrollable again, but this does work
        // most of the time.
        binding.resultOverlappingPanels.registerEndPanelStateListeners(
            object : OverlappingPanelsLayout.PanelStateListener {
                override fun onPanelStateChange(panelState: PanelState) {
                    PanelsChildGestureRegionObserver.Provider.get().apply {
                        resultBinding?.resultCastItems?.let { register(it) }
                    }
                }
            }
        )

        // ===== ===== =====

        binding.resultSearch.isGone = storedData.name.isBlank()
        binding.resultSearch.setOnClickListener {
            QuickSearchFragment.pushSearch(activity, storedData.name)
        }

        resultBinding?.apply {
            resultReloadConnectionerror.setOnClickListener {
                loadResultData(viewModel, storedData)
            }

            resultCastItems.setLinearListLayout(
                isHorizontal = true,
                nextLeft = FOCUS_SELF,
                nextRight = FOCUS_SELF
            )
            resultCastItems.setRecycledViewPool(ActorAdaptor.sharedPool)
            resultCastItems.adapter = ActorAdaptor()
            resultEpisodes.setRecycledViewPool(EpisodeAdapter.sharedPool)
            resultEpisodes.adapter =
                EpisodeAdapter(
                    api?.hasDownloadSupport == true,
                    { episodeClick ->
                        when (episodeClick.action) {
                            ACTION_DOWNLOAD_EPISODE, ACTION_DOWNLOAD_MIRROR -> {
                                requirePathForActions(listOf(episodeClick.action to episodeClick.data))
                            }

                            else -> viewModel.handleAction(episodeClick)
                        }
                    },
                    { downloadClickEvent ->
                        DownloadButtonSetup.handleDownloadClick(downloadClickEvent)
                    }

                )

            observeNullable(viewModel.selectedSorting) {
                resultSortButton.setText(it)
            }

            var boundSortSelections: List<Pair<UiText, EpisodeSortType>>? = null
            observe(viewModel.sortSelections) { sort ->
                if (sort !== boundSortSelections) {
                    boundSortSelections = sort
                    resultBinding?.resultSortButton?.setOnClickListener { view ->
                        view?.context?.let { ctx ->
                            val names = sort
                                .mapNotNull { (text, r) ->
                                    r to (text.asStringNull(ctx) ?: return@mapNotNull null)
                                }

                            activity?.showDialog(
                                names.map { it.second },
                                viewModel.selectedSortingIndex.value ?: -1,
                                ctx.getString(R.string.sort_by),
                                false,
                                {}) { itemId ->
                                viewModel.setSort(names[itemId].first)
                            }
                        }
                    }
                }
            }

            resultScroll.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                GlassHelper.applyPosterScrollBlur(resultBinding?.resultPosterBackground, scrollY)
                val dy = scrollY - oldScrollY
                if (dy > 0) { //check for scroll down
                    binding.resultBookmarkFab.shrink()
                } else if (dy < -5) {
                    binding.resultBookmarkFab.extend()
                }
                if (!isFullScreenPlayer && player.getIsPlaying()) {
                    if (scrollY > (resultBinding?.fragmentTrailer?.playerBackground?.height
                            ?: scrollY)
                    ) {
                        player.handleEvent(CSPlayerEvent.Pause)
                    }
                }
            })
        }

        binding.apply {
            resultOverlappingPanels.setStartPanelLockState(OverlappingPanelsLayout.LockState.CLOSE)
            resultOverlappingPanels.setEndPanelLockState(OverlappingPanelsLayout.LockState.CLOSE)
            resultBack.setOnClickListener {
                activity?.popCurrentPage()
            }

            activity?.attachBackPressedCallback(this@ResultFragmentPhone.toString()) {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    runDefault()
                } else resultOverlappingPanels.closePanels()
            }

            resultMiniSync.setOnClickListener {
                if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    resultOverlappingPanels.openStartPanel()
                } else resultOverlappingPanels.closePanels()
            }

            resultSubscribe.setOnClickListener {
                viewModel.toggleSubscriptionStatus(context) { newStatus: Boolean? ->
                    if (newStatus == null) return@toggleSubscriptionStatus

                    val message = if (newStatus) {
                        // Kinda icky to have this here, but it works.
                        SubscriptionWorkManager.enqueuePeriodicWork(context)
                        R.string.subscription_new
                    } else {
                        R.string.subscription_deleted
                    }

                    val name = (viewModel.page.value as? Resource.Success)?.value?.title
                        ?: com.lagradost.cloudstream3.utils.txt(R.string.no_data)
                            .asStringNull(context) ?: ""
                    showToast(
                        com.lagradost.cloudstream3.utils.txt(message, name),
                        Toast.LENGTH_SHORT
                    )
                }
                context?.let { openBatteryOptimizationSettings(it) }
            }
            resultFavorite.setOnClickListener {
                viewModel.toggleFavoriteStatus(context) { newStatus: Boolean? ->
                    if (newStatus == null) return@toggleFavoriteStatus

                    val message = if (newStatus) {
                        R.string.favorite_added
                    } else {
                        R.string.favorite_removed
                    }

                    val name = (viewModel.page.value as? Resource.Success)?.value?.title
                        ?: com.lagradost.cloudstream3.utils.txt(R.string.no_data)
                            .asStringNull(context) ?: ""
                    showToast(
                        com.lagradost.cloudstream3.utils.txt(message, name),
                        Toast.LENGTH_SHORT
                    )
                }
            }
            val openCastPicker: (View) -> Unit = {
                activity?.let { act ->
                    com.lagradost.cloudstream3.cast.TvCastPickerSheet.show(
                        act,
                        viewLifecycleOwner
                    ) {
                        val targetEp =
                            com.lagradost.cloudstream3.cast.CastEpisodeResolver.resolveTargetEpisode(
                                movieEpisode = (viewModel.movie.value as? Resource.Success)?.value?.second,
                                resumeEpisode = viewModel.resumeWatching.value?.result,
                                visibleEpisodes = (viewModel.episodes.value as? Resource.Success)?.value,
                            )
                        if (targetEp != null) {
                            viewModel.handleAction(
                                EpisodeClickEvent(ACTION_CHROME_CAST_EPISODE, targetEp)
                            )
                        } else {
                            showToast(R.string.cast_start_failed, Toast.LENGTH_SHORT)
                        }
                    }
                }
            }
            tvCastButton.apply {
                alpha = 1f
                setOnClickListener(openCastPicker)
            }
            viewLifecycleOwner.lifecycleScope.launch {
                com.lagradost.cloudstream3.cast.TvCastManager.state.collectLatest {
                    val connected = com.lagradost.cloudstream3.cast.TvCastManager.isAnyCastConnected(activity)
                    val icon = if (connected) R.drawable.ic_cast_connected_24 else R.drawable.ic_cast_24
                    tvCastButton.setImageResource(icon)
                }
            }
            mediaRouteButton.apply {
                isGone = true
            }
        }

        playerBinding?.apply {
            playerOpenSource.setOnClickListener {
                currentTrailers.getOrNull(currentTrailerIndex)?.let { (_, ogTrailerLink) ->
                    context?.openBrowser(ogTrailerLink)
                }
            }
        }

        recommendationBinding?.apply {
            resultRecommendationsList.apply {
                spanCount = 3
                setRecycledViewPool(SearchAdapter.sharedPool)
                adapter =
                    SearchAdapter(
                        this,
                    ) { callback ->
                        SearchHelper.handleSearchClickCallback(callback)
                    }
            }
        }

        /*
        result_bookmark_button?.setOnClickListener {
            it.popupMenuNoIcons(
                items = WatchType.values()
                    .map { watchType -> Pair(watchType.internalId, watchType.stringRes) },
                //.map { watchType -> Triple(watchType.internalId, watchType.iconRes, watchType.stringRes) },
            ) {
                viewModel.updateWatchStatus(WatchType.fromInternalId(this.itemId))
            }
        }*/

        observeNullable(viewModel.resumeWatching) { resume ->
            resultBinding?.apply {
                if (resume == null) {
                    resultResumeParent.isVisible = false
                    resultPlayParent.isVisible = true
                    resultResumeProgressHolder.isVisible = false
                    return@observeNullable
                }
                resultResumeParent.isVisible = true
                resume.progress?.let { progress ->
                    resultNextSeriesButton.isVisible = false
                    resultResumeSeriesTitle.apply {
                        isVisible = !resume.isMovie
                        text =
                            if (resume.isMovie) null else context?.getNameFull(
                                resume.result.name,
                                resume.result.episode,
                                resume.result.season
                            )
                    }
                    if (resume.isMovie) {
                        resultPlayParent.isGone = true
                        resultResumeSeriesProgressText.isVisible = true
                        resultResumeSeriesProgressText.setText(progress.progressLeft)
                    }
                    resultResumeSeriesProgress.apply {
                        isVisible = true
                        this.max = progress.maxProgress
                        this.progress = progress.progress
                    }
                    resultResumeProgressHolder.isVisible = true
                } ?: run {
                    resultResumeProgressHolder.isVisible = false
                    if (!resume.isMovie) {
                        resultNextSeriesButton.isVisible = true
                        resultNextSeriesButton.text = context?.getNameFull(
                            resume.result.name,
                            resume.result.episode,
                            resume.result.season
                        )
                    }
                    resultResumeSeriesProgress.isVisible = false
                    resultResumeSeriesTitle.isVisible = false
                    resultResumeSeriesProgressText.isVisible = false
                }

                resultResumeSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
                resultNextSeriesButton.setOnClickListener {
                    resumeAction(storedData, resume)
                }
            }
        }

        observeNullable(viewModel.subscribeStatus) { isSubscribed ->
            binding.resultSubscribe.isVisible = isSubscribed != null
            if (isSubscribed == null) return@observeNullable

            val drawable = if (isSubscribed) {
                R.drawable.ic_baseline_notifications_active_24
            } else {
                R.drawable.baseline_notifications_none_24
            }

            binding.resultSubscribe.setImageResource(drawable)
        }

        observeNullable(viewModel.favoriteStatus) { isFavorite ->
            binding.resultFavorite.isVisible = isFavorite != null
            if (isFavorite == null) return@observeNullable

            val drawable = if (isFavorite) {
                R.drawable.ic_baseline_favorite_24
            } else {
                R.drawable.ic_baseline_favorite_border_24
            }

            binding.resultFavorite.setImageResource(drawable)
        }

        observeNullable(viewModel.episodes) { episodes ->
            resultBinding?.apply {
                // no failure?
                resultEpisodeLoading.isVisible = episodes is Resource.Loading
                resultEpisodes.isVisible = episodes is Resource.Success
                resultBatchDownloadButton.isVisible =
                    episodes is Resource.Success && episodes.value.isNotEmpty()

                if (episodes is Resource.Success) {
                    (resultEpisodes.adapter as? EpisodeAdapter)?.submitList(episodes.value)

                    // Show quality dialog with all sources
                    resultBatchDownloadButton.setOnLongClickListener {
                        ioSafe {
                            val defaultSources = QualityProfileDialog.getAllDefaultSources()
                            val activity = activity ?: return@ioSafe
                            activity.runOnUiThread {
                                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                QualityProfileDialog(
                                    activity,
                                    R.style.DialogFullscreenPlayer,
                                    defaultSources,
                                ).show()
                            }
                        }

                        true
                    }

                    resultBatchDownloadButton.setOnClickListener { view ->
                        val episodeStart =
                            episodes.value.firstOrNull()?.episode ?: return@setOnClickListener
                        val episodeEnd =
                            episodes.value.lastOrNull()?.episode ?: return@setOnClickListener

                        val episodeRange = if (episodeStart == episodeEnd) {
                            episodeStart.toString()
                        } else {
                            txt(
                                R.string.episodes_range,
                                episodeStart,
                                episodeEnd
                            ).asString(view.context)
                        }

                        val rangeMessage = txt(
                            R.string.download_episode_range,
                            episodeRange
                        ).asString(view.context)

                        AlertDialog.Builder(view.context, R.style.AlertDialogCustom)
                            .setTitle(R.string.download_all)
                            .setMessage(rangeMessage)
                            .setPositiveButton(R.string.yes) { _, _ ->
                                requirePathForActions(episodes.value.map { ACTION_DOWNLOAD_EPISODE to it })
                            }
                            .setNegativeButton(R.string.cancel) { _, _ -> }.show()
                    }
                }
            }
        }

        observeNullable(viewModel.movie) { data ->
            resultBinding?.apply {
                resultPlayMovie.isVisible = data is Resource.Success
                downloadButton.isVisible =
                    data is Resource.Success && viewModel.currentRepo?.api?.hasDownloadSupport == true

                (data as? Resource.Success)?.value?.let { (text, ep) ->
                    resultPlayMovie.setText(text)
                    resultPlayMovie.setOnClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_CLICK_DEFAULT, ep)
                        )
                    }
                    resultPlayMovie.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }
                    resultResumeSeriesButton.setOnLongClickListener {
                        viewModel.handleAction(
                            EpisodeClickEvent(ACTION_SHOW_OPTIONS, ep)
                        )
                        return@setOnLongClickListener true
                    }

                    val status = VideoDownloadManager.downloadStatus[ep.id]
                    downloadButton.setStatus(status)
                    downloadButton.setDefaultClickListener(
                        DownloadObjects.DownloadEpisodeCached(
                            name = ep.name,
                            poster = ep.poster,
                            episode = 0,
                            season = null,
                            id = ep.id,
                            parentId = ep.id,
                            score = ep.score,
                            description = ep.description,
                            cacheTime = System.currentTimeMillis(),
                        ),
                        null
                    ) { click ->
                        context?.let { openBatteryOptimizationSettings(it) }

                        when (click.action) {
                            DOWNLOAD_ACTION_DOWNLOAD -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_EPISODE to ep))
                            }

                            DOWNLOAD_ACTION_LONG_CLICK -> {
                                requirePathForActions(listOf(ACTION_DOWNLOAD_MIRROR to ep))
                            }

                            else -> DownloadButtonSetup.handleDownloadClick(click)
                        }
                    }
                }
            }
        }

        observe(viewModel.page) { data ->
            if (data == null) return@observe
            resultBinding?.apply {
                PanelsChildGestureRegionObserver.Provider.get().apply {
                    register(resultCastItems)
                }
                (data as? Resource.Success)?.value?.let { d ->
                    (resultEpisodes.adapter as? EpisodeAdapter)?.updateDownloadSupport(
                        viewModel.currentRepo?.api?.hasDownloadSupport == true
                    )
                    bindResultMetadataHeader(
                        data = d,
                        vpnView = resultVpn,
                        infoView = resultInfo,
                        noEpisodesView = resultNoEpisodes,
                        titleView = resultTitle,
                        siteView = resultMetaSite,
                        typeView = resultMetaType,
                        yearView = resultMetaYear,
                        durationView = resultMetaDuration,
                        ratingView = resultMetaRating,
                        statusView = resultMetaStatus,
                        contentRatingView = resultMetaContentRating,
                        nextAiringView = resultNextAiring,
                        nextAiringTimeView = resultNextAiringTime,
                    )
                    resultCastText.setText(d.actorsText)
                    resultPoster.loadImage(d.posterImage, headers = d.posterHeaders) {
                        error {
                            getImageFromDrawable(
                                context ?: return@error null,
                                R.drawable.default_cover
                            )
                        }
                    }
                    fun loadBackdrop(url: String?, allowFallback: Boolean) {
                        val targetView = resultBinding?.resultPosterBackground ?: return
                        if (targetView.getTag(R.id.result_backdrop_url_tag) == url &&
                            targetView.drawable != null
                        ) {
                            return
                        }
                        if (targetView.getTag(R.id.result_backdrop_url_tag) != url) {
                            targetView.setTag(R.id.result_backdrop_url_tag, url)
                        }
                        targetView.loadImage(
                            url,
                            headers = d.posterHeaders
                        ) {
                            listener(
                                onError = { _, _ ->
                                    val fallback = d.posterImage
                                    if (allowFallback && !fallback.isNullOrBlank() && fallback != url) {
                                        activity?.runOnUiThread {
                                            if (isAdded &&
                                                resultBinding?.resultPosterBackground === targetView &&
                                                targetView.getTag(R.id.result_backdrop_url_tag) == url
                                            ) {
                                                loadBackdrop(fallback, allowFallback = false)
                                            }
                                        }
                                    } else {
                                        activity?.runOnUiThread {
                                            if (resultBinding?.resultPosterBackground === targetView &&
                                                targetView.getTag(R.id.result_backdrop_url_tag) == url
                                            ) {
                                                targetView.setTag(R.id.result_backdrop_url_tag, null)
                                            }
                                        }
                                    }
                                },
                                onSuccess = { _, result ->
                                    val cacheKey = url ?: return@listener
                                    if (targetView.getTag(R.id.result_backdrop_url_tag) != cacheKey) {
                                        return@listener
                                    }
                                    try {
                                        val res = targetView.resources
                                        com.lagradost.cloudstream3.utils.UIHelper.createPaletteAsync(
                                            url = cacheKey,
                                            bitmapProvider = {
                                                try {
                                                    result.image.asDrawable(res).toBitmap()
                                                } catch (_: Throwable) {
                                                    null
                                                }
                                            }
                                        ) { palette ->
                                            activity?.runOnUiThread {
                                                try {
                                                    if (!isAdded || resultBinding == null) return@runOnUiThread
                                                    if (resultBinding?.resultPosterBackground !== targetView) return@runOnUiThread
                                                    if (targetView.getTag(R.id.result_backdrop_url_tag) != cacheKey) {
                                                        return@runOnUiThread
                                                    }
                                                    val darkColor = palette.getDarkVibrantColor(
                                                        palette.getDarkMutedColor(
                                                            palette.getDominantColor(android.graphics.Color.TRANSPARENT)
                                                        )
                                                    )
                                                    if (darkColor != android.graphics.Color.TRANSPARENT) {
                                                        val bgGradient = android.graphics.drawable.GradientDrawable(
                                                            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                                                            intArrayOf(
                                                                com.lagradost.cloudstream3.utils.UIHelper.adjustAlpha(darkColor, 0.45f),
                                                                android.graphics.Color.TRANSPARENT
                                                            )
                                                        )
                                                        resultBinding?.resultTopHolder?.foreground = bgGradient
                                                        GlassHelper.applyAmbientAuroraGlow(resultBinding?.resultTopHolder, palette, alpha = 0.22f)
                                                    }
                                                    val rCtx = resultBinding?.resultRoot?.context
                                                    if (rCtx != null && GlassHelper.isLiquidGlassEnabled(rCtx)) {
                                                        GlassHelper.applyAdaptiveCinemaWash(
                                                            resultBinding?.resultRoot,
                                                            palette,
                                                            GlassHelper.isLightTheme(rCtx),
                                                        )
                                                    }
                                                } catch (_: Throwable) {}
                                            }
                                        }
                                    } catch (_: Throwable) {}
                                }
                            )
                            error {
                                getImageFromDrawable(
                                    context ?: return@error null,
                                    R.drawable.default_cover
                                )
                            }
                        }
                    }
                    loadBackdrop(
                        url = d.posterBackgroundImage ?: d.posterImage,
                        allowFallback = d.posterBackgroundImage != null,
                    )

                    bindLogo(
                        url = d.logoUrl,
                        headers = d.posterHeaders,
                        titleView = resultTitle,
                        logoView = backgroundPosterWatermarkBadge
                    )

                    var isExpanded = false
                    resultDescription.apply {
                        setTextHtml(d.plotText)
                        setOnClickListener {
                            isExpanded = !isExpanded
                            maxLines = if (isExpanded) {
                                Integer.MAX_VALUE
                            } else 10
                        }
                    }

                    populateChips(resultTag, d.tags)

                    resultComingSoon.isVisible = d.comingSoon
                    resultDataHolder.isGone = d.comingSoon

                    val prefs =
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(root.context)
                    val showCast = prefs.getBoolean(
                        root.context.getString(R.string.show_cast_in_details_key),
                        true
                    )

                    resultCastItems.isGone = !showCast || d.actors.isNullOrEmpty()
                    (resultCastItems.adapter as? ActorAdaptor)?.submitList(if (showCast) d.actors else emptyList())

                    if (d.contentRatingText == null) {
                        // If there is no rating to display, we don't want an empty gap
                        resultMetaContentRating.width = 0
                    }

                    if (syncModel.addSyncs(d.syncData)) {
                        syncModel.updateMetaAndUser()
                        syncModel.updateSynced()
                    } else {
                        syncModel.addFromUrl(d.url)
                    }

                    binding.apply {
                        resultSearch.isGone = d.title.isBlank()
                        resultSearch.setOnClickListener {
                            QuickSearchFragment.pushSearch(activity, d.title, type = d.type)
                        }

                        resultShare.setOnClickListener {
                            try {
                                val i = Intent(Intent.ACTION_SEND)
                                val nameBase64 =
                                    base64Encode(d.apiName.toString().toByteArray(Charsets.UTF_8))
                                val urlBase64 = base64Encode(d.url.toByteArray(Charsets.UTF_8))
                                val encodedUri = URLEncoder.encode(
                                    "$APP_STRING_SHARE:$nameBase64?$urlBase64",
                                    "UTF-8"
                                )
                                val redirectUrl =
                                    "https://recloudstream.github.io/csredirect?redirectto=$encodedUri"
                                i.type = "text/plain"
                                i.putExtra(Intent.EXTRA_SUBJECT, d.title)
                                i.putExtra(Intent.EXTRA_TEXT, redirectUrl)
                                startActivity(Intent.createChooser(i, d.title))
                            } catch (e: Exception) {
                                logError(e)
                            }
                        }
                        setUrl(d.url)
                        resultBookmarkFab.apply {
                            isVisible = true
                            extend()
                        }
                    }
                }

                (data as? Resource.Failure)?.let { data ->
                    @SuppressLint("SetTextI18n")
                    resultErrorText.text = storedData.url.plus("\n") + data.errorString
                }

                val hasPreData = storedData.posterUrl != null || storedData.name.isNotBlank()
                binding.resultBookmarkFab.isVisible = data is Resource.Success
                resultFinishLoading.isVisible = data is Resource.Success || (data is Resource.Loading && hasPreData)

                resultLoading.isVisible = data is Resource.Loading && !hasPreData

                resultLoadingError.isVisible = data is Resource.Failure
                resultErrorText.isVisible = data is Resource.Failure
                resultReloadConnectionOpenInBrowser.isVisible = data is Resource.Failure

                resultTitle.setOnLongClickListener {
                    clipboardHelper(
                        com.lagradost.cloudstream3.utils.txt(R.string.title),
                        resultTitle.text
                    )
                    true
                }
            }
        }

        observeNullable(viewModel.episodesCountText) { count ->
            resultBinding?.resultEpisodesText.setText(count)
        }

        observeNullable(viewModel.selectPopup) { popup ->
            renderSelectPopup(popup, popupDialog) { popupDialog = it }
        }

        observe(viewModel.trailers) { trailers ->
            setTrailers(trailers.flatMap { it.mirros }) // I don't care about subtitles yet!
        }

        observe(syncModel.synced) { list ->
            syncBinding?.resultSyncNames?.text =
                list.filter { it.isSynced && it.hasAccount }.joinToString { it.name }

            val newList = list.filter { it.isSynced && it.hasAccount }

            binding.resultMiniSync.isVisible = newList.isNotEmpty()
        }

        var currentSyncProgress = 0
        fun setSyncMaxEpisodes(totalEpisodes: Int?) {
            syncBinding?.resultSyncEpisodes?.max = (totalEpisodes ?: 0) * 1000

            safe {
                val ctx = syncBinding?.resultSyncEpisodes?.context
                syncBinding?.resultSyncMaxEpisodes?.text =
                    totalEpisodes?.let { episodes ->
                        ctx?.getString(R.string.sync_total_episodes_some)?.format(episodes)
                    } ?: run {
                        ctx?.getString(R.string.sync_total_episodes_none)
                    }
            }
        }
        observe(syncModel.metadata) { meta ->
            when (meta) {
                is Resource.Success -> {
                    val d = meta.value
                    syncBinding?.resultSyncEpisodes?.progress = currentSyncProgress * 1000
                    setSyncMaxEpisodes(d.totalEpisodes)

                    viewModel.setMeta(d, syncModel.getSyncs())
                }

                is Resource.Loading -> {
                    syncBinding?.resultSyncMaxEpisodes?.text =
                        syncBinding?.resultSyncMaxEpisodes?.context?.getString(R.string.sync_total_episodes_none)
                }

                else -> {}
            }
        }

        var isProgrammaticEpisodeUpdate = false

        observe(syncModel.userData) { status ->
            var closed = false
            syncBinding?.apply {
                when (status) {
                    is Resource.Failure -> {
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = false
                        closed = true
                    }

                    is Resource.Loading -> {
                        resultSyncLoadingShimmer.startShimmer()
                        resultSyncLoadingShimmer.isVisible = true
                        resultSyncHolder.isVisible = false
                    }

                    is Resource.Success -> {
                        resultSyncLoadingShimmer.stopShimmer()
                        resultSyncLoadingShimmer.isVisible = false
                        resultSyncHolder.isVisible = true

                        val d = status.value
                        val desiredScore = d.score?.toFloat(1) ?: 0.0f
                        val totalSteps = (resultSyncRating.valueTo / resultSyncRating.stepSize)
                        val desiredStep = (totalSteps * desiredScore).roundToInt()
                        resultSyncRating.value = desiredStep * resultSyncRating.stepSize

                        resultSyncCheck.setItemChecked(d.status.internalId + 1, true)
                        val watchedEpisodes = d.watchedEpisodes ?: 0
                        currentSyncProgress = watchedEpisodes

                        d.maxEpisodes?.let {
                            // don't directly call it because we don't want to override metadata observe
                            setSyncMaxEpisodes(it)
                        }

                        resultSyncEpisodes.setProgress(watchedEpisodes * 1000, true)
                        if (resultSyncCurrentEpisodes.text?.toString() != watchedEpisodes.toString()) {
                            isProgrammaticEpisodeUpdate = true
                            try {
                                resultSyncCurrentEpisodes.text =
                                    Editable.Factory.getInstance()?.newEditable(watchedEpisodes.toString())
                            } finally {
                                isProgrammaticEpisodeUpdate = false
                            }
                        }
                        safe { // format might fail
                            val text = d.score?.toFloat(10)?.roundToInt()?.let {
                                context?.getString(R.string.sync_score_format)?.format(it)
                            } ?: "?"
                            resultSyncScoreText.text = text
                        }
                    }

                    null -> {
                        closed = false
                    }
                }
            }
            binding.resultOverlappingPanels.setStartPanelLockState(if (closed) OverlappingPanelsLayout.LockState.CLOSE else OverlappingPanelsLayout.LockState.UNLOCKED)
        }
        observe(viewModel.recommendations) { recommendations ->
            setRecommendations(recommendations, null)
        }
        context?.let { ctx ->
            val arrayAdapter = ArrayAdapter<String>(ctx, R.layout.sort_bottom_single_choice)
            /*
            -1 -> None
            0 -> Watching
            1 -> Completed
            2 -> OnHold
            3 -> Dropped
            4 -> PlanToWatch
            5 -> ReWatching
            */
            val items = listOf(
                R.string.none,
                R.string.type_watching,
                R.string.type_completed,
                R.string.type_on_hold,
                R.string.type_dropped,
                R.string.type_plan_to_watch,
                R.string.type_re_watching
            ).map { ctx.getString(it) }
            arrayAdapter.addAll(items)
            syncBinding?.apply {
                resultSyncCheck.choiceMode = AbsListView.CHOICE_MODE_SINGLE
                resultSyncCheck.adapter = arrayAdapter
                setListViewHeightBasedOnItems(resultSyncCheck)

                resultSyncCheck.setOnItemClickListener { _, _, which, _ ->
                    syncModel.setStatus(which - 1)
                }

                resultSyncRating.addOnChangeListener { it, value, fromUser ->
                    if (fromUser) syncModel.setScore(Score.from(value, it.valueTo.roundToInt()))
                }

                resultSyncAddEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(1)
                }

                resultSyncSubEpisode.setOnClickListener {
                    syncModel.setEpisodesDelta(-1)
                }

                resultSyncCurrentEpisodes.doOnTextChanged { text, _, _, _ ->
                    if (isProgrammaticEpisodeUpdate) return@doOnTextChanged
                    text?.toString()?.toIntOrNull()?.let { ep ->
                        syncModel.setEpisodes(ep)
                    }
                }
            }
        }

        syncBinding?.resultSyncSetScore?.setOnClickListener {
            syncModel.publishUserData()
        }

        observe(viewModel.watchStatus) { watchType ->
            binding.resultBookmarkFab.apply {
                setText(watchType.buttonLabelRes())
                val isLightGlass = context?.let {
                    GlassHelper.isLiquidGlassEnabled(it) && GlassHelper.isLightTheme(it)
                } == true
                if (isLightGlass) {
                    if (watchType == WatchType.NONE) {
                        android.graphics.Color.WHITE
                    } else {
                        "#64D2FF".toColorInt()
                    }
                } else if (watchType == WatchType.NONE) {
                    context?.colorFromAttribute(R.attr.white)
                } else {
                    context?.colorFromAttribute(R.attr.colorPrimary)
                }?.let {
                    val colorState = ColorStateList.valueOf(it)
                    iconTint = colorState
                    setTextColor(colorState)
                }

                setOnClickListener { fab ->
                    activity?.showBottomDialog(
                        WatchType.entries.map { fab.context.getString(it.stringRes) }.toList(),
                        watchType.ordinal,
                        fab.context.getString(R.string.action_add_to_bookmarks),
                        showApply = false,
                        {}) {
                        viewModel.updateWatchStatus(WatchType.entries[it], context)
                    }
                }
            }
        }

        observeNullable(viewModel.loadedLinks) { load ->
            renderLoadedLinksDialog(load, viewModel, loadingDialog) { loadingDialog = it }
        }

        observeNullable(viewModel.selectedSeason) { text ->
            resultBinding?.apply {
                resultSeasonButton.setText(text)

                selectSeason =
                    text?.asStringNull(resultSeasonButton.context)
                // If the season button is visible the result season button will be next focus down
                if (resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultSeasonButton)
                }
            }
        }

        observeNullable(viewModel.selectedDubStatus) { status ->
            resultBinding?.apply {
                resultDubSelect.setText(status)

                if (resultDubSelect.isVisible && !resultSeasonButton.isVisible && !resultEpisodeSelect.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultDubSelect)
                }
            }
        }
        observeNullable(viewModel.selectedRange) { range ->
            resultBinding?.apply {
                resultEpisodeSelect.setText(range)

                selectEpisodeRange = range?.asStringNull(resultEpisodeSelect.context)
                // If Season button is invisible then the bookmark button next focus is episode select
                if (resultEpisodeSelect.isVisible && !resultSeasonButton.isVisible && resultResumeParent.isVisible) {
                    setFocusUpAndDown(resultResumeSeriesButton, resultEpisodeSelect)
                }
            }
        }

//        val preferDub = context?.getApiDubstatusSettings()?.all { it == DubStatus.Dubbed } == true

        var boundDubSelections: List<Pair<UiText?, DubStatus>>? = null
        observe(viewModel.dubSubSelections) { range ->
            if (range !== boundDubSelections) {
                boundDubSelections = range
                resultBinding?.resultDubSelect?.setOnClickListener { view ->
                    view?.context?.let { ctx ->
                        view.popupMenuNoIconsAndNoStringRes(
                            range
                                .mapNotNull { (text, status) ->
                                    Pair(
                                        status.ordinal,
                                        text?.asStringNull(ctx) ?: return@mapNotNull null
                                    )
                                }) {
                            viewModel.changeDubStatus(DubStatus.entries[itemId])
                        }
                    }
                }
            }
        }

        var boundRangeSelections: List<Pair<UiText?, EpisodeRange>>? = null
        observe(viewModel.rangeSelections) { range ->
            if (range !== boundRangeSelections) {
                boundRangeSelections = range
                resultBinding?.resultEpisodeSelect?.setOnClickListener { view ->
                    view?.context?.let { ctx ->
                        val names = range
                            .mapNotNull { (text, r) ->
                                r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                            }

                        activity?.showDialog(
                            names.map { it.second },
                            names.indexOfFirst { it.second == selectEpisodeRange },
                            ctx.getString(R.string.episodes),
                            false,
                            {}) { itemId ->
                            viewModel.changeRange(names[itemId].first)
                        }
                    }
                }

                resultBinding?.resultEpisodeSelect?.setOnLongClickListener { view ->
                    val ctx = view?.context ?: return@setOnLongClickListener false
                    val currentRanges = range.map { it.second }
                    if (currentRanges.isEmpty()) return@setOnLongClickListener false

                    val editText = EditText(ctx).apply {
                        inputType = InputType.TYPE_CLASS_NUMBER
                        hint = ctx.getString(R.string.enter_episode_number)
                        setSingleLine(true)
                        val padding = (16 * resources.displayMetrics.density).toInt()
                        setPadding(padding, padding, padding, padding)
                    }

                    AlertDialog.Builder(ctx, R.style.AlertDialogCustom)
                        .setTitle(R.string.jump_to_episode)
                        .setView(editText)
                        .setPositiveButton(R.string.search) { _, _ ->
                            val targetEp = editText.text.toString().trim().toIntOrNull()
                            if (targetEp == null) return@setPositiveButton

                            val targetRange = currentRanges.find { r ->
                                val minEp = minOf(r.startEpisode, r.endEpisode)
                                val maxEp = maxOf(r.startEpisode, r.endEpisode)
                                targetEp in minEp..maxEp
                            } ?: currentRanges.firstOrNull()

                            if (targetRange != null) {
                                viewModel.changeRange(targetRange)
                                showToast(ctx.getString(R.string.jumped_to_episode, targetEp), Toast.LENGTH_SHORT)
                                resultBinding?.resultEpisodes?.postDelayed({
                                    val adapter = resultBinding?.resultEpisodes?.adapter as? EpisodeAdapter
                                    val episodesList: List<ResultEpisode> = adapter?.currentList ?: emptyList()
                                    val targetIndex = episodesList.indexOfFirst { it.episode == targetEp }
                                    if (targetIndex >= 0) {
                                        resultBinding?.resultEpisodes?.scrollToPosition(targetIndex)
                                    }
                                }, 300)
                            } else {
                                showToast(ctx.getString(R.string.episode_not_found, targetEp), Toast.LENGTH_SHORT)
                            }
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                    true
                }
            }
        }

        var boundSeasonSelections: List<Pair<UiText?, Int>>? = null
        observe(viewModel.seasonSelections) { seasonList ->
            if (seasonList !== boundSeasonSelections) {
                boundSeasonSelections = seasonList
                resultBinding?.resultSeasonButton?.setOnClickListener { view ->

                    view?.context?.let { ctx ->
                        val names = seasonList
                            .mapNotNull { (text, r) ->
                                r to (text?.asStringNull(ctx) ?: return@mapNotNull null)
                            }

                        activity?.showDialog(
                            names.map { it.second },
                            names.indexOfFirst { it.second == selectSeason },
                            ctx.getString(R.string.season),
                            false,
                            {}) { itemId ->
                            viewModel.changeSeason(names[itemId].first)
                        }
                    }
                }
            }
        }
    }

    private fun resumeAction(
        storedData: ResultFragment.StoredData,
        resume: ResumeWatchingStatus
    ) {
        viewModel.handleAction(
            EpisodeClickEvent(
                ACTION_CLICK_DEFAULT,
                resume.result
            )
        )
    }

    override fun onPause() {
        playerHostView?.releaseKeyEventListener()
        super.onPause()
        PanelsChildGestureRegionObserver.Provider.get()
            .removeGestureRegionsUpdateListener(gestureRegionsListener)
    }

    private fun setRecommendations(rec: List<SearchResponse>?, validApiName: String?) {
        val isInvalid = rec.isNullOrEmpty()
        val matchAgainst = validApiName ?: rec?.firstOrNull()?.apiName
        val isHorizontal = viewModel.isRecommendationsHorizontal()

        recommendationBinding?.apply {
            root.isGone = isInvalid
            if (isHorizontal) {
                val orientation = root.context.resources.configuration.orientation
                resultRecommendationsList.spanCount =
                    if (orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2
            }
            val currentAdapter = resultRecommendationsList.adapter as? SearchAdapter
            val adapter = if (currentAdapter != null) {
                currentAdapter.apply { this.isHorizontal = isHorizontal }
            } else {
                SearchAdapter(
                    resultRecommendationsList,
                    isHorizontal = isHorizontal,
                ) { callback ->
                    SearchHelper.handleSearchClickCallback(callback)
                }.also { resultRecommendationsList.adapter = it }
            }
            root.post {
                rec?.let { list ->
                    adapter.submitList(list.filter { it.apiName == matchAgainst })
                }
            }
        }

        binding?.apply {
            resultRecommendationsBtt.isGone = isInvalid
            resultRecommendationsBtt.setOnClickListener {
                val nextFocusDown = if (resultOverlappingPanels.getSelectedPanel().ordinal == 1) {
                    resultOverlappingPanels.openEndPanel()
                    R.id.result_recommendations
                } else {
                    resultOverlappingPanels.closePanels()
                    R.id.result_description
                }
                resultBinding?.apply {
                    resultRecommendationsBtt.nextFocusDownId = nextFocusDown
                    resultSearch.nextFocusDownId = nextFocusDown
                    resultOpenInBrowser.nextFocusDownId = nextFocusDown
                    resultShare.nextFocusDownId = nextFocusDown
                }
            }
            resultOverlappingPanels.setEndPanelLockState(if (isInvalid) OverlappingPanelsLayout.LockState.CLOSE else OverlappingPanelsLayout.LockState.UNLOCKED)

            rec?.map { it.apiName }?.distinct()?.let { apiNames ->
                // very dirty selection
                recommendationBinding?.resultRecommendationsFilterButton?.apply {
                    isVisible = apiNames.size > 1
                    text = matchAgainst
                    setOnClickListener { _ ->
                        activity?.showBottomDialog(
                            apiNames,
                            apiNames.indexOf(matchAgainst),
                            getString(R.string.home_change_provider_img_des), false, {}
                        ) {
                            setRecommendations(rec, apiNames[it])
                        }
                    }
                }
            } ?: run {
                recommendationBinding?.resultRecommendationsFilterButton?.isVisible = false
            }
        }
    }
}
