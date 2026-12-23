package com.lagradost.cloudstream3.ui.result

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.ActorFilmographyBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.BaseBottomSheetDialogFragment
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.discover.TmdbCatalog
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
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
 * Bottom sheet listing a cast member's TMDB credits. Tapping a credit starts a normal provider
 * search, so TMDB never serves streams.
 */
class ActorFilmographySheet : BaseBottomSheetDialogFragment<ActorFilmographyBinding>(
    BaseFragment.BindingCreator.Inflate(ActorFilmographyBinding::inflate)
) {
    companion object {
        private const val TAG = "actor_filmography"
        private const val ARG_ACTOR_NAME = "actor_name"
        private const val ARG_ACTOR_IMAGE = "actor_image"
        private const val STATE_TYPE = "filmography_type"
        private const val STATE_RATING = "filmography_rating"
        private const val STATE_SORT = "filmography_sort"

        fun show(context: Context, actor: Actor) {
            val manager = (context.getActivity() as? FragmentActivity)?.supportFragmentManager
                ?: return
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return

            ActorFilmographySheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_ACTOR_NAME, actor.name)
                    putString(ARG_ACTOR_IMAGE, actor.image)
                }
            }.showNow(manager, TAG)
        }
    }

    private val repository = ActorFilmographyRepository()
    private var loadJob: Job? = null
    private var allCredits: List<FilmographyCredit> = emptyList()
    private var filters = FilmographyFilters.DEFAULT
    private var hasLoaded = false
    private var isLoading = false
    private var loadFailed = false

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
        view.layoutParams?.let { params ->
            params.height = resources.displayMetrics.heightPixels
            view.layoutParams = params
        }
        binding?.let { configureGrid(it) }
    }

    override fun onStart() {
        super.onStart()
        view?.let { fixLayout(it) }
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            isFitToContents = false
            expandedOffset = 0
            isDraggable = false
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        binding?.filmographyResults?.apply {
            isFocusable = true
            isFocusableInTouchMode = true
            isNestedScrollingEnabled = true
        }
    }

    override fun onBindingCreated(
        binding: ActorFilmographyBinding,
        savedInstanceState: Bundle?,
    ) {
        restoreFilters(savedInstanceState)
        binding.filmographyActor.text = arguments?.getString(ARG_ACTOR_NAME).orEmpty().trim()
        binding.filmographyClose.setOnClickListener { dismiss() }
        binding.filmographyFilterType.setOnClickListener { showTypeDialog() }
        binding.filmographyFilterRating.setOnClickListener { showRatingDialog() }
        binding.filmographyFilterSort.setOnClickListener { showSortDialog() }
        binding.filmographyFilterReset.setOnClickListener {
            filters = FilmographyFilters.DEFAULT
            updateChipBar()
            renderCredits()
        }
        binding.filmographyRetry.setOnClickListener { loadFilmography() }
        binding.filmographyWebSearch.setOnClickListener { searchActorOnWeb() }

        configureGrid(binding)
        binding.filmographyResults.setRecycledViewPool(SearchAdapter.sharedPool)
        binding.filmographyResults.adapter = SearchAdapter(binding.filmographyResults) { callback ->
            if (callback.action == SEARCH_ACTION_LOAD ||
                callback.action == SEARCH_ACTION_PLAY_FILE ||
                callback.action == SEARCH_ACTION_SHOW_METADATA
            ) {
                QuickSearchFragment.pushSearch(
                    activity = activity,
                    autoSearch = callback.card.name,
                    type = callback.card.type,
                )
                dismiss()
            }
        }
        updateChipBar()

        if (hasLoaded) {
            renderCredits()
        } else {
            loadFilmography()
        }
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        loadJob = null
        // The view is gone, so an in-flight load cannot render. A reload starts on recreation;
        // already loaded credits are retained and rendered without another request.
        isLoading = false
        super.onDestroyView()
    }

    private fun configureGrid(binding: ActorFilmographyBinding) {
        val context = binding.root.context
        val columns = context.getSpanCount()
        binding.filmographyResults.spanCount = columns
        val manager = binding.filmographyResults.layoutManager as? GridLayoutManager
        if (manager == null || manager::class != GridLayoutManager::class) {
            // AutofitRecyclerView's manager only searches attached views when D-pad focus leaves
            // the screen. A plain grid lays out off-screen rows for TV remotes.
            binding.filmographyResults.layoutManager = GridLayoutManager(context, columns)
        } else {
            manager.spanCount = columns
        }
    }

    private fun restoreFilters(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        val type = savedInstanceState.getString(STATE_TYPE)
        val rating = savedInstanceState.getString(STATE_RATING)
        val sort = savedInstanceState.getString(STATE_SORT)
        filters = FilmographyFilters(
            type = FilmographyType.entries.firstOrNull { it.name == type } ?: filters.type,
            rating = FilmographyRating.entries.firstOrNull { it.name == rating } ?: filters.rating,
            sort = FilmographySort.entries.firstOrNull { it.name == sort } ?: filters.sort,
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TYPE, filters.type.name)
        outState.putString(STATE_RATING, filters.rating.name)
        outState.putString(STATE_SORT, filters.sort.name)
    }

    private fun loadFilmography() {
        if (binding == null) return
        loadJob?.cancel()
        hasLoaded = false
        isLoading = true
        loadFailed = false
        allCredits = emptyList()
        showLoading()

        if (!TmdbCatalog.isConfigured()) {
            isLoading = false
            loadFailed = true
            binding?.filmographyStatus?.setText(R.string.actor_filmography_not_configured)
            showStatusPanel()
            return
        }

        val actor = Actor(
            name = arguments?.getString(ARG_ACTOR_NAME).orEmpty(),
            image = arguments?.getString(ARG_ACTOR_IMAGE),
        )

        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val credits = withContext(Dispatchers.IO) { repository.load(actor) }
                if (binding == null) return@launch
                allCredits = credits
                hasLoaded = true
                isLoading = false
                renderCredits()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                logError(e)
                val current = binding ?: return@launch
                isLoading = false
                loadFailed = true
                current.filmographyStatus.setText(R.string.actor_filmography_error)
                showStatusPanel()
            }
        }
    }

    private fun renderCredits() {
        val current = binding ?: return
        val adapter = current.filmographyResults.adapter as? SearchAdapter ?: return
        val filtered = allCredits.applyFilmographyFilters(filters)
        adapter.submitList(filtered.map { it.card })
        updateChipBar()

        if (isLoading) {
            showLoading()
            return
        }
        if (loadFailed) {
            showStatusPanel()
            return
        }

        current.filmographyLoading.isVisible = false
        current.filmographyResults.isVisible = filtered.isNotEmpty()
        current.filmographyStatusPanel.isVisible = filtered.isEmpty()
        current.filmographyRetry.isVisible = false
        current.filmographyWebSearch.isVisible = allCredits.isEmpty()

        if (filtered.isEmpty()) {
            current.filmographyStatus.setText(
                if (allCredits.isEmpty()) R.string.actor_filmography_empty
                else R.string.actor_filmography_no_matches
            )
        }
    }

    private fun showLoading() {
        val current = binding ?: return
        current.filmographyLoading.isVisible = true
        current.filmographyStatusPanel.isVisible = false
        current.filmographyResults.isVisible = false
    }

    private fun showStatusPanel() {
        val current = binding ?: return
        current.filmographyLoading.isVisible = false
        current.filmographyResults.isVisible = false
        current.filmographyStatusPanel.isVisible = true
        current.filmographyRetry.isVisible = loadFailed
        current.filmographyWebSearch.isVisible = true
    }

    private fun updateChipBar() {
        val current = binding ?: return
        val typeLabel = when (filters.type) {
            FilmographyType.ALL -> getString(R.string.actor_filmography_all_types)
            FilmographyType.MOVIES -> getString(R.string.movies)
            FilmographyType.SERIES -> getString(R.string.tv_series_singular)
        }
        val ratingLabel = if (filters.rating == FilmographyRating.ANY) {
            getString(R.string.actor_filmography_all_ratings)
        } else {
            getString(R.string.actor_filmography_rating_value, filters.rating.minimum)
        }
        val sortLabel = getString(
            when (filters.sort) {
                FilmographySort.POPULAR -> R.string.actor_filmography_sort_popular
                FilmographySort.TOP_RATED -> R.string.actor_filmography_sort_top_rated
                FilmographySort.NEWEST -> R.string.actor_filmography_sort_newest
                FilmographySort.OLDEST -> R.string.actor_filmography_sort_oldest
                FilmographySort.TITLE_AZ -> R.string.actor_filmography_sort_title
            }
        )

        setChip(current.filmographyFilterType, R.string.actor_filmography_filter_type, typeLabel)
        setChip(current.filmographyFilterRating, R.string.actor_filmography_filter_rating, ratingLabel)
        setChip(current.filmographyFilterSort, R.string.actor_filmography_filter_sort, sortLabel)
        current.filmographyFilterReset.isVisible = !filters.isDefault
    }

    private fun setChip(
        chip: Chip,
        template: Int,
        value: String,
    ) {
        val text = getString(template, value)
        chip.text = text
        chip.contentDescription = text
    }

    private fun showTypeDialog() {
        val options = FilmographyType.entries
        val names = options.map {
            when (it) {
                FilmographyType.ALL -> getString(R.string.actor_filmography_all_types)
                FilmographyType.MOVIES -> getString(R.string.movies)
                FilmographyType.SERIES -> getString(R.string.tv_series_singular)
            }
        }.toTypedArray()
        singleChoiceDialog(
            title = getString(R.string.actor_filmography_filter_type_title),
            names = names,
            checked = options.indexOf(filters.type),
        ) { which ->
            filters = filters.copy(type = options[which])
        }
    }

    private fun showRatingDialog() {
        val options = FilmographyRating.entries.sortedBy { it.minimum }
        val names = options.map {
            if (it == FilmographyRating.ANY) getString(R.string.actor_filmography_all_ratings)
            else getString(R.string.actor_filmography_rating_value, it.minimum)
        }.toTypedArray()
        singleChoiceDialog(
            title = getString(R.string.actor_filmography_filter_rating_title),
            names = names,
            checked = options.indexOf(filters.rating),
        ) { which ->
            filters = filters.copy(rating = options[which])
        }
    }

    private fun showSortDialog() {
        val options = FilmographySort.entries
        val names = options.map {
            getString(
                when (it) {
                    FilmographySort.POPULAR -> R.string.actor_filmography_sort_popular
                    FilmographySort.TOP_RATED -> R.string.actor_filmography_sort_top_rated
                    FilmographySort.NEWEST -> R.string.actor_filmography_sort_newest
                    FilmographySort.OLDEST -> R.string.actor_filmography_sort_oldest
                    FilmographySort.TITLE_AZ -> R.string.actor_filmography_sort_title
                }
            )
        }.toTypedArray()
        singleChoiceDialog(
            title = getString(R.string.actor_filmography_filter_sort_title),
            names = names,
            checked = options.indexOf(filters.sort),
        ) { which ->
            filters = filters.copy(sort = options[which])
        }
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
                renderCredits()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun searchActorOnWeb() {
        val name = arguments?.getString(ARG_ACTOR_NAME)?.trim().orEmpty()
        if (name.isBlank()) return
        val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, name)
        }
        val context = context ?: return
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
        }
    }
}
