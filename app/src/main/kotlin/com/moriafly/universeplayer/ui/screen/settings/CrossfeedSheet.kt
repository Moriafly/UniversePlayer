package com.moriafly.universeplayer.ui.screen.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.CrossfeedPreset
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt

@Composable
internal fun CrossfeedSheet(viewModel: PlayerViewModel, onDismiss: () -> Unit) {
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val settings = preferences.playback.crossfeed
    ChoiceDialog(R.string.crossfeed, onDismiss) {
        for (preset in CrossfeedPreset.entries) {
            item(key = preset.name) {
                val current = preset == settings.preset
                GlasmioListRow(
                    title = stringResource(preset.label),
                    modifier = Modifier.semantics { selected = current },
                    showDisclosure = false,
                    trailing = if (current) ({ SfIcon("checkmark", null) }) else null,
                    onClick = {
                        val crossfeed = viewModel.preferences.value.playback.crossfeed
                        viewModel.setCrossfeed(crossfeed.copy(preset = preset))
                    },
                )
            }
        }
        item(key = "mix") {
            val label = stringResource(R.string.crossfeed_mix)
            GlasmioListRow(
                title = label,
                detail = stringResource(R.string.crossfeed_percent, settings.mixPercent),
                showDisclosure = false,
            )
            GlasmioSlider(
                value = settings.mixPercent.toFloat(),
                onValueChange = {
                    val crossfeed = viewModel.preferences.value.playback.crossfeed
                    viewModel.setCrossfeed(crossfeed.copy(mixPercent = it.roundToInt()))
                },
                modifier = Modifier.padding(horizontal = 8.dp).semantics { contentDescription = label },
                valueRange = 0f..100f,
                enabled = settings.preset != CrossfeedPreset.OFF,
            )
        }
        item(key = "format") {
            PlayerText(
                text = stringResource(R.string.crossfeed_stereo_pcm),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                color = GlasmioTheme.colors.secondaryContent,
                style = GlasmioTheme.typography.bodySmall,
            )
        }
    }
}

internal val CrossfeedPreset.label: Int
    get() = when (this) {
        CrossfeedPreset.OFF -> R.string.crossfeed_off
        CrossfeedPreset.GENTLE -> R.string.crossfeed_gentle
        CrossfeedPreset.DEFAULT -> R.string.crossfeed_default
        CrossfeedPreset.STRONG -> R.string.crossfeed_strong
    }
