package com.lagradost.cloudstream3.ui.settings.extensions

import android.annotation.SuppressLint
import android.text.format.Formatter.formatShortFileSize
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.lagradost.cloudstream4.compose.LiquidGlassDialogBackground
import com.lagradost.cloudstream4.compose.LiquidGlassDialogShape
import com.lagradost.cloudstream4.theme.GlassAuroraBackdrop
import com.lagradost.cloudstream4.theme.GlassSurfaceRole
import com.lagradost.cloudstream4.theme.LocalGlassEnabled
import com.lagradost.cloudstream4.theme.frostedGlassSurface
import androidx.compose.material3.Surface
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusRequester.Companion.FocusRequesterFactory.component1
import androidx.compose.ui.focus.FocusRequester.Companion.FocusRequesterFactory.component2
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.findNavController
import coil3.compose.AsyncImage
import com.fasterxml.jackson.core.JacksonException
import com.lagradost.cloudstream3.BuildConfig
import com.lagradost.cloudstream3.CloudStreamApp.Companion.openBrowser
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lagradost.cloudstream3.PROVIDER_STATUS_DOWN
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.ProfilePluginVisibility
import com.lagradost.cloudstream3.ui.settings.SettingsFragmentScreen
import com.lagradost.cloudstream3.ui.settings.toStringRes
import com.lagradost.cloudstream3.ui.settings.extensions.RepoAdapter.Companion.SHAREABLE_REPO_SEPARATOR
import com.lagradost.cloudstream3.utils.SubtitleHelper.fromTagToLanguageName
import com.lagradost.cloudstream3.utils.SubtitleHelper.getNameNextToFlagEmoji
import com.lagradost.cloudstream3.network.GhostScanner
import com.lagradost.cloudstream3.network.ProviderStatusTier
import com.lagradost.cloudstream3.APIHolder
import android.widget.Toast
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream4.compose.ActionDialog
import com.lagradost.cloudstream4.compose.BlackButton
import com.lagradost.cloudstream4.compose.BlackTextField
import com.lagradost.cloudstream4.compose.IsScrolling
import com.lagradost.cloudstream4.compose.LogBoxBlack
import com.lagradost.cloudstream4.compose.LogBoxWhite
import com.lagradost.cloudstream4.compose.LogText
import com.lagradost.cloudstream4.compose.MultiSelectDialog
import com.lagradost.cloudstream4.compose.PHONE
import com.lagradost.cloudstream4.compose.RoundedShape
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.TV
import com.lagradost.cloudstream4.compose.WhiteButton
import com.lagradost.cloudstream4.compose.WhiteFilterChip
import com.lagradost.cloudstream4.compose.WhiteIconButton
import com.lagradost.cloudstream4.compose.focusOutline
import com.lagradost.cloudstream4.compose.isLayout
import com.lagradost.cloudstream4.compose.rounded
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.no_results_found
import com.lagradost.cloudstream4.getPlainText
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.setPlainText
import com.lagradost.cloudstream4.state.LogLevel
import com.lagradost.cloudstream4.state.ObserveEffect
import com.lagradost.cloudstream4.state.SearchableData
import com.lagradost.cloudstream4.state.SortByName
import com.lagradost.cloudstream4.theme.CloudStreamPreviewTheme
import com.lagradost.cloudstream4.viewmodels.AddRepositoryDialog
import com.lagradost.cloudstream4.viewmodels.DerivedRepositoryState
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.CancelPluginDownloader
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.CancelPluginsUpdate
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.ClearPluginSearch
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.DeletePlugin
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.DeleteRepository
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.DownloadPlugin
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.DownloadRepositoryWithDialog
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.FilterByInverseLanguages
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.FilterByTypes
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.Init
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.ReloadRepository
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.Search
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.SelectPlugin
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.SelectRepository
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.SetRepositoryDialog
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction.UpdateAllPlugins
import com.lagradost.cloudstream4.viewmodels.ExtensionsEffect
import com.lagradost.cloudstream4.viewmodels.ExtensionsState
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import com.lagradost.cloudstream4.viewmodels.FilterPlugin
import com.lagradost.cloudstream4.viewmodels.Plugin
import com.lagradost.cloudstream4.viewmodels.PluginStatus
import com.lagradost.cloudstream4.viewmodels.PluginsUpdatingDialog
import com.lagradost.cloudstream4.viewmodels.Repository
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.lagradost.cloudstream4.viewmodels.RepositoryStatus
import com.mihon.material.AppBar
import com.mihon.material.padding
import com.mihon.presentation.LocalBackPress
import com.mihon.presentation.secondaryItemAlpha
import com.mihon.presentation.settings.LocalPreferenceHighlighted
import com.mihon.presentation.settings.LocalPreferenceMinHeight
import com.mihon.presentation.settings.widget.BasePreferenceWidget
import com.mihon.presentation.settings.widget.PrefsHorizontalPadding
import com.mihon.presentation.settings.widget.TextPreferenceWidget
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

@Composable
@PreviewLightDark
fun Preview() {
    CloudStreamPreviewTheme {
        val uuid1 = Uuid.random()
        val uuid2 = Uuid.random()
        val uuid3 = Uuid.random()
        ExtensionsScreen.Content(
            state = ExtensionsState(
                //addDialog = AddRepositoryDialog(error = Throwable()),
                /*updateAllPluginsDialog = PluginsUpdatingDialog(
                    total = 5,
                    downloaded = 4,
                    failed = 0
                ),*/
                repositories = SearchableData.from(
                    data = persistentMapOf(
                        uuid1 to Repository(
                            uuid = uuid1,
                            info = RepositoryInfo(
                                name = "Cloudstream providers repository",
                                description = "hello",
                                url = "https://raw.githubusercontent.com/recloudstream/extensions/refs/heads/master/repo.json",
                                iconUrl = null
                            ),
                            status = RepositoryStatus.Loading,
                            sortingOrder = 0,
                        ),
                        uuid2 to Repository(
                            uuid = uuid2,
                            info = RepositoryInfo(
                                name = "codeberg test",
                                url = "https://codeberg.org/",
                                iconUrl = null
                            ),
                            status = RepositoryStatus.Loading,
                            sortingOrder = 1,
                        ),
                        uuid3 to Repository(
                            uuid = uuid3,
                            info = RepositoryInfo(
                                name = "parsebin test",
                                url = "https://pastebin.com/",
                                iconUrl = null
                            ),
                            status = RepositoryStatus.Loading,
                            sortingOrder = 2,
                        )
                    ),
                    sortedBy = SortByName { it.info.name }
                )
            ),
            onAction = {}
        )
    }
}


object ExtensionsScreen : Screen {
    @Composable
    override fun Content() {
        val settings = rememberAppSettings()
        val viewModel =
            viewModel<ExtensionsViewModel2> {
                ExtensionsViewModel2(
                    manager = AndroidRepositoryManager,
                    settings = settings
                )
            }
        LaunchedEffect(Unit) { // TODO fix this to only do if necessary
            viewModel.onAction(Init)
        }
        val state by viewModel.state.collectAsState()
        val highLight = remember { mutableStateOf<Uuid?>(null) }
        ObserveEffect(viewModel.effect) { effect ->
            when (effect) {
                is ExtensionsEffect.RepositoryAdded -> {
                    highLight.value = effect.uuid
                }
            }
        }
        Content(state = state, onAction = viewModel::onAction, highLightState = highLight)
    }

