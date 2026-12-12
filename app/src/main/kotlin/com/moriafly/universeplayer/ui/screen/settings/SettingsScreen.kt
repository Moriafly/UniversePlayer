package com.moriafly.universeplayer.ui.screen.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.lyrics.DEFAULT_LYRIC_SIZE
import com.moriafly.universeplayer.data.playback.TransitionStyle
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.data.settings.SongSort
import com.moriafly.universeplayer.data.settings.SpectrumColor
import com.moriafly.universeplayer.data.settings.SpectrumStyle
import com.moriafly.universeplayer.data.settings.ThemeMode
import com.moriafly.universeplayer.data.settings.WaveformHeight
import com.moriafly.universeplayer.data.settings.playerBackgroundSpeeds
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.ScreenList
import com.moriafly.universeplayer.ui.component.label
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.screen.equalizer.EqualizerScreen
import com.moriafly.universeplayer.ui.screen.player.PlaybackRateControls
import com.moriafly.universeplayer.ui.screen.player.playbackSpeedLabel
import com.moriafly.universeplayer.ui.screen.queuemanager.QueueManager
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle

@Composable
internal fun SettingsScreen(
    page: SettingsPage?,
    preferences: LibraryPreferences,
    viewModel: PlayerViewModel,
    service: PlaybackService?,
    listState: LazyListState,
    bottomPadding: Dp,
    onOpen: (SettingsPage) -> Unit,
    onBack: () -> Unit,
) {
    when (page) {
        null -> ScreenList(
            title = stringResource(R.string.settings),
            listState = listState,
            bottomPadding = bottomPadding,
        ) {
            item {
                SettingsGroup {
                    SettingLink(Setting.LIBRARY, onOpen, symbol = "music.note.square.stack.fill")
                    SettingLink(Setting.APPEARANCE, onOpen, symbol = "circle.lefthalf.filled")
                    SettingLink(Setting.LYRICS, onOpen, symbol = "quote.bubble.fill")
                    SettingLink(Setting.PLAYBACK, onOpen, symbol = "play.circle.fill")
                }
            }
        }
        is Setting -> {
            val playback = preferences.playback
            val lyrics = preferences.lyricsDisplay
            val report = if (page == Setting.SYNC_RESULTS) {
                viewModel.playlistSync.collectAsStateWithLifecycle().value.report
            } else null
            ScreenList(
                title = stringResource(page.title),
                listState = listState,
                bottomPadding = bottomPadding,
                onNavigateBack = onBack,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (page) {
                    Setting.LIBRARY -> librarySettings(preferences, viewModel, onOpen)
                    Setting.APPEARANCE -> appearanceSettings(preferences, viewModel::setPreferences, onOpen)
                    Setting.LYRICS -> lyricsSettings(preferences, viewModel::setPreferences, onOpen)
                    Setting.PLAYBACK -> playbackSettings(preferences, service, viewModel::setPreferences, onOpen)
                    Setting.IMPORT -> item { ImportOptions() }
                    Setting.SYNC_RESULTS -> playlistSyncResults(report)
                    Setting.SORT -> item {
                        SettingChoices(SongSort.entries, preferences.sort, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(sort = it))
                        }
                    }
                    Setting.THEME -> item {
                        SettingChoices(ThemeMode.entries, preferences.theme, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(theme = it))
                        }
                    }
                    Setting.BACKGROUND -> item {
                        SettingChoices(PlayerBackgroundMode.entries, preferences.playerBackground, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(playerBackground = it))
                        }
                    }
                    Setting.BACKGROUND_SPEED -> item {
                        SettingChoices(playerBackgroundSpeeds, preferences.playerBackgroundSpeed, { playbackSpeedLabel(it) }) {
                            viewModel.setPreferences(preferences.copy(playerBackgroundSpeed = it))
                        }
                    }
                    Setting.WAVEFORM_HEIGHT -> item {
                        SettingChoices(WaveformHeight.entries, preferences.waveformHeight, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(waveformHeight = it))
                        }
                    }
                    Setting.SPECTRUM_STYLE -> item {
                        SettingChoices(SpectrumStyle.entries, preferences.spectrumStyle, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(spectrumStyle = it))
                        }
                    }
                    Setting.SPECTRUM_COLOR -> item {
                        SettingChoices(SpectrumColor.entries, preferences.spectrumColor, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(spectrumColor = it))
                        }
                    }
                    Setting.LYRIC_SIZE -> item {
                        SettingChoices(listOf(20, 24, 27, DEFAULT_LYRIC_SIZE, 32, 36), preferences.lyricSize, { it.toString() }) {
                            viewModel.setPreferences(preferences.copy(lyricSize = it))
                        }
                    }
                    Setting.COMPANION_SIZE -> item {
                        SettingChoices(listOf(12, 14, 16, 18, 22, 26), lyrics.companionSize, { it.toString() }) {
                            viewModel.setPreferences(preferences.copy(lyricsDisplay = lyrics.copy(companionSize = it)))
                        }
                    }
                    Setting.OVERLAY_SIZE -> item {
                        SettingChoices(listOf(12, 14, 16, 20, 24, 28), lyrics.floatingSize, { it.toString() }) {
                            viewModel.setPreferences(preferences.copy(lyricsDisplay = lyrics.copy(floatingSize = it)))
                        }
                    }
                    Setting.PLAYBACK_BEHAVIOR -> playbackBehaviorSettings(preferences, viewModel::setPreferences)
                    Setting.PLAYBACK_RATE -> item {
                        SettingsGroup {
                            PlaybackRateControls(playback.rate, service) {
                                viewModel.setPreferences(preferences.copy(playback = playback.copy(rate = it)))
                            }
                        }
                    }
                    Setting.DSD_OUTPUT -> item {
                        if (service == null) {
                            GlasmioProgressIndicator(Modifier.padding(IosPageHorizontalPadding))
                        } else {
                            SettingChoices(
                                options = DsdOutput.entries,
                                current = dsdOutput(service),
                                label = { stringResource(it.label) },
                                onSelect = service::setDsdOutput,
                            )
                        }
                    }
                    Setting.REPLAY_GAIN -> replayGainSettings(playback.replayGain, viewModel)
                    Setting.CROSSFEED -> crossfeedSettings(playback.crossfeed, viewModel)
                    Setting.SLEEP_TIMER -> item { SleepTimerSettings(service) }
                    Setting.TRANSITION_STYLE -> item {
                        SettingChoices(TransitionStyle.entries, playback.transitionStyle, { stringResource(it.label) }) {
                            viewModel.setPreferences(preferences.copy(playback = playback.copy(transitionStyle = it)))
                        }
                    }
                    Setting.CROSSFADE_DURATION -> item {
                        SettingChoices(1..12, playback.crossfadeSeconds, { stringResource(R.string.crossfade_seconds, it) }) {
                            viewModel.setPreferences(preferences.copy(playback = playback.copy(crossfadeSeconds = it)))
                        }
                    }
                }
            }
        }
        is EqualizerPage -> EqualizerScreen(
            page = page,
            listState = listState,
            bottomPadding = bottomPadding,
            onOpen = onOpen,
            onBack = onBack,
        )
        is QueuePage -> QueueManager(
            page = page,
            service = service,
            onOpen = onOpen,
            onBack = onBack,
        ) { close, content ->
            ScreenList(
                title = stringResource(page.title),
                listState = listState,
                bottomPadding = bottomPadding,
                onNavigateBack = close,
                content = content,
            )
        }
    }
}

