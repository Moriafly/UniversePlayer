package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.LocalWaveforms
import com.moriafly.universeplayer.data.playback.waveformSource
import com.moriafly.universeplayer.data.settings.WaveformHeight
import kotlin.math.sqrt

internal data class PlayerWaveform(val peaks: FloatArray, val height: WaveformHeight)

@Composable
internal fun rememberPlayerWaveform(song: Song, height: WaveformHeight): PlayerWaveform? {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val source = song.waveformSource()
    var peaks by remember(source) { mutableStateOf<FloatArray?>(null) }
    LaunchedEffect(context, lifecycle, source) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (peaks == null) peaks = LocalWaveforms.load(context, source)
        }
    }
    val resolved = peaks
    return remember(resolved, height) { resolved?.let { PlayerWaveform(it, height) } }
}

@Composable
internal fun PlayerWaveformTrack(
    waveform: PlayerWaveform,
    fraction: Float,
    rightToLeft: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val progress by rememberUpdatedState(fraction)
    Box(modifier.drawWithCache {
        val peaks = waveform.peaks
        val bars = (size.width / 3.dp.toPx()).toInt().coerceIn(1, peaks.size)
        val slot = size.width / bars
        val barWidth = slot * 0.62f
        val heightLimit = size.height * waveform.height.scale
        val minimum = minOf(1.5.dp.toPx(), heightLimit)
        val maximum = (peaks.maxOrNull() ?: 0f).coerceAtLeast(0.05f)
        val outline = Path().apply {
            for (index in 0 until bars) {
                val first = index * peaks.size / bars
                val end = (index + 1) * peaks.size / bars
                var peak = 0f
                for (bin in first until end) peak = maxOf(peak, peaks[bin])
                val height = minimum + (heightLimit - minimum) * sqrt(peak / maximum)
                val top = (size.height - height) / 2
                val column = if (rightToLeft) bars - 1 - index else index
                val left = slot * column + (slot - barWidth) / 2
                addRoundRect(RoundRect(left, top, left + barWidth, top + height, CornerRadius(barWidth / 2)))
            }
        }
        onDrawBehind {
            drawPath(outline, color.copy(alpha = 0.5f))
            val filled = size.width * progress
            if (filled > 0f) {
                val left = if (rightToLeft) size.width - filled else 0f
                clipRect(left = left, right = left + filled) { drawPath(outline, color) }
            }
        }
    })
}
