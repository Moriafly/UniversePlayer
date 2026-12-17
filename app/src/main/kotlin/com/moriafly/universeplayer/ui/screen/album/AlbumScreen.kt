package com.moriafly.universeplayer.ui.screen.album

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.library.CollectionLink
import com.moriafly.universeplayer.ui.component.library.CollectionLinksPage
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.SongCollectionPage
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import java.util.UUID

@Composable
internal fun AlbumScreen(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    selection: String,
    onOpenRipLogs: (UUID) -> Unit,
    onOpen: (String) -> Unit,
) {
    val albums = remember(songs) { songs.filter { it.albumId != null }.groupBy { it.albumId.toString() } }
    if (selection.isBlank()) {
        val links = remember(albums) { albums.map { (id, album) -> CollectionLink(id, album.first().album, album.first()) } }
        CollectionLinksPage(stringResource(R.string.albums), links, "music.note", listState, bottomPadding, onBack, onOpen)
    } else {
        val tracks = remember(albums, selection) {
            albums[selection].orEmpty().sortedWith(compareBy(Song::discNumber, Song::trackNumber, Song::title))
        }
        val title = tracks.firstOrNull()?.album ?: stringResource(R.string.albums)
        SongCollectionPage(title, tracks, currentId, actions, listState, bottomPadding, onBack, showArtwork = true, animateAlbum = true) {
            val albumId = tracks.firstOrNull()?.albumId
            if (albumId != null) {
                GlasmioIconButton(onClick = { onOpenRipLogs(albumId) }) {
                    SfIcon("doc.text", stringResource(R.string.rip_logs))
                }
            }
        }
    }
}
