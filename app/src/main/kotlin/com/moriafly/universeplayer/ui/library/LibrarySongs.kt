package com.moriafly.universeplayer.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.systemGray5
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioButton
import java.util.UUID

@Composable
internal fun LibrarySongs(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onImport: () -> Unit,
) {
    GlasmioPinnedListPage(
        title = stringResource(R.string.songs),
        listState = listState,
        bottomPadding = bottomPadding,
        horizontalContentPadding = 0.dp,
        largeTitleHorizontalPadding = IosPageHorizontalPadding,
        verticalArrangement = Arrangement.Top,
        onNavigateBack = onBack,
        navigateBackContentDescription = stringResource(R.string.back),
    ) {
        item(key = "playback_actions") {
            SongsPlaybackButtons(enabled = songs.isNotEmpty()) { shuffle ->
                val first = if (shuffle) songs.indices.random() else 0
                actions.play(songs, first, shuffle)
            }
        }
        if (songs.isEmpty()) {
            item(key = "empty_songs") {
                PlayerText(
                    text = stringResource(R.string.empty_collection),
                    modifier = Modifier.padding(horizontal = IosPageHorizontalPadding, vertical = 18.dp),
                    color = GlasmioTheme.colors.secondaryContent,
                )
            }
        }
        songItems(songs, currentId, actions, plainOptions = true)
    }
}

@Composable
private fun SongsPlaybackButtons(enabled: Boolean, onPlay: (shuffle: Boolean) -> Unit) {
    val colors = GlasmioTheme.colors
    val tint = if (enabled) colors.accent else colors.tertiaryContent
    CompositionLocalProvider(
        LocalGlassAppearance provides GlasmioTheme.appearance.copy(reduceTransparency = true),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = IosPageHorizontalPadding, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlasmioButton(
                onClick = { onPlay(false) },
                modifier = Modifier.weight(1f),
                enabled = enabled,
                navigationSurfaceColor = colors.systemGray5,
            ) {
                SfIcon("play.fill", null, tint = tint, size = 18.dp)
                PlayerText(stringResource(R.string.play), color = tint, maxLines = 1)
            }
            GlasmioButton(
                onClick = { onPlay(true) },
                modifier = Modifier.weight(1f),
                enabled = enabled,
                navigationSurfaceColor = colors.systemGray5,
            ) {
                SfIcon("shuffle", null, tint = tint, size = 18.dp)
                PlayerText(stringResource(R.string.shuffle), color = tint, maxLines = 1)
            }
        }
    }
}
