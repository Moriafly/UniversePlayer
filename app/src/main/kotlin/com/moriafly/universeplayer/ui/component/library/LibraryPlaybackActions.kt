package com.moriafly.universeplayer.ui.component.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.systemGray5
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioButton

@Composable
internal fun LibraryPlaybackActions(songs: List<Song>, play: (List<Song>, Int, Boolean) -> Unit) {
    val enabled = songs.isNotEmpty()
    val onPlay: (Boolean) -> Unit = { shuffle ->
        if (songs.isNotEmpty()) {
            val first = if (shuffle) songs.indices.random() else 0
            play(songs, first, shuffle)
        }
    }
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
