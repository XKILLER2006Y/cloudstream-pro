package com.lagradost.cloudstream3

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogLagRegressionTest {

    private fun readSource(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        val file = candidates.firstOrNull { it.exists() } ?: File(relativePath)
        return file.readText().replace("\r\n", "\n")
    }

    @Test
    fun imageLoader_reusesSingleOkHttpClientForAllImageRequests() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/ImageModuleCoil.kt")

        assertTrue(src.contains("val imageClient = buildDefaultClient(context)"))
        assertTrue(src.contains("OkHttpNetworkFetcherFactory(callFactory = { imageClient })"))
        assertFalse(src.contains("OkHttpNetworkFetcherFactory(callFactory = { buildDefaultClient(context) })"))
    }

    @Test
    fun viewObservers_doNotUseStaticWeakHashMapRetentionCycle() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/mvvm/Lifecycle.kt")

        assertFalse(src.contains("weakHashMap<View", ignoreCase = true))
        assertFalse(src.contains("private val viewObservers"))
        assertTrue(src.contains("R.id.view_observers_tag"))
        assertTrue(src.contains("getTag(R.id.view_observers_tag)"))
        assertTrue(src.contains("setTag(R.id.view_observers_tag"))
    }

    @Test
    fun homeCatalogue_publishesImmutableCopiesAndBoundsPreviewPrefetch() {
        val viewModel = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeViewModel.kt")
        val fragment = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt")

        assertTrue(viewModel.contains("private const val MAX_PREVIEW_ITEMS = 24"))
        assertTrue(viewModel.contains("expandable[key] = existing.copy("))
        assertFalse(viewModel.contains("this.list.list = (this.list.list + newList.list)"))
        assertTrue(fragment.contains("submitList(d.values)"))
        assertFalse(fragment.contains("it.list.copy(list = it.list.list.toMutableList())"))
    }

    @Test
    fun searchPagination_replacesEntriesInsteadOfMutatingSnapshots() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt")

        assertTrue(src.contains("private const val MAX_GENRE_CACHE_ENTRIES = 4"))
        assertTrue(src.contains("expandableSearches[name] = existing.copy("))
        assertFalse(src.contains("this.list = SearchRelevanceHelper.deduplicateItems"))
    }

    @Test
    fun caches_boundedAndWatchStateLookupIsGenerationCached() {
        val apiRepository = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/APIRepository.kt")
        val dataStoreHelper = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/DataStoreHelper.kt")

        assertTrue(apiRepository.contains("const val CACHE_SIZE = 32"))
        assertTrue(apiRepository.contains("const val HOME_CACHE_SIZE = 8"))
        assertTrue(dataStoreHelper.contains("RESULT_WATCH_STATE_CACHE_SIZE = 2048"))
        assertTrue(dataStoreHelper.contains("val cacheGeneration = DataStore.cacheGeneration.get()"))
    }

    @Test
    fun resultPrewarm_cancelsSafelyWhenViewIsDestroyed() {
        val viewModel = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultViewModel2.kt")
        val phone = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt")
        val tv = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentTv.kt")

        assertTrue(viewModel.contains("fun cancelSpeculativePrewarm()"))
        assertTrue(viewModel.contains("if (prewarmStartedGeneration == prewarmGeneration.get()) return"))
        assertTrue(viewModel.contains("kotlinx.coroutines.delay(1200)"))
        assertTrue(phone.contains("if (::viewModel.isInitialized) viewModel.cancelSpeculativePrewarm()"))
        assertTrue(tv.contains("if (::viewModel.isInitialized) viewModel.cancelSpeculativePrewarm()"))
        assertTrue(phone.contains("player = playerHostView?.player ?: CS3IPlayer()"))
    }

    @Test
    fun baseAdapter_snapshotsWithArrayListAndSkipsUnchangedRebinds() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/BaseAdapter.kt")
        val parent = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapter.kt")

        assertFalse(src.contains("import java.util.concurrent.CopyOnWriteArrayList"))
        assertTrue(src.contains("val snapshot = ArrayList<T>(list.size)"))
        assertTrue(src.contains("fun submitListIfUnchanged"))
        assertTrue(parent.contains("submitListIfUnchanged(item.list.list)"))
    }

    @Test
    fun searchResultBuilder_reusesViewListenersAndSkipsRepeatedSurfaceStyling() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchResultBuilder.kt")

        assertTrue(src.contains("val clickListener = View.OnClickListener"))
        assertTrue(src.contains("val focusListener = View.OnFocusChangeListener"))
        assertTrue(src.contains("if (holder.appliedStyle != style)"))
        assertTrue(src.contains("holder.visibleBoxes"))
        assertFalse(src.contains("arrayListOf<TextView>()"))
        assertFalse(src.contains(".withLayer()"))
    }

    @Test
    fun paletteGeneration_defersBitmapConversionAndDropsStaleHeroUpdates() {
        val helper = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/UIHelper.kt")
        val home = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeScrollAdapter.kt")
        val phone = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt")

        assertTrue(helper.contains("bitmapProvider: () -> Bitmap?"))
        assertTrue(helper.contains("ioSafe {"))
        assertTrue(helper.contains("pendingPaletteCallbacks"))
        assertTrue(home.contains("home_hero_url_tag"))
        assertTrue(home.contains("UIHelper.createPaletteAsync("))
        assertTrue(phone.contains("result_backdrop_url_tag"))
        assertTrue(phone.contains("bitmapProvider = {"))
    }

    @Test
    fun dockBackdropCapture_isThrottledAndPausedDuringCpuScroll() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/widget/LiquidGlassNavBar.kt")
        val glass = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/GlassHelper.kt")

        assertTrue(src.contains("GPU_CAPTURE_INTERVAL_MS = 48L"))
        assertTrue(src.contains("CPU_SCROLL_QUIET_MS"))
        assertTrue(src.contains("scrollChangedListener"))
        assertTrue(src.contains("cpuScrollSettleRunnable"))
        assertTrue(glass.contains("SCROLL_BLUR_QUANTIZATION_STEP = 1f"))
        assertTrue(glass.contains("step = SCROLL_BLUR_QUANTIZATION_STEP"))
    }

    @Test
    fun homeFabAndChildBindings_avoidPerFrameAnimatorAndListenerChurn() {
        val home = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt")
        val child = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeChildItemAdapter.kt")

        assertTrue(home.contains("isFabHidden"))
        assertTrue(home.contains("dy > 2 && !isFabHidden"))
        assertTrue(child.contains("val focusListener: View.OnFocusChangeListener"))
        assertTrue(child.contains("val searchClickCallback"))
        assertTrue(child.contains("boundClickCallback = this@HomeChildItemAdapter.clickCallback"))
    }

    @Test
    fun glassHelper_reusesThreadLocalTypedValueForThemeChecks() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/GlassHelper.kt")

        assertTrue(src.contains("private val lightThemeTypedValue = object : ThreadLocal<TypedValue>()"))
        assertTrue(src.contains("lightThemeTypedValue.get()"))
    }

    @Test
    fun imageLoader_cachesBuiltNetworkHeadersAcrossRequests() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/ImageModuleCoil.kt")

        assertTrue(src.contains("MAX_CACHED_HEADER_SETS = 8"))
        assertTrue(src.contains("defaultNetworkHeaders"))
        assertTrue(src.contains("networkHeadersCache = object : LinkedHashMap<Map<String, String>, NetworkHeaders>"))
        assertTrue(src.contains("getNetworkHeaders(headers)"))
        assertFalse(src.contains("NetworkHeaders.Builder().also"))
    }

    @Test
    fun libraryViewpager_reusesScrollListenerAndCachesSearchBarLookup() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/library/ViewpagerAdapter.kt")

        assertTrue(src.contains("fun resolveSearchBar(): AppBarLayout?"))
        assertTrue(src.contains("root.findViewById(R.id.search_bar)"))
        assertTrue(src.contains("stateHolder.scrollListener = listener"))
        assertTrue(src.contains("binding.pageRecyclerview.addOnScrollListener(listener)"))
        assertTrue(src.contains("submitListIfUnchanged(item.items)"))
        assertFalse(src.contains("clearOnScrollListeners"))
        assertFalse(src.contains("removeOnScrollListener(it)"))
    }

    @Test
    fun libraryFragment_submitsPagesWithoutCopyOnWriteSnapshots() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/library/LibraryFragment.kt")

        assertFalse(src.contains("CopyOnWriteArrayList"))
        assertTrue(src.contains("submitList(pages)"))
    }

    @Test
    fun providerHealthHelper_cachesFormattedLabelsByHealthRevision() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/ProviderHealthHelper.kt")

        assertTrue(src.contains("private val localHealthRevision = AtomicLong(0)"))
        assertTrue(src.contains("fun getHealthRevision(): Long"))
        assertTrue(src.contains("GhostScanner.healthRevision.value"))
        assertTrue(src.contains("private data class LabelCacheKey"))
        assertTrue(src.contains("labelCache = object : LinkedHashMap<LabelCacheKey, CharSequence>"))
        assertTrue(src.contains("revision = getHealthRevision()"))
        assertTrue(src.contains("localHealthRevision.incrementAndGet()"))
    }

    @Test
    fun uiHelper_reusesChipChildrenAndResolvesTextColorOnce() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/utils/UIHelper.kt")

        assertTrue(src.contains("val textColorValue = textColor?.let { context.colorFromAttribute(it) }"))
        assertTrue(src.contains("val childAt = view.getChildAt(i)"))
        assertTrue(src.contains("existing != null && existing.tag == style"))
        assertTrue(src.contains("view.addView(created, i)"))
    }

    @Test
    fun homeParentAdapter_reusesScrollClickAndLabelCaches() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapter.kt")

        assertTrue(src.contains("var cachedLabelRevision: Long = -1L"))
        assertTrue(src.contains("ProviderHealthHelper.getHealthRevision()"))
        assertTrue(src.contains("parentHolder.cachedLabel = ProviderHealthHelper.formatProviderLabel("))
        assertTrue(src.contains("binding.homeChildRecyclerview.addOnScrollListener(object : RecyclerView.OnScrollListener()"))
        assertTrue(src.contains("if (parentHolder.boundExpandName != info.name)"))
        assertTrue(src.contains("homeChildMoreInfo.setOnClickListener {"))
        assertFalse(src.contains("clearOnScrollListeners"))
    }

    @Test
    fun episodeAdapter_reusesListenersDateFormatterAndDownloadCards() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt")

        assertTrue(src.contains("private object EpisodeDateFormatter"))
        assertTrue(src.contains("private fun resolveDownloadCard("))
        assertTrue(src.contains("holder.cachedDownload"))
        assertTrue(src.contains("epHolder.downloadListener"))
        assertTrue(src.contains("epHolder.clickListener"))
        assertTrue(src.contains("setViewWidth(episodeLinHolder, setWidth)"))
        assertTrue(src.contains("epHolder.appliedGlassStyle"))
        assertTrue(src.contains("episodeDate.isVisible = true"))
    }

    @Test
    fun actorAdaptor_reusesListenersAndAnimations() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ActorAdaptor.kt")

        assertTrue(src.contains("private val actorOvershootInterpolator = OvershootInterpolator()"))
        assertTrue(src.contains("private val updateAnimation: Animation = ScaleAnimation("))
        assertTrue(src.contains("var boundUpdateCallback: (() -> Unit)? = null"))
        assertTrue(src.contains("super.onUpdateContent(holder, item, position)"))
        assertTrue(src.contains("val focusListener = View.OnFocusChangeListener"))
        assertTrue(src.contains("val clickListener = View.OnClickListener"))
    }

    @Test
    fun pieFetchButton_reusesDefaultClickAndLongClickListeners() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/download/button/PieFetchButton.kt")

        assertTrue(src.contains("private var defaultClickCard: DownloadObjects.DownloadEpisodeCached? = null"))
        assertTrue(src.contains("private var defaultClickCallback: ((DownloadClickEvent) -> Unit)? = null"))
        assertTrue(src.contains("if (defaultClickTarget !== view)"))
        assertTrue(src.contains("val boundCard = defaultClickCard ?: return@setOnClickListener"))
    }

    @Test
    fun homePreviewAdapter_reusesClickListenersAndFormatsYearOnce() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapterPreview.kt")

        assertTrue(src.contains("private var selectedItem: LoadResponse? = null"))
        assertTrue(src.contains("private var yearFormat: NumberFormat? = null"))
        assertTrue(src.contains("formatYear(year)"))
        assertTrue(src.contains("private val resumeTitleView: TextView?"))
        assertTrue(src.contains("val item = selectedItem ?: return@setOnClickListener"))
        assertTrue(src.contains("previewAdapter.submitListIfUnchanged(previewList)"))
        assertTrue(src.contains("resumeAdapter.submitListIfUnchanged(resumeWatching)"))
        assertTrue(src.contains("bookmarkAdapter.submitListIfUnchanged(list)"))
        assertTrue(src.contains("if (params != null && params.height != 0)"))
    }

    @Test
    fun discoverFragment_keepsKnownKeysAcrossPageLoads() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/discover/DiscoverFragment.kt")

        assertTrue(src.contains("private val knownKeys = HashSet<Any>()"))
        assertTrue(src.contains("knownKeys.clear()"))
        assertTrue(src.contains("if (knownKeys.add(card.id ?: card.url)) items += card"))
        assertFalse(src.contains("val known = items.mapTo(HashSet())"))
    }

    @Test
    fun homeScrollAdapter_reusesTvClickListenerAndSkipsDuplicateHeroLoads() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeScrollAdapter.kt")

        assertTrue(src.contains("private class HomeScrollViewHolder"))
        assertTrue(src.contains("binding.homeScrollPreview.setOnClickListener(holder.clickListener)"))
        assertTrue(src.contains("preview.getTag(R.id.home_hero_url_tag) == url && preview.drawable != null"))
    }

    @Test
    fun searchAndDownloadAdapters_reuseViewListeners() {
        val suggestion = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchSuggestionAdapter.kt")
        val history = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchHistoryAdaptor.kt")
        val download = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/download/DownloadAdapter.kt")
        val queue = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/download/queue/DownloadQueueAdapter.kt")

        assertTrue(suggestion.contains("private class SearchSuggestionViewHolder"))
        assertTrue(suggestion.contains("holder.itemClickListener"))
        assertTrue(suggestion.contains("holder.fillClickListener"))
        assertTrue(suggestion.contains("private val clearClickListener"))
        assertTrue(history.contains("private class SearchHistoryViewHolder"))
        assertTrue(history.contains("holder.clickListener"))
        assertTrue(history.contains("holder.tabFocusListener"))
        assertTrue(history.contains("appliedLightGlass"))
        assertTrue(download.contains("private class DownloadHeaderViewHolder"))
        assertTrue(download.contains("val headerClickListener = View.OnClickListener"))
        assertTrue(download.contains("var boundPosterUrl: String? = null"))
        assertTrue(download.contains("var appliedGlassStyle: Int = Int.MIN_VALUE"))
        assertTrue(queue.contains("private class DownloadQueueViewHolder"))
        assertTrue(queue.contains("binding.downloadButton.setOnClickListener(holder.downloadClickListener)"))
    }

    @Test
    fun focusAnimations_doNotAllocateHardwareLayers() {
        val history = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchHistoryAdaptor.kt")
        val home = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt")
        val search = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchFragment.kt")

        assertFalse(history.contains(".withLayer()"))
        assertFalse(home.contains(".withLayer()"))
        assertFalse(search.contains(".withLayer()"))
    }

    @Test
    fun libraryPageProgress_handlesMissingEpisodeTotalsSafely() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/library/PageAdapter.kt")

        assertTrue(src.contains("val completed = item.episodesCompleted ?: 0"))
        assertTrue(src.contains("val total = item.episodesTotal ?: 0"))
        assertTrue(src.contains("val showProgress = total > 0 && completed > 0"))
        assertTrue(src.contains("binding.watchProgress.progress = completed.coerceAtMost(total)"))
        assertFalse(src.contains("item.episodesCompleted?.let{ it>0 }"))
    }

    @Test
    fun profilesAdapter_cachesPaletteTintsAndReusesClickListeners() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/ProfilesAdapter.kt")

        assertTrue(src.contains("private val paletteTints = ConcurrentHashMap<Int, ColorStateList>()"))
        assertTrue(src.contains("private val generatingPalettes = ConcurrentHashMap.newKeySet<Int>()"))
        assertTrue(src.contains("private inner class ProfileViewHolder"))
        assertTrue(src.contains("holder.binding.cardView.setOnClickListener(holder.clickListener)"))
        assertTrue(src.contains("binding.cardView.setOnClickListener(holderState.clickListener)"))
        assertTrue(src.contains("notifyItemChanged(index)"))
    }

    @Test
    fun pluginAndRepoAdapters_reuseListenersAndCacheExpensiveBindWork() {
        val plugin = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/PluginAdapter.kt")
        val repo = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/RepoAdapter.kt")

        assertTrue(plugin.contains("private inner class RepositoryViewHolderState"))
        assertTrue(plugin.contains("private val descriptionCache = LruCache<String, CharSequence>(64)"))
        assertTrue(plugin.contains("private val resolvedIconUrlCache = LruCache<String, String>(64)"))
        assertTrue(plugin.contains("binding.root.setOnClickListener(holder.itemClickListener)"))
        assertTrue(plugin.contains("binding.actionSettings.setOnClickListener(holder.settingsClickListener)"))
        assertTrue(plugin.contains("binding.actionButton.setOnClickListener(holder.actionClickListener)"))
        assertTrue(repo.contains("private class RepoPhoneViewHolder"))
        assertTrue(repo.contains("private class RepoTvViewHolder"))
        assertTrue(repo.contains("holder.boundItem?.let { item -> imageClickCallback(item) }"))
        assertTrue(repo.contains("clipboardHelper(txt(R.string.repo_copy_label), shareableRepoData)"))
    }

    @Test
    fun accountAdapters_guardRippleForegroundAndReuseBoundListeners() {
        val account = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountAdapter.kt")
        val settings = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/settings/AccountAdapter.kt")

        assertTrue(account.contains("private val rippleTagId = View.generateViewId()"))
        assertTrue(account.contains("if (getTag(rippleTagId) == true) return"))
        assertTrue(account.contains("setTag(rippleTagId, true)"))
        assertTrue(account.contains("private inner class SelectAccountViewHolder"))
        assertTrue(account.contains("private inner class EditAccountViewHolder"))
        assertTrue(account.contains("private inner class AddAccountViewHolder"))
        assertTrue(settings.contains("private inner class AccountViewHolder"))
        assertTrue(settings.contains("val clickListener = View.OnClickListener"))
    }

    @Test
    fun subtitleOffsetAdapter_usesIndexedLookupAndRangeNotifications() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/player/SubtitleOffsetItemAdapter.kt")

        assertTrue(src.contains("private val subtitleInterpolator = DecelerateInterpolator()"))
        assertTrue(src.contains("private inner class SubtitleCueViewHolder"))
        assertTrue(src.contains("var alphaAnimator: ObjectAnimator? = null"))
        assertTrue(src.contains("var progressAnimator: ObjectAnimator? = null"))
        assertTrue(src.contains("private fun ensureIndex(list: List<SubtitleCue>)"))
        assertTrue(src.contains("private fun upperBoundByStart"))
        assertTrue(src.contains("notifyItemRangeChanged(runStart, runEnd - runStart + 1)"))
        assertTrue(src.contains("if (timeMs == previousTime) return"))
        assertFalse(src.contains("notifyItemChanged(item.index)"))
    }

    @Test
    fun homePreview_cachesHtmlAndPreservesChipReuse() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapterPreview.kt")

        assertTrue(src.contains("private val htmlCache = LruCache<String, CharSequence>(32)"))
        assertTrue(src.contains("private fun cachedHtml(raw: String): CharSequence"))
        assertTrue(src.contains("if (selectedItem === item && selectedPosition == position)"))
        assertTrue(src.contains("bindPhoneBookmarkState(viewBinding, item)"))
        assertFalse(src.contains("homePreviewTags.removeAllViews()"))
    }

    @Test
    fun homeAndLibraryScreens_reuseRandomButtonsAndTabControls() {
        val home = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt")
        val library = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/library/LibraryFragment.kt")

        assertTrue(home.contains("private var randomCandidatesSource:"))
        assertTrue(home.contains("private val randomHomeClickListener = View.OnClickListener"))
        assertTrue(home.contains("homeRandom.setOnClickListener(randomHomeClickListener)"))
        assertTrue(home.contains("if (randomCandidatesSource !== d)"))
        assertTrue(library.contains("private var lastPageTitles: List<String?>? = null"))
        assertTrue(library.contains("private val randomLibraryClickListener = View.OnClickListener"))
        assertTrue(library.contains("if (pageTitles != lastPageTitles)"))
        assertTrue(library.contains("libraryTabLayout.addOnTabSelectedListener(tabSelectedListener)"))
        assertTrue(library.contains("lastPageTitles = null"))
    }

    @Test
    fun searchRunSearch_usesAtomicThrottle() {
        val src = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt")

        assertFalse(src.contains("var lastUiPostMs = 0L"))
        assertTrue(src.contains("val lastUiPostMs = java.util.concurrent.atomic.AtomicLong(0L)"))
        assertTrue(src.contains("lastUiPostMs.compareAndSet(prev, now)"))
    }

    @Test
    fun resultAndLogoLoaders_skipDuplicateRequests() {
        val phone = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt")
        val result = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragment.kt")
        val ids = readSource("app/src/main/res/values/ids.xml")

        assertTrue(phone.contains("if (targetView.getTag(R.id.result_backdrop_url_tag) == url &&"))
        assertTrue(phone.contains("targetView.setTag(R.id.result_backdrop_url_tag, null)"))
        assertTrue(phone.contains("var boundSortSelections:"))
        assertTrue(phone.contains("var boundDubSelections:"))
        assertTrue(phone.contains("var boundRangeSelections:"))
        assertTrue(phone.contains("var boundSeasonSelections:"))
        assertTrue(result.contains("logo_url_tag"))
        assertTrue(result.contains("logoView.setImageDrawable(null)"))
        assertTrue(ids.contains("name=\"logo_url_tag\""))
    }

    @Test
    fun priorityAndPlaybackFormatters_avoidPerCallFormatAllocation() {
        val priority = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/PriorityAdapter.kt")
        val dialog = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/player/source_priority/SourcePriorityDialog.kt")
        val speeds = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/player/PlaybackSpeeds.kt")

        assertTrue(priority.contains("private var numberFormat: NumberFormat? = null"))
        assertTrue(priority.contains("private inner class PriorityViewHolder"))
        assertTrue(priority.contains("binding.addButton.setOnClickListener(holder.addClickListener)"))
        assertTrue(dialog.contains("val numberFormat = NumberFormat.getIntegerInstance()"))
        assertFalse(dialog.contains("NumberFormat.getIntegerInstance().format"))
        assertTrue(speeds.contains("private val speedFormat = object : ThreadLocal<DecimalFormat>()"))
        assertTrue(speeds.contains("speedFormat.get().format(speed.toDouble())"))
    }

    @Test
    fun resultAndSelectAdapters_reuseListenersAndStaticFocusSetup() {
        val image = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/ImageAdapter.kt")
        val select = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/SelectAdaptor.kt")

        assertTrue(image.contains("nextFocusDownId = this@ImageAdapter.nextFocusDown ?: View.NO_ID"))
        assertTrue(image.contains("val callback = clickCallback"))
        assertTrue(select.contains("private inner class SelectViewHolder"))
        assertTrue(select.contains("var boundValue: Any? = null"))
        assertTrue(select.contains("setOnClickListener(holder.clickListener)"))
        assertTrue(select.contains("holderState.boundValue = item.second"))
    }

    @Test
    fun homeScrollAndEpisodeAdapters_cacheHtmlParsing() {
        val homeScroll = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeScrollAdapter.kt")
        val episode = readSource("app/src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt")

        assertTrue(homeScroll.contains("private val homeScrollTitleHtmlCache = LruCache<String, CharSequence>(32)"))
        assertTrue(homeScroll.contains("private fun cachedHomeScrollTitleHtml(raw: String): CharSequence"))
        assertTrue(homeScroll.contains("cachedHomeScrollTitleHtml(item.name)"))
        assertFalse(homeScroll.contains("binding.homeScrollPreviewTitle.text = item.name.html()"))
        assertTrue(episode.contains("private val descriptionHtmlCache = LruCache<String, CharSequence>(64)"))
        assertTrue(episode.contains("private fun cachedDescriptionHtml(description: String?): CharSequence"))
        assertTrue(episode.contains("text = cachedDescriptionHtml(item.description)"))
        assertFalse(episode.contains("text = item.description.html()"))
    }
}