    @Composable
    fun Content(
        state: ExtensionsState,
        onAction: (ExtensionsAction) -> Unit,
        highLightState: MutableState<Uuid?> = remember { mutableStateOf(null) },
    ) {
        val (topFocusRequester, bottomFocusRequester) = remember { FocusRequester.createRefs() }
        val fabExpanded = remember { mutableStateOf(true) }
        val glassOn = LocalGlassEnabled.current

        GlassAuroraBackdrop(enabled = glassOn) {
        com.mihon.material.Scaffold(
            // TODO @WindowInsets remove this when we have converted everything to compose
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = if (glassOn) Color.Transparent else MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = {
                AppBar(
                    modifier = Modifier
                        .focusRequester(topFocusRequester)
                        .focusProperties {
                            down = bottomFocusRequester
                        },
                    backgroundColor = if (glassOn) Color.Transparent else null,
                    title = if (state.pluginFilter.repository != null) {
                        state.repositories[state.pluginFilter.repository]?.info?.name
                        /** Should never happen */
                            ?: stringResource(R.string.extensions)
                    } else if (state.searchPlugins) {
                        stringResource(R.string.search)
                    } else {
                        stringResource(R.string.extensions)
                    },
                    navigateUp = LocalBackPress.current,
                    actions = {
                        TopActionRow(state = state, onAction = onAction)
                    },
                    scrollBehavior = it,
                )
            },
            bottomBar = {
                BottomBar(state = state, onAction = onAction)
            },
            floatingActionButton = {
                if (isLayout(PHONE) && !state.searchPlugins) {
                    FloatingActionButton(state = state, onAction = onAction, expanded = fabExpanded)
                }
            },
            content = { contentPadding ->
                Content(
                    contentPadding = contentPadding,
                    state = state,
                    onAction = onAction,
                    highLightState = highLightState,
                    fabExpanded = fabExpanded,
                    focusRequester = bottomFocusRequester,
                    topBarFocusRequester = topFocusRequester
                )
            },
        )
        }
    }

    @Composable
    fun TopActionRow(state: ExtensionsState, onAction: (ExtensionsAction) -> Unit) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val clipboard = LocalClipboard.current

        var extraDialog by remember { mutableStateOf(false) }
        if (!state.searchPlugins) {
            if (isLayout(TV)) {
                WhiteIconButton(
                    onClick = {
                        scope.launch {
                            openRepositoryDialog(clipboard = clipboard, onAction = onAction)
                        }
                    }) {
                    Icon(
                        tint = MaterialTheme.colorScheme.onBackground,
                        painter = painterResource(R.drawable.add_24px),
                        contentDescription = stringResource(R.string.add_repository)
                    )
                }
            }

            WhiteIconButton(
                onClick = {
                    extraDialog = true
                }) {
                Icon(
                    tint = MaterialTheme.colorScheme.onBackground,
                    painter = painterResource(R.drawable.ic_baseline_more_vert_24),
                    contentDescription = stringResource(R.string.extensions)
                )
            }
        }

        DropdownMenu(expanded = extraDialog, onDismissRequest = {
            extraDialog = false
        }, shape = RoundedShape()) {
            DropdownMenuItem(text = {
                Text(text = stringResource(R.string.add_repository))
            }, onClick = {
                scope.launch {
                    openRepositoryDialog(clipboard = clipboard, onAction = onAction)
                    extraDialog = false
                }
            })
            DropdownMenuItem(text = {
                Text(text = stringResource(R.string.category_provider_test))
            }, onClick = {
                extraDialog = false
                activity?.navigate(R.id.navigation_test_providers)
            })
            DropdownMenuItem(text = {
                Text(text = stringResource(R.string.installed_plugins))
            }, onClick = {
                extraDialog = false
                openInstalledPlugins()
            })
            DropdownMenuItem(text = {
                Text(text = stringResource(R.string.update_plugins_manually))
            }, onClick = {
                extraDialog = false
                onAction(UpdateAllPlugins)
            })

            /**
             * Easier to debug the system if we have this.
             * No need to translate this IMPO
             * */
            if (BuildConfig.DEBUG) {
                DropdownMenuItem(text = {
                    Text(text = "Delete all repositories")
                }, onClick = {
                    extraDialog = false
                    onAction(ExtensionsAction.DeleteAllRepositories)
                })
            }
        }

        var languageDialog by remember { mutableStateOf(false) }
        var deleteDialog by remember { mutableStateOf(false) }
        val derivedRepositoryState = state.derivedRepositoryState
        val activeRepository = state.pluginFilter.repository
        var batchDownloadPending by remember(activeRepository) { mutableStateOf(false) }
        var ghostScanning by remember { mutableStateOf(false) }

        val allDownloadedText = stringResource(R.string.all_extensions_downloaded)
        val batchDownloadStartFormat = stringResource(R.string.batch_download_start_format)
        val pluginSingularLabel = stringResource(R.string.plugin_singular)
        val pluginPluralLabel = stringResource(R.string.plugin)

        LaunchedEffect(activeRepository, batchDownloadPending, derivedRepositoryState.notDownloaded) {
            if (batchDownloadPending && derivedRepositoryState.notDownloaded == 0) {
                batchDownloadPending = false
                showToast(activity, allDownloadedText, Toast.LENGTH_SHORT)
            }
        }

        if (state.searchPlugins && activeRepository != null && derivedRepositoryState.notDownloaded > 0) {
            WhiteIconButton(onClick = {
                val remaining = derivedRepositoryState.notDownloaded
                batchDownloadPending = true
                val label = if (remaining == 1) pluginSingularLabel else pluginPluralLabel
                showToast(
                    activity,
                    batchDownloadStartFormat.format(remaining, label),
                    Toast.LENGTH_SHORT
                )
                onAction(ExtensionsAction.DownloadPluginsInRepository(activeRepository))
            }) {
                Icon(
                    tint = MaterialTheme.colorScheme.onBackground,
                    painter = painterResource(R.drawable.arrow_circle_down_24px),
                    contentDescription = stringResource(R.string.batch_download)
                )
            }
        }

        if (state.searchPlugins && activeRepository != null && derivedRepositoryState.notDownloaded != derivedRepositoryState.total) {
            WhiteIconButton(onClick = {
                deleteDialog = true
            }) {
                Icon(
                    tint = MaterialTheme.colorScheme.onBackground,
                    painter = painterResource(R.drawable.delete_sweep_24px),
                    contentDescription = stringResource(R.string.delete_repository)
                )
            }
        }

