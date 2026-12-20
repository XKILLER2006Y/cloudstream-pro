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
}