@Composable
internal fun SettingsGroup(
    @StringRes title: Int? = null,
    content: @Composable () -> Unit,
) {
    Column(Modifier.padding(horizontal = IosPageHorizontalPadding)) {
        if (title != null) {
            GlasmioSectionTitle(stringResource(title))
        }
        GlasmioGroupedList { content() }
    }
}

@Composable
internal fun SettingLink(
    page: SettingsPage,
    onOpen: (SettingsPage) -> Unit,
    value: String? = null,
    symbol: String? = null,
    enabled: Boolean = true,
) {
    GlasmioListRow(
        title = stringResource(page.title),
        detail = value,
        systemName = symbol,
        enabled = enabled,
        onClick = { onOpen(page) },
    )
}

@Composable
internal fun SettingSwitch(
    @StringRes title: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    GlasmioSwitchPreference(
        title = { PlayerText(stringResource(title)) },
        checked = checked,
        onCheckedChange = onCheckedChange,
    )
}

@Composable
internal fun <T> SettingChoices(
    options: Iterable<T>,
    current: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    SettingsGroup {
        for (option in options) {
            val isSelected = option == current
            GlasmioListRow(
                title = label(option),
                modifier = Modifier.semantics { selected = isSelected },
                showDisclosure = false,
                trailing = if (isSelected) ({ SfIcon("checkmark", null, tint = GlasmioTheme.colors.accent) }) else null,
                onClick = { onSelect(option) },
            )
        }
    }
}
