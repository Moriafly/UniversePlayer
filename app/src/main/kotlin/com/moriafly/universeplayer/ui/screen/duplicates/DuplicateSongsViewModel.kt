package com.moriafly.universeplayer.ui.screen.duplicates

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.artwork.loadArtwork
import com.moriafly.universeplayer.data.library.DuplicateRemoval
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.findPossibleDuplicates
import com.moriafly.universeplayer.data.library.preferredDuplicate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class DuplicateSongsViewModel(private val application: Application) : AndroidViewModel(application) {
    private val library = MusicLibraryRepository(PlayerDatabase.getInstance(application))
    private val review = MutableStateFlow(Review())
    private val candidates = library.observeSongs().map(::findPossibleDuplicates).flowOn(Dispatchers.Default)

    val uiState = combine(candidates, review) { groups, state ->
        val selections = mutableMapOf<Set<UUID>, Set<UUID>>()
        val removals = buildList {
            for (group in groups) {
                val ids = group.mapTo(linkedSetOf(), Song::id)
                val kept = state.kept[ids] ?: ids
                selections[ids] = kept
                if (kept != ids) {
                    val preferred = preferredDuplicate(group.filter { it.id in kept }, state.withArtwork)
                    add(DuplicateRemoval(ids, kept, preferred.id))
                }
            }
        }
        DuplicateSongsUiState.Success(groups, selections, removals, state.working, state.outcome)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), DuplicateSongsUiState.Loading)

    fun toggleKeep(group: Set<UUID>, id: UUID) {
        val state = review.value
        val visible = (uiState.value as? DuplicateSongsUiState.Success)?.kept.orEmpty()
        if (state.working || group !in visible || id !in group) return
        val kept = state.kept[group] ?: group
        val updated = if (id in kept) kept - id else kept + id
        if (updated.isEmpty()) return
        review.value = state.copy(kept = state.kept + (group to updated), outcome = null)
    }

    fun keepAll() {
        val state = review.value
        if (!state.working) review.value = state.copy(kept = emptyMap(), outcome = null)
    }

    fun chooseRecommended() {
        val state = review.value
        val groups = (uiState.value as? DuplicateSongsUiState.Success)?.groups.orEmpty()
        if (state.working || groups.isEmpty()) return
        review.value = state.copy(working = true, outcome = null)
        viewModelScope.launch {
            try {
                val artworkBySource = mutableMapOf<Pair<String, Long>, Boolean>()
                val covered = mutableSetOf<UUID>()
                val kept = groups.associate { group ->
                    for (song in group) {
                        ensureActive()
                        val source = song.uri to song.artworkRevision
                        val hasArtwork = artworkBySource[source] ?: (loadArtwork(application, song, pixels = 144) != null)
                            .also { artworkBySource[source] = it }
                        if (hasArtwork) covered.add(song.id)
                    }
                    val ids: Set<UUID> = group.mapTo(linkedSetOf(), Song::id)
                    ids to setOf(preferredDuplicate(group, covered).id)
                }
                review.value = Review(kept = kept, withArtwork = covered)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                review.value = state.copy(outcome = DuplicateCleanupOutcome.Failed)
            }
        }
    }

    fun removeDuplicates(removals: List<DuplicateRemoval>) {
        val state = review.value
        if (state.working || removals.isEmpty()) return
        review.value = state.copy(working = true, outcome = null)
        viewModelScope.launch {
            try {
                val removed = library.removeDuplicates(removals)
                review.value = if (removed == 0) {
                    Review(outcome = DuplicateCleanupOutcome.CatalogChanged)
                } else {
                    Review(outcome = DuplicateCleanupOutcome.Removed(removed))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                review.value = state.copy(outcome = DuplicateCleanupOutcome.Failed)
            }
        }
    }

    private data class Review(
        val kept: Map<Set<UUID>, Set<UUID>> = emptyMap(),
        val withArtwork: Set<UUID> = emptySet(),
        val working: Boolean = false,
        val outcome: DuplicateCleanupOutcome? = null,
    )
}
