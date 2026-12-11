package com.moriafly.universeplayer.ui.screen.equalizer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.CompressorSettings
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.PeakLimiterSettings
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt

internal fun LazyListScope.dynamicsControls(profile: EqualizerProfile, setProfile: (EqualizerProfile) -> Unit) {
    val compressor = profile.compressor
    val limiter = profile.effectivePeakLimiter
    fun setCompressor(settings: CompressorSettings) = setProfile(profile.copy(compressor = settings))
    fun setLimiter(settings: PeakLimiterSettings) = setProfile(profile.copy(peakLimiter = settings))

    item {
        GlasmioGroupedList {
            GlasmioSwitchPreference(
                title = { PlayerText(stringResource(R.string.eq_compressor)) },
                checked = compressor.enabled,
                onCheckedChange = { setCompressor(compressor.copy(enabled = it)) },
            )
        }
    }
    item {
        DynamicsSlider(R.string.eq_compressor_threshold, compressor.thresholdDb, CompressorSettings.ThresholdRange,
            DynamicsUnit.DECIBEL, compressor.enabled) { setCompressor(compressor.copy(thresholdDb = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_compressor_ratio, compressor.ratio, CompressorSettings.RatioRange,
            DynamicsUnit.RATIO, compressor.enabled) { setCompressor(compressor.copy(ratio = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_compressor_knee, compressor.kneeDb, CompressorSettings.KneeRange,
            DynamicsUnit.DECIBEL, compressor.enabled) { setCompressor(compressor.copy(kneeDb = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_compressor_attack, compressor.attackMillis, CompressorSettings.AttackRange,
            DynamicsUnit.MILLIS, compressor.enabled) { setCompressor(compressor.copy(attackMillis = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_dynamics_release, compressor.releaseMillis, CompressorSettings.ReleaseRange,
            DynamicsUnit.MILLIS, compressor.enabled) { setCompressor(compressor.copy(releaseMillis = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_compressor_makeup, compressor.makeupGainDb, CompressorSettings.MakeupGainRange,
            DynamicsUnit.DECIBEL, compressor.enabled) { setCompressor(compressor.copy(makeupGainDb = it)) }
    }

    item {
        GlasmioGroupedList {
            GlasmioSwitchPreference(
                title = { PlayerText(stringResource(R.string.eq_limiter)) },
                checked = limiter.enabled,
                onCheckedChange = { setLimiter(limiter.copy(enabled = it)) },
            )
        }
    }
    item {
        DynamicsSlider(R.string.eq_limiter_input_gain, limiter.inputGainDb, PeakLimiterSettings.InputGainRange,
            DynamicsUnit.DECIBEL, limiter.enabled) { setLimiter(limiter.copy(inputGainDb = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_limiter_ceiling, limiter.ceilingDb, PeakLimiterSettings.CeilingRange,
            DynamicsUnit.DECIBEL, limiter.enabled) { setLimiter(limiter.copy(ceilingDb = it)) }
    }
    item {
        DynamicsSlider(R.string.eq_dynamics_release, limiter.releaseMillis, PeakLimiterSettings.ReleaseRange,
            DynamicsUnit.MILLIS, limiter.enabled) { setLimiter(limiter.copy(releaseMillis = it)) }
    }
}

private enum class DynamicsUnit(val label: Int, val stepsPerUnit: Double) {
    DECIBEL(R.string.eq_dynamics_db, 10.0),
    RATIO(R.string.eq_dynamics_ratio, 10.0),
    MILLIS(R.string.eq_dynamics_ms, 1.0),
}

@Composable
private fun DynamicsSlider(
    title: Int,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    unit: DynamicsUnit,
    enabled: Boolean,
    onChange: (Double) -> Unit,
) {
    val label = stringResource(title)
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(label)
            PlayerText(stringResource(unit.label, value), color = GlasmioTheme.colors.secondaryContent)
        }
        GlasmioSlider(
            value = value.toFloat(),
            onValueChange = { onChange((it * unit.stepsPerUnit).roundToInt() / unit.stepsPerUnit) },
            modifier = Modifier.semantics { contentDescription = label },
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            enabled = enabled,
        )
    }
}
