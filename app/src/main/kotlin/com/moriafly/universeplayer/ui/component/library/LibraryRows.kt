package com.moriafly.universeplayer.ui.component.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Track
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.SongRow
import com.moriafly.universeplayer.ui.component.playbackTime
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import java.util.UUID

internal class LibraryActions(
    val play: (List<Song>, Int, Boolean) -> Unit,
    val favorite: (Song) -> Unit,
    val rate: (UUID) -> Unit,
    val queue: (Song, Boolean) -> Unit,
    val playInNewQueue: ((List<Song>, Int) -> Unit)?,
    val addToSavedQueue: ((Song) -> Unit)?,
    val playlist: (Song) -> Unit,
    val details: (Song) -> Unit,
    val editTags: (Song) -> Unit,
    val analyze: (Song) -> Unit,
)

internal fun sortLibrary(songs: List<Song>, sort: SongSort, descending: Boolean): List<Song> {
    val order = when (sort) {
        SongSort.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::title)
        SongSort.ARTIST -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::artist)
        SongSort.ALBUM -> compareBy(String.CASE_INSENSITIVE_ORDER, Song::album)
        SongSort.ADDED -> compareBy(Song::addedAtEpochMillis)
        SongSort.DURATION -> compareBy(Song::durationMillis)
        SongSort.RATING -> compareBy(Song::rating)
    }.thenBy(String.CASE_INSENSITIVE_ORDER, Song::title).thenBy(Song::id)
    return songs.sortedWith(if (descending) order.reversed() else order)
}

@Composable
internal fun CollectionRow(title: String, symbol: String, cover: Song?, smart: Boolean = false, onOpen: () -> Unit) {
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

internal fun LazyListScope.songItems(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    remove: ((Song) -> Unit)? = null,
    move: ((Song, Int) -> Unit)? = null,
) {
    itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
        SongRow(song, { actions.play(songs, index, false) }, song.id == currentId) {
            val extraQueueActions = listOfNotNull(actions.playInNewQueue, actions.addToSavedQueue).size
            OptionsMenu(
                itemCount = 8 + extraQueueActions + (if (remove == null) 0 else 1) +
                    (if (move != null && index > 0) 1 else 0) + (if (move != null && index < songs.lastIndex) 1 else 0),
                plainAnchor = true,
            ) { close ->
                MenuAction(if (song.isFavorite) R.string.unfavorite else R.string.favorite, close) { actions.favorite(song) }
                MenuAction(R.string.rate_song, close) { actions.rate(song.id) }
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
                MenuAction(R.string.analyze_audio_track, close) { actions.analyze(song) }
                MenuAction(R.string.details, close) { actions.details(song) }
            }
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
