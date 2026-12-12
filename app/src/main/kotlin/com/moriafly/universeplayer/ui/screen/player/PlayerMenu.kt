package com.moriafly.universeplayer.ui.screen.player

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.OptionsMenu
import io.github.neoruaa.glasmio.core.GlassAppearance

internal val LocalPlayerMenuAppearance = staticCompositionLocalOf<GlassAppearance> {
    error("Player menus must be hosted by the player")
}

@Composable
internal fun PlayerOptionsMenu(
    itemCount: Int,
    @StringRes label: Int = R.string.more,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    OptionsMenu(
        itemCount = itemCount,
        label = label,
        menuAppearance = LocalPlayerMenuAppearance.current,
        content = content,
    )
}

@Composable
internal fun FavoriteAction(song: Song, close: () -> Unit, toggle: () -> Unit) {
    val label = if (song.isFavorite) R.string.unfavorite else R.string.favorite
    MenuAction(label, close, if (song.isFavorite) "star.slash" else "star", action = toggle)
}
