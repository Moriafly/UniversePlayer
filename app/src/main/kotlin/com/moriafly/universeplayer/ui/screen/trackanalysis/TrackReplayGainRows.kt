package com.moriafly.universeplayer.ui.screen.trackanalysis

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.library.fileStamp
import com.moriafly.universeplayer.data.playback.ReplayGainScanState
import com.moriafly.universeplayer.data.playback.suggestedReplayGain
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagState
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

@Composable
internal fun TrackReplayGainRows(song: Song, analysis: TrackAnalysisUiState.Success?, viewModel: PlayerViewModel) {
    val work by viewModel.replayGainTags.state.collectAsStateWithLifecycle()
    val scan by viewModel.replayGainScan.collectAsStateWithLifecycle()
    val source = analysis?.song ?: song
    val suggested = analysis?.report?.suggestedReplayGain
    val fileTags = analysis?.embeddedReplayGain
    val status = work.status.takeIf { work.trackId == source.id }
    val available = suggested != null && !work.busy && scan !is ReplayGainScanState.Running
    val localOnly = source.isCueTrack || source.playbackRange != null || !source.fileStamp.isKnown
    val statusLabel = when (status) {
        ReplayGainTagState.SavingLocally -> R.string.replay_gain_track_saving
        ReplayGainTagState.SavedLocally -> R.string.replay_gain_track_saved
        ReplayGainTagState.SourceChanged -> R.string.replay_gain_track_source_changed
        ReplayGainTagState.Preparing -> R.string.replay_gain_track_preparing
        is ReplayGainTagState.Writing -> if (status.awaitingAccess) R.string.replay_gain_track_permission else R.string.replay_gain_track_writing
        is ReplayGainTagState.Finished -> when {
            status.report.backupRetained -> R.string.replay_gain_track_backup
            status.report.refreshFailed > 0 -> R.string.replay_gain_track_source_changed
            status.report.written > 0 -> R.string.replay_gain_track_written
            status.report.unchanged > 0 -> R.string.replay_gain_track_unchanged
            status.report.skipped > 0 -> R.string.replay_gain_track_skipped
            else -> R.string.replay_gain_track_failed
        }
        ReplayGainTagState.Failed -> R.string.replay_gain_track_failed
        else -> null
    }
    GlasmioGroupedList {
        AnalysisValue(R.string.replay_gain_track_suggestion, suggested?.gainDb, R.string.analysis_db)
        AnalysisValue(R.string.replay_gain_track_embedded, fileTags?.track?.gainDb, R.string.analysis_db)
        AnalysisValue(R.string.replay_gain_album_embedded, fileTags?.album?.gainDb, R.string.analysis_db)
        GlasmioListRow(
            title = stringResource(R.string.replay_gain_track_save),
            detail = statusLabel?.takeIf { work.isLocalSave }?.let { stringResource(it) },
            showDisclosure = false,
            enabled = available,
            onClick = { suggested?.let { viewModel.saveTrackReplayGain(source, it) } },
        )
        GlasmioListRow(
            title = stringResource(R.string.replay_gain_track_write),
            detail = when {
                statusLabel != null && !work.isLocalSave -> stringResource(statusLabel)
                localOnly -> stringResource(R.string.replay_gain_track_local_only)
                else -> null
            },
            showDisclosure = false,
            enabled = available && !localOnly,
            onClick = { suggested?.let { viewModel.prepareTrackReplayGainTags(source, it) } },
        )
    }
}
