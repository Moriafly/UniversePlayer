package com.moriafly.universeplayer.ui.main

import android.net.Uri
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.screen.album.AlbumScreen
import com.moriafly.universeplayer.ui.screen.artist.ArtistScreen
import com.moriafly.universeplayer.ui.screen.duplicates.DuplicateSongsScreen
import com.moriafly.universeplayer.ui.screen.folder.FolderScreen
import com.moriafly.universeplayer.ui.screen.genre.GenreScreen
import com.moriafly.universeplayer.ui.screen.playlist.PlaylistScreen
import com.moriafly.universeplayer.ui.screen.riplogs.AlbumRipLogsScreen
import com.moriafly.universeplayer.ui.screen.favorites.FavoritesScreen
import com.moriafly.universeplayer.ui.screen.history.HistoryScreen
import com.moriafly.universeplayer.ui.screen.mostplayed.MostPlayedScreen
import com.moriafly.universeplayer.ui.screen.library.LibraryCategory
import com.moriafly.universeplayer.ui.screen.library.LibraryScreen
import com.moriafly.universeplayer.ui.screen.listening.ListeningStatisticsScreen
import com.moriafly.universeplayer.ui.screen.songs.SongsScreen
import java.util.UUID

private const val RipLogsSegment = ":rip-logs"
private const val RipLogDocumentSegment = "$RipLogsSegment:"

internal fun parentLibraryCollection(collection: String?): String? = when {
    collection == null -> null
    collection.startsWith("${LibraryCategory.ALBUMS.key}:") && RipLogDocumentSegment in collection ->
        collection.substringBefore(RipLogDocumentSegment) + RipLogsSegment
    collection.startsWith("${LibraryCategory.ALBUMS.key}:") && collection.endsWith(RipLogsSegment) ->
        collection.removeSuffix(RipLogsSegment)
    else -> collection.substringBefore(':').takeIf { it != collection }
}

@Composable
internal fun LibraryNavigation(
    state: PlayerUiState.Success,
    songs: List<Song>,
    collection: String?,
    currentId: UUID?,
    actions: LibraryActions,
    viewModel: PlayerViewModel,
    listState: LazyListState,
    bottomPadding: Dp,
    onCollection: (String?) -> Unit,
    onImport: () -> Unit,
    onNewPlaylist: () -> Unit,
    onNewSmartPlaylist: () -> Unit,
    onPlaylistEdit: (Playlist) -> Unit,
    onPlaylistDelete: (Playlist) -> Unit,
) {
    val category = LibraryCategory.entries.firstOrNull { it.key == collection?.substringBefore(':') }
    val detail = collection?.substringAfter(':', "").orEmpty()
    val onBack = { onCollection(parentLibraryCollection(collection)) }
    when (category) {
        null -> LibraryScreen(
            songs = songs,
            listState = listState,
            bottomPadding = bottomPadding,
            onCollection = onCollection,
            onImport = onImport,
            onPlay = actions.play,
        )
        LibraryCategory.SONGS -> SongsScreen(
            songs = songs,
            currentId = currentId,
            actions = actions,
            viewModel = viewModel,
            listState = listState,
            bottomPadding = bottomPadding,
            onBack = { onCollection(null) },
            onImport = onImport,
        )
        LibraryCategory.LISTENING -> ListeningStatisticsScreen(
            detail = detail,
            viewModel = viewModel,
            listState = listState,
            bottomPadding = bottomPadding,
            songs = songs,
            onPlay = { actions.play(listOf(it), 0, false) },
            onOpenDetail = { onCollection("${category.key}:$it") },
            onBack = { onCollection(category.key.takeIf { detail.isNotBlank() }) },
        )
        LibraryCategory.ALBUMS -> {
            val selected = detail.substringBefore(RipLogsSegment)
            val logAlbum = if (detail == selected) null else songs.firstOrNull { it.albumId?.toString() == selected }
            val logAlbumId = logAlbum?.albumId
            if (logAlbumId != null) {
                val source = detail.substringAfter(RipLogDocumentSegment, "").takeIf(String::isNotEmpty)?.let(Uri::decode)
                AlbumRipLogsScreen(logAlbumId, logAlbum.album, source, listState, bottomPadding, onBack, onOpen = { uri ->
                    onCollection("${category.key}:$logAlbumId$RipLogDocumentSegment${Uri.encode(uri)}")
                })
            } else {
                AlbumScreen(
                    songs, currentId, actions, listState, bottomPadding, onBack, selected,
                    onOpenRipLogs = { onCollection("${category.key}:${it}$RipLogsSegment") },
                    onOpen = { onCollection("${category.key}:$it") },
                )
            }
        }
        LibraryCategory.ARTISTS -> ArtistScreen(songs, currentId, actions, listState, bottomPadding, onBack, detail) {
            onCollection("${category.key}:$it")
        }
        LibraryCategory.FOLDERS -> FolderScreen(songs, currentId, actions, listState, bottomPadding, onBack, detail) {
            onCollection("${category.key}:$it")
        }
        LibraryCategory.GENRES -> GenreScreen(songs, currentId, actions, listState, bottomPadding, onBack, state.genres, detail, viewModel) {
            onCollection("${category.key}:$it")
        }
        LibraryCategory.PLAYLISTS -> PlaylistScreen(
            songs = songs,
            currentId = currentId,
            actions = actions,
            listState = listState,
            bottomPadding = bottomPadding,
            onBack = onBack,
            playlists = state.playlists,
            entries = state.playlistEntries,
            selection = detail,
            viewModel = viewModel,
            onOpen = { onCollection("${category.key}:$it") },
            onNewPlaylist = onNewPlaylist,
            onNewSmartPlaylist = onNewSmartPlaylist,
            onPlaylistEdit = onPlaylistEdit,
            onPlaylistDelete = onPlaylistDelete,
        )
        LibraryCategory.FAVORITES -> FavoritesScreen(songs, currentId, actions, listState, bottomPadding, onBack)
        LibraryCategory.DUPLICATES -> DuplicateSongsScreen(currentId, listState, bottomPadding, onBack, onPlay = {
            actions.play(listOf(it), 0, false)
        })
        LibraryCategory.HISTORY -> HistoryScreen(songs, currentId, actions, listState, bottomPadding, onBack)
        LibraryCategory.MOST_PLAYED -> MostPlayedScreen(songs, currentId, actions, listState, bottomPadding, onBack)
    }
}
