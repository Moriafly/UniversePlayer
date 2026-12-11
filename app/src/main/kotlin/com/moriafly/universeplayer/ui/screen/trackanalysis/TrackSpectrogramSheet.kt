package com.moriafly.universeplayer.ui.screen.trackanalysis

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.playback.AudioSpectrogram
import com.moriafly.universeplayer.playback.AudioTrackAnalysis
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.playbackTime
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun TrackSpectrogramSheet(report: AudioTrackAnalysis, spectrogram: AudioSpectrogram, onDismiss: () -> Unit) {
    var selectedChannel by rememberSaveable { mutableIntStateOf(-1) }
    var choosingChannel by rememberSaveable { mutableStateOf(false) }
    val channel = selectedChannel.takeIf { it in 0 until spectrogram.channelViews }
    if (choosingChannel) {
        ChoiceDialog(R.string.analysis_channel_select, { choosingChannel = false }) {
            items((-1 until spectrogram.channelViews).toList()) { choice ->
                GlasmioListRow(
                    title = channelLabel(choice.takeIf { it >= 0 }),
                    showDisclosure = false,
                    onClick = {
                        selectedChannel = choice
                        choosingChannel = false
                    },
                )
            }
        }
    } else {
        ChoiceDialog(R.string.analysis_spectrogram, onDismiss) {
            if (spectrogram.channelViews > 1) {
                item {
                    GlasmioListRow(
                        title = stringResource(R.string.analysis_channel_select),
                        detail = channelLabel(channel),
                        onClick = { choosingChannel = true },
                    )
                }
            }
            item {
                key(channel) {
                    SpectrogramPlot(report = report, spectrogram = spectrogram, channel = channel)
                }
            }
        }
    }
}

@Composable
private fun channelLabel(channel: Int?): String = if (channel == null) stringResource(R.string.analysis_all_channels)
else stringResource(R.string.analysis_channel_number, channel + 1)

