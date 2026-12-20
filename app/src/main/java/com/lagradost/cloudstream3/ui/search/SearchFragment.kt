package com.lagradost.cloudstream3.ui.search

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.DialogInterface
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.doOnLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AllLanguagesName
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKeys
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.databinding.FragmentSearchBinding
import com.lagradost.cloudstream3.databinding.HomeSelectMainpageBinding
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.BaseAdapter
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.bindChips
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.currentSpan
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.loadHomepageList
import com.lagradost.cloudstream3.ui.home.HomeFragment.Companion.updateChips
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.result.FOCUS_SELF
import com.lagradost.cloudstream3.ui.result.setLinearListLayout
import com.lagradost.cloudstream3.ui.setRecycledViewPool
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiProviderLangSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.getApiSettings
import com.lagradost.cloudstream3.utils.AppContextUtils.ownHide
import com.lagradost.cloudstream3.utils.AppContextUtils.ownShow
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.GenreCatalog
import com.lagradost.cloudstream3.utils.GlassHelper
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.Coroutines.main
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.SubtitleHelper
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.dismissSafe
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.utils.ProviderHealthHelper
import com.lagradost.cloudstream3.utils.UIHelper.hideKeyboard
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.core.view.isNotEmpty

class SearchFragment : BaseFragment<FragmentSearchBinding>(
    BaseFragment.BindingCreator.Bind(FragmentSearchBinding::bind)
) {
    companion object {
        fun List<SearchResponse>.filterSearchResponse(): List<SearchResponse> {
            return this.filter { response ->
                if (response is AnimeSearchResponse) {
                    val status = response.dubStatus
                    (status.isNullOrEmpty()) || (status.any {
                        APIRepository.dubStatusActive.contains(it)
                    })
                } else {
                    true
                }
            }
        }

        const val SEARCH_QUERY = "search_query"
        private const val GENRE_STATE_KEY = "search_genre_id"
        private const val GENRE_CLEAR_TAG = "__clear_genres__"

        fun newInstance(query: String): Bundle {
            return Bundle().apply {
                if (query.isNotBlank()) putString(SEARCH_QUERY, query)
            }
        }
    }

    private val searchViewModel: SearchViewModel by activityViewModels()
    private var bottomSheetDialog: BottomSheetDialog? = null
    private var filterDialog: BottomSheetDialog? = null
    private var currentSearchSortJob: Job? = null

    private val speechRecognizerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data: Intent? = result.data
                val matches = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                if (!matches.isNullOrEmpty()) {
                    val recognizedText = matches[0]
                    binding?.mainSearch?.setQuery(recognizedText, true)
                }
            }
        }

    override fun pickLayout(): Int? =
        if (isLayout(TV or EMULATOR)) R.layout.fragment_search_tv else R.layout.fragment_search

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View? {
        val hasActiveGenres = searchViewModel.getSelectedGenreIds().isNotEmpty() ||
            savedInstanceState?.getStringArrayList(GENRE_STATE_KEY)?.isNotEmpty() == true
        @Suppress("DEPRECATION")
        val inputState = if (isLayout(TV) || hasActiveGenres) {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }
        @Suppress("DEPRECATION")
        activity?.window?.setSoftInputMode(
            inputState or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        bottomSheetDialog?.ownShow()
        return super.onCreateView(inflater, container, savedInstanceState)
    }

    override fun onDestroyView() {
        currentSearchSortJob?.cancel()
        currentSearchSortJob = null
        hideKeyboard()
        @Suppress("DEPRECATION")
        activity?.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        bottomSheetDialog?.ownHide()
        filterDialog?.dismissSafe(activity)
        filterDialog = null
        activity?.detachBackPressedCallback("SearchFragment")
        super.onDestroyView()
    }

    override fun onDestroy() {
        bottomSheetDialog?.dismissSafe(activity)
        bottomSheetDialog = null
        super.onDestroy()
    }

    private val reloadReposCallback: (Boolean) -> Unit = { reloadRepos(it) }

    override fun onResume() {
        super.onResume()
        searchViewModel.clearSuggestions()
        afterPluginsLoadedEvent += reloadReposCallback
    }

    override fun onStop() {
        super.onStop()
        afterPluginsLoadedEvent -= reloadReposCallback
    }

    internal fun focusSearchInput() {
        binding?.mainSearch?.requestFocusFromTouch()
    }

    var selectedSearchTypes = mutableListOf<TvType>()
    var selectedApis = mutableSetOf<String>()
    private val selectedGenreIds: List<String>
        get() = searchViewModel.getSelectedGenreIds()
    private var isClearingQueryForGenre = false
    private var hasGuidedFocusToResults = false

    private fun isChildOf(view: View?, parent: View?): Boolean {
        if (view == null || parent == null) return false
        var current: View? = view
        while (current != null) {
            if (current == parent) return true
            val p = current.parent
            current = if (p is View) p else null
        }
        return false
    }

    private fun updateFocusTargets() {
        if (isLayout(PHONE)) return
        val binding = binding ?: return
        val query = binding.mainSearch.query?.toString()
        val isQueryBlank = query.isNullOrBlank()
        val hasSuggestions = binding.searchSuggestionsRecycler.isVisible
        val hasHistory = (binding.searchHistoryRecycler.adapter?.itemCount ?: 0) > 0 && binding.searchHistoryRecycler.isVisible
        val isAdvanced = PreferenceManager.getDefaultSharedPreferences(binding.root.context)
            ?.getBoolean("advanced_search", true) ?: true

        val targetDownId = when {
            hasSuggestions -> R.id.search_suggestions_recycler
            binding.genreEmptyState.isVisible && binding.genreClearButton.isVisible -> R.id.genre_clear_button
            isQueryBlank && hasHistory -> R.id.search_history_recycler
            isAdvanced -> R.id.search_master_recycler
            else -> R.id.search_autofit_results
        }

        val visibleGenreChips = if (binding.genreChipsScroll.isVisible) {
            (0 until binding.genreChips.childCount)
                .map { binding.genreChips.getChildAt(it) }
                .filter { it.isVisible }
        } else {
            emptyList()
        }
        val firstGenreChip = visibleGenreChips.firstOrNull()
        val hasGenreChips = firstGenreChip != null

        val hasProviderChips = binding.providerChipsScroll.isVisible && binding.providerChipsGroup.isNotEmpty()
        val firstProviderChip = if (hasProviderChips) binding.providerChipsGroup.getChildAt(0) else null

        val chipGroup = binding.tvtypesChipsScroll.tvtypesChips
        val pairList = HomeFragment.getPairList(chipGroup)
        val firstVisibleChip = pairList.firstOrNull { it.first?.isVisible == true }?.first

        val nextDownFromTypeChips = when {
            firstGenreChip != null -> firstGenreChip.id
            hasProviderChips && firstProviderChip != null -> firstProviderChip.id
            else -> targetDownId
        }

        chipGroup.root.nextFocusDownId = nextDownFromTypeChips
        for ((button, _) in pairList) {
            button?.nextFocusDownId = nextDownFromTypeChips
            button?.nextFocusUpId = R.id.main_search
        }
        firstVisibleChip?.nextFocusLeftId = R.id.navigation_search

        if (hasGenreChips) {
            binding.genreChipsScroll.nextFocusDownId =
                if (hasProviderChips && firstProviderChip != null) firstProviderChip.id else targetDownId
            visibleGenreChips.forEachIndexed { idx, gChip ->
                gChip.nextFocusUpId = firstVisibleChip?.id ?: R.id.tvtypes_chips_scroll
                gChip.nextFocusDownId =
                    if (hasProviderChips && firstProviderChip != null) firstProviderChip.id else targetDownId
                gChip.nextFocusLeftId = if (idx == 0) R.id.navigation_search else View.NO_ID
            }
        }

        if (hasProviderChips) {
            for (i in 0 until binding.providerChipsGroup.childCount) {
                val pChip = binding.providerChipsGroup.getChildAt(i)
                pChip.nextFocusUpId = firstGenreChip?.id
                    ?: firstVisibleChip?.id
                    ?: R.id.tvtypes_chips_scroll
                pChip.nextFocusDownId = targetDownId
                if (i == 0) pChip.nextFocusLeftId = R.id.navigation_search
            }
        }

        val targetUpId = when {
            hasProviderChips && firstProviderChip != null -> firstProviderChip.id
            firstGenreChip != null -> firstGenreChip.id
            firstVisibleChip != null -> firstVisibleChip.id
            else -> R.id.main_search
        }
        binding.searchHistoryRecycler.nextFocusUpId = targetUpId
        binding.searchSuggestionsRecycler.nextFocusUpId = targetUpId
        binding.searchMasterRecycler.nextFocusUpId = targetUpId
        binding.searchAutofitResults.nextFocusUpId = targetUpId
        binding.genreClearButton.nextFocusUpId = targetUpId
        binding.genreClearButton.nextFocusLeftId = R.id.navigation_search

        val chipsVisible = binding.tvtypesChipsScroll.root.isVisible
        val searchDownTarget = when {
            chipsVisible && firstVisibleChip != null -> firstVisibleChip.id
            firstGenreChip != null -> firstGenreChip.id
            hasProviderChips && firstProviderChip != null -> firstProviderChip.id
            else -> targetDownId
        }

        binding.mainSearch.nextFocusDownId = searchDownTarget
        binding.searchFilter.nextFocusDownId = searchDownTarget
        binding.voiceSearch.nextFocusDownId = searchDownTarget
    }

    private fun updateFilterBadge() {
        val ctx = context ?: return
        val isFiltered = selectedApis.isNotEmpty()
        val useGlass = com.lagradost.cloudstream3.utils.GlassHelper.isLiquidGlassEnabled(ctx)
        val tint = ctx.colorFromAttribute(if (isFiltered && !useGlass) R.attr.colorPrimary else R.attr.textColor)
        binding?.searchFilter?.apply {
            setColorFilter(tint)
            alpha = if (!useGlass || isFiltered) 1.0f else 0.72f
        }
    }

    private fun resolveActiveProviders(ctx: Context): Set<String> {
        val default = enumValues<TvType>().sorted().filter { it != TvType.NSFW }
            .map { it.ordinal.toString() }.toSet()
        val preferredTypes = (PreferenceManager.getDefaultSharedPreferences(ctx)
            .getStringSet(this.getString(R.string.prefer_media_type_key), default)
            ?.ifEmpty { default } ?: default)
            .mapNotNull { it.toIntOrNull() ?: return@mapNotNull null }

        val settings = ctx.getApiSettings()

        val candidateApis = if (selectedApis.isEmpty()) apis.map { it.name }.toSet() else selectedApis
        val notFilteredBySelectedTypes = candidateApis.filter { name ->
            settings.contains(name)
        }.map { name ->
            name to getApiFromNameNull(name)?.supportedTypes
        }.filter { (_, types) ->
            types?.any { preferredTypes.contains(it.ordinal) } == true
        }

        return notFilteredBySelectedTypes.filter { (_, types) ->
            types?.any { selectedSearchTypes.contains(it) } == true
        }.ifEmpty { notFilteredBySelectedTypes }.map { it.first }.toSet()
    }

    /**
     * Will filter all providers by preferred media and selectedSearchTypes.
     * If that results in no available providers then only filter
     * providers by preferred media
     **/
    fun search(query: String?) {
        if (query == null) return
        if (query.isNotBlank() && selectedGenreIds.isNotEmpty()) {
            searchViewModel.clearSelectedGenres()
            updateGenreChipState()
        }
        binding?.genreLoadingSpinner?.isVisible = false
        binding?.genreEmptyState?.isVisible = false
        hasGuidedFocusToResults = false
        searchViewModel.clearSuggestions()
        updateFocusTargets()
        // don't resume state from prev search
        (binding?.searchMasterRecycler?.adapter as? BaseAdapter<*, *>)?.clearState()
        context?.let { ctx ->
            searchViewModel.searchAndCancel(
                query = query,
                providersActive = resolveActiveProviders(ctx)
            )
        }
    }

    private fun runGenreSearch(genreIds: List<String>) {
        if (genreIds.isEmpty()) return
        hasGuidedFocusToResults = false
        searchViewModel.clearSuggestions()
        (binding?.searchMasterRecycler?.adapter as? BaseAdapter<*, *>)?.clearState()
        showGenreLoadingState(genreIds)
        context?.let { ctx ->
            searchViewModel.searchByGenre(
                genreIds = genreIds,
                providersActive = resolveActiveProviders(ctx),
                selectedTypes = selectedSearchTypes.toSet()
            )
        }
    }

    private fun handleSearchCardClick(callback: SearchClickCallback) {
        if (callback.card.apiName == GenreDiscoverApi.DISCOVER_PROVIDER_NAME &&
            (callback.action == SEARCH_ACTION_LOAD || callback.action == SEARCH_ACTION_PLAY_FILE)
        ) {
            val providers = context?.let { resolveActiveProviders(it) }
                ?.takeIf { it.isNotEmpty() }
                ?.toTypedArray()
            QuickSearchFragment.pushSearch(
                activity = activity,
                autoSearch = callback.card.name,
                providers = providers,
                type = callback.card.type,
            )
            return
        }
        SearchHelper.handleSearchClickCallback(callback)
    }

    private fun bindProviderChips(validAPIs: List<MainAPI>) {
        val binding = binding ?: return
        val ctx = context ?: return
        if (validAPIs.size <= 1) {
            binding.providerChipsScroll.isVisible = false
            return
        }

        binding.providerChipsScroll.isVisible = true
        val chipGroup = binding.providerChipsGroup
        chipGroup.removeAllViews()

        val sortedApis = GhostScanner.sortApis(validAPIs)
        for (api in sortedApis) {
            val chip = Chip(ctx).apply {
                id = View.generateViewId()
            }
            val chipDrawable = ChipDrawable.createFromAttributes(
                ctx,
                null,
                0,
                R.style.ChipFilled
            )
            chip.setChipDrawable(chipDrawable)
            ContextCompat.getColorStateList(ctx, R.color.chip_color_text)?.let {
                chip.setTextColor(it)
            }
            chip.tag = api.name
            chip.text = ProviderHealthHelper.formatProviderLabel(api.name, detailed = true)
            chip.isCheckable = true
            chip.isFocusable = true
            chip.isFocusableInTouchMode = isLayout(TV)
            chip.isClickable = true
            // When unfiltered (selectedApis.isEmpty()), keep chips in calm frosted glass rather than blinding solid white.
            val isFiltering = selectedApis.isNotEmpty()
            val dimAlpha = if (com.lagradost.cloudstream3.utils.GlassHelper.isLightTheme(ctx)) 0.62f else 0.48f
            chip.isChecked = isFiltering && selectedApis.contains(api.name)
            chip.alpha = if (!isFiltering || chip.isChecked) 1.0f else dimAlpha
            if (isLayout(TV)) {
                chip.setOnFocusChangeListener { v, hasFocus ->
                    if (hasFocus) {
                        v.animate().withLayer().scaleX(1.08f).scaleY(1.08f).translationZ(6f).setDuration(120).start()
                        binding.providerChipsScroll.smoothScrollTo(v.left - 50, 0)
                    } else {
                        v.animate().withLayer().scaleX(1.0f).scaleY(1.0f).translationZ(0f).setDuration(120).start()
                    }
                }
            }

            chip.setOnClickListener {
                if (selectedApis.isEmpty()) {
                    // Tapping a quiet chip isolates/activates that specific provider filter
                    selectedApis.add(api.name)
                } else {
                    if (selectedApis.contains(api.name)) {
                        selectedApis.remove(api.name)
                    } else {
                        selectedApis.add(api.name)
                    }
                    if (selectedApis.containsAll(validAPIs.map { it.name })) {
                        selectedApis.clear()
                    }
                }
                DataStoreHelper.searchPreferenceProviders = selectedApis.toList()
                updateFilterBadge()
                updateProviderChipsState(validAPIs)
                refreshCurrentResults()
            }

            chip.setOnLongClickListener {
                selectedApis.clear()
                selectedApis.add(api.name)
                DataStoreHelper.searchPreferenceProviders = selectedApis.toList()
                updateFilterBadge()
                updateProviderChipsState(validAPIs)
                showToast(getString(R.string.search_isolated_provider, api.name))
                refreshCurrentResults()
                true
            }

            chipGroup.addView(chip)
        }

        ProviderHealthHelper.probeViewportProviders(validAPIs, limit = 18) {
            refreshProviderChipLabels()
        }
    }

    /** Re-reads live latency labels for Search provider chips without rebuilding the row. */
    private fun refreshProviderChipLabels() {
        val group = binding?.providerChipsGroup ?: return
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            val name = (chip.tag as? String) ?: continue
            chip.text = ProviderHealthHelper.formatProviderLabel(name, detailed = true)
        }
    }

    private fun updateProviderChipsState(validAPIs: List<MainAPI>) {
        val chipGroup = binding?.providerChipsGroup ?: return
        val isFiltering = selectedApis.isNotEmpty()
        val dimAlpha = if (com.lagradost.cloudstream3.utils.GlassHelper.isLightTheme(chipGroup.context)) 0.62f else 0.48f
        for (i in 0 until chipGroup.childCount) {
            val chip = chipGroup.getChildAt(i) as? Chip ?: continue
            val apiName = (chip.tag as? String) ?: chip.text?.toString()?.split(" ")?.firstOrNull() ?: continue
            val checked = isFiltering && selectedApis.contains(apiName)
            chip.isChecked = checked
            chip.alpha = if (!isFiltering || checked) 1.0f else dimAlpha
        }
    }

    // Null if defined as a variable
    // This needs to be run after view created

    private fun reloadRepos(success: Boolean = false) = main {
        searchViewModel.reloadRepos()
        context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false)?.let { validAPIs ->
            bindChips(
                binding?.tvtypesChipsScroll?.tvtypesChips,
                selectedSearchTypes,
                validAPIs.flatMap { api -> api.supportedTypes }.distinct()
            ) { list ->
                if (selectedSearchTypes.toSet() != list.toSet()) {
                    DataStoreHelper.searchPreferenceTags = list
                    selectedSearchTypes.clear()
                    selectedSearchTypes.addAll(list)
                    refreshCurrentResults()
                }
            }
            bindProviderChips(validAPIs)
            bindGenreChips(validAPIs)
            updateFocusTargets()
        }
    }

    private fun refreshCurrentResults() {
        val activeGenres = selectedGenreIds
        if (activeGenres.isNotEmpty()) {
            runGenreSearch(activeGenres)
        } else {
            search(binding?.mainSearch?.query?.toString())
        }
    }

    /**
     * Genre mode blanks the search field, and a blank query normally means "show history".
     * Force the results pane back on so the genre catalog is visible.
     */
    private fun showGenreResultsPane() {
        val binding = binding ?: return
        val isAdvancedSearch = context?.let {
            PreferenceManager.getDefaultSharedPreferences(it)
                .getBoolean("advanced_search", true)
        } ?: true
        binding.genreLoadingSpinner.isVisible = false
        binding.genreEmptyState.isVisible = false
        binding.searchHistoryRecycler.isVisible = false
        binding.searchSuggestionsRecycler.isVisible = false
        binding.searchMasterRecycler.isVisible = isAdvancedSearch
        binding.searchAutofitResults.isVisible = !isAdvancedSearch
        updateFocusTargets()
    }

    private fun showGenreLoadingState(genreIds: List<String>) {
        val b = binding ?: return
        val ctx = context ?: return
        val activeModels = genreIds.mapNotNull { GenreCatalog.byId(it) }
        val label = GenreCatalog.formatLabels(ctx, activeModels)
        b.genreLoadingSpinner.isVisible = true
        b.genreEmptyText.text = getString(R.string.genre_loading, label)
        b.genreEmptyHint.isVisible = false
        b.genreClearButton.isVisible = false
        b.genreEmptyState.isVisible = true
        b.searchHistoryRecycler.isVisible = false
        b.searchSuggestionsRecycler.isVisible = false
        b.searchMasterRecycler.isVisible = false
        b.searchAutofitResults.isVisible = false
        updateFocusTargets()
    }

    private fun showHistoryPane() {
        val binding = binding ?: return
        binding.genreLoadingSpinner.isVisible = false
        binding.genreEmptyState.isVisible = false
        binding.searchHistoryRecycler.isVisible = true
        binding.searchMasterRecycler.isVisible = false
        binding.searchAutofitResults.isVisible = false
        binding.searchSuggestionsRecycler.isVisible = false
        searchViewModel.updateHistory()
        updateFocusTargets()
    }

    private fun clearActiveGenresAndShowHistory() {
        searchViewModel.clearSelectedGenres()
        searchViewModel.clearSearch()
        updateGenreChipState()
        binding?.genreChipsScroll?.smoothScrollTo(0, 0)
        showHistoryPane()
    }

    private fun updateGenreChipState(scrollToSelected: Boolean = false) {
        val b = binding ?: return
        val group = b.genreChips
        val activeGenres = selectedGenreIds
        val isFiltering = activeGenres.isNotEmpty()
        val dimAlpha = if (GlassHelper.isLightTheme(group.context)) 0.62f else 0.48f
        var firstVisibleGenreChip: View? = null
        var clearChipVisibilityChanged = false
        var clearChipLostFocus = false
        for (i in 0 until group.childCount) {
            val chip = group.getChildAt(i) as? Chip ?: continue
            val tag = chip.tag as? String
            if (tag == GENRE_CLEAR_TAG) {
                if (chip.isVisible != isFiltering) {
                    if (!isFiltering && chip.hasFocus()) {
                        clearChipLostFocus = true
                    }
                    chip.isVisible = isFiltering
                    clearChipVisibilityChanged = true
                }
                if (isFiltering) {
                    val activeModels = activeGenres.mapNotNull { GenreCatalog.byId(it) }
                    chip.text = getString(
                        R.string.search_genre_clear_format,
                        GenreCatalog.formatLabels(group.context, activeModels)
                    )
                    chip.alpha = 1.0f
                }
                continue
            }
            if (chip.isVisible && firstVisibleGenreChip == null) {
                firstVisibleGenreChip = chip
            }
            val checked = isFiltering && tag in activeGenres
            chip.isChecked = checked
            chip.alpha = if (!isFiltering || checked) 1.0f else dimAlpha
        }
        if (clearChipVisibilityChanged) {
            updateFocusTargets()
        }
        if (clearChipLostFocus && isLayout(TV)) {
            val fallbackFocus = firstVisibleGenreChip ?: b.mainSearch
            fallbackFocus.post {
                if (isAdded && _binding != null) {
                    fallbackFocus.requestFocus()
                }
            }
        }
        if (scrollToSelected && isFiltering) {
            b.genreChipsScroll.doOnLayout {
                binding?.genreChipsScroll?.smoothScrollTo(0, 0)
            }
        }
    }

    private fun bindGenreChips(validAPIs: List<MainAPI>) {
        val binding = binding ?: return
        val ctx = context ?: return
        val hasGenreSource = validAPIs.any { it.hasMainPage } || GenreDiscoverApi.isConfigured()
        binding.genreChipsScroll.isVisible = hasGenreSource

        val chipGroup = binding.genreChips
        chipGroup.removeAllViews()
        chipGroup.contentDescription = ctx.getString(R.string.genre_filter)

        fun applyChipStyle(chip: Chip, checkable: Boolean) {
            val chipDrawable = ChipDrawable.createFromAttributes(
                ctx,
                null,
                0,
                R.style.ChipFilled
            )
            chip.setChipDrawable(chipDrawable)
            ContextCompat.getColorStateList(ctx, R.color.chip_color_text)?.let {
                chip.setTextColor(it)
            }
            chip.isCheckable = checkable
            chip.isFocusable = true
            chip.isFocusableInTouchMode = isLayout(TV)
            chip.isClickable = true
            if (isLayout(TV)) {
                chip.setOnFocusChangeListener { v, hasFocus ->
                    if (hasFocus) {
                        v.animate().withLayer().scaleX(1.08f).scaleY(1.08f)
                            .translationZ(6f).setDuration(120).start()
                        binding.genreChipsScroll.smoothScrollTo((v.left - 50).coerceAtLeast(0), 0)
                    } else {
                        v.animate().withLayer().scaleX(1.0f).scaleY(1.0f)
                            .translationZ(0f).setDuration(120).start()
                    }
                }
            }
        }

        val clearChip = Chip(ctx).apply {
            id = View.generateViewId()
            tag = GENRE_CLEAR_TAG
            contentDescription = ctx.getString(R.string.genre_clear_filter)
            applyChipStyle(this, checkable = false)
            isVisible = selectedGenreIds.isNotEmpty()
            setOnClickListener {
                clearActiveGenresAndShowHistory()
            }
        }
        chipGroup.addView(clearChip)

        val orderedGenres = GenreCatalog.orderedForProviders(
            validAPIs.flatMap { it.mainPage }.map { it.name }
        )

        for (genre in orderedGenres) {
            val chip = Chip(ctx).apply {
                id = View.generateViewId()
            }
            applyChipStyle(chip, checkable = true)
            chip.tag = genre.id
            chip.text = ctx.getString(genre.labelRes)
            chip.isChecked = genre.id in selectedGenreIds
            chip.setOnClickListener {
                val current = selectedGenreIds
                val nextIds = if (genre.id in current) {
                    current - genre.id
                } else if (current.size >= SearchViewModel.MAX_SELECTED_GENRES) {
                    current.drop(1) + genre.id
                } else {
                    current + genre.id
                }
                searchViewModel.setSelectedGenreIds(nextIds)
                updateGenreChipState()
                if (nextIds.isNotEmpty()) {
                    isClearingQueryForGenre = true
                    try {
                        binding.mainSearch.setQuery("", false)
                    } finally {
                        isClearingQueryForGenre = false
                    }
                    binding.mainSearch.clearFocus()
                    hideKeyboard(binding.mainSearch)
                    runGenreSearch(nextIds)
                } else {
                    searchViewModel.clearSelectedGenres()
                    val query = binding.mainSearch.query?.toString()
                    if (query.isNullOrBlank()) {
                        searchViewModel.clearSearch()
                        showHistoryPane()
                    } else {
                        search(query)
                    }
                }
            }
            chipGroup.addView(chip)
        }
        updateGenreChipState(scrollToSelected = selectedGenreIds.isNotEmpty())
    }

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(
            view,
            padBottom = true,
            padLeft = isLayout(TV or EMULATOR)
        )

        // Fix grid
        currentSpan = view.context.getSpanCount()
        binding?.searchAutofitResults?.spanCount = currentSpan
        HomeFragment.configEvent.invoke()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(GENRE_STATE_KEY, ArrayList(selectedGenreIds))
    }

    override fun onBindingCreated(
        binding: FragmentSearchBinding,
        savedInstanceState: Bundle?
    ) {
        if (selectedGenreIds.isEmpty()) {
            val restored = savedInstanceState?.getStringArrayList(GENRE_STATE_KEY)
                ?: savedInstanceState?.getString(GENRE_STATE_KEY)?.let { listOf(it) }
            if (!restored.isNullOrEmpty()) {
                searchViewModel.setSelectedGenreIds(restored)
            }
        }
        reloadRepos()
        binding.apply {
            val ctx = searchRoot.context
            val isGlass = com.lagradost.cloudstream3.utils.GlassHelper.isLiquidGlassEnabled(ctx)
            val isLight = com.lagradost.cloudstream3.utils.GlassHelper.isLightTheme(ctx)
            if (isLight) {
                searchRoot.setBackgroundResource(R.drawable.bg_ambient_aurora_mesh_light)
                (mainSearch.parent?.parent as? View)?.setBackgroundResource(R.drawable.search_background_light)
                if (!isLayout(TV)) {
                    voiceSearch.setBackgroundResource(R.drawable.search_mic_glass_bg_light)
                }
            } else if (!isGlass) {
                searchRoot.setBackgroundColor(ctx.colorFromAttribute(R.attr.primaryBlackBackground))
            }
            if (isGlass && !isLayout(TV)) {
                searchSuggestionsRecycler.setBackgroundResource(
                    com.lagradost.cloudstream3.utils.GlassHelper.resolveDialogDrawableRes(
                        enabled = true,
                        isLightTheme = isLight,
                    )
                )
            }
            val adapter =
                SearchAdapter(
                    searchAutofitResults,
                ) { callback ->
                    handleSearchCardClick(callback)
                }

            searchRoot.findViewById<TextView>(androidx.appcompat.R.id.search_src_text)?.tag =
                "tv_no_focus_tag"
            searchAutofitResults.setRecycledViewPool(SearchAdapter.sharedPool)
            searchAutofitResults.adapter = adapter
            searchLoadingBar.alpha = 0f
        }

        binding.voiceSearch.setOnClickListener { searchView ->
            searchView?.context?.let { ctx ->
                try {
                    if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                        showToast(R.string.speech_recognition_unavailable)
                    } else {
                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(
                                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                            )
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                            putExtra(
                                RecognizerIntent.EXTRA_PROMPT,
                                ctx.getString(R.string.begin_speaking)
                            )
                        }
                        speechRecognizerLauncher.launch(intent)
                    }
                } catch (_: Throwable) {
                    // launch may throw
                    showToast(R.string.speech_recognition_unavailable)
                }
            }
        }

        binding.discoverButton.setOnClickListener {
            activity?.navigate(R.id.global_to_navigation_discover)
        }

        val searchExitIcon =
            binding.mainSearch.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)

        val allValid = context?.filterProviderByPreferredMedia(hasHomePageIsRequired = false)?.map { it.name }?.toSet().orEmpty()
        val saved = DataStoreHelper.searchPreferenceProviders.toMutableSet()
        selectedApis = if (saved.isEmpty() || saved.containsAll(allValid)) {
            mutableSetOf()
        } else {
            saved
        }
        updateFilterBadge()

        binding.searchFilter.setOnClickListener { searchView ->
            searchView?.context?.let { ctx ->
                val validAPIs = ctx.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
                var currentValidApis = listOf<MainAPI>()
                val currentSelectedApis = if (selectedApis.isEmpty()) validAPIs.map { it.name }
                    .toMutableSet() else selectedApis.toMutableSet()
                val pendingSearchTypes = selectedSearchTypes.toMutableList()
                var applied = false

                filterDialog?.dismissSafe(activity)
                val builder =
                    BottomSheetDialog(ctx)
                filterDialog = builder

                builder.behavior.state = BottomSheetBehavior.STATE_EXPANDED

                val selectMainpageBinding: HomeSelectMainpageBinding =
                    HomeSelectMainpageBinding.inflate(
                        builder.layoutInflater,
                        null,
                        false
                    )
                builder.setContentView(selectMainpageBinding.root)
                com.lagradost.cloudstream3.utils.GlassHelper.applyDialogSurface(builder, selectMainpageBinding.root, 28)
                builder.show()
                builder.let { dialog ->
                    val previousSelectedApis = selectedApis.toSet()
                    val previousSelectedSearchTypes = selectedSearchTypes.toSet()

                    val isMultiLang = ctx.getApiProviderLangSettings().let { set ->
                        set.size > 1 || set.contains(AllLanguagesName)
                    }

                    val cancelBtt = dialog.findViewById<MaterialButton>(R.id.cancel_btt)
                    val applyBtt = dialog.findViewById<MaterialButton>(R.id.apply_btt)

                    val listView = dialog.findViewById<ListView>(R.id.listview1)
                    val arrayAdapter = ArrayAdapter<CharSequence>(ctx, R.layout.sort_bottom_single_choice)
                    listView?.adapter = arrayAdapter
                    listView?.choiceMode = AbsListView.CHOICE_MODE_MULTIPLE

                    listView?.setOnItemClickListener { _, _, i, _ ->
                        if (currentValidApis.isNotEmpty()) {
                            val api = currentValidApis[i].name
                            if (currentSelectedApis.contains(api)) {
                                listView.setItemChecked(i, false)
                                currentSelectedApis -= api
                            } else {
                                listView.setItemChecked(i, true)
                                currentSelectedApis += api
                            }
                        }
                    }

                    fun updateList(types: List<TvType>) {
                        arrayAdapter.clear()
                        currentValidApis = validAPIs.filter { api ->
                            api.supportedTypes.any {
                                types.contains(it)
                            }
                        }.sortedBy { it.name.lowercase() }

                        val names = currentValidApis.map {
                            val flag = if (isMultiLang) SubtitleHelper.getFlagFromIso(it.lang)?.plus(" ") ?: "" else ""
                            com.lagradost.cloudstream3.utils.ProviderHealthHelper.formatProviderLabel(
                                apiName = it.name,
                                displayName = it.name,
                                detailed = true,
                                prefix = flag,
                            )
                        }
                        for ((index, api) in currentValidApis.map { it.name }.withIndex()) {
                            listView?.setItemChecked(index, currentSelectedApis.contains(api))
                        }

                        //arrayAdapter.notifyDataSetChanged()
                        arrayAdapter.addAll(names)
                        arrayAdapter.notifyDataSetChanged()
                    }

                    bindChips(
                        selectMainpageBinding.tvtypesChipsScroll.tvtypesChips,
                        selectedSearchTypes,
                        validAPIs.flatMap { api -> api.supportedTypes }.distinct()
                    ) { list ->
                        pendingSearchTypes.clear()
                        pendingSearchTypes.addAll(list)
                        updateList(list)
                    }

                    cancelBtt?.setOnClickListener {
                        applied = false
                        dialog.dismissSafe()
                    }

                    applyBtt?.setOnClickListener {
                        applied = true
                        dialog.dismissSafe()
                    }

                    dialog.setOnDismissListener {
                        if (filterDialog === dialog) {
                            filterDialog = null
                        }
                        if (!applied || !isAdded || view == null || _binding == null) return@setOnDismissListener

                        val allValidNames = validAPIs.map { it.name }.toSet()
                        selectedApis = if (currentSelectedApis.isEmpty() || currentSelectedApis.containsAll(allValidNames)) {
                            mutableSetOf()
                        } else {
                            currentSelectedApis.toMutableSet()
                        }
                        DataStoreHelper.searchPreferenceProviders = selectedApis.toList()

                        if (selectedSearchTypes.toSet() != pendingSearchTypes.toSet()) {
                            selectedSearchTypes.clear()
                            selectedSearchTypes.addAll(pendingSearchTypes)
                            DataStoreHelper.searchPreferenceTags = pendingSearchTypes.toList()
                            updateChips(
                                binding.tvtypesChipsScroll.tvtypesChips,
                                selectedSearchTypes
                            )
                        }

                        updateFilterBadge()
                        ctx.filterProviderByPreferredMedia(hasHomePageIsRequired = false).let { valid ->
                            updateProviderChipsState(valid)
                        }

                        // run search when dialog is close
                        if (previousSelectedApis != selectedApis.toSet() || previousSelectedSearchTypes != selectedSearchTypes.toSet()) {
                            refreshCurrentResults()
                        }
                    }
                    updateList(pendingSearchTypes.toList())

                    selectMainpageBinding.providerPingRefreshBtt.setOnClickListener {
                        val targets = currentValidApis.filter {
                            GhostScanner.isPingableProviderUrl(it.mainUrl)
                        }
                        selectMainpageBinding.providerPingRefreshBtt.visibility = View.GONE
                        selectMainpageBinding.providerPingProgress.visibility = View.VISIBLE
                        fun refreshVisibleLabels() {
                            val lv = listView ?: return
                            if (!dialog.isShowing) return
                            for (pos in currentValidApis.indices) {
                                val api = currentValidApis[pos]
                                val flag = if (isMultiLang) SubtitleHelper.getFlagFromIso(api.lang)?.plus(" ") ?: "" else ""
                                val visibleIdx = pos - lv.firstVisiblePosition
                                if (visibleIdx in 0 until lv.childCount) {
                                    lv.getChildAt(visibleIdx)?.findViewById<TextView>(android.R.id.text1)?.text =
                                        com.lagradost.cloudstream3.utils.ProviderHealthHelper.formatProviderLabel(
                                            apiName = api.name,
                                            displayName = api.name,
                                            detailed = true,
                                            prefix = flag,
                                        )
                                }
                            }
                        }
                        com.lagradost.cloudstream3.utils.ProviderHealthHelper.probeViewportProviders(
                            apis = targets,
                            limit = targets.size.coerceAtLeast(1),
                            forceRefresh = true,
                            onUpdate = {
                                refreshVisibleLabels()
                                refreshProviderChipLabels()
                            },
                            onComplete = {
                                refreshProviderChipLabels()
                                if (dialog.isShowing) {
                                    selectMainpageBinding.providerPingProgress.visibility = View.GONE
                                    selectMainpageBinding.providerPingRefreshBtt.visibility = View.VISIBLE
                                    updateList(pendingSearchTypes.toList())
                                }
                            }
                        )
                    }
                }
            }
        }

        val settingsManager = context?.let { PreferenceManager.getDefaultSharedPreferences(it) }
        val isAdvancedSearch = settingsManager?.getBoolean("advanced_search", true) ?: true
        val isSearchSuggestionsEnabled = settingsManager?.getBoolean("search_suggestions_enabled", true) ?: true

        selectedSearchTypes = DataStoreHelper.searchPreferenceTags.toMutableList()

        if (!isLayout(PHONE)) {
            binding.searchFilter.isFocusable = true
            binding.searchFilter.isFocusableInTouchMode = true
        }

        // Hide suggestions when search view loses focus (phone only)
        if (isLayout(PHONE)) {
            binding.mainSearch.setOnQueryTextFocusChangeListener { _, hasFocus ->
                if (!hasFocus) {
                    searchViewModel.clearSuggestions()
                }
            }
        }

        binding.mainSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                search(query)
                searchViewModel.clearSuggestions()

                binding.mainSearch.let {
                    hideKeyboard(it)
                }

                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                //searchViewModel.quickSearch(newText)
                if (isClearingQueryForGenre || (newText.isBlank() && selectedGenreIds.isNotEmpty())) {
                    return true
                }
                if (newText.isNotBlank() && selectedGenreIds.isNotEmpty()) {
                    searchViewModel.clearSelectedGenres()
                    updateGenreChipState()
                }
                val showHistory = newText.isBlank()
                if (showHistory) {
                    searchViewModel.clearSearch()
                    searchViewModel.updateHistory()
                    searchViewModel.clearSuggestions()
                } else {
                    // Fetch suggestions when user is typing (if enabled)
                    if (isSearchSuggestionsEnabled) {
                        searchViewModel.fetchSuggestions(newText)
                    }
                }
                binding.apply {
                    genreLoadingSpinner.isVisible = false
                    genreEmptyState.isVisible = false
                    searchHistoryRecycler.isVisible = showHistory
                    searchMasterRecycler.isVisible = !showHistory && isAdvancedSearch
                    searchAutofitResults.isVisible = !showHistory && !isAdvancedSearch
                    // Hide suggestions when showing history or showing search results
                    searchSuggestionsRecycler.isVisible = !showHistory && isSearchSuggestionsEnabled
                }
                updateFocusTargets()

                return true
            }
        })

        observe(searchViewModel.searchResponse) {
            when (it) {
                is Resource.Success -> {
                    val list = it.value.list
                    it.value.let { data ->
                        val adapter = binding.searchAutofitResults.adapter as? SearchAdapter
                        if (list.isNotEmpty()) {
                            val isHorizontal = data.isHorizontalImages
                            binding.searchAutofitResults.spanCount = view?.context?.getSpanCount(isHorizontal) ?: currentSpan
                            adapter?.isHorizontal = isHorizontal
                        }
                        adapter?.submitList(list)
                    }
                    if (selectedGenreIds.isNotEmpty()) {
                        if (list.isNotEmpty()) {
                            showGenreResultsPane()
                        } else if (searchViewModel.genreEmptyLabel.value.isNullOrBlank()) {
                            binding.genreLoadingSpinner.isVisible = false
                        }
                    }
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Failure -> {
                    // Toast.makeText(activity, "Server error", Toast.LENGTH_LONG).show()
                    if (selectedGenreIds.isNotEmpty()) {
                        binding.genreLoadingSpinner.isVisible = false
                    }
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }

                is Resource.Loading -> {
                    if (selectedGenreIds.isNotEmpty() && searchViewModel.currentSearch.value.isNullOrEmpty()) {
                        showGenreLoadingState(selectedGenreIds)
                    }
                    searchExitIcon?.alpha = 0f
                    binding.searchLoadingBar.alpha = 1f
                }
            }
        }

        observe(searchViewModel.genreEmptyLabel) { label ->
            if (!label.isNullOrBlank() && selectedGenreIds.isNotEmpty()) {
                binding.genreLoadingSpinner.isVisible = false
                binding.genreEmptyText.text = getString(R.string.no_genre_results, label)
                binding.genreEmptyHint.isVisible = true
                binding.genreClearButton.isVisible = true
                binding.genreEmptyState.isVisible = true
                binding.searchMasterRecycler.isVisible = false
                binding.searchAutofitResults.isVisible = false
                binding.searchHistoryRecycler.isVisible = false
                updateFocusTargets()
                if (isLayout(TV)) {
                    binding.genreClearButton.post {
                        binding.genreClearButton.requestFocus()
                    }
                }
            } else if (!binding.genreLoadingSpinner.isVisible) {
                binding.genreEmptyState.isVisible = false
            }
        }

        binding.genreClearButton.setOnClickListener {
            clearActiveGenresAndShowHistory()
        }

        observe(searchViewModel.currentSearch) { list ->
            val listSnapshot = list.toList()
            currentSearchSortJob?.cancel()
            currentSearchSortJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
                try {
                    val pinnedOrder = DataStoreHelper.pinnedProviders.reversedArray()
                    val activeQuery = searchViewModel.lastQuery.orEmpty()

                    val sortedList = listSnapshot.sortedWith(compareBy<Pair<String, ExpandableSearchList>> { (providerName, _) ->
                        val index = pinnedOrder.indexOf(providerName)
                        if (index == -1) Int.MAX_VALUE else index
                    }.thenByDescending { (_, providerData) ->
                        SearchRelevanceHelper.providerRelevanceTier(activeQuery, providerData.list)
                    }.thenBy { (providerName, _) ->
                        when (ProviderHealthHelper.getHealth(providerName)) {
                            ProviderHealthHelper.HealthStatus.ONLINE -> 0
                            ProviderHealthHelper.HealthStatus.UNKNOWN -> 1
                            ProviderHealthHelper.HealthStatus.DEGRADED -> 2
                            ProviderHealthHelper.HealthStatus.OFFLINE -> 3
                        }
                    }.thenByDescending { (providerName, _) ->
                        GhostScanner.computePlaybackReadinessScore(providerName)
                    })

                    val currentContext = context
                    val newItems = sortedList.map { (providerName, providerData) ->
                        val dataList = providerData.list
                        val dataListFiltered =
                            currentContext?.filterSearchResultByFilmQuality(dataList) ?: dataList

                        val homePageList = HomePageList(
                            providerName,
                            dataListFiltered,
                            isHorizontalImages = providerData.isHorizontalImages
                        )

                        HomeViewModel.ExpandableHomepageList(
                            homePageList,
                            providerData.currentPage,
                            providerData.hasNext
                        )
                    }

                    withContext(Dispatchers.Main) {
                        if (!isAdded || _binding == null) return@withContext
                        (binding.searchMasterRecycler.adapter as? ParentItemAdapter)?.apply {
                            submitList(newItems)

                            if (selectedGenreIds.isNotEmpty() &&
                                newItems.any { it.list.list.isNotEmpty() } &&
                                binding.genreEmptyState.isVisible
                            ) {
                                showGenreResultsPane()
                            }

                            val firstNonEmptyIndex = newItems.indexOfFirst { it.list.list.isNotEmpty() }
                            if (firstNonEmptyIndex != -1 && pinnedOrder.isNotEmpty() && !hasGuidedFocusToResults) {
                                val currentFocus = activity?.currentFocus
                                val isBrowsingResults = isChildOf(currentFocus, binding.searchMasterRecycler)
                                val isChoosingGenre = isChildOf(currentFocus, binding.genreChipsScroll)

                                if (!isBrowsingResults && !isChoosingGenre) {
                                    hasGuidedFocusToResults = true
                                    val masterRecycler = binding.searchMasterRecycler

                                    masterRecycler.post {
                                        try {
                                            masterRecycler.scrollToPosition(firstNonEmptyIndex)

                                            masterRecycler.post {
                                                val parentVH = masterRecycler.findViewHolderForAdapterPosition(firstNonEmptyIndex)
                                                val parentView = parentVH?.itemView
                                                    ?: masterRecycler.layoutManager?.findViewByPosition(firstNonEmptyIndex)

                                                val childRecycler = parentView
                                                    ?.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.home_child_recyclerview)

                                                childRecycler?.post {
                                                    val firstChild =
                                                        childRecycler.layoutManager?.findViewByPosition(0)
                                                            ?: childRecycler.findViewHolderForAdapterPosition(0)?.itemView

                                                    firstChild?.let { view ->
                                                        view.isFocusableInTouchMode = true
                                                        view.requestFocus()
                                                    }
                                                }
                                            }
                                        } catch (_: Throwable) {
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logError(e)
                }
            }
        }

        //main_search.onActionViewExpanded()*/

        val masterAdapter =
            ParentItemAdapter(id = "masterAdapter".hashCode(), { callback ->
                handleSearchCardClick(callback)
            }, { item ->
                bottomSheetDialog = activity?.loadHomepageList(item, dismissCallback = {
                    bottomSheetDialog = null
                }, expandCallback = { name -> searchViewModel.expandAndReturn(name) })
            }, expandCallback = { name ->
                ioSafe {
                    searchViewModel.expandAndReturn(name)
                }
            })

        val historyAdapter = SearchHistoryAdaptor { click ->
            val searchItem = click.item
            when (click.clickAction) {
                SEARCH_HISTORY_OPEN -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    searchViewModel.clearSearch()
                    if (searchItem.type.isNotEmpty())
                        updateChips(
                            binding.tvtypesChipsScroll.tvtypesChips,
                            searchItem.type.toMutableList()
                        )
                    binding.mainSearch.setQuery(searchItem.searchText, true)
                }

                SEARCH_HISTORY_REMOVE -> {
                    if (searchItem == null) return@SearchHistoryAdaptor
                    removeKey("$currentAccount/$SEARCH_HISTORY_KEY", searchItem.key)
                    searchViewModel.updateHistory()
                }

                SEARCH_HISTORY_CLEAR -> {
                    // Show confirmation dialog (from footer button)
                    activity?.let { ctx ->
                        val builder: AlertDialog.Builder = AlertDialog.Builder(ctx)
                        val dialogClickListener =
                            DialogInterface.OnClickListener { _, which ->
                                when (which) {
                                    DialogInterface.BUTTON_POSITIVE -> {
                                        removeKeys("$currentAccount/$SEARCH_HISTORY_KEY")
                                        searchViewModel.updateHistory()
                                    }

                                    DialogInterface.BUTTON_NEGATIVE -> {
                                    }
                                }
                            }

                        try {
                            builder.setTitle(R.string.clear_history).setMessage(
                                ctx.getString(R.string.delete_message).format(
                                    ctx.getString(R.string.history)
                                )
                            )
                                .setPositiveButton(R.string.sort_clear, dialogClickListener)
                                .setNegativeButton(R.string.cancel, dialogClickListener)
                                .show().setDefaultFocus()
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }

                else -> {
                    // wth are you doing???
                }
            }
        }

        val suggestionAdapter = SearchSuggestionAdapter { callback ->
            when (callback.clickAction) {
                SEARCH_SUGGESTION_CLICK -> {
                    // Search directly
                    binding.mainSearch.setQuery(callback.suggestion, true)
                    searchViewModel.clearSuggestions()
                }
                SEARCH_SUGGESTION_FILL -> {
                    // Fill the search box without searching
                    binding.mainSearch.setQuery(callback.suggestion, false)
                }
                SEARCH_SUGGESTION_CLEAR -> {
                    // Clear suggestions (from footer button)
                    searchViewModel.clearSuggestions()
                }
            }
        }

        binding.apply {
            searchHistoryRecycler.adapter = historyAdapter
            searchHistoryRecycler.setLinearListLayout(isHorizontal = false, nextRight = FOCUS_SELF)
            //searchHistoryRecycler.layoutManager = GridLayoutManager(context, 1)

            // Setup suggestions RecyclerView (disable ItemAnimator to prevent overlapping row transitions while typing)
            searchSuggestionsRecycler.itemAnimator = null
            searchSuggestionsRecycler.adapter = suggestionAdapter
            searchSuggestionsRecycler.layoutManager = LinearLayoutManager(context)

            searchMasterRecycler.setRecycledViewPool(ParentItemAdapter.sharedPool)
            searchMasterRecycler.adapter = masterAdapter
            if (isLayout(TV)) {
                searchMasterRecycler.setLinearListLayout(
                    isHorizontal = false,
                    nextLeft = R.id.navigation_search
                )
            } else {
                searchMasterRecycler.layoutManager = GridLayoutManager(context, 1)
            }

            // Automatically search the specified query, this allows the app search to launch from intent
            var sq =
                arguments?.getString(SEARCH_QUERY) ?: savedInstanceState?.getString(SEARCH_QUERY)
            if (sq.isNullOrBlank()) {
                sq = MainActivity.nextSearchQuery
            }

            sq?.let { query ->
                if (query.isBlank()) return@let

                // Queries are dropped if you are submitted before layout finishes
                mainSearch.doOnLayout {
                    mainSearch.setQuery(query, true)
                }
                // Clear the query as to not make it request the same query every time the page is opened
                arguments?.remove(SEARCH_QUERY)
                savedInstanceState?.remove(SEARCH_QUERY)
                MainActivity.nextSearchQuery = null
            }

            val restoredGenres = selectedGenreIds
            if (sq.isNullOrBlank() && restoredGenres.isNotEmpty()) {
                mainSearch.clearFocus()
                hideKeyboard(mainSearch)
                updateGenreChipState(scrollToSelected = true)
                if (searchViewModel.genreEmptyLabel.value.isNullOrBlank()) {
                    if (searchViewModel.currentSearch.value.isNullOrEmpty()) {
                        runGenreSearch(restoredGenres)
                    } else {
                        showGenreResultsPane()
                    }
                }
            }
        }

        observe(searchViewModel.currentHistory) { list ->
            (binding.searchHistoryRecycler.adapter as? SearchHistoryAdaptor?)?.submitList(list) {
                updateFocusTargets()
            }
             // Scroll to top to show newest items (list is sorted by newest first)
            if (list.isNotEmpty()) {
                binding.searchHistoryRecycler.scrollToPosition(0)
            }
            updateFocusTargets()
        }

        // Attach back-press handler once for both Phone (clear active genres) and TV (1-press rail focus)
        activity?.attachBackPressedCallback("SearchFragment") {
            val b = this@SearchFragment.binding
            when {
                searchViewModel.searchSuggestions.value?.isNotEmpty() == true -> {
                    searchViewModel.clearSuggestions()
                }
                isLayout(PHONE) && selectedGenreIds.isNotEmpty() -> {
                    clearActiveGenresAndShowHistory()
                }
                isLayout(TV) && b != null && (
                    isChildOf(activity?.currentFocus, b.searchMasterRecycler) ||
                        isChildOf(activity?.currentFocus, b.searchAutofitResults) ||
                        isChildOf(activity?.currentFocus, b.searchHistoryRecycler) ||
                        isChildOf(activity?.currentFocus, b.mainSearch) ||
                        isChildOf(activity?.currentFocus, b.genreChipsScroll) ||
                        isChildOf(activity?.currentFocus, b.genreEmptyState) ||
                        isChildOf(activity?.currentFocus, b.providerChipsScroll) ||
                        isChildOf(activity?.currentFocus, b.tvtypesChipsScroll.root)
                    ) -> {
                    val railTarget = activity?.findViewById<View>(R.id.navigation_search)
                        ?: activity?.findViewById<View>(R.id.nav_rail_view)
                    if (railTarget != null && railTarget.requestFocus()) {
                        // Focused rail cleanly in 1 press
                    } else {
                        runDefault()
                    }
                }
                else -> runDefault()
            }
        }

        // Observe search suggestions
        observe(searchViewModel.searchSuggestions) { suggestions ->
            val hasSuggestions = suggestions.isNotEmpty()
            binding.searchSuggestionsRecycler.isVisible = hasSuggestions
            if (hasSuggestions) {
                binding.searchHistoryRecycler.isVisible = false
            }
            (binding.searchSuggestionsRecycler.adapter as? SearchSuggestionAdapter?)?.submitList(suggestions)
            if (!isLayout(PHONE)) {
                updateFocusTargets()
            }
        }

        searchViewModel.updateHistory()
        binding.root.post {
            updateFocusTargets()
        }
    }
}
