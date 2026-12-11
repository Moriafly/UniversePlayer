package com.moriafly.universeplayer.ui.screen.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.PlaylistSyncIssue
import com.moriafly.universeplayer.data.lyrics.DEFAULT_LYRIC_SIZE
import com.moriafly.universeplayer.data.playback.AudioPreloadState
import com.moriafly.universeplayer.data.playback.ReplayGainScanState
import com.moriafly.universeplayer.data.playback.TransitionStyle
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.SpectrumColor
import com.moriafly.universeplayer.data.settings.WaveformHeight
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.data.settings.ThemeMode
import com.moriafly.universeplayer.data.settings.playerBackgroundSpeeds
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.ReplayGainMode
import com.moriafly.universeplayer.playback.ReplayGainSettings
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import com.moriafly.universeplayer.ui.component.label
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.equalizer.EqualizerScreen
import com.moriafly.universeplayer.ui.screen.player.PlaybackRateSheet
import com.moriafly.universeplayer.ui.screen.player.SpectrumStylePicker
import com.moriafly.universeplayer.ui.screen.player.playbackSpeedLabel
import com.moriafly.universeplayer.ui.screen.queuemanager.QueueManagerScreen
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun SettingsScreen(
    preferences: LibraryPreferences,
    viewModel: PlayerViewModel,
    service: PlaybackService?,
    listState: LazyListState,
    bottomPadding: Dp,
    onImport: () -> Unit,
) {
    val context = LocalContext.current
    val onPreferences = viewModel::setPreferences
    var picker by rememberSaveable { mutableIntStateOf(0) }
    val output = if (service != null) {
        val flow = remember(service) { service.state.map { it.dsdOutput }.distinctUntilChanged() }
        flow.collectAsStateWithLifecycle(service.state.value.dsdOutput).value
    } else DsdOutput.D2P
    ScreenList(
        title = stringResource(R.string.settings),
        listState = listState,
        bottomPadding = bottomPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SettingsGroup(R.string.library) {
                SettingRow(R.string.import_audio, onClick = onImport)
                SettingRow(R.string.refresh_library, onClick = viewModel::refreshLibrary)
                SettingRow(R.string.sort, stringResource(preferences.sort.label)) { picker = R.string.sort }
                SettingSwitch(R.string.sort_descending, preferences.descending) { onPreferences(preferences.copy(descending = it)) }
            }
        }
        item { PlaylistFolderSettings(viewModel) }
        item { AudioPreloadSettings(preferences, viewModel) }
        item { BackupSettings(viewModel) }
        item {
            SettingsGroup(R.string.theme) {
                SettingRow(R.string.theme, stringResource(preferences.theme.label)) { picker = R.string.theme }
                SettingRow(R.string.player_background, stringResource(preferences.playerBackground.label)) {
                    picker = R.string.player_background
                }
                if (preferences.playerBackground.hasMotion) {
                    SettingRow(R.string.player_background_speed, playbackSpeedLabel(preferences.playerBackgroundSpeed)) {
                        picker = R.string.player_background_speed
                    }
                }
                SettingSwitch(R.string.waveform_progress, preferences.waveformProgress) {
                    onPreferences(preferences.copy(waveformProgress = it))
                }
                SettingRow(R.string.waveform_height, stringResource(preferences.waveformHeight.label)) {
                    picker = R.string.waveform_height
                }
                SettingRow(R.string.spectrum_style, stringResource(preferences.spectrumStyle.label)) {
                    picker = R.string.spectrum_style
                }
                SettingRow(R.string.spectrum_color, stringResource(preferences.spectrumColor.label)) {
                    picker = R.string.spectrum_color
                }
            }
        }
        item {
            val lyrics = preferences.lyricsDisplay
            SettingsGroup(R.string.lyrics) {
                SettingRow(R.string.lyric_size, preferences.lyricSize.toString()) { picker = R.string.lyric_size }
                SettingRow(R.string.lyrics_companion_size, lyrics.companionSize.toString()) { picker = R.string.lyrics_companion_size }
                SettingSwitch(R.string.lyrics_translations, lyrics.translations) {
                    onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(translations = it)))
                }
                SettingSwitch(R.string.lyrics_pronunciation, lyrics.pronunciation) {
                    onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(pronunciation = it)))
                }
                SettingSwitch(R.string.lyrics_highlight_words, lyrics.highlightWords) {
                    onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(highlightWords = it)))
                }
                SettingSwitch(R.string.keep_lyrics_awake, preferences.keepLyricsAwake) {
                    onPreferences(preferences.copy(keepLyricsAwake = it))
                }
            }
        }
        item {
            val lyrics = preferences.lyricsDisplay
            SettingsGroup(R.string.lyrics_overlay_settings) {
                SettingSwitch(R.string.lyrics_overlay, preferences.floatingLyrics) { enabled ->
                    onPreferences(preferences.copy(floatingLyrics = enabled))
                    if (enabled && !Settings.canDrawOverlays(context)) {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
                    }
                }
                SettingRow(R.string.lyrics_overlay_size, lyrics.floatingSize.toString()) { picker = R.string.lyrics_overlay_size }
                SettingSwitch(R.string.lyrics_overlay_translations, lyrics.floatingTranslations) {
                    onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(floatingTranslations = it)))
                }
                SettingSwitch(R.string.lyrics_overlay_next_line, lyrics.floatingNextLine) {
                    onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(floatingNextLine = it)))
                }
            }
        }
        item {
            SettingsGroup(R.string.now_playing) {
                if (service != null) {
                    SettingRow(R.string.playback_queues) { picker = R.string.playback_queues }
                }
                SettingRow(R.string.playback_rate, playbackSpeedLabel(preferences.playback.rate.speedPercent)) {
                    picker = R.string.playback_rate
                }
                SettingRow(R.string.dsd_output, stringResource(output.label)) { picker = R.string.dsd_output }
                SettingSwitch(R.string.prefer_usb_pcm, preferences.playback.preferUsbPcm) {
                    onPreferences(preferences.copy(playback = preferences.playback.copy(preferUsbPcm = it)))
                }
                val replayGain = preferences.playback.replayGain
                SettingRow(R.string.replay_gain, stringResource(replayGain.mode.label)) {
                    picker = R.string.replay_gain
                }
                SettingRow(R.string.replay_gain_preamp, stringResource(R.string.replay_gain_decibels, replayGain.preampDb)) {
                    picker = R.string.replay_gain_preamp
                }
                SettingSwitch(R.string.replay_gain_prevent_clipping, replayGain.preventClipping) {
                    onPreferences(preferences.copy(playback = preferences.playback.copy(replayGain = replayGain.copy(preventClipping = it))))
                }
                ReplayGainScanRow(viewModel)
                ReplayGainTagRow(viewModel)
                SettingRow(R.string.crossfeed, stringResource(preferences.playback.crossfeed.preset.label)) {
                    picker = R.string.crossfeed
                }
                SettingRow(R.string.equalizer) { picker = R.string.equalizer }
                SettingRow(R.string.sleep_timer) { picker = R.string.sleep_timer }
            }
        }
        item {
            val playback = preferences.playback
            SettingsGroup(R.string.song_transitions) {
                SettingSwitch(R.string.transition_songs, playback.transitionsEnabled) {
                    onPreferences(preferences.copy(playback = playback.copy(transitionsEnabled = it)))
                }
                if (playback.transitionsEnabled) {
                    SettingRow(R.string.transition_style, stringResource(playback.transitionStyle.label)) {
                        picker = R.string.transition_style
                    }
                }
                if (playback.transitionsEnabled && playback.transitionStyle == TransitionStyle.CROSSFADE) {
                    SettingRow(
                        title = R.string.crossfade_duration,
                        value = stringResource(R.string.crossfade_seconds, playback.crossfadeSeconds),
                    ) { picker = R.string.crossfade_duration }
                }
                SettingSwitch(R.string.gapless_playback, playback.gaplessPlayback) {
                    onPreferences(preferences.copy(playback = playback.copy(gaplessPlayback = it)))
                }
            }
        }
        item {
            val playback = preferences.playback
            SettingsGroup(R.string.playback_behavior) {
                SettingSwitch(R.string.local_autoplay, playback.localAutoplay) {
                    onPreferences(preferences.copy(playback = playback.copy(localAutoplay = it)))
                }
                SettingSwitch(R.string.skip_unavailable_tracks, playback.skipUnavailable) {
                    onPreferences(preferences.copy(playback = playback.copy(skipUnavailable = it)))
                }
                SettingSwitch(R.string.restart_with_previous, playback.restartOnPrevious) {
                    onPreferences(preferences.copy(playback = playback.copy(restartOnPrevious = it)))
                }
                SettingSwitch(R.string.restore_playback_position, playback.restorePosition) {
                    onPreferences(preferences.copy(playback = playback.copy(restorePosition = it)))
                }
                SettingSwitch(R.string.resume_playback_on_launch, playback.resumeOnLaunch) {
                    onPreferences(preferences.copy(playback = playback.copy(resumeOnLaunch = it)))
                }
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
    val dismiss = { picker = 0 }
    when (picker) {
        R.string.theme -> ChoiceDialog(picker, dismiss) {
            ThemeMode.entries.forEach { theme ->
                DialogOption(theme.label) {
                    onPreferences(preferences.copy(theme = theme))
                    dismiss()
                }
            }
        }
        R.string.player_background -> ChoiceDialog(picker, dismiss) {
            PlayerBackgroundMode.entries.forEach { mode ->
                DialogOption(mode.label) {
                    onPreferences(preferences.copy(playerBackground = mode))
                    dismiss()
                }
            }
        }
        R.string.player_background_speed -> ChoiceDialog(picker, dismiss) {
            items(playerBackgroundSpeeds) { speed ->
                GlasmioListRow(
                    title = playbackSpeedLabel(speed),
                    onClick = {
                        onPreferences(preferences.copy(playerBackgroundSpeed = speed))
                        dismiss()
                    },
                    showDisclosure = false,
                )
            }
        }
        R.string.sort -> ChoiceDialog(picker, dismiss) {
            SongSort.entries.forEach { sort ->
                DialogOption(sort.label) {
                    onPreferences(preferences.copy(sort = sort))
                    dismiss()
                }
            }
        }
        R.string.lyric_size, R.string.lyrics_companion_size, R.string.lyrics_overlay_size -> ChoiceDialog(picker, dismiss) {
            val sizes = when (picker) {
                R.string.lyric_size -> listOf(20, 24, 27, DEFAULT_LYRIC_SIZE, 32, 36)
                R.string.lyrics_companion_size -> listOf(12, 14, 16, 18, 22, 26)
                else -> listOf(12, 14, 16, 20, 24, 28)
            }
            items(sizes) { size ->
                GlasmioButton({
                    val updated = when (picker) {
                        R.string.lyric_size -> preferences.copy(lyricSize = size)
                        R.string.lyrics_companion_size -> preferences.copy(
                            lyricsDisplay = preferences.lyricsDisplay.copy(companionSize = size),
                        )
                        else -> preferences.copy(lyricsDisplay = preferences.lyricsDisplay.copy(floatingSize = size))
                    }
                    onPreferences(updated)
                    dismiss()
                }, Modifier.fillMaxWidth()) { PlayerText(size.toString()) }
            }
        }
        R.string.dsd_output -> ChoiceDialog(picker, dismiss) {
            DsdOutput.entries.forEach { setting ->
                DialogOption(setting.label) {
                    service?.setDsdOutput(setting)
                    dismiss()
                }
            }
        }
        R.string.playback_queues -> if (service != null) QueueManagerScreen(service, dismiss)
        R.string.sleep_timer -> SleepTimer(dismiss) { service?.setSleepTimer(it) }
        R.string.equalizer -> EqualizerScreen(onDismiss = dismiss)
        R.string.playback_rate -> PlaybackRateSheet(
            rate = preferences.playback.rate,
            service = service,
            onChange = { onPreferences(preferences.copy(playback = preferences.playback.copy(rate = it))) },
            onDismiss = dismiss,
        )
        R.string.crossfeed -> CrossfeedSheet(viewModel, dismiss)
        R.string.replay_gain -> ChoiceDialog(picker, dismiss) {
            ReplayGainMode.entries.forEach { mode ->
                DialogOption(mode.label) {
                    val playback = preferences.playback
                    onPreferences(preferences.copy(playback = playback.copy(replayGain = playback.replayGain.copy(mode = mode))))
                    dismiss()
                }
            }
        }
        R.string.replay_gain_preamp -> ChoiceDialog(picker, dismiss) {
            item {
                val decibels = preferences.playback.replayGain.preampDb
                val label = stringResource(R.string.replay_gain_preamp)
                val range = ReplayGainSettings.PreampRange
                GlasmioListRow(stringResource(R.string.replay_gain_decibels, decibels), showDisclosure = false)
                GlasmioSlider(
                    value = decibels.toFloat(),
                    onValueChange = { value ->
                        val current = viewModel.preferences.value
                        val playback = current.playback
                        val updated = playback.replayGain.copy(preampDb = value.roundToInt())
                        if (updated != playback.replayGain) {
                            onPreferences(current.copy(playback = playback.copy(replayGain = updated)))
                        }
                    },
                    modifier = Modifier.semantics { contentDescription = label },
                    valueRange = range.first.toFloat()..range.last.toFloat(),
                )
            }
        }
        R.string.crossfade_duration -> ChoiceDialog(picker, dismiss) {
            items((1..12).toList()) { seconds ->
                GlasmioListRow(
                    title = stringResource(R.string.crossfade_seconds, seconds),
                    showDisclosure = false,
                    onClick = {
                        onPreferences(preferences.copy(playback = preferences.playback.copy(crossfadeSeconds = seconds)))
                        dismiss()
                    },
                )
            }
        }
        R.string.transition_style -> ChoiceDialog(picker, dismiss) {
            TransitionStyle.entries.forEach { style ->
                DialogOption(style.label) {
                    onPreferences(preferences.copy(playback = preferences.playback.copy(transitionStyle = style)))
                    dismiss()
                }
            }
        }
        R.string.waveform_height -> ChoiceDialog(picker, dismiss) {
            for (height in WaveformHeight.entries) {
                DialogOption(height.label) {
                    onPreferences(preferences.copy(waveformHeight = height))
                    dismiss()
                }
            }
        }
        R.string.spectrum_style -> SpectrumStylePicker(preferences.spectrumStyle, dismiss) {
            onPreferences(preferences.copy(spectrumStyle = it))
        }
        R.string.spectrum_color -> ChoiceDialog(picker, dismiss) {
            for (color in SpectrumColor.entries) {
                DialogOption(color.label) {
                    onPreferences(preferences.copy(spectrumColor = color))
                    dismiss()
                }
            }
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

@Composable
private fun AudioPreloadSettings(preferences: LibraryPreferences, viewModel: PlayerViewModel) {
    val state by viewModel.audioPreload.collectAsStateWithLifecycle()
    val current = state
    val progress = when (current) {
        is AudioPreloadState.Running -> current.progress
        is AudioPreloadState.Complete -> current.progress
        is AudioPreloadState.Cancelled -> current.progress
        is AudioPreloadState.Stopping -> current.progress
        else -> null
    }
    val status = when (current) {
        AudioPreloadState.Idle -> R.string.audio_preload_idle
        is AudioPreloadState.Running -> R.string.audio_preload_running
        is AudioPreloadState.Complete -> R.string.audio_preload_complete
        is AudioPreloadState.Cancelled -> R.string.audio_preload_cancelled
        is AudioPreloadState.Stopping -> R.string.audio_preload_stopping
        AudioPreloadState.Failed -> R.string.audio_preload_failed
    }
    SettingsGroup(R.string.audio_preload_title) {
        SettingSwitch(R.string.audio_preload_automatic, preferences.audioPreloadAfterScan) {
            viewModel.setPreferences(viewModel.preferences.value.copy(audioPreloadAfterScan = it))
        }
        GlasmioListRow(
            title = stringResource(status),
            subtitle = progress?.currentTitle ?: progress?.let {
                stringResource(R.string.audio_preload_result, it.analyzed, it.reused, it.failed)
            } ?: stringResource(R.string.audio_preload_description),
            detail = progress?.let { stringResource(R.string.audio_preload_count, it.processed, it.total) } ?: "—",
            showDisclosure = false,
        )
        val active = current is AudioPreloadState.Running || current is AudioPreloadState.Stopping
        GlasmioListRow(
            title = stringResource(if (active) R.string.audio_preload_stop else if (current is AudioPreloadState.Cancelled) {
                R.string.audio_preload_continue
            } else R.string.audio_preload_start),
            showDisclosure = false,
            enabled = current !is AudioPreloadState.Stopping,
            onClick = if (active) viewModel::cancelAudioPreload else viewModel::startAudioPreload,
        )
    }
}

private val ReplayGainMode.label: Int get() = when (this) {
    ReplayGainMode.OFF -> R.string.replay_gain_off
    ReplayGainMode.TRACK -> R.string.replay_gain_track
    ReplayGainMode.ALBUM -> R.string.replay_gain_album
}

@Composable
internal fun SleepTimer(onDismiss: () -> Unit, onSet: (Int?) -> Unit) {
    ChoiceDialog(R.string.sleep_timer, onDismiss) {
        DialogOption(R.string.timer_off) {
            onSet(null)
            onDismiss()
        }
        items(listOf(5, 15, 30, 45, 60, 90)) { minutes ->
            GlasmioButton({
                onSet(minutes)
                onDismiss()
            }, Modifier.fillMaxWidth()) { PlayerText(stringResource(R.string.timer_minutes, minutes)) }
        }
    }
}

@Composable
private fun PlaylistFolderSettings(viewModel: PlayerViewModel) {
    val documents = LocalPlayerDocuments.current
    val sync by viewModel.playlistSync.collectAsStateWithLifecycle()
    var showReport by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(R.string.playlist_sync) {
        GlasmioListRow(
            title = stringResource(R.string.playlist_sync_choose_folder),
            detail = sync.folderName,
            onClick = documents::choosePlaylistSyncFolder.takeUnless { sync.running },
        )
        if (sync.folder != null) {
            GlasmioListRow(
                title = stringResource(if (sync.running) R.string.playlist_sync_running else R.string.playlist_sync_now),
                onClick = if (sync.running) null else ({ viewModel.syncPlaylists() }),
                showDisclosure = false,
            )
            SettingSwitch(R.string.playlist_sync_automatic, sync.automatic, viewModel::setAutomaticPlaylistSync)
            if (sync.report != null) {
                SettingRow(R.string.playlist_sync_results) { showReport = true }
            }
            GlasmioListRow(
                title = stringResource(R.string.playlist_sync_disconnect),
                onClick = if (sync.running) null else viewModel::removePlaylistSyncFolder,
                showDisclosure = false,
            )
        }
    }
    val report = sync.report
    if (showReport && report != null) {
        val summary = LocalContext.current.playlistSyncSummary(report)
        ChoiceDialog(R.string.playlist_sync_results, { showReport = false }) {
            item { PlayerText(summary, Modifier.padding(8.dp)) }
            items(report.issues) { issue ->
                val reason = when (issue.reason) {
                    PlaylistSyncIssue.Reason.UNMATCHED_TRACKS -> stringResource(R.string.playlist_sync_unmatched, issue.count)
                    PlaylistSyncIssue.Reason.MISSING_FILE -> stringResource(R.string.playlist_sync_missing)
                    PlaylistSyncIssue.Reason.UNAVAILABLE -> stringResource(R.string.playlist_sync_unavailable)
                    PlaylistSyncIssue.Reason.CHANGED_DURING_SYNC -> stringResource(R.string.playlist_sync_changed)
                    PlaylistSyncIssue.Reason.RECOVERY_PENDING -> stringResource(R.string.playlist_sync_recovery_pending, issue.count)
                }
                if (issue.path.isNotBlank()) {
                    GlasmioListRow(title = issue.path, subtitle = reason, showDisclosure = false)
                } else {
                    PlayerText(reason, Modifier.padding(8.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: Int, content: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = IosPageHorizontalPadding)) {
        GlasmioSectionTitle(stringResource(title))
        GlasmioGroupedList { content() }
    }
}

@Composable
private fun SettingRow(title: Int, value: String? = null, onClick: () -> Unit) {
    GlasmioListRow(title = stringResource(title), detail = value, onClick = onClick)
}

@Composable
private fun SettingSwitch(title: Int, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    GlasmioSwitchPreference(
        title = { PlayerText(stringResource(title)) },
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}