@Composable
private fun SpectrogramPlot(report: AudioTrackAnalysis, spectrogram: AudioSpectrogram, channel: Int?) {
    val image by produceState<ImageBitmap?>(null, spectrogram) { value = renderSpectrogram(spectrogram, channel) }
    var inspected by remember { mutableStateOf<SpectrogramCell?>(null) }
    val horizontalScale = if (spectrogram.columns == 1) 1.0
    else spectrogram.framesPerColumn.toDouble() * spectrogram.columns / report.frameCount
    val middleHz = sqrt(spectrogram.minimumHz * spectrogram.maximumHz)
    val description = stringResource(R.string.analysis_spectrogram_accessibility)
    val compactTime = report.durationSeconds >= 60.0
    GlasmioGroupedList {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.height(184.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                    AxisLabel(frequency(spectrogram.maximumHz))
                    AxisLabel(frequency(middleHz))
                    AxisLabel(frequency(spectrogram.minimumHz))
                }
                Column(Modifier.weight(1f)) {
                    Canvas(
                        Modifier.fillMaxWidth().height(184.dp)
                            .pointerInput(spectrogram, report.frameCount) {
                                detectTapGestures { position ->
                                    val fraction = (position.x / size.width).coerceIn(0f, 1f)
                                    val column = (fraction * report.frameCount / spectrogram.framesPerColumn).toInt()
                                        .coerceIn(0, spectrogram.columns - 1)
                                    val band = ((1f - position.y / size.height) * spectrogram.bands).toInt()
                                        .coerceIn(0, spectrogram.bands - 1)
                                    inspected = SpectrogramCell(column, band)
                                }
                            }
                            .semantics { contentDescription = description },
                    ) {
                        drawRect(SpectrogramColors.first())
                        image?.let { bitmap ->
                            clipRect {
                                drawImage(
                                    image = bitmap,
                                    dstSize = IntSize(ceil(size.width * horizontalScale).toInt(), size.height.roundToInt()),
                                    filterQuality = FilterQuality.None,
                                )
                            }
                        }
                        inspected?.let { cell ->
                            val x = (cell.frameCenter(spectrogram.framesPerColumn, report.frameCount) / report.frameCount * size.width).toFloat()
                            val y = (1f - (cell.band + 0.5f) / spectrogram.bands) * size.height
                            drawLine(Color.White.copy(alpha = 0.72f), Offset(x, 0f), Offset(x, size.height))
                            drawLine(Color.White.copy(alpha = 0.72f), Offset(0f, y), Offset(size.width, y))
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        AxisLabel(axisTime(0.0, compactTime))
                        AxisLabel(axisTime(report.durationSeconds / 2.0, compactTime))
                        AxisLabel(axisTime(report.durationSeconds, compactTime))
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AxisLabel(stringResource(R.string.analysis_legend_quiet))
                Canvas(Modifier.weight(1f).height(5.dp)) {
                    drawRect(Brush.horizontalGradient(SpectrogramColors))
                }
                AxisLabel(stringResource(R.string.analysis_legend_loud))
            }
        }
        val cell = inspected
        GlasmioListRow(
            title = stringResource(R.string.analysis_spectrum_time),
            detail = cell?.let {
                val time = it.frameCenter(spectrogram.framesPerColumn, report.frameCount) / report.sampleRateHz
                stringResource(R.string.analysis_seconds, time)
            } ?: "—",
            showDisclosure = false,
        )
        GlasmioListRow(
            title = stringResource(R.string.analysis_spectrum_frequency),
            detail = cell?.let { frequency(spectrogram.bandCenterHz(it.band)) } ?: "—",
            showDisclosure = false,
        )
        GlasmioListRow(
            title = stringResource(R.string.analysis_spectrum_level),
            detail = cell?.let {
                val db = AudioSpectrogram.decibels(spectrogram.level(it.column, it.band, channel))
                stringResource(R.string.analysis_dbfs, db)
            } ?: "—",
            showDisclosure = false,
        )
    }
}

private data class SpectrogramCell(val column: Int, val band: Int) {
    fun frameCenter(span: Long, frameCount: Long): Double {
        val start = column * span
        val end = minOf(start + span, frameCount)
        return start.toDouble() + (end - start) / 2.0
    }
}

@Composable
private fun AxisLabel(text: String) {
    PlayerText(text, color = GlasmioTheme.colors.secondaryContent, style = GlasmioTheme.typography.bodySmall, maxLines = 1)
}

@Composable
private fun frequency(hz: Double): String = if (hz >= 1_000.0) {
    stringResource(R.string.analysis_axis_khz, hz / 1_000.0)
} else stringResource(R.string.playback_sample_rate, hz.roundToInt())

@Composable
private fun axisTime(seconds: Double, compact: Boolean): String = if (compact) playbackTime((seconds * 1_000).toLong())
else stringResource(R.string.analysis_axis_seconds, seconds)

private val SpectrogramColors = listOf(Color(0xFF111627), Color(0xFF244B83), Color(0xFF884D95), Color(0xFFE05461), Color(0xFFFFDA91))
private val SpectrogramPalette = IntArray(256) { level ->
    val brightness = ((AudioSpectrogram.decibels(level) + 95f) / 95f).coerceIn(0f, 1f)
    val position = brightness * SpectrogramColors.lastIndex
    val low = position.toInt().coerceAtMost(SpectrogramColors.lastIndex - 1)
    lerp(SpectrogramColors[low], SpectrogramColors[low + 1], position - low).toArgb()
}

private suspend fun renderSpectrogram(spectrogram: AudioSpectrogram, channel: Int?): ImageBitmap = withContext(Dispatchers.Default) {
    val pixels = IntArray(spectrogram.columns * spectrogram.bands)
    for (row in 0 until spectrogram.bands) {
        ensureActive()
        for (column in 0 until spectrogram.columns) {
            val level = spectrogram.level(column, spectrogram.bands - 1 - row, channel)
            pixels[row * spectrogram.columns + column] = SpectrogramPalette[level]
        }
    }
    Bitmap.createBitmap(pixels, spectrogram.columns, spectrogram.bands, Bitmap.Config.ARGB_8888).asImageBitmap()
}
