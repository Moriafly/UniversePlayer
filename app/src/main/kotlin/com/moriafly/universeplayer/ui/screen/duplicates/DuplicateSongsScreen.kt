package com.moriafly.universeplayer.ui.screen.duplicates

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.DuplicateRemoval
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.OptionsMenu
import com.moriafly.universeplayer.ui.component.ScreenList
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import java.util.UUID

@Composable
internal fun DuplicateSongsScreen(
    currentId: UUID?,
    listState: LazyListState,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlay: (Song) -> Unit,
    viewModel: DuplicateSongsViewModel = viewModel(factory = viewModelFactory {
        initializer { DuplicateSongsViewModel(checkNotNull(this[APPLICATION_KEY])) }
    }),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var confirmation by remember { mutableStateOf<List<DuplicateRemoval>?>(null) }
    ScreenList(
        title = stringResource(R.string.possible_duplicates),
        listState = listState,
        bottomPadding = bottomPadding,
        onNavigateBack = onBack,
        actions = {
            val state = uiState as? DuplicateSongsUiState.Success
            GlasmioIconButton(
                onClick = { confirmation = state?.removals },
                enabled = state != null && state.removalCount > 0 && !state.working,
            ) {
                SfIcon("trash", stringResource(R.string.duplicate_remove_selected))
            }
            OptionsMenu(itemCount = 2, plainAnchor = true) { close ->
                GlasmioMenuItem(
                    title = stringResource(R.string.duplicate_keep_recommended),
                    enabled = state != null && state.groups.isNotEmpty() && !state.working,
                    onClick = {
                        close()
                        viewModel.chooseRecommended()
                    },
                )
                GlasmioMenuItem(
                    title = stringResource(R.string.duplicate_keep_all),
                    enabled = state != null && state.removalCount > 0 && !state.working,
                    onClick = {
                        close()
                        viewModel.keepAll()
                    },
                )
            }
        },
    ) {
        when (val state = uiState) {
            DuplicateSongsUiState.Loading -> item(key = "loading") { GlasmioProgressIndicator() }
            is DuplicateSongsUiState.Success -> duplicateSongs(state, currentId, onPlay, viewModel::toggleKeep)
        }
    }
    confirmation?.let { removals ->
        val count = removals.sumOf { it.removed.size }
        GlasmioAlertDialog(
            title = pluralStringResource(R.plurals.duplicate_remove_title, count, count),
            message = stringResource(R.string.duplicate_remove_details),
            onDismissRequest = { confirmation = null },
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), { confirmation = null }, GlasmioAlertButtonRole.Cancel),
                GlasmioAlertButtonSpec(stringResource(R.string.duplicate_remove), {
                    confirmation = null
                    viewModel.removeDuplicates(removals)
                }, GlasmioAlertButtonRole.Destructive),
            ),
        )
    }
}

private fun LazyListScope.duplicateSongs(
    state: DuplicateSongsUiState.Success,
    currentId: UUID?,
    onPlay: (Song) -> Unit,
    onToggleKeep: (Set<UUID>, UUID) -> Unit,
) {
    item(key = "summary") { DuplicateSummary(state) }
    for (group in state.groups) {
        val first = group.first()
        val ids = group.mapTo(linkedSetOf(), Song::id)
        val kept = state.kept[ids] ?: ids
        item(key = "group-${first.id}") { GlasmioSectionTitle(first.title) }
        items(group, key = { it.id }) { song ->
            val path = listOf(song.folder, song.fileName).filter(String::isNotBlank).joinToString("/")
            val keeping = song.id in kept
            GlasmioListRow(
                title = song.album.ifBlank { song.artist },
                subtitle = path.ifBlank { null },
                detail = song.bitRateBps.takeIf { it > 0 }?.let {
                    stringResource(R.string.duplicate_bitrate, (it + 500) / 1_000)
                },
                titleColor = if (song.id == currentId) GlasmioTheme.colors.accent else Color.Unspecified,
                showDisclosure = false,
                leading = { Cover(song, Modifier.size(44.dp), pixels = 144, radius = 8.dp) },
                trailing = {
                    GlasmioIconButton(
                        onClick = { onToggleKeep(ids, song.id) },
                        enabled = !state.working && (!keeping || kept.size > 1),
                        modifier = Modifier.semantics { selected = keeping },
                    ) {
                        SfIcon(
                            if (keeping) "checkmark.circle.fill" else "circle",
                            stringResource(if (keeping) R.string.duplicate_uncheck_version else R.string.duplicate_keep_version),
                            tint = if (keeping) GlasmioTheme.colors.accent else GlasmioTheme.colors.secondaryContent,
                        )
                    }
                },
                onClick = { onPlay(song) },
            )
        }
    }
}

@Composable
private fun DuplicateSummary(state: DuplicateSongsUiState.Success) {
    val outcome = state.outcome
    val title = when {
        state.working -> stringResource(R.string.duplicate_working)
        outcome is DuplicateCleanupOutcome.Removed -> pluralStringResource(R.plurals.duplicate_removed, outcome.count, outcome.count)
        outcome == DuplicateCleanupOutcome.CatalogChanged -> stringResource(R.string.duplicate_catalog_changed)
        outcome == DuplicateCleanupOutcome.Failed -> stringResource(R.string.operation_failed)
        state.groups.isEmpty() -> stringResource(R.string.no_possible_duplicates)
        state.removalCount == 0 -> stringResource(R.string.duplicate_keep_instructions)
        else -> pluralStringResource(R.plurals.duplicate_marked, state.removalCount, state.removalCount)
    }
    GlasmioListRow(
        title = title,
        subtitle = if (state.groups.isNotEmpty()) stringResource(R.string.duplicate_audition_hint) else null,
        showDisclosure = false,
        trailing = if (state.working) ({ GlasmioProgressIndicator(size = 18.dp) }) else null,
    )
}
