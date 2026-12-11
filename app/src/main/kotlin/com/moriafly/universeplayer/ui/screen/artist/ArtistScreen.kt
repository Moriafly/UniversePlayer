package com.moriafly.universeplayer.ui.screen.artist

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
import java.util.UUID

@Composable
internal fun ArtistScreen(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    selection: String,
    onOpen: (String) -> Unit,
) {
    val groups = remember(songs) { songs.groupBy(Song::artist) }
    val unknown = stringResource(R.string.unknown_artist)
    if (selection.isBlank()) {
        val links = remember(groups, unknown) {
            groups.keys.map { name -> CollectionLink(name.ifBlank { "?" }, name.ifBlank { unknown }) }
        }
        CollectionLinksPage(stringResource(R.string.artists), links, "person.fill", listState, bottomPadding, onBack, onOpen)
    } else {
        val name = selection.takeUnless { it == "?" }.orEmpty()
        val title = name.ifBlank { unknown }
        val tracks = groups[name].orEmpty()
        SongCollectionPage(title, tracks, currentId, actions, listState, bottomPadding, onBack, showArtwork = true)
    }
}
