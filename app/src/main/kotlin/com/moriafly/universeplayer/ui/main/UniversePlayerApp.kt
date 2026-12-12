package com.moriafly.universeplayer.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueue
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.ThemeMode
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.label
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.SongDetails
import com.moriafly.universeplayer.ui.component.library.SongRatingPicker
import com.moriafly.universeplayer.ui.component.library.sortLibrary
import com.moriafly.universeplayer.ui.screen.equalizer.EqualizerViewModel
import com.moriafly.universeplayer.ui.screen.lyricseditor.LyricsEditorScreen
import com.moriafly.universeplayer.ui.screen.lyricseditor.LyricsViewModel
import com.moriafly.universeplayer.ui.screen.player.ExpansionLayer
import com.moriafly.universeplayer.ui.screen.player.MiniPlayer
import com.moriafly.universeplayer.ui.screen.player.MiniPlayerHeight
import com.moriafly.universeplayer.ui.screen.player.PlayerExpansion
import com.moriafly.universeplayer.ui.screen.player.PlayerPanel
import com.moriafly.universeplayer.ui.screen.player.PlayerScreen
import com.moriafly.universeplayer.ui.screen.queuemanager.QueueNameDialog
import com.moriafly.universeplayer.ui.screen.search.SearchScreen
import com.moriafly.universeplayer.ui.screen.settings.BackupRestorePreview
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagConfirmation
import com.moriafly.universeplayer.ui.screen.settings.SettingsScreen
import com.moriafly.universeplayer.ui.screen.settings.playlistSyncSummary
import com.moriafly.universeplayer.ui.screen.smartplaylist.SmartPlaylistEditorScreen
import com.moriafly.universeplayer.ui.screen.trackanalysis.TrackAnalysisSheet
import com.moriafly.universeplayer.ui.screen.tracktags.TrackTagEditorScreen
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.glasmioColorScheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBarWithTrailingItem
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationScrollState
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.scaffold.GlasmioScaffold
import io.github.neoruaa.glasmio.scaffold.collapsedAnchor
import io.github.neoruaa.glasmio.scaffold.glasmioNavigationScrollHint
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioBottomSheetState
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioNavigationScrollState
import io.github.neoruaa.glasmio.ui.CompactBottomControlSize
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioBottomToolbar
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import io.github.neoruaa.glasmio.ui.NavigationBarSurfaceHeight
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

internal enum class Destination(val title: Int, val symbol: SfSymbol, val icon: Int) {
    LIBRARY(R.string.library, SfSymbol.MusicNoteSquareStackFilled, R.drawable.ic_library),
    SEARCH(R.string.search, SfSymbol.Search, R.drawable.ic_search),
    SETTINGS(R.string.settings, SfSymbol.Settings, R.drawable.ic_settings),
}

private val navigationTabs = listOf(Destination.LIBRARY, Destination.SETTINGS)
private val bottomNavigationInset = 20.dp
private val bottomNavigationGap = 8.dp

