package com.moriafly.universeplayer.ui.screen.settings

import android.Manifest
import android.app.AlertDialog
import android.os.Build
import android.widget.EditText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.playback.ReplayGainScanState
import com.moriafly.universeplayer.data.playback.TransitionStyle
import com.moriafly.universeplayer.data.playback.artworkSpeeds
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.playback.CrossfeedPreset
import com.moriafly.universeplayer.playback.CrossfeedSettings
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.ReplayGainMode
import com.moriafly.universeplayer.playback.ReplayGainSettings
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.label
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.player.SleepCountdown
import com.moriafly.universeplayer.ui.screen.player.playbackSpeedLabel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt

internal fun LazyListScope.playbackSettings(
    preferences: LibraryPreferences,
    service: PlaybackService?,
    onPreferences: (LibraryPreferences) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    val playback = preferences.playback
    item {
        SettingsGroup {
            SettingLink(Setting.PLAYBACK_BEHAVIOR, onOpen)
            SettingLink(QueuePage.Queues, onOpen, enabled = service != null)
            SettingLink(Setting.PLAYBACK_RATE, onOpen, playbackSpeedLabel(playback.rate.speedPercent))
            SettingLink(Setting.SLEEP_TIMER, onOpen, enabled = service != null)
        }
    }
    item {
        SettingsGroup {
            SettingLink(
                page = Setting.DSD_OUTPUT,
                onOpen = onOpen,
                value = service?.let { stringResource(dsdOutput(it).label) },
                enabled = service != null,
            )
            SettingSwitch(R.string.prefer_usb_pcm, playback.preferUsbPcm) {
                onPreferences(preferences.copy(playback = playback.copy(preferUsbPcm = it)))
            }
            SettingLink(Setting.REPLAY_GAIN, onOpen, stringResource(playback.replayGain.mode.label))
            SettingLink(Setting.CROSSFEED, onOpen, stringResource(playback.crossfeed.preset.label))
            SettingLink(EqualizerPage.CONTROLS, onOpen)
        }
    }
    item {
        val context = LocalContext.current
        SettingsGroup {
            SettingSwitch(R.string.animated_artwork, playback.animatedArtwork) {
                onPreferences(preferences.copy(playback = playback.copy(animatedArtwork = it)))
            }
            if (playback.animatedArtwork) {
                SettingSwitch(R.string.artwork_loop_pause, playback.artworkLoopPause) {
                    onPreferences(preferences.copy(playback = playback.copy(artworkLoopPause = it)))
                }
                val labels = artworkSpeeds.map { "${it}×" }.toTypedArray()
                GlasmioListRow(
                    title = stringResource(R.string.artwork_speed),
                    detail = "${playback.artworkSpeed}×",
                    onClick = {
                        AlertDialog.Builder(context)
                            .setTitle(R.string.artwork_speed)
                            .setSingleChoiceItems(labels, artworkSpeeds.indexOf(playback.artworkSpeed)) { dialog, index ->
                                onPreferences(preferences.copy(playback = playback.copy(artworkSpeed = artworkSpeeds[index])))
                                dialog.dismiss()
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    },
                )
                GlasmioListRow(
                    title = stringResource(R.string.artwork_names),
                    detail = playback.artworkNames.lines().count { it.isNotBlank() }.toString(),
                    onClick = {
                        val input = EditText(context).apply {
                            setText(playback.artworkNames)
                            setMinLines(5)
                            setMaxLines(10)
                            setHorizontallyScrolling(false)
                        }
                        AlertDialog.Builder(context)
                            .setTitle(R.string.artwork_names)
                            .setMessage(R.string.artwork_hint)
                            .setView(input)
                            .setNegativeButton(R.string.cancel, null)
                            .setPositiveButton(R.string.save) { _, _ ->
                                onPreferences(preferences.copy(playback = playback.copy(artworkNames = input.text.toString())))
                            }.show()
                    },
                )
                if (Build.VERSION.SDK_INT >= 33) {
                    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                    GlasmioListRow(
                        title = stringResource(R.string.artwork_access),
                        onClick = { access.launch(Manifest.permission.READ_MEDIA_VIDEO) },
                    )
                }
            }
        }
    }
    item {
        SettingsGroup(R.string.song_transitions) {
            SettingSwitch(R.string.transition_songs, playback.transitionsEnabled) {
                onPreferences(preferences.copy(playback = playback.copy(transitionsEnabled = it)))
            }
            if (playback.transitionsEnabled) {
                SettingLink(Setting.TRANSITION_STYLE, onOpen, stringResource(playback.transitionStyle.label))
                if (playback.transitionStyle == TransitionStyle.CROSSFADE) {
                    SettingLink(
                        page = Setting.CROSSFADE_DURATION,
                        onOpen = onOpen,
                        value = stringResource(R.string.crossfade_seconds, playback.crossfadeSeconds),
                    )
                }
            }
            SettingSwitch(R.string.gapless_playback, playback.gaplessPlayback) {
                onPreferences(preferences.copy(playback = playback.copy(gaplessPlayback = it)))
            }
        }
    }
}

internal fun LazyListScope.playbackBehaviorSettings(
    preferences: LibraryPreferences,
    onPreferences: (LibraryPreferences) -> Unit,
) {
    val playback = preferences.playback
    item {
        SettingsGroup {
            SettingSwitch(R.string.local_autoplay, playback.localAutoplay) {
                onPreferences(preferences.copy(playback = playback.copy(localAutoplay = it)))
            }
            SettingSwitch(R.string.skip_unavailable_tracks, playback.skipUnavailable) {
                onPreferences(preferences.copy(playback = playback.copy(skipUnavailable = it)))
            }
            SettingSwitch(R.string.restart_with_previous, playback.restartOnPrevious) {
                onPreferences(preferences.copy(playback = playback.copy(restartOnPrevious = it)))
            }
        }
    }
    item {
        SettingsGroup {
            SettingSwitch(R.string.restore_playback_position, playback.restorePosition) {
                onPreferences(preferences.copy(playback = playback.copy(restorePosition = it)))
            }
            SettingSwitch(R.string.resume_playback_on_launch, playback.resumeOnLaunch) {
                onPreferences(preferences.copy(playback = playback.copy(resumeOnLaunch = it)))
            }
        }
    }
    item {
        SettingsGroup {
            SettingSwitch(R.string.allow_concurrent_playback, playback.allowConcurrentPlayback) {
                onPreferences(preferences.copy(playback = playback.copy(allowConcurrentPlayback = it)))
            }
            SettingSwitch(R.string.pause_on_usb_audio_connect, playback.pauseOnUsbAudioConnect) {
                onPreferences(preferences.copy(playback = playback.copy(pauseOnUsbAudioConnect = it)))
            }
            SettingSwitch(R.string.pause_on_bluetooth_audio_connect, playback.pauseOnBluetoothAudioConnect) {
                onPreferences(preferences.copy(playback = playback.copy(pauseOnBluetoothAudioConnect = it)))
            }
        }
    }
}

@Composable
internal fun dsdOutput(service: PlaybackService): DsdOutput {
    val playback = service.state.collectAsStateWithLifecycle()
    return remember(playback) { derivedStateOf { playback.value.dsdOutput } }.value
}

internal fun LazyListScope.replayGainSettings(
    settings: ReplayGainSettings,
    viewModel: PlayerViewModel,
) {
    fun update(change: ReplayGainSettings.() -> ReplayGainSettings) {
        val current = viewModel.preferences.value
        val playback = current.playback
        val updated = playback.replayGain.change()
        if (updated != playback.replayGain) {
            viewModel.setPreferences(current.copy(playback = playback.copy(replayGain = updated)))
        }
    }

    item {
        SettingChoices(ReplayGainMode.entries, settings.mode, { stringResource(it.label) }) { mode ->
            update { copy(mode = mode) }
        }
    }
    item {
        SettingsGroup {
            val label = stringResource(R.string.replay_gain_preamp)
            val range = ReplayGainSettings.PreampRange
            GlasmioListRow(title = label, detail = stringResource(R.string.replay_gain_decibels, settings.preampDb))
            GlasmioSlider(
                value = settings.preampDb.toFloat(),
                onValueChange = { value -> update { copy(preampDb = value.roundToInt()) } },
                modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = label },
                valueRange = range.first.toFloat()..range.last.toFloat(),
            )
            SettingSwitch(R.string.replay_gain_prevent_clipping, settings.preventClipping) { enabled ->
                update { copy(preventClipping = enabled) }
            }
        }
    }
    item {
        SettingsGroup {
            ReplayGainScanRow(viewModel)
            ReplayGainTagRow(viewModel)
        }
    }
}

