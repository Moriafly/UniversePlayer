package com.moriafly.universeplayer.ui.component.library

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clip
import com.moriafly.universeplayer.ui.screen.player.AlbumVideo
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import java.util.UUID

internal data class CollectionLink(
    val id: String,
    val title: String,
    val cover: Song? = null,
    val smart: Boolean = false,
)

@Composable
internal fun CollectionLinksPage(
    title: String,
    links: List<CollectionLink>,
    symbol: String,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val sorted = remember(links) { links.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, CollectionLink::title)) }
    ScreenList(title, listState, bottomPadding, onNavigateBack = onBack, actions = actions) {
        if (sorted.isEmpty()) item { EmptyCollection(R.string.empty_collection) }
        items(sorted, key = { it.id }) { link ->
            CollectionRow(link.title, symbol, link.cover, smart = link.smart) { onOpen(link.id) }
        }
    }
}

@Composable
internal fun SongCollectionPage(
    title: String,
    songs: List<Song>?,
    currentId: UUID?,
    libraryActions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    showArtwork: Boolean = false,
    @StringRes emptyLabel: Int = R.string.empty_collection,
    remove: ((Song) -> Unit)? = null,
    move: ((Song, Int) -> Unit)? = null,
    animateAlbum: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    ScreenList(
        title = title,
        listState = listState,
        bottomPadding = bottomPadding,
        onNavigateBack = onBack,
        showsLargeTitle = !showArtwork,
        actions = actions,
    ) {
        when {
            songs == null -> item(key = "collection_status") {
                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                    GlasmioProgressIndicator()
                }
            }
            songs.isEmpty() -> item(key = "collection_status") { EmptyCollection(emptyLabel) }
            else -> {
                if (showArtwork) item(key = "collection_artwork") {
                    val videoSong = if (animateAlbum) songs.find { it.id == currentId } ?: songs.first() else null
                    CollectionArtwork(title, songs.first(), songs.size, videoSong)
                }
                item(key = "collection_playback") { LibraryPlaybackActions(songs, libraryActions.play) }
                songItems(songs, currentId, libraryActions, remove = remove, move = move)
            }
        }
    }
}

@Composable
private fun EmptyCollection(@StringRes label: Int) {
    PlayerText(
        text = stringResource(label),
        modifier = Modifier.padding(horizontal = IosPageHorizontalPadding, vertical = 18.dp),
        color = GlasmioTheme.colors.secondaryContent,
    )
}

@Composable
private fun CollectionArtwork(title: String, cover: Song, songCount: Int, videoSong: Song?) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = IosPageHorizontalPadding, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(160.dp).clip(RoundedCornerShape(18.dp))) {
            Cover(cover, Modifier.matchParentSize(), radius = 18.dp)
            if (videoSong != null) AlbumVideo(videoSong, Modifier.matchParentSize())
        }
        PlayerText(title, style = GlasmioTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        PlayerText(
            text = pluralStringResource(R.plurals.song_count, songCount, songCount),
            color = GlasmioTheme.colors.secondaryContent,
            style = GlasmioTheme.typography.bodyMedium,
        )
    }
}
