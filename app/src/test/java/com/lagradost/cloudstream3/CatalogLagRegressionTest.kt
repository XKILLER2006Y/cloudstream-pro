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
}
