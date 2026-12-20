package com.lagradost.cloudstream3.ui.discover

import android.content.DialogInterface
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentDiscoverBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.anilist.AniListBrowseSheet
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.schedule.WeeklyScheduleSheet
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_LOAD
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_PLAY_FILE
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_SHOW_METADATA
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TMDB browse surface: catalogue, sort, rating, year, language and genre filters over a paged grid.
 * Tapping a card starts a normal provider search, so TMDB never serves streams.
 */
class DiscoverFragment : BaseFragment<FragmentDiscoverBinding>(
    BaseFragment.BindingCreator.Inflate(FragmentDiscoverBinding::inflate)
) {
    companion object {
        private const val STATE_CATALOGUE = "discover_catalogue"
        private const val STATE_SORT = "discover_sort"
        private const val STATE_RATING = "discover_rating"
        private const val STATE_YEAR = "discover_year"
        private const val STATE_LANGUAGE = "discover_language"
        private const val STATE_GENRES = "discover_genres"
    }

    private val repository = DiscoverRepository()
    private val items = mutableListOf<SearchResponse>()
    private val knownKeys = HashSet<Any>()
    private var filters = DiscoverFilters.DEFAULT
    private var currentPage = 0
    private var hasNext = false
    private var hasLoaded = false
    private var isLoading = false
    private var loadFailed = false
    private var loadJob: Job? = null

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
    }

    override fun onBindingCreated(
        binding: FragmentDiscoverBinding,
        savedInstanceState: Bundle?,
    ) {
        restoreFilters(savedInstanceState)
        binding.discoverBack.setOnClickListener {
            dispatchBackPressed()
        }
        binding.discoverFilterCatalogue.setOnClickListener { showCatalogueDialog() }
        binding.discoverFilterSort.setOnClickListener { showSortDialog() }
        binding.discoverFilterRating.setOnClickListener { showRatingDialog() }
        binding.discoverFilterYear.setOnClickListener { showYearDialog() }
        binding.discoverFilterLanguage.setOnClickListener { showLanguageDialog() }
        binding.discoverFilterGenres.setOnClickListener { showGenresDialog() }
        binding.discoverFilterReset.setOnClickListener {
            filters = DiscoverFilters.DEFAULT
            updateChipBar()
            reload()
        }
        binding.discoverSchedule.setOnClickListener {
            WeeklyScheduleSheet.show(parentFragmentManager)
        }
        binding.discoverAnilist.setOnClickListener {
            AniListBrowseSheet.show(parentFragmentManager)
        }
        binding.discoverRetry.setOnClickListener { reload() }

        configureGrid(binding)
        binding.discoverResults.setRecycledViewPool(SearchAdapter.sharedPool)
        binding.discoverResults.adapter = SearchAdapter(binding.discoverResults) { callback ->
            if (callback.action == SEARCH_ACTION_LOAD ||
                callback.action == SEARCH_ACTION_PLAY_FILE ||
                callback.action == SEARCH_ACTION_SHOW_METADATA
            ) {
                QuickSearchFragment.pushSearch(
                    activity = activity,
                    autoSearch = callback.card.name,
                    type = callback.card.type,
                )
            }
        }
        binding.discoverResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val manager = recyclerView.layoutManager as? GridLayoutManager ?: return
                val lastVisible = manager.findLastVisibleItemPosition()
                val prefetchFrom = (recyclerView.adapter?.itemCount ?: 0) - manager.spanCount * 2
                if (lastVisible >= prefetchFrom) loadMore()
            }
        })

        updateChipBar()
        if (hasLoaded) {
            render()
        } else {
            reload()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CATALOGUE, filters.catalogue.name)
        outState.putString(STATE_SORT, filters.sort.name)
        outState.putString(STATE_RATING, filters.rating.name)
        outState.putString(STATE_YEAR, filters.year.name)
        outState.putString(STATE_LANGUAGE, filters.language.name)
        outState.putIntArray(STATE_GENRES, filters.genreIds.toIntArray())
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        loadJob = null
        // The view is gone, so an in-flight page cannot render; it is restarted on recreation.
        isLoading = false
        super.onDestroyView()
    }

    private fun restoreFilters(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        fun <T : Enum<T>> restored(key: String, options: List<T>, fallback: T): T {
            val name = savedInstanceState.getString(key) ?: return fallback
            return options.firstOrNull { it.name == name } ?: fallback
        }
        val catalogue = restored(
            STATE_CATALOGUE, DiscoverCatalogue.entries, filters.catalogue
        )
        val allowedGenres = DiscoverGenres.idsFor(catalogue)
        val genres = savedInstanceState.getIntArray(STATE_GENRES)
            ?.filter { it in allowedGenres }?.toSet().orEmpty()
        filters = DiscoverFilters(
            catalogue = catalogue,
            sort = restored(STATE_SORT, DiscoverSort.entries, filters.sort),
            rating = restored(STATE_RATING, DiscoverRating.entries, filters.rating),
            year = restored(STATE_YEAR, DiscoverYear.entries, filters.year),
            language = restored(STATE_LANGUAGE, DiscoverLanguage.entries, filters.language),
            genreIds = genres,
        )
    }

    private fun configureGrid(binding: FragmentDiscoverBinding) {
        val context = binding.root.context
        val columns = context.getSpanCount()
        binding.discoverResults.spanCount = columns
        val manager = binding.discoverResults.layoutManager as? GridLayoutManager
        if (manager == null || manager::class != GridLayoutManager::class) {
            // AutofitRecyclerView's manager only searches attached views when D-pad focus leaves
            // the screen. A plain grid lays out off-screen rows for TV remotes.
            binding.discoverResults.layoutManager = GridLayoutManager(context, columns)
        } else {
            manager.spanCount = columns
        }
    }

    private fun reload() {
        loadJob?.cancel()
        loadJob = null
        isLoading = false
        loadFailed = false
        hasLoaded = false
        items.clear()
        knownKeys.clear()
        currentPage = 0
        hasNext = false
        (binding?.discoverResults?.adapter as? SearchAdapter)?.submitList(emptyList())
        load(reset = true)
    }

    private fun loadMore() {
        if (isLoading || !hasNext || !hasLoaded) return
        load(reset = false)
    }

    private fun load(reset: Boolean) {
        if (binding == null || isLoading) return
        if (!TmdbCatalog.isConfigured()) {
            isLoading = false
            loadFailed = true
            render()
            return
        }

        isLoading = true
        loadFailed = false
        if (reset) render()
        val nextPage = if (reset) 1 else currentPage + 1

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { repository.load(filters, nextPage) }
                if (binding == null) return@launch
                if (reset) {
                    items.clear()
                    knownKeys.clear()
                }
                page.items.forEach { card ->
                    if (knownKeys.add(card.id ?: card.url)) items += card
                }
                currentPage = nextPage
                hasNext = page.hasNext
                hasLoaded = true
                isLoading = false
                render()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                logError(e)
                if (binding == null) return@launch
                isLoading = false
                if (items.isEmpty()) {
                    loadFailed = true
                } else {
                    hasNext = false
                }
                render()
            }
        }
    }

    private fun render() {
        val current = binding ?: return
        val adapter = current.discoverResults.adapter as? SearchAdapter ?: return
        adapter.submitList(items.toList())

        val configured = TmdbCatalog.isConfigured()
        val showLoading = isLoading && items.isEmpty()
        val showPanel = items.isEmpty() && !showLoading

        current.discoverLoading.isVisible = showLoading
        current.discoverResults.isVisible = items.isNotEmpty()
        current.discoverStatusPanel.isVisible = showPanel
        current.discoverRetry.isVisible = showPanel && loadFailed && configured
        if (showPanel) {
            current.discoverStatus.setText(
                when {
                    !configured -> R.string.discover_not_configured
                    loadFailed -> R.string.discover_error
                    else -> R.string.discover_empty
                }
            )
        }
    }

    private fun updateChipBar() {
        val current = binding ?: return
        val genresLabel = when (filters.genreIds.size) {
            0 -> getString(R.string.discover_any)
            1 -> DiscoverGenres.forCatalogue(filters.catalogue)
                .firstOrNull { it.id in filters.genreIds }?.name
                ?: getString(R.string.discover_any)

            else -> getString(R.string.discover_genre_count, filters.genreIds.size)
        }

        setChip(
            current.discoverFilterCatalogue,
            R.string.discover_filter_catalogue,
            catalogueLabel(filters.catalogue),
        )
        setChip(current.discoverFilterSort, R.string.discover_filter_sort, sortLabel(filters.sort))
        setChip(
            current.discoverFilterRating,
            R.string.discover_filter_rating,
            ratingLabel(filters.rating),
        )
        setChip(current.discoverFilterYear, R.string.discover_filter_year, yearLabel(filters.year))
        setChip(
            current.discoverFilterLanguage,
            R.string.discover_filter_language,
            languageLabel(filters.language),
        )
        setChip(current.discoverFilterGenres, R.string.discover_filter_genres, genresLabel)
        current.discoverFilterReset.isVisible = !filters.isDefault
    }

    private fun setChip(chip: Chip, template: Int, value: String) {
        val text = getString(template, value)
        chip.text = text
        chip.contentDescription = text
    }

    private fun catalogueLabel(value: DiscoverCatalogue): String = getString(
        if (value.isTv) R.string.tv_series_singular else R.string.movies
    )

    private fun sortLabel(value: DiscoverSort): String = getString(
        when (value) {
            DiscoverSort.POPULAR -> R.string.discover_sort_popular
            DiscoverSort.TOP_RATED -> R.string.discover_sort_top_rated
            DiscoverSort.NEWEST -> R.string.discover_sort_newest
            DiscoverSort.OLDEST -> R.string.discover_sort_oldest
            DiscoverSort.TITLE_AZ -> R.string.discover_sort_title
        }
    )

    private fun ratingLabel(value: DiscoverRating): String =
        if (value == DiscoverRating.ANY) getString(R.string.discover_any)
        else getString(R.string.discover_rating_value, value.minimum)

    private fun yearLabel(value: DiscoverYear): String = getString(
        when (value) {
            DiscoverYear.ANY -> R.string.discover_any
            DiscoverYear.Y2020S -> R.string.discover_year_2020s
            DiscoverYear.Y2010S -> R.string.discover_year_2010s
            DiscoverYear.Y2000S -> R.string.discover_year_2000s
            DiscoverYear.Y1990S -> R.string.discover_year_1990s
            DiscoverYear.CLASSIC -> R.string.discover_year_classic
        }
    )

    private fun languageLabel(value: DiscoverLanguage): String = getString(
        when (value) {
            DiscoverLanguage.ANY -> R.string.discover_any
            DiscoverLanguage.ENGLISH -> R.string.discover_language_english
            DiscoverLanguage.HINDI -> R.string.discover_language_hindi
            DiscoverLanguage.JAPANESE -> R.string.discover_language_japanese
            DiscoverLanguage.KOREAN -> R.string.discover_language_korean
            DiscoverLanguage.SPANISH -> R.string.discover_language_spanish
            DiscoverLanguage.FRENCH -> R.string.discover_language_french
            DiscoverLanguage.GERMAN -> R.string.discover_language_german
        }
    )

    private fun showCatalogueDialog() {
        val options = DiscoverCatalogue.entries
        singleChoiceDialog(
            title = getString(R.string.discover_filter_catalogue_title),
            names = options.map { catalogueLabel(it) }.toTypedArray(),
            checked = options.indexOf(filters.catalogue),
        ) { which -> filters = filters.withCatalogue(options[which]) }
    }

    private fun showSortDialog() {
        val options = DiscoverSort.entries
        singleChoiceDialog(
            title = getString(R.string.discover_filter_sort_title),
            names = options.map { sortLabel(it) }.toTypedArray(),
            checked = options.indexOf(filters.sort),
        ) { which -> filters = filters.copy(sort = options[which]) }
    }

    private fun showRatingDialog() {
        val options = DiscoverRating.entries.sortedBy { it.minimum }
        singleChoiceDialog(
            title = getString(R.string.discover_filter_rating_title),
            names = options.map { ratingLabel(it) }.toTypedArray(),
            checked = options.indexOf(filters.rating),
        ) { which -> filters = filters.copy(rating = options[which]) }
    }

    private fun showYearDialog() {
        val options = DiscoverYear.entries
        singleChoiceDialog(
            title = getString(R.string.discover_filter_year_title),
            names = options.map { yearLabel(it) }.toTypedArray(),
            checked = options.indexOf(filters.year),
        ) { which -> filters = filters.copy(year = options[which]) }
    }

    private fun showLanguageDialog() {
        val options = DiscoverLanguage.entries
        singleChoiceDialog(
            title = getString(R.string.discover_filter_language_title),
            names = options.map { languageLabel(it) }.toTypedArray(),
            checked = options.indexOf(filters.language),
        ) { which -> filters = filters.copy(language = options[which]) }
    }

    private fun showGenresDialog() {
        val catalogue = DiscoverGenres.forCatalogue(filters.catalogue)
        val names = catalogue.map { it.name }.toTypedArray()
        val checked = BooleanArray(catalogue.size) { catalogue[it].id in filters.genreIds }

        AlertDialog.Builder(requireContext())
            .setTitle(R.string.discover_filter_genres_title)
            .setMultiChoiceItems(names, checked) { _: DialogInterface, which: Int, isChecked: Boolean ->
                checked[which] = isChecked
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                filters = filters.copy(
                    genreIds = catalogue.filterIndexed { index, _ -> checked[index] }
                        .mapTo(HashSet()) { it.id },
                )
                updateChipBar()
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun singleChoiceDialog(
        title: String,
        names: Array<String>,
        checked: Int,
        onSelected: (Int) -> Unit,
    ) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setSingleChoiceItems(names, checked) { dialog: DialogInterface, which: Int ->
                dialog.dismiss()
                onSelected(which)
                updateChipBar()
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
