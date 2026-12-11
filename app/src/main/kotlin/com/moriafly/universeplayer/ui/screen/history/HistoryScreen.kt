package com.moriafly.universeplayer.ui.screen.history

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.SongCollectionPage
import java.util.UUID

@Composable
internal fun HistoryScreen(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
) {
    val tracks = remember(songs) {
        songs.filter { it.lastPlayedAtEpochMillis > 0 }.sortedByDescending(Song::lastPlayedAtEpochMillis)
    }
    SongCollectionPage(stringResource(R.string.history), tracks, currentId, actions, listState, bottomPadding, onBack)
}
