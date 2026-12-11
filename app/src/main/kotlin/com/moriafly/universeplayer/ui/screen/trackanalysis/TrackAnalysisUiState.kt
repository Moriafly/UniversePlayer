package com.moriafly.universeplayer.ui.screen.trackanalysis

import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.AudioTrackAnalysis
import com.moriafly.universeplayer.playback.EmbeddedReplayGain

internal sealed interface TrackAnalysisUiState {
    data class Loading(val progress: Int? = null, val previous: AudioTrackAnalysis? = null) : TrackAnalysisUiState
    data class Success(
        val song: Song,
        val report: AudioTrackAnalysis,
        val embeddedReplayGain: EmbeddedReplayGain?,
    ) : TrackAnalysisUiState
    data class Failure(val previous: AudioTrackAnalysis?) : TrackAnalysisUiState
}
