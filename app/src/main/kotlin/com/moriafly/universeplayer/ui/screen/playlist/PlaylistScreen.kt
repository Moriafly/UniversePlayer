package com.moriafly.universeplayer.ui.screen.playlist

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.library.CollectionLink
import com.moriafly.universeplayer.ui.component.library.CollectionLinksPage
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.SongCollectionPage
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import java.util.UUID

@Composable
internal fun PlaylistScreen(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    playlists: List<Playlist>,
    entries: List<PlaylistEntry>,
    selection: String,
    viewModel: PlayerViewModel,
    onOpen: (String) -> Unit,
    onNewPlaylist: () -> Unit,
    onNewSmartPlaylist: () -> Unit,
    onPlaylistEdit: (Playlist) -> Unit,
    onPlaylistDelete: (Playlist) -> Unit,
) {
    val documents = LocalPlayerDocuments.current
    if (selection.isBlank()) {
        val links = remember(playlists) {
            playlists.map { CollectionLink(it.id.toString(), it.name, smart = it.smartRules != null) }
        }
        CollectionLinksPage(stringResource(R.string.playlists), links, "music.note.list", listState, bottomPadding, onBack, onOpen) {
            GlasmioButton(onClick = documents::openPlaylist) { PlayerText(stringResource(R.string.import_playlist)) }
            PlaylistCreationMenu(onNewPlaylist, onNewSmartPlaylist)
        }
    } else {
        val playlist = playlists.firstOrNull { it.id.toString() == selection }
        val rules = playlist?.smartRules
        val tracks = if (rules != null) {
            remember(viewModel, rules) { viewModel.observeSmartPlaylist(rules) }
                .collectAsStateWithLifecycle(initialValue = null).value
        } else remember(playlist?.id, entries, songs) {
            val byId = songs.associateBy(Song::id)
            entries.filter { it.playlistId == playlist?.id }.mapNotNull { byId[it.trackId] }
        }
        val manual = playlist?.takeIf { rules == null }
        SongCollectionPage(
            title = playlist?.name ?: stringResource(R.string.playlists),
            songs = tracks,
            currentId = currentId,
            libraryActions = actions,
            listState = listState,
            bottomPadding = bottomPadding,
            onBack = onBack,
            showArtwork = true,
            emptyLabel = if (rules == null) R.string.empty_collection else R.string.smart_playlist_empty,
            remove = manual?.let { owning -> { song -> viewModel.removeFromPlaylist(owning, song.id) } },
            move = manual?.let { owning -> { song, offset -> viewModel.movePlaylistEntry(owning, song.id, offset) } },
        ) {
            if (playlist != null) {
                OptionsMenu(3) { close ->
                    MenuAction(if (rules == null) R.string.rename else R.string.edit_smart_playlist, close) { onPlaylistEdit(playlist) }
                    MenuAction(R.string.export_playlist, close) { documents.exportPlaylist(playlist) }
                    MenuAction(R.string.delete_playlist, close) { onPlaylistDelete(playlist) }
                }
            }
        }
    }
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
