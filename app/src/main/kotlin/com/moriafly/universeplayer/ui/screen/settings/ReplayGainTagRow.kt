package com.moriafly.universeplayer.ui.screen.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.playback.ReplayGainScanState
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioListRow

@Composable
internal fun ReplayGainTagRow(viewModel: PlayerViewModel) {
    val work = viewModel.replayGainTags
    val state by work.state.collectAsStateWithLifecycle()
    val scan by viewModel.replayGainScan.collectAsStateWithLifecycle()
    val current = state.status.takeIf { state.trackId == null } ?: ReplayGainTagState.Idle
    val subtitle = when (current) {
        ReplayGainTagState.Idle, is ReplayGainTagState.Review -> stringResource(R.string.replay_gain_tags_description)
        ReplayGainTagState.Preparing -> stringResource(R.string.replay_gain_tags_preparing)
        is ReplayGainTagState.Writing -> if (current.awaitingAccess) stringResource(R.string.tag_write_access_required)
        else stringResource(R.string.audio_preload_count, current.processed, current.total)
        is ReplayGainTagState.Finished -> ReplayGainTagResultText(current)
        ReplayGainTagState.SavingLocally, ReplayGainTagState.SavedLocally, ReplayGainTagState.SourceChanged ->
            stringResource(R.string.replay_gain_tags_description)
        ReplayGainTagState.Failed -> stringResource(R.string.tag_save_failed)
    }
    val writing = current is ReplayGainTagState.Writing
    GlasmioListRow(
        title = stringResource(if (writing) R.string.replay_gain_tags_stop else R.string.replay_gain_tags_title),
        subtitle = subtitle,
        enabled = when (current) {
            ReplayGainTagState.Preparing, is ReplayGainTagState.Review -> false
            is ReplayGainTagState.Writing -> !current.awaitingAccess
            else -> scan !is ReplayGainScanState.Running && !state.busy
        },
        showDisclosure = false,
        onClick = if (writing) work::stop else viewModel::prepareReplayGainTags,
    )
}

@Composable
internal fun ReplayGainTagConfirmation(work: ReplayGainTagWork) {
    val state by work.state.collectAsStateWithLifecycle()
    val reviewed = state.status as? ReplayGainTagState.Review
    if (reviewed != null) {
        val single = state.trackId != null
        GlasmioAlertDialog(
            onDismissRequest = work::dismissReview,
            title = stringResource(if (single) R.string.replay_gain_track_write else R.string.replay_gain_tags_title),
            message = if (single) stringResource(R.string.replay_gain_track_confirm)
            else stringResource(R.string.replay_gain_tags_confirm, reviewed.files, reviewed.unavailable),
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), work::dismissReview, GlasmioAlertButtonRole.Cancel),
                GlasmioAlertButtonSpec(stringResource(R.string.replay_gain_tags_write), work::confirm),
            ),
        )
    }
}

@Composable
private fun ReplayGainTagResultText(state: ReplayGainTagState.Finished): String {
    val report = state.report
    return when {
        report.backupRetained -> stringResource(R.string.tag_backup_retained)
        report.refreshFailed > 0 -> stringResource(
            R.string.replay_gain_tags_refresh_failed, report.written, report.unchanged, report.skipped, report.failed, report.refreshFailed,
        )
        state.stopped -> stringResource(R.string.replay_gain_tags_stopped, report.written)
        report == ReplayGainTagReport() -> stringResource(R.string.replay_gain_tags_empty)
        else -> stringResource(R.string.replay_gain_tags_result, report.written, report.unchanged, report.skipped, report.failed)
    }
}
