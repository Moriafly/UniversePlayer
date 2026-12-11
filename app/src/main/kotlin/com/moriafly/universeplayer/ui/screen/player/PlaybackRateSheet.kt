package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.PlaybackRate
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.DialogOption
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun playbackSpeedLabel(speedPercent: Int): String {
    val locale = LocalConfiguration.current.locales[0]
    val number = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 } }
    return stringResource(R.string.playback_speed_multiplier, number.format(speedPercent / 100.0))
}

@Composable
internal fun PlaybackRateSheet(
    rate: PlaybackRate,
    service: PlaybackService?,
    onChange: (PlaybackRate) -> Unit,
    onDismiss: () -> Unit,
) {
    val enabled: Boolean
    val rejected: Boolean
    if (service == null) {
        enabled = true
        rejected = false
    } else {
        val current = service.state.value
        val flow = remember(service) {
            service.state.map { it.supportsRateAdjustment to it.rateAdjustmentRejected }.distinctUntilChanged()
        }
        val status by flow.collectAsStateWithLifecycle(current.supportsRateAdjustment to current.rateAdjustmentRejected)
        enabled = status.first
        rejected = status.second
    }
    ChoiceDialog(R.string.playback_rate, onDismiss) {
        item {
            RateSlider(
                label = stringResource(R.string.playback_speed),
                valueText = playbackSpeedLabel(rate.speedPercent),
                value = rate.speedPercent,
                range = PlaybackRate.SPEED_RANGE,
                enabled = enabled,
                onChange = { value -> onChange(rate.copy(speedPercent = (value / 5f).roundToInt() * 5)) },
            )
            FlowRow(
                modifier = Modifier.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(75, 100, 125, 150, 200).forEach { percent ->
                    val active = rate.speedPercent == percent
                    GlasmioButton(
                        onClick = { onChange(rate.copy(speedPercent = percent)) },
                        modifier = Modifier.semantics { selected = active },
                        enabled = enabled,
                        style = GlassSurfaceStyle.Navigation,
                    ) {
                        PlayerText(
                            text = playbackSpeedLabel(percent),
                            color = if (active) GlasmioTheme.colors.accent else GlasmioTheme.colors.content,
                        )
                    }
                }
            }
        }
        item {
            val pitch = rate.pitchSemitones
            RateSlider(
                label = stringResource(R.string.playback_pitch),
                valueText = if (pitch == 0) stringResource(R.string.original_pitch)
                else stringResource(R.string.pitch_semitones, pitch),
                value = pitch,
                range = PlaybackRate.PITCH_RANGE,
                enabled = enabled,
                onChange = { onChange(rate.copy(pitchSemitones = it)) },
            )
        }
        if (!enabled || rejected) {
            item {
                PlayerText(
                    text = stringResource(if (enabled) R.string.playback_rate_rejected else R.string.playback_rate_dsd),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    color = GlasmioTheme.colors.secondaryContent,
                    style = GlasmioTheme.typography.bodySmall,
                )
            }
        }
        if (enabled && rate != PlaybackRate()) {
            DialogOption(R.string.reset_playback_rate) { onChange(PlaybackRate()) }
        }
    }
}

@Composable
private fun RateSlider(
    label: String,
    valueText: String,
    value: Int,
    range: IntRange,
    enabled: Boolean,
    onChange: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayerText(label, Modifier.weight(1f))
            PlayerText(valueText, color = GlasmioTheme.colors.secondaryContent)
        }
        GlasmioSlider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}
