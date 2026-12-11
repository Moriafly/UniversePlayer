package com.moriafly.universeplayer.ui.main

import com.moriafly.universeplayer.data.entity.Genre
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.entity.PlaylistEntry
import com.moriafly.universeplayer.data.library.Song

internal sealed interface PlayerUiState {
    data object Loading : PlayerUiState

    data class Success(
        val songs: List<Song>,
        val playlists: List<Playlist>,
        val playlistEntries: List<PlaylistEntry>,
        val genres: List<Genre>,
    ) : PlayerUiState
}
