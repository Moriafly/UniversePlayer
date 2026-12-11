package com.moriafly.universeplayer.ui.screen.duplicates

import com.moriafly.universeplayer.data.library.DuplicateRemoval
import com.moriafly.universeplayer.data.library.Song
import java.util.UUID

internal sealed interface DuplicateSongsUiState {
    data object Loading : DuplicateSongsUiState

    data class Success(
        val groups: List<List<Song>>,
        val kept: Map<Set<UUID>, Set<UUID>>,
        val removals: List<DuplicateRemoval>,
        val working: Boolean,
        val outcome: DuplicateCleanupOutcome?,
    ) : DuplicateSongsUiState {
        val removalCount = removals.sumOf { it.removed.size }
    }
}

internal sealed interface DuplicateCleanupOutcome {
    data class Removed(val count: Int) : DuplicateCleanupOutcome
    data object CatalogChanged : DuplicateCleanupOutcome
    data object Failed : DuplicateCleanupOutcome
}
