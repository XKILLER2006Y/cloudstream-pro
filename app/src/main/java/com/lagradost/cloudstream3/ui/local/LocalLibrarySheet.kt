package com.lagradost.cloudstream3.ui.local

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.fragment.app.FragmentManager
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.player.OfflinePlaybackHelper
import com.lagradost.cloudstream3.utils.BaseDialogComposeFragment
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.focusOutline

/**
 * Read-only view over the videos that already sit in the download folder.
 *
 * Downloads whose database entry was removed (or files copied in by the user) stay invisible in
 * the normal download list; this sheet rescans the folder itself and plays whatever it finds.
 */
class LocalLibrarySheet : BaseDialogComposeFragment(), Screen {
    companion object {
        private const val TAG = "LocalLibrarySheet"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.isStateSaved) return
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            LocalLibrarySheet().show(fragmentManager, TAG)
        }
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        var state by remember { mutableStateOf<LibraryState>(LibraryState.Loading) }
        var query by remember { mutableStateOf("") }
        var reload by remember { mutableIntStateOf(0) }

        LaunchedEffect(reload) {
            state = LibraryState.Loading
            state = try {
                LibraryState.Loaded(LocalLibraryScanner.scan(context))
            } catch (_: Throwable) {
                LibraryState.Failed
            }
        }

        val play: (LocalVideoEntry) -> Unit = { entry ->
            val activity = context.getActivity()
            if (activity != null) {
                OfflinePlaybackHelper.playUri(activity, entry.uri.toUri())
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
                        text = stringResource(R.string.local_library),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { reload++ }) {
                        Text(stringResource(R.string.local_library_refresh))
                    }
                    TextButton(onClick = { dismiss() }) {
                        Text(stringResource(R.string.local_library_close))
                    }
                }

                when (val current = state) {
                    LibraryState.Loading -> CenteredBox {
                        CircularProgressIndicator()
                    }

                    LibraryState.Failed -> CenteredBox {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = stringResource(R.string.local_library_error),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(onClick = { reload++ }) {
                                Text(stringResource(R.string.local_library_retry))
                            }
                        }
                    }

                    is LibraryState.Loaded -> {
                        val folders = LocalLibraryIndex.filter(current.result.folders, query)
                        if (current.result.folders.isEmpty()) {
                            CenteredBox {
                                Text(
                                    text = stringResource(R.string.local_library_empty),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(R.string.local_library_filter)) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp)
                            )
                            if (current.result.truncated) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.local_library_truncated,
                                        LocalLibraryScanner.MAX_FILES,
                                        LocalLibraryScanner.MAX_FILES
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                folders.forEach { folder ->
                                    item(key = "folder:${folder.path}") {
                                        FolderHeader(folder)
                                    }
                                    items(folder.entries, key = { "entry:${it.uri}" }) { entry ->
                                        VideoRow(entry = entry, onPlay = play)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private sealed interface LibraryState {
    data object Loading : LibraryState
    data class Loaded(val result: LocalLibraryScanner.ScanResult) : LibraryState
    data object Failed : LibraryState
}

@Composable
private fun CenteredBox(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun FolderHeader(folder: LocalLibraryFolder) {
    val context = LocalContext.current
    val countText = pluralStringResource(
        R.plurals.local_library_video_count,
        folder.entries.size,
        folder.entries.size
    )
    val sizeText = Formatter.formatShortFileSize(context, folder.totalBytes)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = folder.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Text(
            text = stringResource(R.string.local_library_folder_summary, countText, sizeText),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun VideoRow(entry: LocalVideoEntry, onPlay: (LocalVideoEntry) -> Unit) {
    val context = LocalContext.current
    val subtitle = buildString {
        append(Formatter.formatShortFileSize(context, entry.sizeBytes))
        if (entry.lastModified > 0L) {
            append(" · ")
            append(
                DateUtils.getRelativeTimeSpanString(
                    entry.lastModified,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                )
            )
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .focusOutline()
            .clickable { onPlay(entry) }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.netflix_play),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .size(18.dp)
                .padding(end = 4.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
