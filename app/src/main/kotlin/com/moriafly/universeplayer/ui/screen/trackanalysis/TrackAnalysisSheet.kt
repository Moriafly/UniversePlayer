package com.moriafly.universeplayer.ui.screen.trackanalysis

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagState
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

private enum class AnalysisPage { SUMMARY, CHANNEL_LEVELS, SPECTROGRAM }

@Composable
internal fun TrackAnalysisSheet(song: Song, playerViewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val model: TrackAnalysisViewModel = viewModel { TrackAnalysisViewModel(context) }
    val current by model.uiState.collectAsStateWithLifecycle()
    val writeState by playerViewModel.replayGainTags.state.collectAsStateWithLifecycle()
    val updatedSource = (writeState.status as? ReplayGainTagState.Finished)?.refreshedTrack
    var page by rememberSaveable { mutableStateOf(AnalysisPage.SUMMARY) }
    DisposableEffect(song.id, song.artworkRevision, song.playbackRange, model) {
        model.analyze(song, requireSpectrogram = page == AnalysisPage.SPECTROGRAM)
        onDispose(model::close)
    }
    LaunchedEffect(updatedSource) {
        if (updatedSource?.id == song.id) model.reloadWrittenTags(updatedSource)
    }
    val state = current
    val report = when (state) {
        is TrackAnalysisUiState.Loading -> state.previous
        is TrackAnalysisUiState.Success -> state.report
        is TrackAnalysisUiState.Failure -> state.previous
    }
    if (page == AnalysisPage.SPECTROGRAM) {
        val spectrogram = report?.spectrogram
        if (report != null && spectrogram != null) {
            TrackSpectrogramSheet(report = report, spectrogram = spectrogram, onDismiss = { page = AnalysisPage.SUMMARY })
        } else {
            ChoiceDialog(R.string.analysis_spectrogram, { page = AnalysisPage.SUMMARY }) {
                item {
                    val failed = state is TrackAnalysisUiState.Failure
                    val running = (state as? TrackAnalysisUiState.Loading)?.progress?.let {
                        stringResource(R.string.analysis_progress, it)
                    } ?: stringResource(R.string.analysis_running)
                    GlasmioListRow(
                        title = if (failed) stringResource(R.string.analysis_again) else running,
                        subtitle = if (failed) stringResource(R.string.analysis_failed) else null,
                        enabled = failed,
                        showDisclosure = false,
                        onClick = { model.analyze(song, requireSpectrogram = true) },
                    )
                }
            }
        }
    } else if (page == AnalysisPage.CHANNEL_LEVELS && report != null) {
        ChoiceDialog(R.string.analysis_channel_levels, { page = AnalysisPage.SUMMARY }) {
            itemsIndexed(report.channels, key = { index, _ -> index }) { index, channel ->
                GlasmioGroupedList {
                    GlasmioListRow(
                        title = stringResource(R.string.analysis_channel_number, index + 1),
                        showDisclosure = false,
                    )
                    AnalysisValue(R.string.analysis_sample_peak, channel.samplePeakDbfs, R.string.analysis_dbfs)
                    AnalysisValue(R.string.analysis_rms, channel.rmsDbfs, R.string.analysis_dbfs)
                    AnalysisValue(R.string.analysis_true_peak, channel.truePeakDbtp, R.string.analysis_dbtp)
                }
            }
        }
    } else {
        ChoiceDialog(R.string.analyze_audio_track, onDismiss) {
            item(key = "status") {
                val subtitle = when (state) {
                    is TrackAnalysisUiState.Loading -> state.progress?.let { stringResource(R.string.analysis_progress, it) }
                        ?: stringResource(R.string.analysis_running)
                    is TrackAnalysisUiState.Success -> stringResource(
                        if (state.report.fromDsd) R.string.analysis_dsd_pcm else R.string.analysis_ready,
                    )
                    is TrackAnalysisUiState.Failure -> stringResource(R.string.analysis_failed)
                }
                GlasmioListRow(title = song.title, subtitle = subtitle, showDisclosure = false)
            }
            item(key = "refresh") {
                GlasmioListRow(
                    title = stringResource(R.string.analysis_again),
                    enabled = state !is TrackAnalysisUiState.Loading,
                    showDisclosure = false,
                    onClick = { model.analyze(song, refresh = true) },
                )
            }
            item(key = "spectrogram") {
                GlasmioListRow(
                    title = stringResource(R.string.analysis_spectrogram),
                    enabled = report != null,
                    onClick = {
                        page = AnalysisPage.SPECTROGRAM
                        if (report?.spectrogram == null) model.analyze(song, requireSpectrogram = true)
                    },
                )
            }
            item(key = "integrated") { AnalysisValue(R.string.analysis_integrated, report?.integratedLufs, R.string.analysis_lufs) }
            item(key = "replay_gain") {
                TrackReplayGainRows(song, state as? TrackAnalysisUiState.Success, playerViewModel)
            }
            item(key = "momentary") { AnalysisValue(R.string.analysis_momentary, report?.maxMomentaryLufs, R.string.analysis_lufs) }
            item(key = "short_term") { AnalysisValue(R.string.analysis_short_term, report?.maxShortTermLufs, R.string.analysis_lufs) }
            item(key = "range") { AnalysisValue(R.string.analysis_range, report?.loudnessRangeLu, R.string.analysis_lu) }
            item(key = "true_peak") { AnalysisValue(R.string.analysis_true_peak, report?.truePeakDbtp, R.string.analysis_dbtp) }
            item(key = "headroom") { AnalysisValue(R.string.analysis_headroom, report?.truePeakDbtp?.unaryMinus(), R.string.analysis_db) }
            item(key = "plr") { AnalysisValue(R.string.analysis_plr, report?.peakToLoudnessDb, R.string.analysis_db) }
            item(key = "dr") { AnalysisValue(R.string.analysis_estimated_dr, report?.estimatedDynamicRangeDb, R.string.analysis_db) }
            item(key = "clipping") {
                AnalysisDetail(R.string.analysis_clipped_samples, report?.let { stringResource(R.string.analysis_sample_count, it.clippedSamples) })
            }
            item(key = "leading") { AnalysisValue(R.string.analysis_leading, report?.leadingSilenceSeconds, R.string.analysis_seconds) }
            item(key = "trailing") { AnalysisValue(R.string.analysis_trailing, report?.trailingSilenceSeconds, R.string.analysis_seconds) }
            item(key = "balance") { AnalysisValue(R.string.analysis_balance, report?.leftRightBalanceDb, R.string.analysis_db) }
            item(key = "side_mid") { AnalysisValue(R.string.analysis_side_mid, report?.sideToMidDb, R.string.analysis_db) }
            item(key = "channels") {
                GlasmioListRow(
                    title = stringResource(R.string.analysis_channel_levels),
                    detail = report?.channels?.size?.toString(),
                    enabled = report != null,
                    onClick = { page = AnalysisPage.CHANNEL_LEVELS },
                )
            }
            item(key = "sample_rate") {
                AnalysisDetail(R.string.playback_output_sample_rate, report?.let { stringResource(R.string.playback_sample_rate, it.sampleRateHz) })
            }
            item(key = "bits") {
                AnalysisDetail(R.string.analysis_bit_depth, report?.integerBitDepth?.let { stringResource(R.string.analysis_bits, it) })
            }
            item(key = "duration") { AnalysisValue(R.string.analysis_duration, report?.durationSeconds, R.string.analysis_seconds) }
            item(key = "source_size") {
                AnalysisDetail(R.string.analysis_file_size, report?.sourceSizeBytes?.let { Formatter.formatFileSize(context, it) })
            }
        }
    }
}

@Composable
internal fun AnalysisValue(@StringRes title: Int, value: Double?, @StringRes format: Int) {
    AnalysisDetail(title, value?.let { stringResource(format, it) })
}

@Composable
private fun AnalysisDetail(@StringRes title: Int, value: String?) {
    GlasmioListRow(title = stringResource(title), detail = value ?: "—", showDisclosure = false)
}
