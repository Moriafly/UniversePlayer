package com.moriafly.universeplayer.ui.screen.library

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow

internal enum class LibraryCategory(val key: String, val title: Int, val symbol: String) {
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
    DUPLICATES("duplicates", R.string.possible_duplicates, "doc.on.doc"),
}

@Composable
internal fun LibraryScreen(
    songs: List<Song>,
    listState: LazyListState,
    bottomPadding: Dp,
    onCollection: (String) -> Unit,
    onImport: () -> Unit,
    onPlay: (List<Song>, Int, Boolean) -> Unit,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val recentSongs = remember(songs) { songs.sortedByDescending(Song::addedAtEpochMillis).take(10) }
    ScreenList(
        title = stringResource(R.string.library),
        listState = listState,
        bottomPadding = bottomPadding,
        actions = {
            GlasmioIconButton(onClick = onImport) {
                SfIcon("plus", stringResource(R.string.import_audio))
            }
        },
    ) {
        items(LibraryCategory.entries, key = { it.key }) { category ->
            GlasmioListRow(
                title = stringResource(category.title),
                systemName = category.symbol,
                onClick = { onCollection(category.key) },
            )
        }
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