@Composable
internal fun UniversePlayerApp(
    viewModel: PlayerViewModel,
    equalizerViewModel: EqualizerViewModel,
    lyricsViewModel: LyricsViewModel,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val service by viewModel.service.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    LaunchedEffect(viewModel, equalizerViewModel, lyricsViewModel, service, context) {
        message = null
        val libraryMessages = viewModel.messages.map { event ->
            when (event) {
                is LibraryEvent.Imported -> context.getString(R.string.imported, event.count, event.failed)
                is LibraryEvent.PlaylistImported -> if (event.count == 0 && event.missing > 0) {
                    context.getString(R.string.playlist_no_matches)
                } else {
                    context.getString(R.string.playlist_imported, event.count, event.missing)
                }
                is LibraryEvent.PlaylistExported -> context.getString(R.string.playlist_exported, event.count)
                is LibraryEvent.PlaylistsSynced -> context.playlistSyncSummary(event.report)
                LibraryEvent.PlaylistSyncFolderFailed -> context.getString(R.string.playlist_sync_folder_failed)
                LibraryEvent.BackupExported -> context.getString(R.string.backup_saved)
                LibraryEvent.BackupFailed -> context.getString(R.string.backup_failed)
                LibraryEvent.Failed -> context.getString(R.string.operation_failed)
                LibraryEvent.TagReadFailed -> context.getString(R.string.tag_read_failed)
                LibraryEvent.TagRefreshFailed -> context.getString(R.string.tag_refresh_failed)
                LibraryEvent.TagsSaved -> context.getString(R.string.tags_saved)
            }
        }
        val playbackMessages = service?.state
            ?.map { it.failure }
            ?.distinctUntilChanged()
            ?.filterNotNull()
            ?.map { context.getString(it.label) }
            ?: emptyFlow()
        merge(
            libraryMessages,
            equalizerViewModel.messages.map { context.getString(it.text) },
            lyricsViewModel.messages.map { context.getString(it.text) },
            playbackMessages,
        ).collectLatest { text ->
            message = text
            delay(3_500)
            message = null
        }
    }
    val dark = when (preferences.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val accent = if (dark) Color(0xFFFF4245) else Color(0xFFFF3B30)
    GlasmioTheme(isDark = dark, colorScheme = glasmioColorScheme(dark, accent)) {
        val window = (context as? androidx.activity.ComponentActivity)?.window
        SideEffect {
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
        GlasmioBackdropHost(sampledColor = GlasmioTheme.colors.groupedBackground, modifier = Modifier.fillMaxSize()) {
            when (val state = uiState) {
                PlayerUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    GlasmioProgressIndicator()
                }
                is PlayerUiState.Success -> LibraryApp(
                    state, service, viewModel, preferences, importing, message,
                )
            }
            BackupRestorePreview(viewModel)
            val lyricsEditor by lyricsViewModel.lyricsEditor.collectAsStateWithLifecycle()
            lyricsEditor?.let { editor -> LyricsEditorScreen(editor, service, lyricsViewModel) }
            val editor by viewModel.tagEditor.collectAsStateWithLifecycle()
            editor?.let {
                TrackTagEditorScreen(
                    state = it,
                    onChange = viewModel::changeTag,
                    onCover = viewModel::changeTagCover,
                    onSave = viewModel::saveTags,
                    onDismiss = viewModel::closeTagEditor,
                )
            }
            val analyzedTrack by viewModel.analyzedTrack.collectAsStateWithLifecycle()
            analyzedTrack?.let { TrackAnalysisSheet(it, viewModel, onDismiss = viewModel::closeTrackAnalysis) }
            ReplayGainTagConfirmation(viewModel.replayGainTags)
        }
    }

}

@Composable
private fun LibraryApp(
    state: PlayerUiState.Success,
    service: PlaybackService?,
    viewModel: PlayerViewModel,
    preferences: LibraryPreferences,
    importing: Boolean,
    message: String?,
) {
    val documents = LocalPlayerDocuments.current
    val playerNavigation = rememberPlayerNavigation()
    val destination = playerNavigation.current.destination
    val focusManager = LocalFocusManager.current
    var playerPanel by rememberSaveable { mutableStateOf(PlayerPanel.COVER) }
    var importMenu by rememberSaveable { mutableStateOf(false) }
    var editingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var playlistEditor by remember { mutableStateOf(false) }
    var smartEditor by rememberSaveable { mutableStateOf(false) }
    var editingSmartId by rememberSaveable { mutableStateOf<String?>(null) }
    var initialPlaylistSong by remember { mutableStateOf<UUID?>(null) }
    var deletingPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var selectingPlaylist by remember { mutableStateOf<Song?>(null) }
    var details by remember { mutableStateOf<Song?>(null) }
    var ratingTrackId by rememberSaveable { mutableStateOf<UUID?>(null) }
    var newQueue by remember { mutableStateOf<Pair<List<Song>, Int>?>(null) }
    var namedQueueSong by remember { mutableStateOf<Song?>(null) }
    var creatingQueue by remember { mutableStateOf(false) }
    var creationFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val namedQueues = service?.queueCatalog?.collectAsStateWithLifecycle()?.value?.named.orEmpty()

    val entries = if (service != null) service.queue.collectAsStateWithLifecycle().value else PlaybackQueue()
    val current = entries.current?.song
    val songs = remember(state.songs, preferences.sort, preferences.descending) {
        sortLibrary(state.songs, preferences.sort, preferences.descending)
    }
    val actions = LibraryActions(
        play = { tracks, index, shuffle -> service?.playSongs(tracks, index, shuffle) },
        favorite = { viewModel.toggleFavorite(it.id) },
        rate = { ratingTrackId = it },
        queue = { song, next -> service?.enqueue(song, next) },
        playInNewQueue = if (service != null) { tracks, index ->
            creationFailed = false
            newQueue = tracks to index
        } else null,
        addToSavedQueue = if (namedQueues.isNotEmpty()) { song -> namedQueueSong = song } else null,
        playlist = { selectingPlaylist = it },
        details = { details = it },
        editTags = viewModel::editTags,
        analyze = viewModel::openTrackAnalysis,
    )

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        val viewportWidth = maxWidth
        val inlinePlayer = viewportWidth >= 620.dp && viewportWidth > viewportHeight && current != null
        val canCompact = current != null && !inlinePlayer && viewportWidth >= 300.dp
        val bottomInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Bottom).union(WindowInsets(bottom = bottomNavigationInset))
        val anchorInset = if (inlinePlayer) WindowInsets.navigationBars else bottomInsets
        val bottom = with(LocalDensity.current) { anchorInset.getBottom(this).toDp() }
        val navigationHeight = if (inlinePlayer) 6.dp else NavigationBarSurfaceHeight + bottomNavigationGap
        // Keep the regular mini-player anchor while compacting its visible accessory.
        val collapsedHeight = (bottom + navigationHeight + MiniPlayerHeight).coerceAtMost(viewportHeight / 2)
        val sheet = rememberGlasmioBottomSheetState(
            dismissedBound = collapsedHeight,
            expandedBound = viewportHeight,
            collapsedBound = collapsedHeight,
            initialAnchor = collapsedAnchor,
        )
        val transition = remember(sheet) { PlayerExpansion(sheet) }
        val visible by remember(sheet) { derivedStateOf { sheet.isContentVisible } }
        val fullPlayer = current != null && visible
        LaunchedEffect(current == null, sheet) {
            if (current == null && !sheet.isCollapsed) sheet.collapseSoft()
        }
        val scrollNavigation = canCompact && !fullPlayer
        val navigation = rememberGlasmioNavigationScrollState(
            scrollState = playerNavigation.activeListState,
            enabled = scrollNavigation,
        )
        val expandedProgress = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(current != null) {
            if (current == null) navigation.expand()
        }
        val selectTab: (Destination) -> Unit = { tab ->
            if (tab != destination) {
                focusManager.clearFocus()
            }
            playerNavigation.selectTab(tab)
        }
        val accessory: @Composable (Modifier) -> Unit = { modifier ->
            if (current != null && service != null) {
                MiniPlayer(
                    current,
                    service,
                    compactProgress = if (canCompact) navigation.compactProgress else expandedProgress,
                    transition = transition,
                    modifier = modifier,
                )
            }
        }
        GlasmioScaffold(
            modifier = Modifier.fillMaxSize().then(if (fullPlayer) Modifier.semantics { hideFromAccessibility() } else Modifier),
            contentWindowInsets = WindowInsets.safeDrawing,
            edgeBlur = true,
            bottomBar = {
                val barPadding = if (inlinePlayer) {
                    Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)
                } else {
                    Modifier.windowInsetsPadding(bottomInsets).padding(horizontal = bottomNavigationInset)
                }
                Box(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .then(barPadding),
                ) {
                    if (inlinePlayer) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GlasmioBottomToolbar(Modifier.width(116.dp)) {
                                navigationTabs.forEach { tab -> NavigationIcon(tab, destination, selectTab) }
                            }
                            accessory(Modifier.weight(1f))
                            NavigationIcon(Destination.SEARCH, destination, selectTab)
                        }
                    } else {
                        PlayerBottomNavigation(
                            destination = destination,
                            onSelect = selectTab,
                            onExpand = navigation::expand,
                            compactProgress = if (canCompact) navigation.compactProgress else expandedProgress,
                            transition = transition,
                            miniPlayer = accessory.takeIf { current != null && service != null },
                            modifier = Modifier.glasmioNavigationScrollHint(navigation.scrollHintProgress),
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize()) {
                val bottomInset = padding.calculateBottomPadding()
                val bottom = bottomInset + 16.dp
                PlayerNavigationHost(
                    navigation = playerNavigation,
                    swipeBackEnabled = !fullPlayer,
                    modifier = Modifier.fillMaxSize(),
                ) { route, listState ->
                    val isCurrent = route == playerNavigation.current
                    Box(
                        Modifier.fillMaxSize().playerNavigationScroll(
                            navigation = navigation,
                            listState = listState,
                            enabled = scrollNavigation && isCurrent,
                        ),
                    ) {
                        when (route.destination) {
                            Destination.LIBRARY -> LibraryNavigation(
                                state = state,
                                songs = songs,
                                collection = route.collection,
                                currentId = current?.id,
                                actions = actions,
                                viewModel = viewModel,
                                listState = listState,
                                bottomPadding = bottomInset,
                                onCollection = { playerNavigation.openCollection(it, from = route) },
                                onBack = { playerNavigation.back(from = route) },
                                onImport = { importMenu = true },
                                onNewPlaylist = {
                                    editingPlaylist = null
                                    initialPlaylistSong = null
                                    playlistEditor = true
                                },
                                onNewSmartPlaylist = {
                                    editingSmartId = null
                                    smartEditor = true
                                },
                                onPlaylistEdit = { playlist ->
                                    if (playlist.smartRules != null) {
                                        editingSmartId = playlist.id.toString()
                                        smartEditor = true
                                    } else {
                                        editingPlaylist = playlist
                                        initialPlaylistSong = null
                                        playlistEditor = true
                                    }
                                },
                                onPlaylistDelete = { deletingPlaylist = it },
                            )
                            Destination.SEARCH -> SearchScreen(
                                songs = songs,
                                playlists = state.playlists,
                                currentId = current?.id,
                                actions = actions,
                                listState = listState,
                                bottomPadding = bottomInset,
                                isCurrent = isCurrent,
                            ) { target ->
                                focusManager.clearFocus()
                                playerNavigation.openCollection(target, from = route)
                            }
                            Destination.SETTINGS -> SettingsScreen(
                                page = route.settingsPage,
                                preferences = preferences,
                                viewModel = viewModel,
                                service = service,
                                listState = listState,
                                bottomPadding = bottomInset,
                                onOpen = { playerNavigation.openSettings(it, from = route) },
                                onBack = { playerNavigation.back(from = route) },
                            )
                        }
                    }
                }
                // 在同一个 Scaffold 内容中晚于导航注册，让播放界面优先处理系统返回
                BackHandler(enabled = fullPlayer) {
                    when (playerPanel) {
                        PlayerPanel.COVER -> sheet.collapseSoft()
                        PlayerPanel.LYRICS, PlayerPanel.QUEUE -> playerPanel = PlayerPanel.COVER
                    }
                }
                if (!fullPlayer && (message != null || importing)) {
                    AppNotice(
                        message = message,
                        importing = importing,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom),
                    )
                }
            }
        }

        if (fullPlayer && service != null) {
            ExpansionLayer(transition) {
                PlayerScreen(
                    song = state.songs.firstOrNull { it.id == current.id } ?: current,
                    librarySongs = songs,
                    service = service,
                    viewModel = viewModel,
                    preferences = preferences,
                    panel = playerPanel,
                    onPanelChange = { playerPanel = it },
                    onRateSong = actions.rate,
                    transition = transition,
                    modifier = Modifier.fillMaxSize(),
                )
                if (message != null) {
                    AppNotice(
                        message = message,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                            .padding(top = 24.dp),
                    )
                }
            }
        }
    }

    val ratingSong = ratingTrackId?.let { id -> state.songs.firstOrNull { it.id == id } }
    if (ratingSong != null) {
        SongRatingPicker(
            rating = ratingSong.rating,
            onDismiss = { ratingTrackId = null },
            onSelect = { rating ->
                viewModel.setSongRating(ratingSong.id, rating)
                ratingTrackId = null
            },
        )
    }

    if (importMenu) {
        ChoiceDialog(R.string.import_audio, onDismiss = { importMenu = false }) {
            DialogOption(R.string.open_audio) {
                importMenu = false
                documents.openAudio()
            }
            DialogOption(R.string.import_folder) {
                importMenu = false
                documents.openFolder()
            }
            DialogOption(R.string.scan_device) {
                importMenu = false
                documents.scanDevice()
            }
        }
    }

    if (playlistEditor) {
        PlaylistEditor(editingPlaylist, onDismiss = { playlistEditor = false }) { name ->
            viewModel.savePlaylist(name, editingPlaylist, initialPlaylistSong)
            playlistEditor = false
        }
    }

    if (smartEditor) {
        val existing = state.playlists.firstOrNull { it.id.toString() == editingSmartId }
        if (editingSmartId == null || existing != null) {
            SmartPlaylistEditorScreen(
                playlist = existing,
                viewModel = viewModel,
                onDismiss = { smartEditor = false },
                onSaved = { id ->
                    smartEditor = false
                    playerNavigation.openCollection("playlists:$id")
                },
            )
        }
    }

    deletingPlaylist?.let { playlist ->
        GlasmioAlertDialog(
            onDismissRequest = { deletingPlaylist = null },
            title = stringResource(R.string.delete_playlist),
            message = stringResource(R.string.delete_playlist_prompt, playlist.name),
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), { deletingPlaylist = null }, GlasmioAlertButtonRole.Cancel),
                GlasmioAlertButtonSpec(
                    stringResource(R.string.delete_playlist), {
                        viewModel.deletePlaylist(playlist)
                        deletingPlaylist = null
                        playerNavigation.openCollection("playlists")
                    },
                    GlasmioAlertButtonRole.Destructive,
                ),
            ),
        )
    }

    selectingPlaylist?.let { song ->
        ChoiceDialog(R.string.add_to_playlist, onDismiss = { selectingPlaylist = null }) {
            items(state.playlists.filter { it.smartRules == null }, key = { it.id }) { playlist ->
                GlasmioButton({
                    viewModel.addToPlaylist(playlist, song.id)
                    selectingPlaylist = null
                }, modifier = Modifier.fillMaxWidth()) { PlayerText(playlist.name) }
            }
            DialogOption(R.string.new_playlist) {
                selectingPlaylist = null
                editingPlaylist = null
                initialPlaylistSong = song.id
                playlistEditor = true
            }
        }
    }

    if (service != null) {
        newQueue?.let { (tracks, index) ->
            QueueNameDialog(
                title = R.string.play_in_new_queue,
                working = creatingQueue,
                failed = creationFailed,
                onDismiss = { if (!creatingQueue) newQueue = null },
            ) { name ->
                creatingQueue = true
                scope.launch {
                    creationFailed = !service.playInNewQueue(name, tracks, index)
                    creatingQueue = false
                    if (!creationFailed) newQueue = null
                }
            }
        }
        namedQueueSong?.let { song ->
            ChoiceDialog(R.string.add_to_saved_queue, onDismiss = { namedQueueSong = null }) {
                items(namedQueues, key = { it.id.toString() }) { queue ->
                    GlasmioListRow(
                        title = queue.name,
                        showDisclosure = false,
                        onClick = {
                            service.addToSavedQueue(queue.id, song)
                            namedQueueSong = null
                        },
                    )
                }
            }
        }
    }

    details?.let { song -> SongDetails(song, viewModel) { details = null } }
}