@Composable
private fun ReplayGainScanRow(viewModel: PlayerViewModel) {
    val state by viewModel.replayGainScan.collectAsStateWithLifecycle()
    val current = state
    val detail = when (current) {
        ReplayGainScanState.Idle -> stringResource(R.string.replay_gain_scan_local)
        is ReplayGainScanState.Running -> stringResource(
            R.string.audio_preload_count, current.progress.processed, current.progress.total,
        )
        is ReplayGainScanState.Complete -> stringResource(
            R.string.replay_gain_scan_result, current.progress.tracks, current.progress.albums, current.progress.skipped,
        )
        ReplayGainScanState.Cancelled -> stringResource(R.string.replay_gain_scan_cancelled)
        ReplayGainScanState.Failed -> stringResource(R.string.replay_gain_scan_failed)
    }
    val running = current is ReplayGainScanState.Running
    GlasmioListRow(
        title = stringResource(if (running) R.string.replay_gain_scan_stop else R.string.replay_gain_scan),
        subtitle = detail,
        showDisclosure = false,
        onClick = if (running) viewModel::cancelReplayGainScan else viewModel::startReplayGainScan,
    )
}

private val ReplayGainMode.label: Int get() = when (this) {
    ReplayGainMode.OFF -> R.string.replay_gain_off
    ReplayGainMode.TRACK -> R.string.replay_gain_track
    ReplayGainMode.ALBUM -> R.string.replay_gain_album
}

