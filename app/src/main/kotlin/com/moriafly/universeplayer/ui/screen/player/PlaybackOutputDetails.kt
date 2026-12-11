package com.moriafly.universeplayer.ui.screen.player

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.PlaybackFormat
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.playback.PlaybackState
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.trackanalysis.TrackAnalysisSheet
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PlaybackOutputDetails(service: PlaybackService, song: Song, viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    var analysisSong by remember { mutableStateOf<Song?>(null) }
    val selected = analysisSong
    if (selected != null) {
        TrackAnalysisSheet(song = selected, playerViewModel = viewModel, onDismiss = { analysisSong = null })
    } else {
        PlaybackOutputSheet(service, onDismiss) { analysisSong = song }
    }
}

@Composable
private fun PlaybackOutputSheet(
    service: PlaybackService,
    onDismiss: () -> Unit,
    onAnalyze: () -> Unit,
) {
    val currentOutput = remember(service) { service.state.map { it.outputInfo }.distinctUntilChanged() }
    val info by currentOutput.collectAsStateWithLifecycle(service.state.value.outputInfo)
    val output = info.format
    val unknown = stringResource(R.string.playback_output_unknown)
    val route = when (output) {
        is PlaybackFormat.Pcm -> "Android AudioTrack"
        is PlaybackFormat.UsbPcm -> stringResource(R.string.usb_pcm_output_route)
        is PlaybackFormat.Dop, is PlaybackFormat.NativeDsd -> "USB DAC"
        null -> unknown
    }
    val encoding = when (output) {
        is PlaybackFormat.Pcm -> stringResource(if (output.fromDsd) R.string.output_d2p else R.string.output_pcm_float)
        is PlaybackFormat.UsbPcm -> stringResource(R.string.usb_pcm_output_encoding, output.wireBits)
        is PlaybackFormat.Dop -> stringResource(R.string.output_dop)
        is PlaybackFormat.NativeDsd -> stringResource(R.string.output_native_dsd)
        null -> unknown
    }
    val rate = when (output) {
        is PlaybackFormat.Pcm -> stringResource(R.string.playback_sample_rate, output.sampleRateHz)
        is PlaybackFormat.UsbPcm -> stringResource(R.string.playback_sample_rate, output.sampleRateHz)
        is PlaybackFormat.Dop -> stringResource(R.string.playback_sample_rate, output.carrierSampleRateHz)
        is PlaybackFormat.NativeDsd -> stringResource(R.string.playback_dsd_bit_rate, output.dsdBitRate)
        null -> unknown
    }
    val channels = if (output == null) unknown else stringResource(R.string.playback_channels, output.channels)

    ChoiceDialog(R.string.playback_output_details, onDismiss) {
        item(key = "route") { OutputDetail(R.string.playback_output_route, route) }
        item(key = "encoding") { OutputDetail(R.string.playback_output_encoding, encoding) }
        item(key = "rate") {
            val label = when (output) {
                is PlaybackFormat.NativeDsd -> R.string.playback_output_bit_rate
                is PlaybackFormat.Dop -> R.string.playback_output_carrier_rate
                else -> R.string.playback_output_sample_rate
            }
            OutputDetail(label, rate)
        }
        item(key = "channels") { OutputDetail(R.string.playback_output_channels, channels) }
        if (output is PlaybackFormat.UsbPcm) {
            item(key = "source_bits") {
                OutputDetail(R.string.usb_pcm_source_bits, stringResource(R.string.analysis_bits, output.sourceBits))
            }
            item(key = "verification") {
                OutputDetail(
                    R.string.usb_pcm_verification,
                    stringResource(if (info.usbPcmVerified) R.string.usb_pcm_verified else R.string.usb_pcm_unverified),
                )
            }
        }
        item(key = "source_analysis") {
            GlasmioListRow(title = stringResource(R.string.analyze_audio_track), onClick = onAnalyze)
        }
    }
}

private data class OutputInfo(val format: PlaybackFormat?, val usbPcmVerified: Boolean)

private val PlaybackState.outputInfo: OutputInfo
    get() = OutputInfo(format.takeIf { phase == PlaybackPhase.PLAYING || phase == PlaybackPhase.PAUSED }, usbPcmVerified)

@Composable
private fun OutputDetail(@StringRes label: Int, value: String) {
    GlasmioListRow(title = stringResource(label), detail = value, showDisclosure = false)
}