@Composable
private fun AppNotice(message: String?, modifier: Modifier = Modifier, importing: Boolean = false) {
    GlassSurface(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = GlassSurfaceStyle.Navigation,
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (importing) GlasmioProgressIndicator(size = 16.dp)
            PlayerText(message ?: stringResource(R.string.importing))
        }
    }
}

@Composable
private fun Modifier.playerNavigationScroll(
    navigation: GlasmioNavigationScrollState,
    listState: LazyListState,
    enabled: Boolean,
): Modifier {
    val revealDistance = with(LocalDensity.current) { 72.dp.toPx() }
    val reveal = remember(navigation, listState, enabled, revealDistance) {
        object : NestedScrollConnection {
            private var distance = 0f

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && navigation.isCompact) {
                    distance = (distance + consumed.y).coerceAtLeast(0f)
                    if (distance >= revealDistance) {
                        navigation.expand()
                        distance = 0f
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                distance = 0f
                return Velocity.Zero
            }
        }
    }
    return if (enabled) nestedScroll(reveal).nestedScroll(navigation.nestedScrollConnection) else this
}

@Composable
private fun PlayerBottomNavigation(
    destination: Destination,
    onSelect: (Destination) -> Unit,
    onExpand: () -> Unit,
    compactProgress: State<Float>,
    transition: PlayerExpansion,
    miniPlayer: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val tabs = navigationTabs.map { GlasmioTabItem(it, stringResource(it.title), it.symbol) }
    val search = GlasmioTabItem(Destination.SEARCH, stringResource(R.string.search), Destination.SEARCH.symbol)
    val selectedLabel = stringResource(destination.title)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var selectedBounds by remember(destination) { mutableStateOf<Rect?>(null) }
    Layout(
        modifier = modifier.fillMaxWidth().onGloballyPositioned { origin = it.positionInWindow() },
        content = {
            GlasmioNavigationBarWithTrailingItem(
                items = tabs,
                trailingItem = search,
                selectedKey = destination,
                onSelected = onSelect,
                onReselect = onSelect,
                onExpand = onExpand,
                compactProgress = compactProgress,
                modifier = Modifier.graphicsLayer {
                    translationY = (size.height + (bottomNavigationInset + bottomNavigationGap).toPx()) * transition.sheet.progress
                },
                onItemBoundsChanged = { tab, bounds ->
                    if (tab == destination && tab != Destination.SEARCH && compactProgress.value <= 0f) {
                        selectedBounds = bounds
                    }
                },
            )
            // Glasmio draws the expanded selected tab separately from its accessibility label.
            Box(Modifier.semantics {
                contentDescription = selectedLabel
                selected = true
                role = Role.Tab
                onClick {
                    onSelect(destination)
                    true
                }
            })
            miniPlayer?.invoke(Modifier)
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val navigation = measurables.first().measure(Constraints.fixedWidth(width))
        val progress = compactProgress.value.coerceIn(0f, 1f)
        val compactSize = CompactBottomControlSize.roundToPx()
        val gap = bottomNavigationGap.roundToPx()
        val side = (navigation.height + compactSize) / 2 + 14.dp.roundToPx()
        val playerInset = lerp(0, side, progress)
        val player = measurables.getOrNull(2)?.measure(Constraints.fixedWidth((width - 2 * playerInset).coerceAtLeast(1)))
        val playerTopFromBottom = player?.let {
            lerp(navigation.height + gap + it.height, (navigation.height + it.height) / 2, progress)
        } ?: 0
        val height = maxOf(navigation.height, playerTopFromBottom)
        val tab = selectedBounds?.takeIf { progress == 0f && !it.isEmpty }
        val tabLabel = tab?.let {
            measurables[1].measure(Constraints.fixed(it.width.roundToInt(), it.height.roundToInt()))
        }
        layout(width, height) {
            navigation.placeRelative(0, height - navigation.height)
            if (tab != null && tabLabel != null) {
                val start = tab.topLeft - origin
                tabLabel.place(start.x.roundToInt(), start.y.roundToInt())
            }
            player?.placeRelative(playerInset, height - playerTopFromBottom)
        }
    }
}

@Composable
private fun NavigationIcon(tab: Destination, selectedTab: Destination, onSelect: (Destination) -> Unit) {
    val colors = GlasmioTheme.colors
    PlayerIcon(
        tab.icon, tab.title, { onSelect(tab) },
        modifier = Modifier.semantics { selected = tab == selectedTab },
        tint = if (tab == selectedTab) colors.accent else colors.secondaryContent,
        size = 46.dp,
    )
}

@Composable
private fun PlaylistEditor(playlist: Playlist?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(playlist?.name.orEmpty()) }
    GlasmioAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(if (playlist == null) R.string.new_playlist else R.string.rename),
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), onDismiss, GlasmioAlertButtonRole.Cancel),
            GlasmioAlertButtonSpec(stringResource(R.string.save), { onConfirm(name.trim()) }, enabled = name.isNotBlank()),
        ),
    ) {
        GlasmioTextField(name, { name = it }, placeholder = stringResource(R.string.name))
    }
}
