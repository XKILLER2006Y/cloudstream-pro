package com.lagradost.cloudstream3.ui.schedule

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentManager
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.utils.BaseDialogComposeFragment
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.focusOutline
import kotlinx.coroutines.CancellationException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

/**
 * The next seven days of TMDB airings, grouped per day.
 *
 * Tapping a row starts a normal provider search, matching the Discover contract: TMDB is a
 * catalogue, never a stream source.
 */
class WeeklyScheduleSheet : BaseDialogComposeFragment(), Screen {
    companion object {
        private const val TAG = "WeeklyScheduleSheet"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            WeeklyScheduleSheet().show(fragmentManager, TAG)
        }
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val repository = remember { WeeklyScheduleRepository() }
        var state by remember { mutableStateOf<ScheduleState>(ScheduleState.Loading) }
        var reload by remember { mutableIntStateOf(0) }

        LaunchedEffect(reload) {
            if (!WeeklyScheduleRepository.isConfigured()) {
                state = ScheduleState.NotConfigured
                return@LaunchedEffect
            }
            state = ScheduleState.Loading
            val result = try {
                repository.load(force = reload > 0)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
            state = if (result == null) ScheduleState.Failed else ScheduleState.Loaded(result)
        }

        val openSearch: (ScheduleEntry) -> Unit = { entry ->
            val activity = context.getActivity()
            if (activity != null) {
                QuickSearchFragment.pushSearch(
                    activity = activity,
                    autoSearch = entry.showName,
                    type = TvType.TvSeries,
                )
                dismiss()
            }
        }

        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.schedule_title),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { reload++ }) {
                        Text(stringResource(R.string.schedule_refresh))
                    }
                    TextButton(onClick = { dismiss() }) {
                        Text(stringResource(R.string.schedule_close))
                    }
                }

                when (val current = state) {
                    ScheduleState.Loading -> Centered {
                        CircularProgressIndicator()
                    }

                    ScheduleState.NotConfigured -> Centered {
                        Text(
                            text = stringResource(R.string.schedule_not_configured),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    ScheduleState.Failed -> Centered {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.schedule_error),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = { reload++ }) {
                                Text(stringResource(R.string.schedule_retry))
                            }
                        }
                    }

                    is ScheduleState.Loaded -> ScheduleContent(
                        result = current.result,
                        onOpenSearch = openSearch,
                    )
                }
            }
        }
    }
}

private sealed interface ScheduleState {
    data object Loading : ScheduleState
    data object Failed : ScheduleState
    data object NotConfigured : ScheduleState
    data class Loaded(val result: WeeklyScheduleResult) : ScheduleState
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        content()
    }
}

@Composable
private fun ScheduleContent(
    result: WeeklyScheduleResult,
    onOpenSearch: (ScheduleEntry) -> Unit,
) {
    if (result.isEmpty) {
        Centered {
            Text(
                text = stringResource(R.string.schedule_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (result.stale) {
            Text(
                text = stringResource(R.string.schedule_stale),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            result.days.filter { it.entries.isNotEmpty() }.forEach { day ->
                item(key = "day:${day.date}") {
                    DayHeader(day)
                }
                items(day.entries, key = { "ep:${it.identity}" }) { entry ->
                    ScheduleRow(entry = entry, onOpenSearch = onOpenSearch)
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: ScheduleDay) {
    val locale = LocalConfiguration.current.locale
    val today = remember { LocalDate.now() }
    val label = when (day.date) {
        today -> stringResource(R.string.schedule_today)
        today.plusDays(1) -> stringResource(R.string.schedule_tomorrow)
        else -> day.date.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
    }
    val date = day.date.format(DateTimeFormatter.ofPattern("MMM d", locale))
    val countText = pluralStringResource(
        R.plurals.schedule_episode_count,
        day.entries.size,
        day.entries.size
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.schedule_day_header, label, date),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = countText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ScheduleRow(entry: ScheduleEntry, onOpenSearch: (ScheduleEntry) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .focusOutline()
            .clickable { onOpenSearch(entry) }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!entry.posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = entry.posterUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(48.dp)
                    .height(72.dp)
                    .clip(RoundedCornerShape(6.dp))
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = entry.showName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val details = listOfNotNull(entry.episodeCode, entry.episodeName).joinToString(" · ")
            if (details.isNotBlank()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
