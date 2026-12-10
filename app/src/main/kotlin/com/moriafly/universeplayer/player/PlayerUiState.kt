package com.moriafly.universeplayer.player

import androidx.annotation.StringRes

internal sealed interface PlayerUiState {
    data object Loading : PlayerUiState

    data class Ready(
        val displayName: String?,
        val playWhenReady: Boolean,
        val playbackFailed: Boolean,
        val audioDetected: Boolean?,
        @StringRes val message: Int?,
    ) : PlayerUiState
}
