package com.lagradost.cloudstream3.ui.anilist

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.utils.BaseDialogComposeFragment
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.focusOutline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * An all-anime browse sheet backed by AniList, opened from the Discover header.
 *
 * The filter model follows the reference fork's Browse tab: genre and tag chips cycle through
 * off, include and exclude. Rows route to a normal provider search, exactly like the TMDB grid.
 */
class AniListBrowseSheet : BaseDialogComposeFragment(), Screen {
    companion object {
        private const val TAG = "AniListBrowseSheet"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            AniListBrowseSheet().show(fragmentManager, TAG)
        }
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val today = remember { LocalDate.now() }
        val repository = remember { AniListBrowseRepository() }
        val scope = rememberCoroutineScope()

        var filters by remember { mutableStateOf(AniListBrowseFilters()) }
        var queryDraft by remember { mutableStateOf("") }
        var results by remember { mutableStateOf<List<SearchResponse>>(emptyList()) }
        var request by remember { mutableIntStateOf(0) }
        var page by remember { mutableIntStateOf(0) }
        var hasNext by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        var loadMoreFailed by remember { mutableStateOf(false) }

        LaunchedEffect(request) {
            loading = true
            failed = false
            loadMoreFailed = false
            val loaded = try {
                repository.load(filters, 1)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (loaded == null) {
                results = emptyList()
                page = 0
                hasNext = false
                failed = true
            } else {
                results = loaded.items
                page = 1
                hasNext = loaded.hasNext
            }
            loading = false
        }

        val reload: () -> Unit = { request++ }

        val loadMore: () -> Unit = {
            if (!loading && hasNext) {
                val requestAtStart = request
                val filtersAtStart = filters
                loading = true
                loadMoreFailed = false
                scope.launch {
                    val loaded = try {
                        repository.load(filtersAtStart, page + 1)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (requestAtStart == request) {
                        if (loaded == null) {
                            loadMoreFailed = true
                        } else {
                            val known = results.mapTo(HashSet()) { it.id ?: it.url }
                            results = results + loaded.items.filter { known.add(it.id ?: it.url) }
                            page += 1
                            hasNext = loaded.hasNext
                        }
                        loading = false
                    }
                }
            }
        }

        val openSearch: (SearchResponse) -> Unit = { card ->
            val activity = context.getActivity()
            if (activity != null) {
                QuickSearchFragment.pushSearch(
                    activity = activity,
                    autoSearch = card.name,
                    type = card.type,
                )
                dismiss()
            }
        }

        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            AniListSheetContent(
                filters = filters,
                queryDraft = queryDraft,
                results = results,
                loading = loading,
                failed = failed,
                loadMoreFailed = loadMoreFailed,
                hasNext = hasNext,
                today = today,
                onQueryDraft = { queryDraft = it },
                onSubmitSearch = {
                    filters = filters.copy(query = queryDraft)
                    reload()
                },
                onPreset = { preset ->
                    filters = preset.apply(filters, today)
                    reload()
                },
                onToggleGenre = { name ->
                    filters = filters.copy(genres = filters.genres.toggle(name))
                    reload()
                },
                onToggleTag = { name ->
                    filters = filters.copy(tags = filters.tags.toggle(name))
                    reload()
                },
                onYear = { year ->
                    filters = filters.copy(year = year)
                    reload()
                },
                onSeason = { season ->
                    filters = filters.copy(season = season)
                    reload()
                },
                onFormat = { format ->
                    filters = filters.copy(format = format)
                    reload()
                },
                onSort = { sort ->
                    filters = filters.copy(sort = sort)
                    reload()
                },
                onReset = {
                    filters = AniListBrowseFilters()
                    queryDraft = ""
                    reload()
                },
                onRefresh = reload,
                onClose = { dismiss() },
                onLoadMore = loadMore,
                onOpenSearch = openSearch,
            )
        }
    }
}

