package com.moriafly.universeplayer.player

import androidx.annotation.StringRes
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.PlaybackState

internal sealed interface PlayerUiState {
    data object Loading : PlayerUiState

    data class Ready(
        val displayName: String?,
        val playback: PlaybackState,
        val dsdOutput: DsdOutput,
        @StringRes val message: Int?,
    ) : PlayerUiState
}
