package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.os.Bundle
import android.os.Parcelable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.navigation.NavigationBarItemView
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentHomeHeadBinding
import com.lagradost.cloudstream3.databinding.FragmentHomeHeadTvBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.ViewHolderState
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.account.AccountHelper.showAccountEditDialog
import com.lagradost.cloudstream3.ui.account.AccountHelper.showAccountSelectLinear
import com.lagradost.cloudstream3.ui.account.AccountViewModel
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.ResultFragment.bindLogo
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.result.getId
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.search.SearchActionRouting
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_SHOW_METADATA
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showOptionSelectStringRes
import com.lagradost.cloudstream3.utils.UIHelper.fixPaddingStatusbarMargin
import com.lagradost.cloudstream3.utils.UIHelper.fixPaddingStatusbarView
import com.lagradost.cloudstream3.utils.UIHelper.populateChips
import androidx.core.graphics.toColorInt
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import java.text.NumberFormat
import java.util.Locale

class HomeParentItemAdapterPreview(
    private val viewModel: HomeViewModel,
    private val accountViewModel: AccountViewModel
) : ParentItemAdapter(
    id = "HomeParentItemAdapterPreview".hashCode(),
    clickCallback = {
        viewModel.click(it)
    }, moreInfoClickCallback = {
        viewModel.popup(it)
    }, expandCallback = {
        viewModel.expand(it)
    }) {
    override val headers = 1
    override fun onCreateHeader(parent: ViewGroup): ViewHolderState<Bundle> {
        val inflater = LayoutInflater.from(parent.context)
        val binding = if (isLayout(TV or EMULATOR)) FragmentHomeHeadTvBinding.inflate(
            inflater,
            parent,
            false
        ) else FragmentHomeHeadBinding.inflate(inflater, parent, false)

        if (binding is FragmentHomeHeadTvBinding && isLayout(EMULATOR)) {
            binding.homeBookmarkParentItemMoreInfo.isVisible = true

            val marginInDp = 50
            val density = binding.horizontalScrollChips.context.resources.displayMetrics.density
            val marginInPixels = (marginInDp * density).toInt()

            val params = binding.horizontalScrollChips.layoutParams as ViewGroup.MarginLayoutParams
            params.marginEnd = marginInPixels
            binding.horizontalScrollChips.layoutParams = params
            binding.homeWatchParentItemTitle.setCompoundDrawablesWithIntrinsicBounds(
                null,
                null,
                ContextCompat.getDrawable(
                    parent.context,
                    R.drawable.ic_baseline_arrow_forward_24
                ),
                null
            )
        }

        return HeaderViewHolder(binding, viewModel, accountViewModel)
    }

    override fun onBindHeader(holder: ViewHolderState<Bundle>) {
        (holder as? HeaderViewHolder)?.bind()
    }

    override fun onViewDetachedFromWindow(holder: ViewHolderState<Bundle>) {
        when (holder) {
            is HeaderViewHolder -> {
                holder.onViewDetachedFromWindow()
            }
        }
    }

    override fun onViewAttachedToWindow(holder: ViewHolderState<Bundle>) {
        when (holder) {
            is HeaderViewHolder -> {
                holder.onViewAttachedToWindow()
            }
        }
    }

    private class HeaderViewHolder(
        val binding: ViewBinding,
        val viewModel: HomeViewModel,
        accountViewModel: AccountViewModel,
    ) :
        ViewHolderState<Bundle>(binding) {

        override fun save(): Bundle =
            Bundle().apply {
                putParcelable(
                    "resumeRecyclerView",
                    resumeRecyclerView.layoutManager?.onSaveInstanceState()
                )
                putParcelable(
                    "bookmarkRecyclerView",
                    bookmarkRecyclerView.layoutManager?.onSaveInstanceState()
                )
                //putInt("previewViewpager", previewViewpager.currentItem)
            }

        override fun restore(state: Bundle) {
            state.getSafeParcelable<Parcelable>("resumeRecyclerView")?.let { recycle ->
                resumeRecyclerView.layoutManager?.onRestoreInstanceState(recycle)
            }
            state.getSafeParcelable<Parcelable>("bookmarkRecyclerView")?.let { recycle ->
                bookmarkRecyclerView.layoutManager?.onRestoreInstanceState(recycle)
            }
        }

        val previewAdapter = HomeScrollAdapter { view, position, item ->
            viewModel.click(
                LoadClickCallback(0, view, position, item)
            )
        }

        private var selectedItem: LoadResponse? = null
        private var selectedPosition: Int = -1
        private var resumeList: List<SearchResponse> = emptyList()
        private var bookmarkList: List<SearchResponse> = emptyList()
        private var yearFormatLocale: Locale? = null
        private var yearFormat: NumberFormat? = null
        private val htmlCache = LruCache<String, CharSequence>(32)

        private fun cachedHtml(raw: String): CharSequence {
            htmlCache.get(raw)?.let { return it }
            return raw.html().also { htmlCache.put(raw, it) }
        }

        private fun formatYear(year: Int): String {
            val locale = Locale.getDefault()
            val format = yearFormat
            if (format == null || yearFormatLocale != locale) {
                val created = NumberFormat.getIntegerInstance(locale)
                yearFormat = created
                yearFormatLocale = locale
                return created.format(year)
            }
            return format.format(year)
        }

        private val resumeTitleView: TextView?
            get() = when (val currentBinding = binding) {
                is FragmentHomeHeadBinding -> currentBinding.homeWatchParentItemTitle
                is FragmentHomeHeadTvBinding -> if (isLayout(EMULATOR)) {
                    currentBinding.homeWatchParentItemTitle
                } else {
                    null
                }

                else -> null
            }

        private val bookmarkTitleView: View?
            get() = when (val currentBinding = binding) {
                is FragmentHomeHeadBinding -> currentBinding.homeBookmarkParentItemTitle
                is FragmentHomeHeadTvBinding -> if (isLayout(EMULATOR)) {
                    currentBinding.homeBookmarkParentItemTitle
                } else {
                    null
                }

                else -> null
            }

        private val resumeAdapter = ResumeItemAdapter(
            nextFocusUp = itemView.nextFocusUpId,
            nextFocusDown = itemView.nextFocusDownId,
            removeCallback = { v ->
                try {
                    val context = v.context ?: return@ResumeItemAdapter
                    val builder: AlertDialog.Builder =
                        AlertDialog.Builder(context)
                    // Copy pasted from https://github.com/recloudstream/cloudstream/pull/1658/files
                    builder.apply {
                        setTitle(R.string.clear_history)
                        setMessage(
                            context.getString(R.string.delete_message).format(
                                context.getString(
                                    R.string.continue_watching
                                )
                            )
                        )
                        setNegativeButton(R.string.cancel) { _, _ -> /*NO-OP*/ }
                        setPositiveButton(R.string.delete) { _, _ ->
                            DataStoreHelper.deleteAllResumeStateIds()
                            viewModel.reloadStored()
                        }
                        show().setDefaultFocus()
                    }
                } catch (t: Throwable) {
                    // This may throw a formatting error
                    logError(t)
                }
            },
            clickCallback = { callback ->
                if (callback.action != SEARCH_ACTION_SHOW_METADATA) {
                    viewModel.click(callback)
                    return@ResumeItemAdapter
                }
                callback.view.context?.getActivity()?.showOptionSelectStringRes(
                    callback.view,
                    callback.card.posterUrl,
                    listOf(
                        R.string.action_open_watching,
                        R.string.action_remove_watching
                    ),
                    listOf(
                        R.string.action_open_play,
                        R.string.action_open_watching,
                        R.string.action_remove_watching
                    )
                ) { (isTv, actionId) ->
                    when (actionId + if (isTv) 0 else 1) {
                        // play
                        0 -> {
                            viewModel.click(
                                SearchClickCallback(
                                    SearchActionRouting.resumePlaybackAction(),
                                    callback.view,
                                    -1,
                                    callback.card
                                )
                            )
                        }
                        //info
                        1 -> {
                            viewModel.click(
                                SearchClickCallback(
                                    SEARCH_ACTION_LOAD,
                                    callback.view,
                                    -1,
                                    callback.card
                                )
                            )
                        }
                        // remove
                        2 -> {
                            val card = callback.card
                            if (card is DataStoreHelper.ResumeWatchingResult) {
                                DataStoreHelper.removeLastWatched(card.parentId)
                                viewModel.reloadStored()
                            }
                        }
                    }
                }
            })
        private val bookmarkAdapter = HomeChildItemAdapter(
            id = "bookmarkAdapter".hashCode(),
            nextFocusUp = itemView.nextFocusUpId,
            nextFocusDown = itemView.nextFocusDownId
        ) { callback ->
            if (callback.action != SEARCH_ACTION_SHOW_METADATA) {
                viewModel.click(callback)
                return@HomeChildItemAdapter
            }

            (callback.view.context?.getActivity() as? MainActivity)?.loadPopup(
                callback.card,
                load = false
            )
        }

        private val previewViewpager: ViewPager2 =
            itemView.findViewById(R.id.home_preview_viewpager)

        private val homePreviewShimmer: com.facebook.shimmer.ShimmerFrameLayout? =
            itemView.findViewById(R.id.home_preview_shimmer)

        private val previewViewpagerText: ViewGroup =
            itemView.findViewById(R.id.home_preview_viewpager_text)

        // private val previewHeader: FrameLayout = itemView.findViewById(R.id.home_preview)
        private val resumeHolder: View = itemView.findViewById(R.id.home_watch_holder)
        private val resumeRecyclerView: RecyclerView =
            itemView.findViewById(R.id.home_watch_child_recyclerview)
        private val bookmarkHolder: View = itemView.findViewById(R.id.home_bookmarked_holder)
        private val bookmarkRecyclerView: RecyclerView =
            itemView.findViewById(R.id.home_bookmarked_child_recyclerview)

        private val headProfilePic: ImageView? = itemView.findViewById(R.id.home_head_profile_pic)
        private val headProfilePicCard: View? =
            itemView.findViewById(R.id.home_head_profile_padding)

        private val alternateHeadProfilePic: ImageView? =
            itemView.findViewById(R.id.alternate_home_head_profile_pic)
        private val alternateHeadProfilePicCard: View? =
            itemView.findViewById(R.id.alternate_home_head_profile_padding)

        private val topPadding: View? = itemView.findViewById(R.id.home_padding)

        private val alternativeAccountPadding: View? =
            itemView.findViewById(R.id.alternative_account_padding)

        private val homeNonePadding: View = itemView.findViewById(R.id.home_none_padding)

        private fun bindPhoneBookmarkState(
            viewBinding: FragmentHomeHeadBinding,
            item: LoadResponse,
        ) {
            val id = item.getId()
            val watchType =
                DataStoreHelper.getResultWatchState(id)
            viewBinding.homePreviewBookmark.setText(watchType.buttonLabelRes())
            viewBinding.homePreviewBookmark.setCompoundDrawablesWithIntrinsicBounds(
                null,
                ContextCompat.getDrawable(
                    viewBinding.homePreviewBookmark.context,
                    watchType.iconRes
                ),
                null,
                null
            )
        }

        fun onSelect(item: LoadResponse, position: Int) {
            if (selectedItem === item && selectedPosition == position) {
                (binding as? FragmentHomeHeadBinding)?.let { viewBinding ->
                    bindPhoneBookmarkState(viewBinding, item)
                }
                return
            }
            selectedItem = item
            selectedPosition = position
            (binding as? FragmentHomeHeadTvBinding)?.apply {
                homePreviewDescription.isGone = item.plot.isNullOrBlank()
                homePreviewDescription.text = item.plot?.let { cachedHtml(it) } ?: ""

                val scoreText = item.score?.toStringNull(0.1, 10, 1, false)

                scoreText?.let { score ->
                    homePreviewScore.text =
                        homePreviewScore.context.getString(R.string.extension_rating, score)

                    // while it should never fail, we do this just in case
                    val rating = score.toDoubleOrNull() ?: item.score?.toDouble() ?: 0.0

                    val color = when {
                        rating < 5.0 -> "#eb2f2f".toColorInt() // Red
                        rating < 8.0 -> "#eda009".toColorInt() // Yellow
                        else -> "#3bb33b".toColorInt() // Green
                    }
                    homePreviewScore.backgroundTintList =
                        android.content.res.ColorStateList.valueOf(color)
                }
                homePreviewScore.isGone = scoreText == null

                item.year?.let { year ->
                    homePreviewYear.text = formatYear(year)
                }
                homePreviewYear.isGone = item.year == null

                val duration = item.duration
                duration?.let { min ->
                    homePreviewDuration.text =
                        homePreviewDuration.context.getString(R.string.duration_format, min)
                }
                homePreviewDuration.isGone = duration == null || duration <= 0

                val castText = item.actors?.take(3)?.joinToString(", ") { it.actor.name }
                if (!castText.isNullOrBlank()) {
                    homePreviewCast.text =
                        homePreviewCast.context.getString(R.string.cast_format, castText)
                    homePreviewCast.isVisible = true
                } else {
                    homePreviewCast.isVisible = false
                }

                homePreviewText.text = cachedHtml(item.name)
                populateChips(
                    homePreviewTags,
                    item.tags?.take(6) ?: emptyList(),
                    R.style.ChipFilledSemiTransparent,
                    null
                )

                bindLogo(
                    url = item.logoUrl,
                    headers = item.posterHeaders,
                    titleView = homePreviewText,
                    logoView = homeBackgroundPosterWatermarkBadgeHolder
                )

                homePreviewTags.isGone =
                    item.tags.isNullOrEmpty()

                homePreviewInfoBtt.isClickable = true
            }
            (binding as? FragmentHomeHeadBinding)?.let { viewBinding ->
                bindPhoneBookmarkState(viewBinding, item)
            }
        }

        private var dotsView: HeroPaginationDotsView? = null

        private val previewCallback: ViewPager2.OnPageChangeCallback =
            object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    previewAdapter.apply {
                        if (position >= itemCount - 1 && hasMoreItems) {
                            hasMoreItems = false // don't make two requests
                            viewModel.loadMoreHomeScrollResponses()
                        }
                    }
                    dotsView?.update(position, previewAdapter.itemCount)
                    val item = previewAdapter.getItemOrNull(position) ?: return
                    onSelect(item, position)
                }
            }

        private val toggleList = listOf<Pair<Chip, WatchType>>(
            Pair(itemView.findViewById(R.id.home_type_watching_btt), WatchType.WATCHING),
            Pair(itemView.findViewById(R.id.home_type_completed_btt), WatchType.COMPLETED),
            Pair(itemView.findViewById(R.id.home_type_dropped_btt), WatchType.DROPPED),
            Pair(itemView.findViewById(R.id.home_type_on_hold_btt), WatchType.ONHOLD),
            Pair(itemView.findViewById(R.id.home_plan_to_watch_btt), WatchType.PLANTOWATCH),
        )

        private val toggleListHolder: ChipGroup? = itemView.findViewById(R.id.home_type_holder)

        fun syncPreviewState() {
            val current = viewModel.preview.value
            if (current != null) {
                updatePreview(current)
            } else if (viewModel.apiName.value == com.lagradost.cloudstream3.ui.APIRepository.noneApi.name) {
                updatePreview(Resource.Failure(false, "No homepage"))
            }
        }

        fun bind() {
            syncPreviewState()
        }

        init {
            previewViewpager.setPageTransformer(HomeScrollTransformer())

            previewViewpager.adapter = previewAdapter
            resumeRecyclerView.adapter = resumeAdapter
            bookmarkRecyclerView.setRecycledViewPool(HomeChildItemAdapter.sharedPool)
            bookmarkRecyclerView.adapter = bookmarkAdapter

            resumeRecyclerView.setLinearListLayout(
                nextLeft = R.id.nav_rail_view,
                nextRight = FOCUS_SELF
            )

            bookmarkRecyclerView.setLinearListLayout(
                nextLeft = R.id.nav_rail_view,
                nextRight = FOCUS_SELF
            )

            (binding as? FragmentHomeHeadBinding)?.apply {
                val dots = HeroPaginationDotsView(root.context)
                dotsView = dots
                (previewViewpagerText as? FrameLayout)?.addView(
                    dots,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        12.toPx,
                        android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL,
                    ).apply {
                        bottomMargin = 7.toPx
                    },
                )
                if (GlassHelper.isLiquidGlassEnabled(root.context) && GlassHelper.isLightTheme(root.context)) {
                    previewViewpagerText.apply {
                        val r = 24.toPx
                        outlineProvider = object : android.view.ViewOutlineProvider() {
                            override fun getOutline(view: View, outline: android.graphics.Outline) {
                                outline.setRoundRect(0, -r, view.width, view.height, r.toFloat())
                            }
                        }
                        clipToOutline = true
                    }
                }
                homeSearch.findViewById<View>(androidx.appcompat.R.id.search_button)?.apply {
                    val isLight = GlassHelper.isLightTheme(root.context)
                    setBackgroundResource(
                        if (isLight) R.drawable.search_mic_glass_bg_light else R.drawable.search_mic_glass_bg
                    )
                    layoutParams = layoutParams?.apply {
                        width = 40.toPx
                        height = 40.toPx
                        if (this is android.widget.LinearLayout.LayoutParams) {
                            gravity = android.view.Gravity.CENTER_VERTICAL
                        }
                    }
                    val p = 9.toPx
                    setPadding(p, p, p, p)
                }
            }

            fixPaddingStatusbarMargin(topPadding)

            for ((chip, watch) in toggleList) {
                chip.isChecked = false
                chip.setOnCheckedChangeListener { _, isChecked ->
                    if (isUpdatingChips) return@setOnCheckedChangeListener
                    if (isChecked) {
                        viewModel.loadStoredData(setOf(watch))
                    }
                    // Else if all are unchecked -> Do not load data
                    else if (toggleList.all { !it.first.isChecked }) {
                        viewModel.loadStoredData(emptySet())
                    }
                }
            }

            headProfilePicCard?.isGone = isLayout(TV or EMULATOR)
            alternateHeadProfilePicCard?.isGone = isLayout(TV or EMULATOR)
            alternativeAccountPadding?.isVisible = false
            resetPreviewDetails()

            (headProfilePic ?: alternateHeadProfilePic)?.observe(viewModel.currentAccount) { currentAccount ->
                headProfilePic?.loadImage(currentAccount?.image)
                alternateHeadProfilePic?.loadImage(currentAccount?.image)
            }

            headProfilePicCard?.setOnClickListener {
                activity?.showAccountSelectLinear()
            }

            fun showAccountEditBox(context: Context): Boolean {
                val currentAccount = DataStoreHelper.getCurrentAccount()
                return if (currentAccount != null) {
                    showAccountEditDialog(
                        context = context,
                        account = currentAccount,
                        isNewAccount = false,
                        accountEditCallback = { accountViewModel.handleAccountUpdate(it, context) },
                        accountDeleteCallback = {
                            accountViewModel.handleAccountDelete(
                                it,
                                context
                            )
                        }
                    )
                    true
                } else false
            }

            alternateHeadProfilePicCard?.setOnLongClickListener {
                showAccountEditBox(it.context)
            }
            headProfilePicCard?.setOnLongClickListener {
                showAccountEditBox(it.context)
            }

            alternateHeadProfilePicCard?.setOnClickListener {
                activity?.showAccountSelectLinear()
            }

            (binding as? FragmentHomeHeadTvBinding)?.apply {
                /*homePreviewChangeApi.setOnClickListener { view ->
                    view.context.selectHomepage(viewModel.repo?.name) { api ->
                        viewModel.loadAndCancel(api, forceReload = true, fromUI = true)
                    }
                }
                homePreviewReloadProvider.setOnClickListener {
                    viewModel.loadAndCancel(
                        viewModel.apiName.value ?: noneApi.name,
                        forceReload = true,
                        fromUI = true
                    )
                    showToast(R.string.action_reload, Toast.LENGTH_SHORT)
                    true
                }
                homePreviewSearchButton.setOnClickListener { _ ->
                    // Open blank screen.
                    viewModel.queryTextSubmit("")
                }*/

                // A workaround to the focus problem of always centering the view on focus
                // as that causes higher android versions to stretch the ui when switching between shows
                var lastFocusTimeoutMs = 0L
                homePreviewInfoBtt.setOnFocusChangeListener { view, hasFocus ->
                    val lastFocusMs = lastFocusTimeoutMs
                    // Always reset timer, as we only want to update
                    // it if we have not interacted in half a second
                    lastFocusTimeoutMs = System.currentTimeMillis()
                    if (!hasFocus) return@setOnFocusChangeListener
                    if (lastFocusMs + 500L < System.currentTimeMillis()) {
                        MainActivity.centerView(view)
                    }
                }

                homePreviewHiddenNextFocus.setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) return@setOnFocusChangeListener
                    previewViewpager.setCurrentItem(previewViewpager.currentItem + 1, true)
                    homePreviewInfoBtt.requestFocus()
                }

                homePreviewHiddenPrevFocus.setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) return@setOnFocusChangeListener
                    if (previewViewpager.currentItem <= 0) {
                        //Focus the Home item as the default focus will be the header item
                        (activity as? MainActivity)?.binding?.navRailView?.findViewById<NavigationBarItemView>(
                            R.id.navigation_home
                        )?.requestFocus()
                    } else {
                        previewViewpager.setCurrentItem(previewViewpager.currentItem - 1, true)
                        binding.homePreviewInfoBtt.requestFocus()
                        //binding.homePreviewPlayBtt.requestFocus()
                    }
                }
            }

            (binding as? FragmentHomeHeadBinding)?.apply {
                homeSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                    override fun onQueryTextSubmit(query: String): Boolean {
                        viewModel.queryTextSubmit(query)
                        return true
                    }

                    override fun onQueryTextChange(newText: String): Boolean {
                        viewModel.queryTextChange(newText)
                        return true
                    }
                })
            }
        }

        private fun resetPreviewDetails() {
            selectedItem = null
            selectedPosition = -1
            dotsView?.update(0, 0)
            (binding as? FragmentHomeHeadBinding)?.apply {
                homePreviewTitleHolder.isVisible = false
            }
            (binding as? FragmentHomeHeadTvBinding)?.apply {
                homePreviewInfoBtt.isVisible = true
                homePreviewInfoBtt.isClickable = false
                homePreviewText.text = ""
                homePreviewDescription.text = ""
                homePreviewDescription.isGone = true
                homePreviewScore.text = ""
                homePreviewScore.isGone = true
                homePreviewYear.text = ""
                homePreviewYear.isGone = true
                homePreviewDuration.text = ""
                homePreviewDuration.isGone = true
                homePreviewCast.text = ""
                homePreviewCast.isVisible = false
                homePreviewTags.isGone = true
                homeBackgroundPosterWatermarkBadgeHolder.setImageDrawable(null)
                homeBackgroundPosterWatermarkBadgeHolder.isVisible = false
            }
        }

        private fun updatePreview(preview: Resource<Pair<Boolean, List<LoadResponse>>>) {
            if (preview is Resource.Success || preview is Resource.Loading) {
                homeNonePadding.apply {
                    val params = layoutParams
                    if (params != null && params.height != 0) {
                        params.height = 0
                        layoutParams = params
                    }
                }
            } else fixPaddingStatusbarView(homeNonePadding)

            val heroStyle = runCatching {
                PreferenceManager.getDefaultSharedPreferences(itemView.context)
                    .getInt("hero_carousel_style_key", 0)
            }.getOrDefault(0)

            when (preview) {
                is Resource.Success -> {
                    homePreviewShimmer?.stopShimmer()
                    homePreviewShimmer?.isGone = true
                    val previewList = preview.value.second
                    previewAdapter.submitListIfUnchanged(previewList)
                    previewAdapter.hasMoreItems = preview.value.first

                    if (heroStyle == 2 || previewList.isEmpty()) {
                        previewViewpager.isVisible = false
                        previewViewpagerText.isVisible = false
                        alternativeAccountPadding?.isVisible = true
                        fixPaddingStatusbarView(homeNonePadding)
                        resetPreviewDetails()
                        (binding as? FragmentHomeHeadTvBinding)?.apply {
                            homePreviewInfoBtt.isVisible = false
                        }
                    } else {
                        val heightPx = if (heroStyle == 1) 300.toPx else 500.toPx
                        previewViewpagerText.apply {
                            val params = layoutParams
                            if (params != null && params.height != heightPx) {
                                params.height = heightPx
                                layoutParams = params
                            }
                        }
                        (binding as? FragmentHomeHeadTvBinding)?.apply {
                            val tvHeightPx = if (heroStyle == 1) 260.toPx else 400.toPx
                            val params = homePreviewInfoBtt.layoutParams
                            if (params != null && params.height != tvHeightPx) {
                                params.height = tvHeightPx
                                homePreviewInfoBtt.layoutParams = params
                            }
                            homePreviewInfoBtt.isVisible = true
                        }
                        previewViewpager.isVisible = true
                        previewViewpagerText.isVisible = true
                        alternativeAccountPadding?.isVisible = !previewViewpagerText.isVisible
                        (binding as? FragmentHomeHeadBinding)?.apply {
                            homePreviewTitleHolder.isVisible = true
                        }
                        // Explicitly bind the current item to ensure instant loading
                        val currentPos = previewViewpager.currentItem
                        dotsView?.update(currentPos, previewList.size)
                        val item = previewList.getOrNull(currentPos)
                        if (item != null) {
                            onSelect(item, currentPos)
                        }
                    }
                }

                is Resource.Loading -> {
                    if (heroStyle == 2) {
                        dotsView?.update(0, 0)
                        homePreviewShimmer?.stopShimmer()
                        homePreviewShimmer?.isGone = true
                        previewViewpager.isVisible = false
                        previewViewpagerText.isVisible = false
                        alternativeAccountPadding?.isVisible = true
                        (binding as? FragmentHomeHeadTvBinding)?.apply {
                            homePreviewInfoBtt.isVisible = false
                        }
                    } else {
                        val heightPx = if (heroStyle == 1) 300.toPx else 500.toPx
                        previewViewpagerText.apply {
                            val params = layoutParams
                            if (params != null && params.height != heightPx) {
                                params.height = heightPx
                                layoutParams = params
                            }
                        }
                        (binding as? FragmentHomeHeadTvBinding)?.apply {
                            val tvHeightPx = if (heroStyle == 1) 260.toPx else 400.toPx
                            val params = homePreviewInfoBtt.layoutParams
                            if (params != null && params.height != tvHeightPx) {
                                params.height = tvHeightPx
                                homePreviewInfoBtt.layoutParams = params
                            }
                        }
                        previewAdapter.submitListIfUnchanged(emptyList())
                        previewViewpager.setCurrentItem(0, false)
                        previewViewpager.isInvisible = true
                        previewViewpagerText.isVisible = true
                        homePreviewShimmer?.isVisible = true
                        homePreviewShimmer?.startShimmer()
                        alternativeAccountPadding?.isVisible = !previewViewpagerText.isVisible
                        resetPreviewDetails()
                    }
                }

                else -> {
                    homePreviewShimmer?.stopShimmer()
                    homePreviewShimmer?.isGone = true
                    previewAdapter.submitListIfUnchanged(emptyList())
                    previewViewpager.setCurrentItem(0, false)
                    previewViewpager.isVisible = false
                    previewViewpagerText.isVisible = false
                    alternativeAccountPadding?.isVisible = !previewViewpagerText.isVisible
                    (binding as? FragmentHomeHeadTvBinding)?.apply {
                        homePreviewInfoBtt.isVisible = false
                    }
                    //previewHeader.isVisible = false
                    resetPreviewDetails()
                }
            }
        }

        private fun updateTvHeaderFocus() {
            if (!isLayout(TV)) return
            val tvBinding = binding as? FragmentHomeHeadTvBinding ?: return
            val nextDownId = when {
                resumeHolder.isVisible -> R.id.home_watch_child_recyclerview
                bookmarkHolder.isVisible -> R.id.home_bookmarked_child_recyclerview
                else -> R.id.home_child_recyclerview
            }
            tvBinding.homePreviewInfoBtt.nextFocusDownId = nextDownId
        }

        private fun updateResume(resumeWatching: List<SearchResponse>) {
            resumeList = resumeWatching
            resumeHolder.isVisible = resumeWatching.isNotEmpty()
            resumeAdapter.submitListIfUnchanged(resumeWatching)
            updateTvHeaderFocus()
        }

        private fun updateBookmarks(data: Pair<Boolean, List<SearchResponse>>) {
            val (visible, list) = data
            bookmarkList = list
            bookmarkHolder.isVisible = visible
            bookmarkAdapter.submitListIfUnchanged(list)
            updateTvHeaderFocus()
        }

        private var isRegistered = false
        private var isUpdatingChips = false

        init {
            previewViewpager.apply {
                observe(viewModel.preview) {
                    updatePreview(it)
                }
                observe(viewModel.resumeWatching) {
                    updateResume(it)
                }
                observe(viewModel.bookmarks) {
                    updateBookmarks(it)
                }
                observe(viewModel.availableWatchStatusTypes) { (checked, visible) ->
                    isUpdatingChips = true
                    try {
                        for ((chip, watch) in toggleList) {
                            chip.apply {
                                isVisible = visible.contains(watch)
                                isChecked = checked.contains(watch)
                            }
                        }
                    } finally {
                        isUpdatingChips = false
                    }
                    toggleListHolder?.isGone = visible.isEmpty()
                }
            }

            resumeTitleView?.setOnClickListener { view ->
                val currentList = resumeList
                val titleText = (view as? TextView)?.text?.toString()
                    ?: resumeTitleView?.text?.toString()
                    ?: ""
                viewModel.popup(
                    HomeViewModel.ExpandableHomepageList(
                        HomePageList(
                            titleText,
                            currentList,
                            false
                        ), 1, false
                    ),
                    deleteCallback = {
                        viewModel.deleteResumeWatching()
                    }
                )
            }

            bookmarkTitleView?.setOnClickListener {
                val items = toggleList.map { it.first }.filter { it.isChecked }
                if (items.isEmpty()) return@setOnClickListener
                val textSum = items.mapNotNull { it.text }.joinToString()
                val currentList = bookmarkList
                viewModel.popup(
                    HomeViewModel.ExpandableHomepageList(
                        HomePageList(
                            textSum,
                            currentList,
                            false
                        ), 1, false
                    ), deleteCallback = {
                        viewModel.deleteBookmarks(currentList)
                    }
                )
            }

            (binding as? FragmentHomeHeadTvBinding)?.apply {
                homePreviewInfoBtt.setOnClickListener { view ->
                    val item = selectedItem ?: return@setOnClickListener
                    viewModel.click(
                        LoadClickCallback(0, view, selectedPosition, item)
                    )
                }
            }

            (binding as? FragmentHomeHeadBinding)?.apply {
                homePreviewPlay.setOnClickListener { view ->
                    val item = selectedItem ?: return@setOnClickListener
                    viewModel.click(
                        LoadClickCallback(
                            SearchActionRouting.resumePlaybackAction(),
                            view,
                            selectedPosition,
                            item
                        )
                    )
                }

                homePreviewInfo.setOnClickListener { view ->
                    val item = selectedItem ?: return@setOnClickListener
                    viewModel.click(
                        LoadClickCallback(0, view, selectedPosition, item)
                    )
                }

                homePreviewBookmark.setOnClickListener { fab ->
                    val item = selectedItem ?: return@setOnClickListener
                    val id = item.getId()
                    fab.context.getActivity()?.showBottomDialog(
                        WatchType.entries
                            .map { fab.context.getString(it.stringRes) }
                            .toList(),
                        DataStoreHelper.getResultWatchState(id).ordinal,
                        fab.context.getString(R.string.action_add_to_bookmarks),
                        showApply = false,
                        {}) {
                        val newValue = WatchType.entries[it]

                        val owner = fab.context.getActivity() as? ViewModelStoreOwner
                        val resultViewModel = owner?.let { ViewModelProvider(it)[ResultViewModel2::class.java] }
                            ?: ResultViewModel2()

                        resultViewModel.updateWatchStatus(
                            newValue,
                            fab.context,
                            item
                        ) { statusChanged: Boolean ->
                            if (!statusChanged) return@updateWatchStatus

                            homePreviewBookmark.setCompoundDrawablesWithIntrinsicBounds(
                                null,
                                ContextCompat.getDrawable(
                                    homePreviewBookmark.context,
                                    newValue.iconRes
                                ),
                                null,
                                null
                            )
                            homePreviewBookmark.setText(newValue.buttonLabelRes())
                        }
                    }
                }
            }
        }

        fun onViewAttachedToWindow() {
            if (!isRegistered) {
                previewViewpager.registerOnPageChangeCallback(previewCallback)
                isRegistered = true
            }
            syncPreviewState()
        }

        fun onViewDetachedFromWindow() {
            if (isRegistered) {
                try {
                    previewViewpager.unregisterOnPageChangeCallback(previewCallback)
                } catch (_: Throwable) {}
                isRegistered = false
            }
        }
    }

    private class HeroPaginationDotsView(context: Context) : View(context) {
        private var currentIndex: Int = 0
        private var totalCount: Int = 0
        private val density = context.resources.displayMetrics.density
        private val activePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            style = android.graphics.Paint.Style.FILL
        }
        private val inactivePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x5CFFFFFF
            style = android.graphics.Paint.Style.FILL
        }

        fun update(index: Int, total: Int) {
            currentIndex = index
            totalCount = total
            visibility = if (total > 1) VISIBLE else GONE
            requestLayout()
            invalidate()
        }

        private fun visibleDots(): Int = totalCount.coerceIn(0, 7)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val count = visibleDots()
            if (count <= 1) {
                setMeasuredDimension(0, 0)
                return
            }
            val dotW = 5f * density
            val pillW = 16f * density
            val gap = 5f * density
            val w = (pillW + (count - 1) * (dotW + gap)).toInt().coerceAtLeast(1)
            val h = (10f * density).toInt().coerceAtLeast(1)
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val count = visibleDots()
            if (count <= 1) return
            val dotW = 5f * density
            val pillW = 16f * density
            val dotH = 4f * density
            val gap = 5f * density
            val activeIdx = currentIndex.coerceAtLeast(0) % count
            var x = 0f
            val top = (height - dotH) * 0.5f
            val r = dotH * 0.5f
            for (i in 0 until count) {
                val w = if (i == activeIdx) pillW else dotW
                canvas.drawRoundRect(
                    x,
                    top,
                    x + w,
                    top + dotH,
                    r,
                    r,
                    if (i == activeIdx) activePaint else inactivePaint,
                )
                x += w + gap
            }
        }
    }
}