internal fun LazyListScope.crossfeedSettings(
    settings: CrossfeedSettings,
    viewModel: PlayerViewModel,
) {
    item {
        SettingChoices(CrossfeedPreset.entries, settings.preset, { stringResource(it.label) }) { preset ->
            viewModel.setCrossfeed(viewModel.preferences.value.playback.crossfeed.copy(preset = preset))
        }
    }
    item {
        SettingsGroup {
            val label = stringResource(R.string.crossfeed_mix)
            GlasmioListRow(title = label, detail = stringResource(R.string.crossfeed_percent, settings.mixPercent))
            GlasmioSlider(
                value = settings.mixPercent.toFloat(),
                onValueChange = {
                    val crossfeed = viewModel.preferences.value.playback.crossfeed
                    viewModel.setCrossfeed(crossfeed.copy(mixPercent = it.roundToInt()))
                },
                modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = label },
                valueRange = 0f..100f,
                enabled = settings.preset != CrossfeedPreset.OFF,
            )
        }
        PlayerText(
            text = stringResource(R.string.crossfeed_stereo_pcm),
            modifier = Modifier.padding(horizontal = IosPageHorizontalPadding + 16.dp, vertical = 6.dp),
            color = GlasmioTheme.colors.secondaryContent,
            style = GlasmioTheme.typography.bodySmall,
        )
    }
}

private val CrossfeedPreset.label: Int
    get() = when (this) {
        CrossfeedPreset.OFF -> R.string.crossfeed_off
        CrossfeedPreset.GENTLE -> R.string.crossfeed_gentle
        CrossfeedPreset.DEFAULT -> R.string.crossfeed_default
        CrossfeedPreset.STRONG -> R.string.crossfeed_strong
    }

@Composable
internal fun SleepTimer(onDismiss: () -> Unit, onSet: (Int?) -> Unit) {
    ChoiceDialog(R.string.sleep_timer, onDismiss) {
        item {
            SleepTimerOptions {
                onSet(it)
                onDismiss()
            }
        }
    }
}

@Composable
internal fun SleepTimerSettings(service: PlaybackService?) {
    val until = service?.queue?.collectAsStateWithLifecycle()?.value?.sleepUntil
    SettingsGroup {
        SleepTimerOptions(enabled = service != null) { service?.setSleepTimer(it) }
    }
    if (until != null) {
        Box(Modifier.padding(horizontal = IosPageHorizontalPadding + 16.dp, vertical = 6.dp)) {
            SleepCountdown(until)
        }
    }
}

@Composable
private fun SleepTimerOptions(
    enabled: Boolean = true,
    onSet: (Int?) -> Unit,
) {
    GlasmioListRow(
        title = stringResource(R.string.timer_off),
        enabled = enabled,
        showDisclosure = false,
        onClick = { onSet(null) },
    )
    for (minutes in listOf(5, 15, 30, 45, 60, 90)) {
        GlasmioListRow(
            title = stringResource(R.string.timer_minutes, minutes),
            enabled = enabled,
            showDisclosure = false,
            onClick = { onSet(minutes) },
        )
    }
}
