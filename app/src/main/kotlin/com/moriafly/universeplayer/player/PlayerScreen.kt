package com.moriafly.universeplayer.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousRoundedRectangle
import com.moriafly.salt.ui.Item
import com.moriafly.salt.ui.ItemArrowType
import com.moriafly.salt.ui.ItemDropdown
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.popup.PopupMenuItem
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.PlaybackFailure
import com.moriafly.universeplayer.playback.PlaybackFormat
import com.moriafly.universeplayer.playback.PlaybackPhase
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassDimensions
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.navigationGlassBackground
import io.github.neoruaa.glasmio.glass.rememberNavigationInnerShadows

@Composable
internal fun PlayerScreen(
    viewModel: PlayerViewModel,
    onOpenAudio: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isDark = isSystemInDarkTheme()

    SaltTheme(
        configs = SaltConfigs.default(isDarkTheme = isDark),
    ) {
        GlasmioTheme(isDark = isDark) {
            GlasmioBackdropHost(
                modifier = Modifier.fillMaxSize(),
                sampledContent = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        SaltTheme.colors.background,
                                        SaltTheme.colors.highlight.copy(alpha = 0.18f)
                                            .compositeOver(SaltTheme.colors.background),
                                        SaltTheme.colors.background,
                                    )
                                )
                            ),
                    )
                },
                overlayContent = {
                    BoxWithConstraints(
                        modifier = Modifier
                            .safeDrawingPadding()
                            .align(Alignment.Center)
                            .widthIn(max = 480.dp)
                            .fillMaxSize(),
                    ) {
                        val viewportHeight = maxHeight
                        val state = uiState
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(
                                    start = 24.dp,
                                    end = 24.dp,
                                    bottom = 24.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .layout { measurable, constraints ->
                                        val controls = measurable.measure(constraints)
                                        // Center the controls independently of the details below.
                                        val top = ((viewportHeight.roundToPx() - controls.height) / 2)
                                            .coerceAtLeast(24.dp.roundToPx())
                                        layout(controls.width, top + controls.height) {
                                            controls.placeRelative(x = 0, y = top)
                                        }
                                    },
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = GlasmioTheme.typography.headlineLarge,
                                )

                                when (state) {
                                    PlayerUiState.Loading -> Unit
                                    is PlayerUiState.Ready -> PlayerControls(
                                        state = state,
                                        onOpenAudio = onOpenAudio,
                                        onTogglePlayback = viewModel::togglePlayback,
                                        onDsdOutputChange = viewModel::setDsdOutput,
                                    )
                                }
                            }

                            if (state is PlayerUiState.Ready) {
                                PlaybackDetails(state = state)
                            }
                        }
                    }
                },
            )
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun PlayerControls(
    state: PlayerUiState.Ready,
    onOpenAudio: () -> Unit,
    onTogglePlayback: () -> Unit,
    onDsdOutputChange: (DsdOutput) -> Unit,
) {
    Text(text = state.displayName ?: stringResource(R.string.no_audio_selected))

    val playRequested = state.playback.phase == PlaybackPhase.PLAYING ||
        state.playback.phase == PlaybackPhase.PREPARING
    val playbackShape = ContinuousRoundedRectangle(LocalGlassDimensions.current.regularCornerRadius)
    val glassColors = GlasmioTheme.colors
    val glassAppearance = LocalGlassAppearance.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .navigationGlassBackground(
                backdrop = LocalGlassBackdrop.current,
                shape = { playbackShape },
                containerColor = glassColors.container,
                navigationMaterial = glassAppearance.usesBackdrop,
                innerShadows = rememberNavigationInnerShadows(enabled = glassAppearance.usesBackdrop),
                isDark = glassColors.isDark,
                appearance = glassAppearance,
            )
            .clip(playbackShape)
            .clickable(
                enabled = state.displayName != null,
                role = Role.Button,
                onClick = onTogglePlayback,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = stringResource(if (playRequested) R.string.pause else R.string.play))
    }

    ItemDropdown(
        text = stringResource(R.string.dsd_output),
        value = stringResource(state.playback.dsdOutput.label),
    ) {
        for (output in DsdOutput.entries) {
            PopupMenuItem(
                text = stringResource(output.label),
                selected = output == state.playback.dsdOutput,
                onClick = {
                    onDsdOutputChange(output)
                    this.state.dismiss()
                },
            )
        }
    }

    Item(
        text = stringResource(R.string.open_audio),
        onClick = onOpenAudio,
        arrowType = ItemArrowType.Link,
    )
}

@Composable
private fun PlaybackDetails(state: PlayerUiState.Ready) {
    val message = state.playback.failure?.message ?: state.message
    val format = state.playback.format
    if (message != null || format != null) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (message != null) {
                Text(
                    text = stringResource(message),
                    color = SaltTheme.colors.subText,
                )
            }
            if (format != null) {
                val rate = when (format) {
                    is PlaybackFormat.Pcm -> stringResource(R.string.playback_sample_rate, format.sampleRateHz)
                    is PlaybackFormat.Dop -> stringResource(R.string.playback_sample_rate, format.carrierSampleRateHz)
                    is PlaybackFormat.NativeDsd -> stringResource(R.string.playback_dsd_bit_rate, format.dsdBitRate)
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(format.label),
                        color = SaltTheme.colors.subText,
                    )
                    Text(
                        text = rate,
                        color = SaltTheme.colors.subText,
                    )
                    Text(
                        text = stringResource(R.string.playback_channels, format.channels),
                        color = SaltTheme.colors.subText,
                    )
                }
            }
        }
    }
}

private val DsdOutput.label: Int
    get() = when (this) {
        DsdOutput.D2P -> R.string.output_d2p
        DsdOutput.DOP -> R.string.output_dop
        DsdOutput.NATIVE -> R.string.output_native_dsd
    }

private val PlaybackFormat.label: Int
    get() = when (this) {
        is PlaybackFormat.Pcm -> if (fromDsd) R.string.output_d2p else R.string.output_pcm
        is PlaybackFormat.Dop -> R.string.output_dop
        is PlaybackFormat.NativeDsd -> R.string.output_native_dsd
    }

private val PlaybackFailure.message: Int
    get() = when (this) {
        PlaybackFailure.SOURCE -> R.string.playback_failed
        PlaybackFailure.SYSTEM_OUTPUT -> R.string.system_output_failed
        PlaybackFailure.AUDIO_FOCUS -> R.string.audio_focus_failed
        PlaybackFailure.USB_MISSING -> R.string.usb_dac_missing
        PlaybackFailure.USB_MULTIPLE -> R.string.usb_dac_multiple
        PlaybackFailure.USB_PERMISSION -> R.string.usb_dac_permission_denied
        PlaybackFailure.USB_FORMAT -> R.string.usb_dac_format_failed
        PlaybackFailure.USB_STREAM -> R.string.usb_dac_stream_failed
        PlaybackFailure.USB_DISCONNECTED -> R.string.usb_dac_disconnected
    }
