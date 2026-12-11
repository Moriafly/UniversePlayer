package com.moriafly.universeplayer.ui.screen.genre

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Genre
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.library.CollectionLink
import com.moriafly.universeplayer.ui.component.library.CollectionLinksPage
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.SongCollectionPage
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import java.util.UUID

@Composable
internal fun GenreScreen(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    genres: List<Genre>,
    selection: String,
    viewModel: PlayerViewModel,
    onOpen: (String) -> Unit,
) {
    if (selection.isBlank()) {
        val links = remember(genres) { genres.map { CollectionLink(it.id.toString(), it.name) } }
        CollectionLinksPage(stringResource(R.string.genres), links, "square.stack.fill", listState, bottomPadding, onBack, onOpen)
    } else {
        val genre = genres.firstOrNull { it.id.toString() == selection }
        val title = genre?.name ?: stringResource(R.string.genres)
        val matchingSongs = if (genre != null) {
            val tracks = remember(viewModel, genre.id) { viewModel.observeGenre(genre.id) }
                .collectAsStateWithLifecycle(initialValue = null).value
            remember(songs, tracks) {
                tracks?.mapTo(mutableSetOf()) { it.id }?.let { ids -> songs.filter { it.id in ids } }
            }
        } else emptyList()
        SongCollectionPage(title, matchingSongs, currentId, actions, listState, bottomPadding, onBack,
            showArtwork = true,
        )
    }
}
