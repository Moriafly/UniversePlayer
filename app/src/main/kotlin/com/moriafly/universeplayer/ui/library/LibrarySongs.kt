package com.moriafly.universeplayer.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.systemGray5
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import java.util.UUID

@Composable
internal fun LibrarySongs(
    songs: List<Song>,
    currentId: UUID?,
    actions: LibraryActions,
    viewModel: PlayerViewModel,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onImport: () -> Unit,
) {
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var choosingOrder by rememberSaveable { mutableStateOf(false) }
    val visibleSongs = remember(songs, favoritesOnly) {
        if (favoritesOnly) songs.filter(Song::isFavorite) else songs
    }

    GlasmioPinnedListPage(
        title = stringResource(R.string.songs),
        listState = listState,
        bottomPadding = bottomPadding,
        horizontalContentPadding = 0.dp,
        largeTitleHorizontalPadding = IosPageHorizontalPadding,
        verticalArrangement = Arrangement.Top,
        onNavigateBack = onBack,
        navigateBackContentDescription = stringResource(R.string.back),
        actions = {
            SongsToolbarMenu(
                label = R.string.filter_songs,
                symbol = if (favoritesOnly) "line.3.horizontal.decrease.circle.fill" else "line.3.horizontal.decrease",
                itemCount = 2,
            ) { close ->
                GlasmioMenuItem(
                    title = stringResource(R.string.all_songs),
                    trailing = if (!favoritesOnly) ({ SfIcon("checkmark", null) }) else null,
                    onClick = {
                        if (favoritesOnly) listState.requestScrollToItem(0)
                        favoritesOnly = false
                        close()
                    },
                )
                GlasmioMenuItem(
                    title = stringResource(R.string.favorites),
                    trailing = if (favoritesOnly) ({ SfIcon("checkmark", null) }) else null,
                    onClick = {
                        if (!favoritesOnly) listState.requestScrollToItem(0)
                        favoritesOnly = true
                        close()
                    },
                )
            }
            SongsToolbarMenu(label = R.string.more, symbol = "ellipsis", itemCount = 3) { close ->
                MenuAction(R.string.sort, close) { choosingOrder = true }
                MenuAction(R.string.import_audio, close, onImport)
                MenuAction(R.string.refresh_library, close, viewModel::refreshLibrary)
            }
        },
    ) {
        item(key = "playback_actions") {
            SongsPlaybackButtons(enabled = visibleSongs.isNotEmpty()) { shuffle ->
                val first = if (shuffle) visibleSongs.indices.random() else 0
                actions.play(visibleSongs, first, shuffle)
            }
        }
        if (visibleSongs.isEmpty()) {
            item(key = "empty_songs") {
                PlayerText(
                    text = stringResource(R.string.empty_collection),
                    modifier = Modifier.padding(horizontal = IosPageHorizontalPadding, vertical = 18.dp),
                    color = GlasmioTheme.colors.secondaryContent,
                )
            }
        }
        songItems(visibleSongs, currentId, actions, plainOptions = true)
    }

    if (choosingOrder) {
        SongOrderPicker(viewModel, onDismiss = { choosingOrder = false })
    }
}

@Composable
private fun SongsToolbarMenu(
    @StringRes label: Int,
    symbol: String,
    itemCount: Int,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    GlasmioMenu(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        itemCount = itemCount,
        anchor = { open ->
            GlasmioIconButton(onClick = open) { SfIcon(symbol, stringResource(label)) }
        },
        content = { _, close -> content(close) },
    )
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

@Composable
private fun SongOrderPicker(viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    ChoiceDialog(R.string.sort, onDismiss) {
        items(SongSort.entries, key = { it.name }) { order ->
            GlasmioListRow(
                title = stringResource(order.label),
                showDisclosure = false,
                trailing = if (preferences.sort == order) ({ SfIcon("checkmark", null) }) else null,
                onClick = {
                    viewModel.setPreferences(viewModel.preferences.value.copy(sort = order))
                    onDismiss()
                },
            )
        }
        item(key = "sort_direction") {
            GlasmioListRow(
                title = stringResource(if (preferences.descending) R.string.sort_ascending else R.string.sort_descending),
                showDisclosure = false,
                onClick = {
                    val current = viewModel.preferences.value
                    viewModel.setPreferences(current.copy(descending = !current.descending))
                    onDismiss()
                },
            )
        }
    }
}
