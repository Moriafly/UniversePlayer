package com.moriafly.universeplayer.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousRoundedRectangle
import com.moriafly.salt.ui.Item
import com.moriafly.salt.ui.ItemArrowType
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.universeplayer.R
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
                    Column(
                        modifier = Modifier
                            .safeDrawingPadding()
                            .align(Alignment.Center)
                            .widthIn(max = 480.dp)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = GlasmioTheme.typography.headlineLarge,
                        )

                        when (val state = uiState) {
                            PlayerUiState.Loading -> Unit
                            is PlayerUiState.Ready -> PlayerControls(
                                state = state,
                                onOpenAudio = onOpenAudio,
                                onTogglePlayback = viewModel::togglePlayback,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun PlayerControls(
    state: PlayerUiState.Ready,
    onOpenAudio: () -> Unit,
    onTogglePlayback: () -> Unit,
) {
    Text(text = state.displayName ?: stringResource(R.string.no_audio_selected))

    val message = when {
        state.playbackFailed -> R.string.playback_failed
        state.message != null -> state.message
        state.audioDetected == true -> R.string.audio_detected
        state.audioDetected == false -> R.string.audio_probe_failed
        else -> null
    }
    if (message != null) {
        Text(
            text = stringResource(message),
            color = SaltTheme.colors.subText,
        )
    }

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
        Text(text = stringResource(if (state.playWhenReady) R.string.pause else R.string.play))
    }

    Item(
        text = stringResource(R.string.open_audio),
        onClick = onOpenAudio,
        arrowType = ItemArrowType.Link,
    )
}