@Composable
private fun AniListSheetContent(
    filters: AniListBrowseFilters,
    queryDraft: String,
    results: List<SearchResponse>,
    loading: Boolean,
    failed: Boolean,
    loadMoreFailed: Boolean,
    hasNext: Boolean,
    today: LocalDate,
    onQueryDraft: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onPreset: (AniListPreset) -> Unit,
    onToggleGenre: (String) -> Unit,
    onToggleTag: (String) -> Unit,
    onYear: (Int?) -> Unit,
    onSeason: (AniListSeason?) -> Unit,
    onFormat: (AniListFormat?) -> Unit,
    onSort: (AniListSort) -> Unit,
    onReset: () -> Unit,
    onRefresh: () -> Unit,
    onClose: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenSearch: (SearchResponse) -> Unit,
) {
    val anyLabel = stringResource(R.string.anilist_any)
    val yearLabels = remember(anyLabel, today.year) {
        listOf(anyLabel) + (today.year downTo AniListBrowseFilters.MIN_YEAR).map { it.toString() }
    }
    val seasonLabels = listOf(anyLabel, stringResource(R.string.anilist_season_winter)) +
        listOf(
            stringResource(R.string.anilist_season_spring),
            stringResource(R.string.anilist_season_summer),
            stringResource(R.string.anilist_season_fall),
        )
    val formatLabels = listOf(anyLabel) + AniListFormat.entries.map { formatName(it) }
    val sortLabels = AniListSort.entries.map { sortName(it) }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 108.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 28.dp),
    ) {
        fullWidthItem {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.anilist_browse_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefresh) {
                    Text(stringResource(R.string.anilist_refresh))
                }
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.anilist_close))
                }
            }
        }

        fullWidthItem {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                OutlinedTextField(
                    value = queryDraft,
                    onValueChange = onQueryDraft,
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.anilist_search_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onSubmitSearch) {
                    Text(stringResource(R.string.anilist_search))
                }
            }
        }

        fullWidthItem {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 4.dp),
            ) {
                AniListPreset.entries.forEach { preset ->
                    OutlinedButton(onClick = { onPreset(preset) }) {
                        Text(presetName(preset))
                    }
                }
            }
        }

        fullWidthItem {
            FilterSection(
                title = stringResource(R.string.anilist_genres),
                names = AniListGenres.ALL,
                selection = filters.genres,
                onToggle = onToggleGenre,
            )
        }

        fullWidthItem {
            FilterSection(
                title = stringResource(R.string.anilist_tags),
                names = AniListTags.ALL,
                selection = filters.tags,
                onToggle = onToggleTag,
            )
        }

        fullWidthItem {
            Column(modifier = Modifier.padding(top = 6.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                ) {
                    SelectorButton(
                        label = filters.year?.let {
                            stringResource(R.string.anilist_year_value, it)
                        } ?: stringResource(R.string.anilist_year_any),
                        options = yearLabels,
                        onSelect = { index -> onYear(if (index == 0) null else yearLabels[index].toIntOrNull()) },
                    )
                    SelectorButton(
                        label = filters.season?.let { stringResource(R.string.anilist_season_value, seasonName(it)) }
                            ?: stringResource(R.string.anilist_season_any),
                        options = seasonLabels,
                        onSelect = { index -> onSeason(if (index == 0) null else AniListSeason.entries[index - 1]) },
                    )
                    SelectorButton(
                        label = filters.format?.let { stringResource(R.string.anilist_format_value, formatName(it)) }
                            ?: stringResource(R.string.anilist_format_any),
                        options = formatLabels,
                        onSelect = { index -> onFormat(if (index == 0) null else AniListFormat.entries[index - 1]) },
                    )
                    SelectorButton(
                        label = stringResource(R.string.anilist_sort_value, sortName(filters.sort)),
                        options = sortLabels,
                        onSelect = { index -> onSort(AniListSort.entries[index]) },
                    )
                }
                if (!filters.isDefault) {
                    TextButton(onClick = onReset, modifier = Modifier.padding(top = 2.dp)) {
                        Text(stringResource(R.string.anilist_reset))
                    }
                }
            }
        }

        when {
            loading && results.isEmpty() -> {
                fullWidthItem { Centered { CircularProgressIndicator() } }
            }

            failed -> {
                fullWidthItem {
                    Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.anilist_error),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onRefresh) {
                                Text(stringResource(R.string.anilist_retry))
                            }
                        }
                    }
                }
            }

            results.isEmpty() -> {
                fullWidthItem {
                    Centered {
                        Text(
                            text = stringResource(R.string.anilist_empty),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            else -> {
                items(results, key = { it.id ?: it.url }) { card ->
                    ResultCard(card = card, onClick = onOpenSearch)
                }
                if (hasNext || loadMoreFailed) {
                    fullWidthItem {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        ) {
                            if (loading) {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .width(24.dp)
                                        .height(24.dp),
                                )
                            } else {
                                TextButton(onClick = onLoadMore) {
                                    Text(
                                        stringResource(
                                            if (loadMoreFailed) R.string.anilist_load_more_failed
                                            else R.string.anilist_load_more
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyGridScope.fullWidthItem(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 180.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun FilterSection(
    title: String,
    names: List<String>,
    selection: AniListFilterSelection,
    onToggle: (String) -> Unit,
) {
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
            names.forEach { name ->
                FilterToggle(
                    name = name,
                    state = selection.stateOf(name),
                    onClick = { onToggle(name) },
                )
            }
        }
    }
}

@Composable
private fun FilterToggle(name: String, state: AniListFilterState, onClick: () -> Unit) {
    val container = when (state) {
        AniListFilterState.OFF -> MaterialTheme.colorScheme.surfaceVariant
        AniListFilterState.INCLUDE -> MaterialTheme.colorScheme.primaryContainer
        AniListFilterState.EXCLUDE -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (state) {
        AniListFilterState.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
        AniListFilterState.INCLUDE -> MaterialTheme.colorScheme.onPrimaryContainer
        AniListFilterState.EXCLUDE -> MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(50),
        border = if (state == AniListFilterState.INCLUDE) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .focusOutline()
            .clickable(onClick = onClick),
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelMedium,
            textDecoration = if (state == AniListFilterState.EXCLUDE) TextDecoration.LineThrough else null,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun SelectorButton(label: String, options: List<String>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(label)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                )
            }
        }
    }
}

@Composable
private fun ResultCard(card: SearchResponse, onClick: (SearchResponse) -> Unit) {
    Column(
        modifier = Modifier
            .padding(4.dp)
            .clip(RoundedCornerShape(8.dp))
            .focusOutline()
            .clickable { onClick(card) }
            .padding(4.dp),
    ) {
        if (!card.posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = card.posterUrl,
                contentDescription = card.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(6.dp)),
            )
        }
        Text(
            text = card.name,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        val year = (card as? AnimeSearchResponse)?.year
        if (year != null) {
            Text(
                text = year.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun presetName(preset: AniListPreset): String = stringResource(
    when (preset) {
        AniListPreset.TRENDING -> R.string.anilist_preset_trending
        AniListPreset.THIS_SEASON -> R.string.anilist_preset_this_season
        AniListPreset.TOP_RATED -> R.string.anilist_preset_top_rated
        AniListPreset.MOVIES -> R.string.anilist_preset_movies
    }
)

@Composable
private fun seasonName(season: AniListSeason): String = stringResource(
    when (season) {
        AniListSeason.WINTER -> R.string.anilist_season_winter
        AniListSeason.SPRING -> R.string.anilist_season_spring
        AniListSeason.SUMMER -> R.string.anilist_season_summer
        AniListSeason.FALL -> R.string.anilist_season_fall
    }
)

@Composable
private fun formatName(format: AniListFormat): String = stringResource(
    when (format) {
        AniListFormat.TV -> R.string.anilist_format_tv
        AniListFormat.MOVIE -> R.string.anilist_format_movie
        AniListFormat.TV_SHORT -> R.string.anilist_format_tv_short
        AniListFormat.SPECIAL -> R.string.anilist_format_special
        AniListFormat.OVA -> R.string.anilist_format_ova
        AniListFormat.ONA -> R.string.anilist_format_ona
    }
)

@Composable
private fun sortName(sort: AniListSort): String = stringResource(
    when (sort) {
        AniListSort.TRENDING -> R.string.anilist_sort_trending
        AniListSort.POPULAR -> R.string.anilist_sort_popular
        AniListSort.SCORE -> R.string.anilist_sort_score
        AniListSort.FAVOURITES -> R.string.anilist_sort_favourites
        AniListSort.TITLE -> R.string.anilist_sort_title
        AniListSort.NEWEST -> R.string.anilist_sort_newest
    }
)
