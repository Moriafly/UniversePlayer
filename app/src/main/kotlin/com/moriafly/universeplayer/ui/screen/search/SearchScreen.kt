package com.moriafly.universeplayer.ui.screen.search

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import com.moriafly.universeplayer.ui.component.library.CollectionRow
import com.moriafly.universeplayer.ui.component.library.LibraryActions
import com.moriafly.universeplayer.ui.component.library.matchesLibrarySearch
import com.moriafly.universeplayer.ui.component.library.songItems
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import java.util.UUID

@Composable
internal fun SearchScreen(
    songs: List<Song>,
    playlists: List<Playlist>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    isCurrent: Boolean,
    onCollection: (String) -> Unit,
) {
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isCurrent) {
        if (!isCurrent) {
            searching = false
        }
    }
    val search = query.text.trim()
    val matches = remember(search, songs) {
        if (search.isBlank()) emptyList()
        else songs.filter { it.matchesLibrarySearch(search) }
    }
    val matchingLists = remember(search, playlists) {
        if (search.isBlank()) emptyList() else playlists.filter { it.name.contains(search, true) }
    }
    ScreenList(
        title = stringResource(R.string.search),
        listState = listState,
        bottomPadding = bottomPadding,
    ) {
        item {
            GlasmioSearchBar(
                query = query,
                onQueryChange = { query = it },
                active = isCurrent && searching,
                onActiveChange = { searching = isCurrent && it },
                onClose = {
                    query = TextFieldValue()
                    searching = false
                },
                placeholder = stringResource(R.string.search_hint),
                closeContentDescription = stringResource(R.string.close),
                modifier = Modifier.fillMaxWidth().padding(horizontal = IosPageHorizontalPadding).padding(bottom = 12.dp),
            )
        }
        items(matchingLists, key = { it.id }) { list ->
            CollectionRow(list.name, "music.note.list", null, smart = list.smartRules != null) { onCollection("playlists:${list.id}") }
        }
        songItems(matches, currentId, actions)
        if (search.isNotBlank() && matches.isEmpty() && matchingLists.isEmpty()) {
            item { PlayerText(
                    stringResource(R.string.no_results),
                    modifier = Modifier.padding(horizontal = IosPageHorizontalPadding, vertical = 18.dp),
                ) }
        }
    }
}