        if (state.searchPlugins && activeRepository != null) {
            WhiteIconButton(enabled = !ghostScanning, onClick = {
                if (!ghostScanning) {
                    ghostScanning = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.Main) {
                                showToast(activity, "⚡ Ghost Scanning provider latency...", Toast.LENGTH_SHORT)
                            }
                            withContext(Dispatchers.IO) {
                                val apis = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
                                GhostScanner.scanAll(apis)
                            }
                            withContext(Dispatchers.Main) {
                                showToast(activity, "✓ Ghost Scan Complete!", Toast.LENGTH_SHORT)
                            }
                        } finally {
                            ghostScanning = false
                        }
                    }
                }
            }) {
                if (ghostScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                } else {
                    Icon(
                        tint = MaterialTheme.colorScheme.onBackground,
                        painter = painterResource(R.drawable.ic_baseline_speed_24),
                        contentDescription = stringResource(R.string.ghost_scan_all)
                    )
                }
            }
        }

        /** We only show the langauge filter button if we are searching plugins and there is languages to pick from*/
        if (state.searchPlugins && derivedRepositoryState.languageCount.isNotEmpty()) {
            WhiteIconButton(onClick = {
                languageDialog = true
            }) {
                Icon(
                    tint = MaterialTheme.colorScheme.onBackground,
                    painter = painterResource(R.drawable.plugin_lang),
                    contentDescription = stringResource(R.string.extension_language)
                )
            }
        }

        if (deleteDialog && activeRepository != null) {
            val downloadedPluginsInRepo = remember(state.plugins, activeRepository) {
                state.plugins.data.values.filter { plugin ->
                    plugin.repository == activeRepository && plugin.downloadLocation != null
                }
            }
            val deleteEntries = remember(downloadedPluginsInRepo) {
                downloadedPluginsInRepo.associate { it.uuid to it.info.name }
            }

            if (deleteEntries.isNotEmpty()) {
                MultiSelectDialog(
                    title = stringResource(R.string.delete_files),
                    entries = deleteEntries,
                    selectedKeys = deleteEntries.keys,
                    selectAllText = stringResource(R.string.select_all),
                    deselectAllText = stringResource(R.string.deselect_all),
                    confirmText = stringResource(R.string.delete),
                    dismissText = stringResource(R.string.cancel),
                    dismiss = {
                        deleteDialog = false
                    },
                    confirm = { selectedUuids ->
                        if (selectedUuids.isNotEmpty()) {
                            onAction(ExtensionsAction.DeleteSelectedPlugins(selectedUuids))
                        }
                        deleteDialog = false
                    }
                )
            } else {
                deleteDialog = false
            }
        }

        if (languageDialog) {
            val entries =
                derivedRepositoryState.languageCount.keys.sortedBy { lang ->
                    fromTagToLanguageName(lang) ?: lang
                }

            MultiSelectDialog(
                title = stringResource(R.string.extension_language),
                entries = entries.associateWith { lang ->
                    if (lang == "") {
                        stringResource(R.string.no_data)
                    } else {
                        (getNameNextToFlagEmoji(
                            lang
                        ) ?: lang)
                    }
                },
                properties = DialogProperties(
                    usePlatformDefaultWidth = true,
                ),
                confirmText = stringResource(R.string.ok),
                confirm = { selection ->
                    val removed =
                        derivedRepositoryState.languageCount.keys.subtract(selection)
                    onAction(
                        FilterByInverseLanguages(
                            removed.toPersistentSet()
                        )
                    )
                    languageDialog = false
                },
                dismissText = stringResource(R.string.cancel),
                dismiss = {
                    languageDialog = false
                },
                selectedKeys = derivedRepositoryState.languageCount.keys.subtract(
                    state.pluginFilter.removeLanguages
                ),
            )
        }
    }

    /** To make the UI even remotely usable, we batch the types */
    val contentTypes: PersistentList<Pair<Int, PersistentList<TvType>>> = persistentListOf(
        R.string.movies_singular to persistentListOf(TvType.Movie),
        R.string.tv_series_singular to persistentListOf(TvType.TvSeries),
        R.string.anime_singular to persistentListOf(TvType.Anime, TvType.AnimeMovie, TvType.OVA),
        R.string.cartoons_singular to persistentListOf(TvType.Cartoon),
        R.string.asian_drama_singular to persistentListOf(TvType.AsianDrama),
        R.string.live_singular to persistentListOf(TvType.Live),
        R.string.documentaries_singular to persistentListOf(TvType.Documentary),
        R.string.torrent_singular to persistentListOf(TvType.Torrent),
        R.string.audio_singular to persistentListOf(
            TvType.Audio,
            TvType.AudioBook,
            TvType.Podcast,
            TvType.Music
        ),
        R.string.nsfw_singular to persistentListOf(TvType.NSFW),
        R.string.others to persistentListOf(
            TvType.CustomMedia,
            TvType.Video,
            TvType.Others
        ),
    )

    fun openInstalledPlugins() {
        val activity = activity ?: return
        com.lagradost.cloudstream3.mvvm.safe {
            activity.findNavController(R.id.nav_host_fragment).navigate(
                R.id.navigation_settings_extensions_to_navigation_settings_plugins,
                PluginsFragment.newLocalInstance(
                    activity.getString(R.string.extensions),
                )
            )
        }
    }

    @SuppressLint("UnrememberedMutableState")
    @Composable
    fun Content(
        contentPadding: PaddingValues,
        state: ExtensionsState,
        onAction: (ExtensionsAction) -> Unit,
        highLightState: MutableState<Uuid?>,
        fabExpanded: MutableState<Boolean>,
        topBarFocusRequester: FocusRequester,
        focusRequester: FocusRequester,
    ) {
        AddDialog(dialog = state.addDialog, onAction = onAction)
        UpdateDialog(dialog = state.updateAllPluginsDialog, onAction = onAction)

        val lazyRepoState = rememberLazyListState()
        val textState = rememberTextFieldState()
        val lazyState = if (state.searchPlugins) {
            rememberLazyListState()
        } else {
            lazyRepoState
        }

        BackHandler(enabled = state.searchPlugins) {
            textState.clearText()
            onAction(ClearPluginSearch)
        }

        /** Fab scrolling, this works but is currently a bit too fast IMPO */
        lazyRepoState.IsScrolling(up = {
            fabExpanded.value = true
        }, down = {
            fabExpanded.value = false
        })

        /**
         * We are using mihons highlight here, meaning that we scroll for a few sec
         * and then remove the highlight to prevent backpresses from rehighlighting it.
         * The highlight is never in the viewmodel as it is a view issue.
         * */
        var highLight by highLightState
        LaunchedEffect(highLight, lazyState) {
            if (highLight == null) return@LaunchedEffect
            val list = if (state.searchPlugins) {
                state.plugins.sorted
            } else {
                state.repositories.sorted
            }
            val index = list.indexOfFirst { uuid -> uuid == highLight }
            if (index != -1) {
                lazyState.animateScrollToItem(
                    /** We have some extra items here */
                    index + 2
                )
            }
            delay(5.0.seconds)
            highLight = null
        }

        /**
         * This may look a bit weird, but it is very jarring to snap the UI like this
         * (because we want to have 2 different scrolls)
         *
         * The user expects a transition, so we fade it using animateTo + remember(repository),
         * NOT snapTo(0.0f) as snapTo is 1 recomposition too slow!
         * */
        val itemAlpha = remember(state.pluginFilter.repository) { Animatable(0f) }
        LaunchedEffect(state.pluginFilter.repository) {
            itemAlpha.snapTo(0.0f)
            itemAlpha.animateTo(1f)
        }

        LaunchedEffect(textState.text) {
            onAction(Search(textState.text.toString()))
        }

        LazyColumn(
            state = lazyState,
            contentPadding = contentPadding,
            modifier = Modifier
                .fillMaxSize()
                .focusGroup()
                .focusRequester(focusRequester)
                .focusProperties {
                    up = topBarFocusRequester
                },
        ) {
            item(key = "header") {
                Spacer(modifier = Modifier.height(MaterialTheme.padding.medium))
                SettingsFragmentScreen.SettingsSearch(textState)
            }
            if (state.searchPlugins) {
                item(key = "filter") {
                    Spacer(modifier = Modifier.height(MaterialTheme.padding.small))

                    /**
                     * In the case of a filter applied to the repository,
                     * we want to use the associated derived state to calculate what types this
                     * repository has
                     * */
                    val derivedState =
                        state.pluginFilter.repository?.let(state.plugins.state.repositories::get)
                            ?: state.plugins.state.sumOfRepositories

                    FilterRow(
                        filter = state.pluginFilter,
                        derivedState = derivedState,
                        onAction = onAction
                    )
                }

                items(items = state.plugins.sorted, key = { uuid -> uuid }) { uuid ->
                    val plugin = state.plugins[uuid] ?: return@items
                    val isHighlighted = uuid == highLight
                    val glassOn = LocalGlassEnabled.current
                    CompositionLocalProvider(
                        LocalPreferenceHighlighted provides isHighlighted,
                    ) {
                        val pluginModifier = Modifier
                            .animateItem()
                            .graphicsLayer { alpha = itemAlpha.value }
                        val pluginClick = if (state.pluginFilter.repository != null) {
                            null
                        } else {
                            {
                                onAction(SelectPlugin(plugin.uuid))
                                highLightState.value = plugin.uuid
                            }
                        }
                        if (glassOn) {
                            val cardShape = RoundedCornerShape(16.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .frostedGlassSurface(
                                        role = GlassSurfaceRole.FrostedCard,
                                        shape = cardShape,
                                    )
                            ) {
                                CompositionLocalProvider(
                                    LocalContentColor provides MaterialTheme.colorScheme.onSurface
                                ) {
                                    Plugin(
                                        plugin = plugin,
                                        onAction = onAction,
                                        modifier = pluginModifier,
                                        onClick = pluginClick,
                                    )
                                }
                            }
                        } else {
                            Plugin(
                                plugin = plugin,
                                onAction = onAction,
                                modifier = pluginModifier,
                                onClick = pluginClick,
                            )
                        }
                    }
                }

                val repository = state.pluginFilter.repository
                val status = state.repositories[repository]?.status
                if (state.plugins.sorted.isEmpty()) {
                    when (status) {
                        is RepositoryStatus.Failure -> {
                            item {
                                ErrorButton(status.cause)
                            }
                        }

                        RepositoryStatus.Loading -> {
                            item {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                        }

                        RepositoryStatus.Success, null -> {
                            val derivedState =
                                repository?.let(state.plugins.state.repositories::get)

                            item {
                                Text(
                                    text =
                                        if (repository != null && (derivedState == null || derivedState.total == 0)) {
                                            /**
                                             * If we have a repository filter on,
                                             * but it does not contain anything then show this
                                             * instead as we do not really filter it but
                                             * the repo is simply empty. This should mostly be used
                                             * for plugin authors
                                             * */
                                            stringResource(R.string.no_plugins_found_error)
                                        } else {
                                            org.jetbrains.compose.resources.stringResource(Res.string.no_results_found)
                                        },
                                    modifier = Modifier
                                        .secondaryItemAlpha()
                                        .fillMaxWidth()
                                        .padding(20.dp),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            } else {
                if (state.repositories.sorted.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(R.string.blank_repo_message),
                            modifier = Modifier
                                .secondaryItemAlpha()
                                .fillMaxWidth()
                                .padding(20.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                    item {
                        val scope = rememberCoroutineScope()
                        val clipboard = LocalClipboard.current
                        val minHeight = LocalPreferenceMinHeight.current
                        Row(
                            modifier = Modifier
                                .focusOutline()
                                .sizeIn(minHeight = minHeight)
                                .combinedClickable(onClick = {
                                    scope.launch {
                                        openRepositoryDialog(
                                            clipboard = clipboard,
                                            onAction = onAction
                                        )
                                    }
                                })
                                .fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.add_24px),
                                tint = MaterialTheme.colorScheme.onBackground,
                                contentDescription = stringResource(R.string.add_repository)
                            )
                            Spacer(modifier = Modifier.width(MaterialTheme.padding.medium))
                            Text(
                                text = stringResource(R.string.add_repository),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                } else {
                    item(key = "items top padding") {
                        Spacer(modifier = Modifier.height(MaterialTheme.padding.small))
                    }
                }

                items(items = state.repositories.sorted, key = { uuid -> uuid }) { uuid ->
                    val repository = state.repositories[uuid] ?: return@items
                    val isHighlighted = uuid == highLight
                    val derivedState = state.plugins.state.repositories[uuid]
                    val glassOn = LocalGlassEnabled.current

                    CompositionLocalProvider(
                        LocalPreferenceHighlighted provides isHighlighted,
                    ) {
                        if (glassOn) {
                            val cardShape = RoundedCornerShape(18.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 5.dp)
                                    .frostedGlassSurface(
                                        role = GlassSurfaceRole.FrostedCard,
                                        shape = cardShape,
                                    )
                            ) {
                                CompositionLocalProvider(
                                    LocalContentColor provides MaterialTheme.colorScheme.onSurface
                                ) {
                                    Repository(
                                        repository = repository,
                                        onAction = onAction,
                                        derivedState = derivedState,
                                        modifier = Modifier
                                            .animateItem()
                                            .graphicsLayer { alpha = itemAlpha.value }
                                    )
                                }
                            }
                        } else {
                            Repository(
                                repository = repository,
                                onAction = onAction,
                                derivedState = derivedState,
                                modifier = Modifier
                                    .animateItem()
                                    .graphicsLayer { alpha = itemAlpha.value }
                            )
                        }
                    }
                }
            }
            item(key = "extensions_bottom_clearance") {
                Spacer(modifier = Modifier.height(84.dp))
            }
        }
    }

    @Composable
    fun FilterRow(
        filter: FilterPlugin,
        derivedState: DerivedRepositoryState,
        onAction: (ExtensionsAction) -> Unit,
    ) {
        val defaultFocusRequester = remember { FocusRequester() }
        val visibleGroups = remember(derivedState) {
            contentTypes.filter { (_, types) -> types.any(derivedState::containsType) }
        }
        val allTypesSelected = visibleGroups.isNotEmpty() &&
            visibleGroups.all { (_, types) -> filter.tvTypes.contains(types[0]) }
        val allVisibleTypes = remember(visibleGroups) {
            visibleGroups.flatMap { it.second }.toPersistentSet()
        }

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .focusGroup()
                .focusRestorer(defaultFocusRequester),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            contentPadding = PaddingValues(horizontal = MaterialTheme.padding.small)
        ) {
            var first = true
            for ((text, types) in visibleGroups) {
                val modifier = if (first) {
                    first = false
                    Modifier.focusRequester(defaultFocusRequester)
                } else {
                    Modifier
                }
                item(key = text) {
                    FilterSelection(
                        modifier = modifier,
                        filter = filter,
                        text = text,
                        types = types,
                        allSelected = allTypesSelected,
                        allVisibleTypes = allVisibleTypes,
                        onAction = onAction
                    )
                }
            }
        }
    }

    @Composable
    fun FilterSelection(
        filter: FilterPlugin,
        text: Int,
        types: PersistentList<TvType>,
        allSelected: Boolean,
        allVisibleTypes: PersistentSet<TvType>,
        onAction: (ExtensionsAction) -> Unit,
        modifier: Modifier = Modifier,
    ) {
        val selected = filter.tvTypes.contains(types[0])

        WhiteFilterChip(
            modifier = modifier,
            selected = !allSelected && selected,
            label = stringResource(text),
        ) {
            val updated: PersistentSet<TvType> = when {
                allSelected -> types.toPersistentSet()
                selected -> {
                    val remaining = filter.tvTypes.removingAll(types)
                    if (remaining.isEmpty()) allVisibleTypes else remaining
                }
                else -> filter.tvTypes.addingAll(types)
            }
            onAction(FilterByTypes(updated))
        }
    }

    @Composable
    fun ErrorDialog(
        error: Throwable,
        tag: String,
        confirmButton: @Composable ((Modifier) -> Unit),
        onDismissRequest: () -> Unit
    ) {
        val message = error.toString()
        val stackTrace = error.stackTraceToString()
            .lines()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("at ")) return@mapNotNull null
                // pull "File.kt:42" out of "at com.pkg.Class.method(File.kt:42)"
                Regex("""\(([^)]+)\)$""").find(trimmed)?.groupValues?.get(1)
                    ?.replace(":", " ")
            }
            .joinToString("\n")

        val (logFocusRequester, dismissFocusRequester) = remember { FocusRequester.createRefs() }
        val isTv = isLayout(TV)

        val dialogContainer = if (LocalGlassEnabled.current) {
            if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                LiquidGlassDialogBackground
            }
        } else {
            MaterialTheme.colorScheme.background
        }
        AlertDialog(
            containerColor = dialogContainer,
            shape = LiquidGlassDialogShape,
            onDismissRequest = onDismissRequest,
            confirmButton = {
                confirmButton(Modifier)
            },
            dismissButton = {
                LaunchedEffect(isTv) {
                    if (isTv) {
                        runCatching { dismissFocusRequester.requestFocus() }
                    }
                }
                BlackButton(
                    text = stringResource(R.string.dismiss),
                    onClick = onDismissRequest,
                    modifier = Modifier
                        .focusRequester(dismissFocusRequester)
                )
            },
            text = {
                val clipboard = LocalClipboard.current
                val scope = rememberCoroutineScope()
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .focusRequester(logFocusRequester)
                        .focusProperties {
                            down = dismissFocusRequester
                        }) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        LogBoxWhite(LogLevel.Error.identifier)
                        LogBoxBlack(tag)
                    }
                    LogText(
                        level = LogLevel.Error,
                        message = message,
                        onClick = {
                            scope.launch {
                                clipboard.setPlainText("Error", message)
                            }
                        },
                    )
                    if (stackTrace.isNotBlank()) {
                        LogText(
                            level = LogLevel.Error,
                            message = stackTrace,
                            onClick = {
                                scope.launch {
                                    clipboard.setPlainText("Stacktrace", stackTrace)
                                }
                            })
                    }
                }
            },
            title = {
                Text(text = stringResource(R.string.error))
            })
    }

    /** Providers registered by an installed extension, used for its latency HUD badge. */
    fun providersForPlugin(plugin: Plugin): List<MainAPI> {
        val location = plugin.downloadLocation ?: return emptyList()
        val providers = APIHolder.allProviders.withLock { APIHolder.allProviders.toList() }
        val owned = providers.filter { it.sourcePlugin == location }
        if (owned.isNotEmpty()) return owned
        val internalName = plugin.info.internalName.trim().lowercase()
        val displayName = plugin.info.name.trim().lowercase()
        val normalizedInternal = internalName.replace("provider", "").trim()
        return providers.filter { api ->
            val name = api.name.trim().lowercase()
            name == displayName ||
                name == internalName ||
                name.replace("provider", "").trim() == normalizedInternal
        }
    }

    @Composable
    fun Plugin(
        plugin: Plugin,
        onAction: (ExtensionsAction) -> Unit,
        modifier: Modifier,
        onClick: (() -> Unit)?,
    ) {
        val description = plugin.info.description
        var extendedDialog by remember { mutableStateOf(false) }
        val isTv = isLayout(TV)
        val isPluginDisabledByAuthor = plugin.info.status == PROVIDER_STATUS_DOWN
        val healthRevision by GhostScanner.healthRevision.collectAsState()
        var refreshingProviders by remember(plugin.uuid) { mutableStateOf(false) }
        val pluginProviders = providersForPlugin(plugin)
        val providerHealth = remember(pluginProviders, plugin.info.name, healthRevision) {
            pluginProviders
                .asSequence()
                .mapNotNull { GhostScanner.getHealth(it.name) }
                .firstOrNull()
                ?: GhostScanner.getHealth(plugin.info.name)
        }

        if (extendedDialog) {
            val dismissFocusRequester = remember { FocusRequester() }

            val dialogContainer = if (LocalGlassEnabled.current) {
                if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    LiquidGlassDialogBackground
                }
            } else {
                MaterialTheme.colorScheme.background
            }
            AlertDialog(
                containerColor = dialogContainer,
                shape = LiquidGlassDialogShape,
                onDismissRequest = {
                    extendedDialog = false
                },
                confirmButton = {
                    val downloadLocation = plugin.downloadLocation
                    val repository = plugin.info.repositoryUrl
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        // Profiles isolate data today; this lets one profile hide an installed
                        // extension from Home/search without touching the file or other profiles.
                        if (downloadLocation != null) {
                            var hiddenInProfile by remember(plugin.uuid, downloadLocation) {
                                mutableStateOf(
                                    ProfilePluginVisibility.isHidden(
                                        DataStoreHelper.profileHiddenPlugins,
                                        downloadLocation,
                                    )
                                )
                            }
                            WhiteButton(
                                text = stringResource(
                                    if (hiddenInProfile) R.string.profile_show_plugin
                                    else R.string.profile_hide_plugin
                                )
                            ) {
                                hiddenInProfile = !hiddenInProfile
                                DataStoreHelper.profileHiddenPlugins =
                                    ProfilePluginVisibility.toggle(
                                        DataStoreHelper.profileHiddenPlugins,
                                        downloadLocation,
                                    )
                                showToast(
                                    activity,
                                    if (hiddenInProfile) R.string.profile_plugin_hidden
                                    else R.string.profile_plugin_shown,
                                    Toast.LENGTH_SHORT,
                                )
                                MainActivity.reloadHomeEvent(true)
                            }
                        }
                        if (repository != null) {
                            /** TODO filter this based on trusted urls? */
                            WhiteButton(text = stringResource(R.string.result_open_in_browser)) {
                                openBrowser(repository)
                            }
                        }
                    }
                },
                dismissButton = {
                    LaunchedEffect(isTv) {
                        if (isTv) {
                            runCatching { dismissFocusRequester.requestFocus() }
                        }
                    }
                    BlackButton(
                        modifier = Modifier.focusRequester(dismissFocusRequester),
                        text = stringResource(R.string.dismiss),
                        onClick = { extendedDialog = false }
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                        ProvideTextStyle(
                            LocalTextStyle.current.copy(
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        ) {
                            val roundedBackground =
                                Modifier
                                    .background(
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .padding(horizontal = 8.dp, vertical = 3.dp)

                            val description = plugin.info.description
                            if (description.isNullOrBlank()) {
                                InfoRow(
                                    modifier = roundedBackground,
                                    text = R.string.extension_description,
                                    content = stringResource(R.string.no_data)
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.extension_description),
                                    modifier = roundedBackground
                                )
                                Text(text = description)
                            }

                            if (plugin.info.authors.isNotEmpty()) {
                                InfoRow(
                                    modifier = roundedBackground,
                                    text = R.string.extension_authors,
                                    content = plugin.info.authors.joinToString()
                                )
                            }
                            InfoRow(
                                modifier = roundedBackground,
                                text = R.string.extension_version,
                                content = plugin.info.version.toString()
                            )
                            InfoRow(
                                modifier = roundedBackground,
                                text = R.string.extension_status,
                                content = stringArrayResource(R.array.extension_statuses).getOrNull(
                                    plugin.info.status
                                ) ?: stringResource(R.string.no_data)
                            )
                            val size = plugin.source?.size
                            if (size != null) {
                                InfoRow(
                                    modifier = roundedBackground,
                                    text = R.string.extension_size,
                                    content = formatShortFileSize(LocalContext.current, size)
                                )
                            }
                            if (plugin.info.tvTypes.isNotEmpty()) {
                                InfoRow(
                                    modifier = roundedBackground,
                                    text = R.string.extension_types,
                                    content =
                                        @Suppress("SimplifiableCallChain")
                                        plugin.info.tvTypes.map { stringResource(it.toStringRes()) }
                                            .joinToString())
                            }
                            InfoRow(
                                modifier = roundedBackground,
                                text = R.string.extension_language,
                                content = plugin.info.language?.let { language ->
                                    getNameNextToFlagEmoji(language) ?: language
                                } ?: stringResource(R.string.no_data))
                        }
                    }
                },
                title = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RepositoryIcon(
                            iconUrl = plugin.info.iconUrl,
                            defaultIcon = if (isPluginDisabledByAuthor) {
                                painterResource(R.drawable.extension_off_24px)
                            } else {
                                painterResource(R.drawable.extension_24px)
                            }
                        )
                        Text(text = plugin.info.name)
                    }
                })
        }

        val (backgroundFocusRequester, buttonsFocusRequester) =
            remember { FocusRequester.createRefs() }


        BasePreferenceWidget(
            modifier = modifier
                .focusRequester(backgroundFocusRequester)
                .focusProperties {
                    end = buttonsFocusRequester
                },
            title =
                if (isPluginDisabledByAuthor) {
                    stringResource(R.string.single_plugin_disabled, plugin.info.name)
                } else {
                    plugin.info.name
                },
            subcomponent =
                {
                    Column(modifier = Modifier.padding(horizontal = PrefsHorizontalPadding)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val pillShape = RoundedCornerShape(6.dp)
                            val pillBg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
                            val pillBorder = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                            val language = plugin.info.language
                            if (!language.isNullOrBlank()) {
                                Surface(
                                    color = pillBg,
                                    border = pillBorder,
                                    shape = pillShape,
                                ) {
                                    Text(
                                        text = getNameNextToFlagEmoji(language) ?: language,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Surface(
                                color = pillBg,
                                border = pillBorder,
                                shape = pillShape,
                            ) {
                                Text(
                                    text = "v${plugin.info.version}",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            val health = providerHealth
                            if (health != null) {
                                val (dotColor, badgeLabel) = when (health.statusTier) {
                                    ProviderStatusTier.FAST, ProviderStatusTier.MEDIUM ->
                                        Color(0xFF34D399) to "${health.latencyMs}ms"
                                    ProviderStatusTier.SLOW ->
                                        Color(0xFFFBBF24) to "${health.latencyMs}ms"
                                    ProviderStatusTier.DEAD ->
                                        Color(0xFFF87171) to "Offline"
                                }
                                Surface(
                                    color = dotColor.copy(alpha = 0.14f),
                                    border = BorderStroke(0.5.dp, dotColor.copy(alpha = 0.28f)),
                                    shape = pillShape,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .background(dotColor, CircleShape)
                                        )
                                        Text(
                                            text = badgeLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = dotColor,
                                        )
                                    }
                                }
                            }
                            if (pluginProviders.isNotEmpty()) {
                                if (refreshingProviders) {
                                    Box(
                                        modifier = Modifier.size(22.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                refreshingProviders = true
                                                com.lagradost.cloudstream3.utils.ProviderHealthHelper
                                                    .probeViewportProviders(
                                                        apis = pluginProviders,
                                                        limit = pluginProviders.size.coerceAtLeast(1),
                                                        forceRefresh = true,
                                                        onComplete = { refreshingProviders = false },
                                                    )
                                            }
                                            .focusOutline(shape = CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            painter = painterResource(R.drawable.ic_refresh),
                                            contentDescription = stringResource(R.string.refresh_provider_latency),
                                            modifier = Modifier.size(14.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            val sizeBytes = plugin.source?.size
                            if (sizeBytes != null) {
                                Surface(
                                    color = pillBg,
                                    border = pillBorder,
                                    shape = pillShape,
                                ) {
                                    Text(
                                        text = formatShortFileSize(LocalContext.current, sizeBytes),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (plugin.info.tvTypes.contains(TvType.NSFW)) {
                                val adultTint = colorResource(R.color.adultColor)
                                Surface(
                                    color = adultTint.copy(alpha = 0.14f),
                                    border = BorderStroke(0.5.dp, adultTint.copy(alpha = 0.30f)),
                                    shape = pillShape,
                                ) {
                                    Text(
                                        text = "18+",
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = adultTint
                                    )
                                }
                            }
                        }
                        if (!description.isNullOrBlank()) {
                            Text(
                                text = description,
                                modifier = Modifier
                                    .secondaryItemAlpha(),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
            icon = {
                RepositoryIcon(
                    iconUrl = plugin.info.iconUrl,
                    defaultIcon =
                        if (isPluginDisabledByAuthor) {
                            painterResource(R.drawable.extension_off_24px)
                        } else {
                            painterResource(R.drawable.extension_24px)
                        }
                )
            },
            onClick = onClick ?: {
                extendedDialog = true
            },
            onLongClick = {
                extendedDialog = true
            },
            widget = {
                PluginWidget(
                    plugin = plugin,
                    onAction = onAction,
                    returnFocusRequester = backgroundFocusRequester,
                    modifier = Modifier
                        .focusRequester(buttonsFocusRequester)
                        .focusProperties {
                            start = backgroundFocusRequester
                        }
                        .focusGroup()
                )
            },
        )
    }

    @Composable
    fun PluginWidget(
        plugin: Plugin,
        onAction: (ExtensionsAction) -> Unit,
        modifier: Modifier,
        returnFocusRequester: FocusRequester,
    ) {
        var errorDialog by remember { mutableStateOf<Throwable?>(null) }
        val errorCause = errorDialog
        if (errorCause != null) {
            ErrorDialog(
                error = errorCause,
                tag = stringResource(
                    R.string.plugin_load_fail,
                    plugin.info.name
                ),
                confirmButton = { modifier ->
                    if (plugin.downloadLocation != null) {
                        WhiteButton(
                            modifier = modifier,
                            text = stringResource(R.string.delete_plugin),
                            onClick = {
                                errorDialog = null
                                onAction(DeletePlugin(plugin.uuid))
                            })
                    } else {
                        WhiteButton(
                            modifier = modifier,
                            text = stringResource(R.string.reload_error),
                            onClick = {
                                errorDialog = null
                                onAction(DownloadPlugin(plugin.uuid))
                            })
                    }
                },
                onDismissRequest = {
                    errorDialog = null
                }
            )
        }

        val isPluginDisabledByAuthor = plugin.info.status == PROVIDER_STATUS_DOWN
        val isDownloadDisabled = isPluginDisabledByAuthor || plugin.source == null
        Row(
            modifier = modifier
        ) {
            val cs3Plugin = plugin.downloadLocation?.let { location ->
                (plugin.source?.pluginUrl?.let(PluginManager.urlPlugins::get)
                    ?: (PluginManager.plugins[location])) as? com.lagradost.cloudstream3.plugins.Plugin
            }
            val settings = cs3Plugin?.openSettings

            val (button1FocusRequester, button2FocusRequester) = remember {
                FocusRequester.createRefs()
            }

            if (settings != null) {
                val context = LocalContext.current
                WhiteIconButton(
                    modifier = Modifier
                        .focusRequester(button1FocusRequester)
                        .focusProperties {
                            start = returnFocusRequester
                            end = button2FocusRequester
                        },
                    onClick = {
                        try {
                            settings.invoke(context)
                        } catch (e: Throwable) {
                            Log.e(
                                "PluginAdapter",
                                "Failed to open ${plugin.info.name} settings: ${
                                    Log.getStackTraceString(e)
                                }"
                            )
                        }
                    }) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_tune_24),
                        contentDescription = null
                    )
                }
            }

            WhiteIconButton(
                modifier = Modifier
                    .focusRequester(button2FocusRequester)
                    .focusProperties {
                        start = if (settings == null) {
                            returnFocusRequester
                        } else {
                            button1FocusRequester
                        }
                    },
                onClick = {
                    when (val status = plugin.status) {
                        is PluginStatus.Downloading -> {
                            onAction(CancelPluginDownloader(plugin.uuid))
                        }

                        is PluginStatus.Failed -> {
                            errorDialog = status.cause
                        }

                        PluginStatus.Idle -> {
                            if (plugin.downloadLocation != null) {
                                onAction(DeletePlugin(plugin.uuid))
                            } else if (isDownloadDisabled) {
                                /** The author has disabled the plugin, so do nothing here */
                            } else {
                                onAction(DownloadPlugin(plugin.uuid))
                            }
                        }
                    }
                },
            ) {
                when (val status = plugin.status) {
                    is PluginStatus.Downloading -> {
                        val total = status.total
                        if (total != null && total > 0L) {
                            CircularProgressIndicator(
                                progress = {
                                    (status.progress.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                },
                                modifier = Modifier
                                    .size(IconButtonDefaults.smallContainerSize())
                                    .padding(MaterialTheme.padding.small),
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .size(IconButtonDefaults.smallContainerSize())
                                    .padding(MaterialTheme.padding.small),
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }

                    is PluginStatus.Failed -> {
                        Icon(
                            painter = painterResource(R.drawable.warning_24px),
                            contentDescription = stringResource(R.string.error)
                        )
                    }

                    PluginStatus.Idle -> {
                        if (plugin.downloadLocation != null) {
                            Icon(
                                painter = painterResource(R.drawable.delete_24px),
                                contentDescription = stringResource(R.string.delete_plugin)
                            )
                        } else if (isDownloadDisabled) {
                            Icon(
                                painter = painterResource(R.drawable.visibility_off_24px),
                                contentDescription = stringResource(
                                    R.string.single_plugin_disabled,
                                    plugin.info.name
                                )
                            )
                        } else {
                            Icon(
                                painter = painterResource(R.drawable.arrow_circle_down_24px),
                                contentDescription = stringResource(R.string.download)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun InfoRow(
        modifier: Modifier,
        text: Int,
        content: String,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(text),
                modifier = modifier
            )
            Text(text = content)
        }
    }

    @Composable
    fun UpdateDialog(dialog: PluginsUpdatingDialog?, onAction: (ExtensionsAction) -> Unit) {
        if (dialog == null) {
            return
        }
        val finished = dialog.progress >= dialog.total

        val dialogContainer = if (LocalGlassEnabled.current) {
            if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                LiquidGlassDialogBackground
            }
        } else {
            MaterialTheme.colorScheme.background
        }
        AlertDialog(
            containerColor = dialogContainer,
            shape = LiquidGlassDialogShape,
            onDismissRequest = {
                onAction(CancelPluginsUpdate)
            },
            confirmButton = {
            },
            dismissButton = {
                BlackButton(
                    text = if (finished) {
                        stringResource(R.string.dismiss)
                    } else {
                        stringResource(R.string.cancel)
                    }, onClick = {
                        onAction(CancelPluginsUpdate)
                    })
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    if (dialog.failed > 0) {
                        Text(
                            text =
                                stringResource(R.string.plugins_not_downloaded, dialog.failed)
                        )
                    }
                    if (!finished) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.onBackground,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            progress = {
                                if (dialog.total == 0) {
                                    1.0f
                                } else {
                                    dialog.progress.toFloat() / dialog.total.toFloat()
                                }
                            }
                        )
                    }
                }
            },
            title = {
                Text(text = stringResource(R.string.plugins_updated, dialog.downloaded))
            })
    }

    @Composable
    fun AddDialog(dialog: AddRepositoryDialog?, onAction: (ExtensionsAction) -> Unit) {
        if (dialog == null) {
            return
        }

        val nextFocusRequester = remember { FocusRequester() }

        val dialogContainer = if (LocalGlassEnabled.current) {
            if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                LiquidGlassDialogBackground
            }
        } else {
            MaterialTheme.colorScheme.background
        }
        AlertDialog(
            containerColor = dialogContainer,
            shape = LiquidGlassDialogShape,
            onDismissRequest = {
                onAction(SetRepositoryDialog(null))
            },
            confirmButton = {
                WhiteButton(text = stringResource(R.string.add_repository), onClick = {
                    onAction(DownloadRepositoryWithDialog(url = dialog.url))
                }, modifier = Modifier.focusRequester(nextFocusRequester))
            },
            dismissButton = {
                BlackButton(text = stringResource(R.string.cancel), onClick = {
                    onAction(SetRepositoryDialog(null))
                })
            },
            text = {
                Column {
                    BlackTextField(
                        value = dialog.url,
                        placeHolder = stringResource(R.string.repository_url_hint),
                        keyboardOptions = KeyboardOptions.Default.copy(keyboardType = KeyboardType.Uri),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                onAction(DownloadRepositoryWithDialog(url = dialog.url))
                            },
                            onNext = {
                                nextFocusRequester.requestFocus()
                            }
                        ),
                        singleLine = true
                    ) { newValue ->
                        onAction(
                            SetRepositoryDialog(
                                dialog.copy(
                                    url = newValue,
                                    error = null
                                )
                            )
                        )
                    }
                    Crossfade(dialog.loading) { loading ->
                        if (loading) {
                            Column {
                                Spacer(modifier = Modifier.height(MaterialTheme.padding.medium))
                                LinearProgressIndicator(
                                    modifier = Modifier.width(TextFieldDefaults.MinWidth),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                        } else {
                            ErrorButton(dialog.error)
                        }
                    }
                }
            },
            title = {
                Text(text = stringResource(R.string.add_repository))
            })
    }

    @Composable
    fun ErrorButton(error: Throwable?) {
        var shownError by remember { mutableStateOf(false) }

        if (shownError && error != null) {
            ErrorDialog(
                error = error,
                tag = stringResource(R.string.error_invalid_url),
                confirmButton = {},
                onDismissRequest = {
                    shownError = false
                })
        }

        AnimatedVisibility(error != null, enter = fadeIn(), exit = fadeOut()) {
            if (error == null) {
                return@AnimatedVisibility
            }

            val message = error.message
            TextPreferenceWidget(
                modifier = Modifier
                    .rounded()
                    .width(TextFieldDefaults.MinWidth),
                title = when {
                    error is JacksonException -> {
                        stringResource(R.string.no_repository_found_error)
                    }

                    error is SerializationException -> {
                        stringResource(R.string.no_repository_found_error)
                    }

                    message != null -> {
                        message
                    }

                    else -> stringResource(R.string.error_invalid_data)
                },
                icon = painterResource(R.drawable.warning_24px),
                iconTint = LocalContentColor.current
            ) {
                shownError = true
            }
        }
    }

    @Composable
    fun RepositoryIcon(iconUrl: String?, defaultIcon: Painter) {
        val shape = RoundedCornerShape(10.dp)
        val borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
        if (iconUrl != null) {
            AsyncImage(
                model = remapUrl(url = iconUrl, size = 36.dp),
                contentDescription = null,
                modifier = Modifier
                    .size(36.dp)
                    .clip(shape)
                    .border(0.65.dp, borderColor, shape),
                error = defaultIcon
            )
        } else {
            Surface(
                modifier = Modifier.size(36.dp),
                shape = shape,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f),
                border = BorderStroke(0.65.dp, borderColor),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = defaultIcon,
                        tint = MaterialTheme.colorScheme.onSurface,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }

    @Composable
    fun FloatingActionButton(
        state: ExtensionsState,
        expanded: MutableState<Boolean>,
        onAction: (ExtensionsAction) -> Unit
    ) {
        val clipboard = LocalClipboard.current
        val scope = rememberCoroutineScope()
        val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
        val glassOn = LocalGlassEnabled.current
        val containerClr = when {
            !glassOn -> MaterialTheme.colorScheme.surfaceVariant
            isLight -> Color(0xFFFFFFFF)
            else -> Color(0xFF14151A)
        }
        val contentClr = when {
            !glassOn -> MaterialTheme.colorScheme.onBackground
            isLight -> Color(0xFF111318)
            else -> Color(0xFFF5F6F8)
        }
        val borderClr = if (isLight) Color(0x1F0F1117) else Color(0x28FFFFFF)

        ExtendedFloatingActionButton(
            modifier = if (glassOn) {
                Modifier.border(0.75.dp, borderClr, CircleShape)
            } else {
                Modifier
            },
            shape = CircleShape,
            containerColor = containerClr,
            contentColor = contentClr,
            elevation = FloatingActionButtonDefaults.elevation(
                defaultElevation = if (glassOn) 2.dp else 0.dp,
                pressedElevation = 0.dp,
                focusedElevation = 0.dp,
                hoveredElevation = 0.dp
            ),
            expanded = expanded.value,
            text = {
                Text(stringResource(R.string.add_repository), fontWeight = FontWeight.Medium)
            },
            icon = {
                Icon(
                    painter = painterResource(R.drawable.add_24px),
                    contentDescription = stringResource(R.string.add_repository)
                )
            },
            onClick = {
                scope.launch {
                    openRepositoryDialog(clipboard, onAction)
                }
            })
    }

    suspend fun openRepositoryDialog(
        clipboard: Clipboard,
        onAction: (ExtensionsAction) -> Unit
    ) {
        val copiedText = clipboard.getPlainText()?.trim() ?: ""

        /** text is of format <repository name> : <repository url> */
        val url = if (copiedText.contains(SHAREABLE_REPO_SEPARATOR)) {
            val (_, url) = copiedText.split(
                SHAREABLE_REPO_SEPARATOR,
                limit = 2
            )
            url.trim()
        }
        /** Can this realistically be an url? */
        else if (copiedText.length < 200 && !copiedText.contains("\n")) {
            copiedText
        }
        /** Otherwise we just do a clear */
        else {
            ""
        }
        onAction(
            SetRepositoryDialog(
                AddRepositoryDialog(url = url)
            )
        )
    }

    @Composable
    fun BottomBar(
        state: ExtensionsState,
        onAction: (ExtensionsAction) -> Unit
    ) {
        val glassOn = LocalGlassEnabled.current
        val barShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)
        val barContent: @Composable () -> Unit = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.extensions),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (isLayout(PHONE)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.installed_plugins),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Medium
                            )
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                val shape = CircleShape
                val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(shape)
                        .background(trackColor)
                ) {
                    val downloaded = state.plugins.state.downloadedAndEnabled
                    val disabled = state.plugins.state.downloadedAndDisabled
                    val notDownloaded = state.plugins.state.notDownloaded
                    val total = downloaded + disabled + notDownloaded

                    if (total > 0) {
                        if (downloaded > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .background(color = Color(0xFF34D399))
                                    .weight(downloaded.toFloat())
                            )
                        }
                        if (disabled > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .background(color = Color(0xFFFBBF24))
                                    .weight(disabled.toFloat())
                            )
                        }
                        if (notDownloaded > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .background(color = trackColor)
                                    .weight(notDownloaded.toFloat())
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(trackColor)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    DownloadBox(
                        text = stringResource(
                            R.string.plugins_downloaded,
                            state.plugins.state.downloadedAndEnabled
                        ), color = Color(0xFF34D399)
                    )
                    DownloadBox(
                        text = stringResource(
                            R.string.plugins_disabled,
                            state.plugins.state.downloadedAndDisabled
                        ), color = Color(0xFFFBBF24)
                    )
                    DownloadBox(
                        text = stringResource(
                            R.string.plugins_not_downloaded,
                            state.plugins.state.notDownloaded
                        ), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    )
                }
            }
        }

        if (glassOn) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .frostedGlassSurface(
                        role = GlassSurfaceRole.FrostedSheet,
                        shape = barShape,
                    )
                    .clickable(
                        enabled = isLayout(PHONE),
                        onClick = { openInstalledPlugins() }
                    )
            ) {
                CompositionLocalProvider(
                    LocalContentColor provides MaterialTheme.colorScheme.onSurface
                ) {
                    barContent()
                }
            }
        } else {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        enabled = isLayout(PHONE),
                        onClick = { openInstalledPlugins() }
                    ),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 4.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                shape = barShape,
            ) {
                barContent()
            }
        }
    }

    @Composable
    fun Repository(
        modifier: Modifier,
        repository: Repository,
        derivedState: DerivedRepositoryState?,
        onAction: (ExtensionsAction) -> Unit
    ) {
        var deleteDialog by remember { mutableStateOf(false) }

        if (deleteDialog) {
            ActionDialog(
                icon = painterResource(R.drawable.delete_24px),
                title = stringResource(R.string.delete_repository),
                text = stringResource(R.string.delete_repository_plugins),
                dismiss = {
                    deleteDialog = false
                },
                confirm = {
                    onAction(DeleteRepository(repository.uuid))
                    deleteDialog = false
                },
                confirmText = stringResource(R.string.delete),
                dismissText = stringResource(R.string.cancel),
            )
        }

        val clipboard = LocalClipboard.current
        val scope = rememberCoroutineScope()
        val copyTextLabel = stringResource(R.string.repo_copy_label)

        val (backgroundFocusRequester, buttonFocusRequester) = remember { FocusRequester.createRefs() }

        BasePreferenceWidget(
            modifier = modifier
                .focusRequester(backgroundFocusRequester)
                .focusProperties {
                    end = buttonFocusRequester
                },
            title = repository.info.name,
            subcomponent = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    modifier = Modifier
                        .padding(horizontal = PrefsHorizontalPadding)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(
                            MaterialTheme.padding.extraSmall
                        ),
                        modifier = Modifier.defaultMinSize(minHeight = 14.dp)
                    ) {
                        if (derivedState != null) {
                            val badgeShape = RoundedCornerShape(6.dp)
                            val neutralBg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
                            val neutralBorder = BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
                            Surface(
                                color = neutralBg,
                                border = neutralBorder,
                                shape = badgeShape,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .background(Color(0xFF34D399), CircleShape)
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.plugins_downloaded,
                                            derivedState.downloadedAndEnabled
                                        ) + "/${derivedState.total}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (derivedState.downloadedAndDisabled > 0) {
                                Surface(
                                    color = Color(0xFFFBBF24).copy(alpha = 0.14f),
                                    border = BorderStroke(0.5.dp, Color(0xFFFBBF24).copy(alpha = 0.28f)),
                                    shape = badgeShape,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .background(Color(0xFFFBBF24), CircleShape)
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.plugins_disabled,
                                                derivedState.downloadedAndDisabled
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color(0xFFFBBF24),
                                        )
                                    }
                                }
                            }
                        } else if (repository.status == RepositoryStatus.Loading) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.onBackground,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            )
                        } else {
                            Text(
                                text = stringResource(
                                    R.string.plugin_load_fail,
                                    repository.info.name
                                ),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                    Text(
                        text = repository.info.description ?: repository.info.url,
                        modifier = Modifier.secondaryItemAlpha(),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 10,
                    )
                }
            },
            icon = {
                RepositoryIcon(
                    iconUrl = repository.info.iconUrl,
                    painterResource(
                        when {
                            repository.info.url.contains("codeberg") -> R.drawable.codeberg
                            repository.info.url.contains("pastebin") -> R.drawable.pastebin
                            else -> R.drawable.ic_github_logo
                        }
                    )
                )
            },
            onClick = {
                onAction(SelectRepository(repository.uuid))
            },
            onLongClick = {
                val shareableRepoData =
                    "${repository.info.name}$SHAREABLE_REPO_SEPARATOR\n ${repository.info.url}"

                scope.launch {
                    clipboard.setPlainText(
                        label = copyTextLabel,
                        text = shareableRepoData
                    )
                }
            },
            widget = {
                when (val reason = repository.status) {
                    is RepositoryStatus.Failure -> {
                        var errorDialog by remember { mutableStateOf(false) }
                        WhiteIconButton(
                            onClick = {
                                errorDialog = true
                            },
                            modifier = Modifier
                                .focusRequester(buttonFocusRequester)
                                .focusProperties {
                                    start = backgroundFocusRequester
                                })
                        {
                            Icon(
                                painter = painterResource(R.drawable.warning_24px),
                                contentDescription = null
                            )
                        }
                        if (errorDialog) {
                            ErrorDialog(
                                error = reason.cause,
                                tag = stringResource(R.string.error_invalid_data),
                                confirmButton = { modifier ->
                                    WhiteButton(
                                        text = stringResource(R.string.reload_error),
                                        modifier = modifier
                                    ) {
                                        onAction(ReloadRepository(repository.uuid))
                                        errorDialog = false
                                    }
                                    WhiteButton(
                                        text = stringResource(R.string.delete_repository),
                                        modifier = modifier
                                    ) {
                                        errorDialog = false
                                        deleteDialog = true
                                    }
                                },
                                onDismissRequest = {
                                    errorDialog = false
                                })
                        }
                    }

                    RepositoryStatus.Loading, RepositoryStatus.Success -> {
                        WhiteIconButton(
                            onClick = {
                                deleteDialog = true
                            },
                            modifier = Modifier
                                .focusRequester(buttonFocusRequester)
                                .focusProperties {
                                    start = backgroundFocusRequester
                                }
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.delete_24px),
                                contentDescription = null
                            )
                            /*CircularProgressIndicator(
                                modifier = Modifier
                                    .size(IconButtonDefaults.smallContainerSize())
                                    .padding(MaterialTheme.padding.small),
                                color = MaterialTheme.colorScheme.onBackground,
                            )*/
                        }
                    }
                }
            },
        )
    }

    @Composable
    fun DownloadBox(
        text: String,
        color: Color,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        color = color,
                        shape = CircleShape
                    )
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
        }
    }

    @Composable
    fun remapUrl(url: String, size: Dp): String {
        tailrec fun findClosestBase2(target: Int, current: Int = 16, max: Int = 512): Int {
            if (current >= max) return max
            if (current >= target) return current
            return findClosestBase2(target, current * 2, max)
        }

        val pxValue = with(LocalDensity.current) { maxOf(1, size.toPx().roundToInt()) }
        return url.replace(
            "%size%",
            "${findClosestBase2(pxValue, 16, 512)}"
        ).replace(
            "%exact_size%",
            "$pxValue"
        )
    }
}