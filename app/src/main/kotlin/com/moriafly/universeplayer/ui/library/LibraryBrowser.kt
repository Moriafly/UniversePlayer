package com.moriafly.universeplayer.ui.library

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.SongRow
import com.moriafly.universeplayer.ui.component.playbackTime
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerUiState
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioPinnedListPage
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import io.github.neoruaa.glasmio.ui.GlasmioTopBar
import io.github.neoruaa.glasmio.ui.GlasmioTopBarStyle
import java.util.UUID

internal class LibraryActions(
    val play: (List<Song>, Int, Boolean) -> Unit,
    val favorite: (Song) -> Unit,
    val queue: (Song, Boolean) -> Unit,
    val playInNewQueue: ((List<Song>, Int) -> Unit)?,
    val addToSavedQueue: ((Song) -> Unit)?,
    val playlist: (Song) -> Unit,
    val details: (Song) -> Unit,
    val editTags: (Song) -> Unit,
)

private enum class Category(val key: String, val title: Int, val symbol: String) {
    SONGS("songs", R.string.songs, "music.note"),
    ALBUMS("albums", R.string.albums, "music.note"),
    ARTISTS("artists", R.string.artists, "person.fill"),
    PLAYLISTS("playlists", R.string.playlists, "music.note.list"),
    FAVORITES("favorites", R.string.favorites, "heart"),
    HISTORY("history", R.string.history, "clock"),
    LISTENING("listening", R.string.listening_stats, "clock"),
    MOST_PLAYED("most-played", R.string.most_played, "music.note"),
    GENRES("genres", R.string.genres, "square.stack.fill"),
    FOLDERS("folders", R.string.folders, "folder"),
}

private data class CollectionLink(
    val id: String,
    val title: String,
    val cover: Song? = null,
    val smart: Boolean = false,
)

internal fun sortLibrary(songs: List<Song>, sort: SongSort, descending: Boolean): List<Song> {
    val order = when (sort) {
        SongSort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::title)
        SongSort.ARTIST -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::artist)
        SongSort.ALBUM -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::album)
        SongSort.ADDED -> compareBy(Song::addedAtEpochMillis)
        SongSort.DURATION -> compareBy(Song::durationMillis)
    }.thenBy(String.CASE_INSENSITIVE_ORDER, Song::title).thenBy(Song::id)
    return songs.sortedWith(if (descending) order.reversed() else order)
}

