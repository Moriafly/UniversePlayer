package com.moriafly.universeplayer.ui.screen.queuepicker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.UnavailableAudioPrefix
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.SongRow
import com.moriafly.universeplayer.ui.component.library.matchesLibrarySearch
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.icons.GlasmioIcon
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding

@Composable
internal fun QueuePickerScreen(
    songs: List<Song>,
    onDismiss: () -> Unit,
    onAdd: (songs: List<Song>, next: Boolean) -> Unit,
) {
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val search = query.text.trim()
    val playableSongs = remember(songs) { songs.filterNot { it.uri.startsWith(UnavailableAudioPrefix) } }
    val songsById = remember(playableSongs) { playableSongs.associateBy { it.id.toString() } }
    val matches = remember(playableSongs, search) {
        if (search.isEmpty()) playableSongs else playableSongs.filter { it.matchesLibrarySearch(search) }
    }
    val selection = remember(selectedIds, songsById) { selectedIds.mapNotNull(songsById::get) }
    val selectedSet = remember(selectedIds) { selectedIds.toHashSet() }
    val list = rememberLazyListState()
    LaunchedEffect(search) { list.requestScrollToItem(0) }

    val title = stringResource(R.string.add_songs_to_queue)
    GlasmioBottomSheet(
        onDismissRequest = onDismiss,
        title = title,
        skipPartiallyExpanded = true,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(list),
        topBar = {
            Column {
                GlasmioSheetTopToolbar(
                    title,
                    navigation = { PlayerIcon(R.drawable.ic_down, R.string.close, onDismiss) },
                )
                GlasmioSearchBar(
                    query = query,
                    onQueryChange = { query = it },
                    active = searching,
                    onActiveChange = { searching = it },
                    onClose = {
                        query = TextFieldValue()
                        searching = false
                    },
                    placeholder = stringResource(R.string.queue_song_search),
                    closeContentDescription = stringResource(R.string.close),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        },
    ) {
        val chromePadding = LocalGlasmioSheetContentPadding.current
        Column(
            Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(bottom = chromePadding.calculateBottomPadding()),
        ) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = list,
                contentPadding = PaddingValues(top = chromePadding.calculateTopPadding() + 4.dp, bottom = 4.dp),
            ) {
                if (matches.isEmpty()) item {
                    PlayerText(
                        stringResource(if (search.isEmpty()) R.string.empty_library else R.string.no_results),
                        Modifier.padding(16.dp),
                        color = GlasmioTheme.colors.secondaryContent,
                    )
                }
                items(matches, key = { it.id.toString() }) { song ->
                    val id = song.id.toString()
                    val picked = id in selectedSet
                    SongRow(
                        song = song,
                        onClick = {
                            selectedIds = ArrayList(selectedIds).apply { if (!remove(id)) add(id) }
                            searching = false
                        },
                        current = picked,
                        modifier = Modifier.semantics { selected = picked },
                        horizontalPadding = 20.dp,
                    ) {
                        Box(
                            modifier = Modifier.size(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (picked) {
                                GlasmioIcon("checkmark", null, tint = GlasmioTheme.colors.accent)
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerText(
                    pluralStringResource(R.plurals.queue_song_selection, selection.size, selection.size),
                    Modifier.weight(1f),
                    style = GlasmioTheme.typography.labelMedium,
                )
                GlasmioButton({ onAdd(selection, true) }, enabled = selection.isNotEmpty()) {
                    PlayerText(stringResource(R.string.play_next))
                }
                GlasmioButton({ onAdd(selection, false) }, enabled = selection.isNotEmpty()) {
                    PlayerText(stringResource(R.string.play_later))
                }
            }
        }
    }
}