@Composable
internal fun LibraryBrowser(
    state: PlayerUiState.Success,
    songs: List<Song>,
    collection: String?,
    currentId: UUID?,
    actions: LibraryActions,
    viewModel: PlayerViewModel,
    listState: LazyListState,
    pageInsets: PaddingValues,
    onCollection: (String?) -> Unit,
    onImport: () -> Unit,
    onNewPlaylist: () -> Unit,
    onNewSmartPlaylist: () -> Unit,
    onPlaylistEdit: (Playlist) -> Unit,
    onPlaylistDelete: (Playlist) -> Unit,
) {
    val category = Category.entries.firstOrNull { it.key == collection?.substringBefore(':') }
    val detail = collection?.substringAfter(':', "").orEmpty()
    val bottomPadding = pageInsets.calculateBottomPadding()
    when (category) {
        null -> LibraryHome(
            songs = songs,
            listState = listState,
            bottomPadding = bottomPadding,
            onCollection = onCollection,
            onImport = onImport,
            onPlay = actions.play,
        )
        Category.SONGS -> LibrarySongs(
            songs = songs,
            currentId = currentId,
            actions = actions,
            viewModel = viewModel,
            listState = listState,
            bottomPadding = bottomPadding,
            onBack = { onCollection(null) },
            onImport = onImport,
        )
        Category.LISTENING -> Box(Modifier.fillMaxSize().padding(top = pageInsets.calculateTopPadding())) {
            ListeningStatistics(
                detail = detail,
                viewModel = viewModel,
                listState = listState,
                bottomPadding = bottomPadding + 16.dp,
                songs = songs,
                onPlay = { actions.play(listOf(it), 0, false) },
                onOpenDetail = { onCollection("${category.key}:$it") },
                onBack = { onCollection(category.key.takeIf { detail.isNotBlank() }) },
            )
        }
        else -> {
            val documents = LocalPlayerDocuments.current
            val playlist = if (category == Category.PLAYLISTS) state.playlists.firstOrNull { it.id.toString() == detail } else null
            val albumGroups = remember(songs) { songs.filter { it.albumId != null }.groupBy { it.albumId.toString() } }
            val artistGroups = remember(songs) { songs.groupBy(Song::artist) }
            val folderGroups = remember(songs) { songs.groupBy(Song::folder) }
            val artist = detail.takeIf { it != "?" }.orEmpty()
            val folder = detail.takeIf { it != "?" }.orEmpty()
            val genre = if (category == Category.GENRES) state.genres.firstOrNull { it.id.toString() == detail } else null
            val genreSongs = if (genre != null) {
                val tracks by remember(genre.id) { viewModel.observeGenre(genre.id) }.collectAsStateWithLifecycle(emptyList())
                remember(songs, tracks) {
                    val ids = tracks.mapTo(mutableSetOf()) { it.id }
                    songs.filter { it.id in ids }
                }
            } else emptyList()
            val title = when {
                detail.isBlank() -> stringResource(category.title)
                playlist != null -> playlist.name
                genre != null -> genre.name
                category == Category.ALBUMS -> albumGroups[detail]?.firstOrNull()?.album.orEmpty()
                category == Category.ARTISTS -> artist.ifBlank { stringResource(R.string.unknown_artist) }
                category == Category.FOLDERS -> folder.ifBlank { stringResource(R.string.unknown_folder) }
                else -> stringResource(category.title)
            }
            val unknownArtist = stringResource(R.string.unknown_artist)
            val unknownFolder = stringResource(R.string.unknown_folder)
            val links = if (detail.isBlank()) when (category) {
                Category.ALBUMS -> albumGroups.map { (id, album) -> CollectionLink(id, album.first().album, album.first()) }
                Category.ARTISTS -> artistGroups.map { (name, _) -> CollectionLink(name.ifBlank { "?" }, name.ifBlank { unknownArtist }) }
                Category.PLAYLISTS -> state.playlists.map { CollectionLink(it.id.toString(), it.name, smart = it.smartRules != null) }
                Category.GENRES -> state.genres.map { CollectionLink(it.id.toString(), it.name) }
                Category.FOLDERS -> folderGroups.map { (name, _) -> CollectionLink(name.ifBlank { "?" }, name.ifBlank { unknownFolder }) }
                else -> null
            }?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, CollectionLink::title)) else null

            val smartRules = playlist?.smartRules
            val smartSongs = if (smartRules != null) {
                val flow = remember(viewModel, smartRules) { viewModel.observeSmartPlaylist(smartRules) }
                flow.collectAsStateWithLifecycle(initialValue = null).value
            } else null
            val manualPlaylist = playlist?.takeIf { it.smartRules == null }

            val displayedSongs = when (category) {
                Category.FAVORITES -> songs.filter(Song::isFavorite)
                Category.HISTORY -> songs.filter { it.lastPlayedAtEpochMillis > 0 }.sortedByDescending(Song::lastPlayedAtEpochMillis)
                Category.MOST_PLAYED -> songs.filter { it.playCount > 0 }.sortedWith(
                    compareByDescending(Song::playCount).thenByDescending(Song::lastPlayedAtEpochMillis),
                )
                Category.ALBUMS -> albumGroups[detail].orEmpty().sortedWith(compareBy(Song::discNumber, Song::trackNumber, Song::title))
                Category.ARTISTS -> artistGroups[artist].orEmpty()
                Category.FOLDERS -> folderGroups[folder].orEmpty()
                Category.GENRES -> genreSongs
                Category.PLAYLISTS -> if (smartRules != null) {
                    smartSongs.orEmpty()
                } else {
                    val byId = songs.associateBy(Song::id)
                    state.playlistEntries.filter { it.playlistId == playlist?.id }.mapNotNull { byId[it.trackId] }
                }
                Category.SONGS, Category.LISTENING -> emptyList()
            }

            val showCover = detail.isNotBlank() && displayedSongs.isNotEmpty()
            Column(
                Modifier.fillMaxSize()
                    .padding(top = pageInsets.calculateTopPadding())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                PageTitle(
                    title = if (showCover) "" else title,
                    onBack = { onCollection(if (detail.isBlank()) null else category.key) },
                    action = {
                        when {
                            playlist != null -> OptionsMenu(3) { close ->
                                MenuAction(if (smartRules == null) R.string.rename else R.string.edit_smart_playlist, close) {
                                    onPlaylistEdit(playlist)
                                }
                                MenuAction(R.string.export_playlist, close) { documents.exportPlaylist(playlist) }
                                MenuAction(R.string.delete_playlist, close) { onPlaylistDelete(playlist) }
                            }
                            category == Category.PLAYLISTS -> Row(verticalAlignment = Alignment.CenterVertically) {
                                GlasmioButton(onClick = documents::openPlaylist) { PlayerText(stringResource(R.string.import_playlist)) }
                                PlaylistCreationMenu(onNewPlaylist, onNewSmartPlaylist)
                            }
                        }
                    },
                )
                androidx.compose.runtime.key(collection) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        state = listState,
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = bottomPadding + 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (links != null) {
                            if (links.isEmpty()) item { EmptyCollection() }
                            items(links, key = { it.id }) { link ->
                                CollectionRow(link.title, category.symbol, link.cover, smart = link.smart) {
                                    onCollection("${category.key}:${link.id}")
                                }
                            }
                        } else {
                            if (smartRules != null && smartSongs == null) {
                                item { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                    GlasmioProgressIndicator()
                                } }
                            } else if (displayedSongs.isEmpty()) {
                                item { EmptyCollection(if (smartRules != null) R.string.smart_playlist_empty else R.string.empty_collection) }
                            } else {
                                item {
                                    if (showCover) {
                                        Column(
                                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Cover(displayedSongs.first(), Modifier.size(160.dp), radius = 18.dp)
                                            PlayerText(title, style = GlasmioTheme.typography.headlineSmall,
                                                fontWeight = FontWeight.SemiBold)
                                            PlayerText(pluralStringResource(R.plurals.song_count, displayedSongs.size, displayedSongs.size),
                                                color = GlasmioTheme.colors.secondaryContent,
                                                style = GlasmioTheme.typography.bodyMedium)
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        GlasmioButton({ actions.play(displayedSongs, 0, false) }, Modifier.weight(1f)) {
                                            PlayerText(stringResource(R.string.play))
                                        }
                                        GlasmioButton({
                                            actions.play(displayedSongs, displayedSongs.indices.random(), true)
                                        }, Modifier.weight(1f)) { PlayerText(stringResource(R.string.shuffle)) }
                                    }
                                }
                                songItems(
                                    displayedSongs, currentId, actions,
                                    remove = manualPlaylist?.let { owning -> { song -> viewModel.removeFromPlaylist(owning, song.id) } },
                                    move = manualPlaylist?.let { owning ->
                                        { song, offset -> viewModel.movePlaylistEntry(owning, song.id, offset) }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryHome(
    songs: List<Song>,
    listState: LazyListState,
    bottomPadding: Dp,
    onCollection: (String) -> Unit,
    onImport: () -> Unit,
    onPlay: (List<Song>, Int, Boolean) -> Unit,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val recentSongs = remember(songs) { songs.sortedByDescending(Song::addedAtEpochMillis).take(10) }
    GlasmioPinnedListPage(
        title = stringResource(R.string.library),
        listState = listState,
        bottomPadding = bottomPadding,
        horizontalContentPadding = 0.dp,
        largeTitleHorizontalPadding = IosPageHorizontalPadding,
        verticalArrangement = Arrangement.Top,
        actions = {
            GlasmioIconButton(onClick = onImport) {
                SfIcon("plus", stringResource(R.string.import_audio))
            }
        },
    ) {
        if (songs.isEmpty()) {
            item(key = "empty_library") {
                GlassSurface(
                    modifier = Modifier.padding(horizontal = IosPageHorizontalPadding),
                    shape = RoundedCornerShape(24.dp),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        PlayerText(stringResource(R.string.empty_library), style = GlasmioTheme.typography.headlineSmall)
                        GlasmioButton(onImport) { PlayerText(stringResource(R.string.import_audio)) }
                    }
                }
            }
        }
        items(Category.entries, key = { it.key }) { category ->
            GlasmioListRow(
                title = stringResource(category.title),
                systemName = category.symbol,
                onClick = { onCollection(category.key) },
            )
        }
        if (recentSongs.isNotEmpty()) {
            recentlyAdded(recentSongs, landscape) { index -> onPlay(recentSongs, index, false) }
        }
    }
}

private fun LazyListScope.recentlyAdded(songs: List<Song>, landscape: Boolean, onPlay: (Int) -> Unit) {
    item(key = "recently_added_title") {
        PlayerText(
            text = stringResource(R.string.recently_added),
            modifier = Modifier.padding(horizontal = IosPageHorizontalPadding).padding(top = 22.dp, bottom = 8.dp),
            style = GlasmioTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }

    if (landscape) {
        item(key = "recently_added_carousel") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = IosPageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                    RecentSongCard(song, onClick = { onPlay(index) }, modifier = Modifier.width(144.dp))
                }
            }
        }
    } else {
        val columns = 2
        itemsIndexed(songs.chunked(columns), key = { _, row -> row.first().id }) { rowIndex, row ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = IosPageHorizontalPadding, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEachIndexed { columnIndex, song ->
                    RecentSongCard(
                        song = song,
                        onClick = { onPlay(rowIndex * columns + columnIndex) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun RecentSongCard(song: Song, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.clickable(role = Role.Button, onClick = onClick)) {
        Cover(song, Modifier.fillMaxWidth().aspectRatio(1f), pixels = 480)
        PlayerText(
            text = song.title,
            modifier = Modifier.padding(top = 6.dp),
            style = GlasmioTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (song.artist.isNotBlank()) {
            PlayerText(
                text = song.artist,
                style = GlasmioTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun PageTitle(title: String, onBack: (() -> Unit)? = null, action: @Composable () -> Unit = {}) {
    val navigation: (@Composable () -> Unit)? = onBack?.let { back ->
        @Composable { PlayerIcon(R.drawable.ic_back, R.string.back, back) }
    }
    GlasmioTopBar(
        title = title,
        style = if (onBack == null) GlasmioTopBarStyle.LargeTitle else GlasmioTopBarStyle.Default,
        navigation = navigation,
        actions = { action() },
    )
}

@Composable
private fun CollectionRow(title: String, symbol: String, cover: Song?, smart: Boolean = false, onOpen: () -> Unit) {
    val artwork: (@Composable () -> Unit)? = if (cover != null && !smart) {
        { Cover(cover, Modifier.size(44.dp), pixels = 144, radius = 8.dp) }
    } else null
    GlasmioListRow(
        title = title,
        subtitle = if (smart) stringResource(R.string.smart_playlist) else null,
        systemName = when {
            smart -> "wand.and.stars"
            artwork != null -> null
            else -> symbol
        },
        leading = artwork,
        onClick = onOpen,
    )
}

@Composable
private fun PlaylistCreationMenu(onNewPlaylist: () -> Unit, onNewSmartPlaylist: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    GlasmioMenu(
        expanded = open,
        onExpandedChange = { open = it },
        itemCount = 2,
        anchor = { expand -> PlayerIcon(R.drawable.ic_add, R.string.new_playlist, expand) },
        content = { _, close ->
            MenuAction(R.string.new_playlist, close, onNewPlaylist)
            MenuAction(R.string.new_smart_playlist, close, onNewSmartPlaylist)
        },
    )
}

@Composable
private fun EmptyCollection(label: Int = R.string.empty_collection) {
    PlayerText(stringResource(label), color = GlasmioTheme.colors.secondaryContent,
        modifier = Modifier.padding(vertical = 18.dp))
}

internal fun LazyListScope.songItems(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    remove: ((Song) -> Unit)? = null,
    move: ((Song, Int) -> Unit)? = null,
    plainOptions: Boolean = false,
) {
    itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
        SongRow(song, { actions.play(songs, index, false) }, song.id == currentId) {
            val extraQueueActions = listOfNotNull(actions.playInNewQueue, actions.addToSavedQueue).size
            OptionsMenu(
                itemCount = 6 + extraQueueActions + (if (remove == null) 0 else 1) +
                    (if (move != null && index > 0) 1 else 0) + (if (move != null && index < songs.lastIndex) 1 else 0),
                plainAnchor = plainOptions,
            ) { close ->
                MenuAction(if (song.isFavorite) R.string.unfavorite else R.string.favorite, close) { actions.favorite(song) }
                MenuAction(R.string.play_next, close) { actions.queue(song, true) }
                MenuAction(R.string.play_later, close) { actions.queue(song, false) }
                actions.playInNewQueue?.let { play ->
                    MenuAction(R.string.play_in_new_queue, close) { play(songs, index) }
                }
                actions.addToSavedQueue?.let { add ->
                    MenuAction(R.string.add_to_saved_queue, close) { add(song) }
                }
                MenuAction(R.string.add_to_playlist, close) { actions.playlist(song) }
                if (move != null && index > 0) MenuAction(R.string.move_up, close) { move(song, -1) }
                if (move != null && index < songs.lastIndex) MenuAction(R.string.move_down, close) { move(song, 1) }
                if (remove != null) MenuAction(R.string.remove_from_playlist, close) { remove(song) }
                MenuAction(R.string.edit_tags, close) { actions.editTags(song) }
                MenuAction(R.string.details, close) { actions.details(song) }
            }
        }
    }
}

@Composable
internal fun SearchLibrary(
    songs: List<Song>,
    playlists: List<Playlist>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onCollection: (String) -> Unit,
) {
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val search = query.text.trim()
    val matches = remember(search, songs) {
        if (search.isBlank()) emptyList()
        else songs.filter { it.matchesLibrarySearch(search) }
    }
    val matchingLists = remember(search, playlists) {
        if (search.isBlank()) emptyList() else playlists.filter { it.name.contains(search, true) }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item { PageTitle(stringResource(R.string.search)) }
        item {
            GlasmioSearchBar(
                query = query,
                onQueryChange = { query = it },
                active = searching,
                onActiveChange = { searching = it },
                onClose = {
                    query = TextFieldValue()
                    searching = false
                },
                placeholder = stringResource(R.string.search_hint),
                closeContentDescription = stringResource(R.string.close),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
        }
        items(matchingLists, key = { it.id }) { list ->
            CollectionRow(list.name, "music.note.list", null, smart = list.smartRules != null) { onCollection("playlists:${list.id}") }
        }
        songItems(matches, currentId, actions)
        if (search.isNotBlank() && matches.isEmpty() && matchingLists.isEmpty()) {
            item { PlayerText(stringResource(R.string.no_results), modifier = Modifier.padding(vertical = 18.dp)) }
        }
    }
}

internal fun Song.matchesLibrarySearch(query: String): Boolean =
    title.contains(query, ignoreCase = true) || artist.contains(query, ignoreCase = true) ||
        album.contains(query, ignoreCase = true)

@Composable
internal fun SongDetails(song: Song, viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val track by produceState<Track?>(null, song.id) { value = viewModel.songDetails(song.id) }
    GlasmioAlertDialog(
        onDismissRequest = onDismiss,
        title = song.title,
        buttons = listOf(GlasmioAlertButtonSpec(stringResource(R.string.close), onDismiss)),
    ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (song.artist.isNotBlank()) PlayerText(song.artist)
                if (song.album.isNotBlank()) PlayerText(song.album)
                if (song.folder.isNotBlank()) PlayerText(song.folder)
                if (song.durationMillis > 0) PlayerText(playbackTime(song.durationMillis))
                track?.let {
                    if (it.sampleRateHz > 0) PlayerText(stringResource(R.string.playback_sample_rate, it.sampleRateHz))
                    if (it.channelCount > 0) PlayerText(stringResource(R.string.playback_channels, it.channelCount))
                }
            }
    }
}
