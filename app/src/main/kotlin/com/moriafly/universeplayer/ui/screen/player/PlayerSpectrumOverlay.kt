package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.artwork.cachedArtworkPalette
import com.moriafly.universeplayer.data.artwork.loadArtworkPalette
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.SpectrumColor
import com.moriafly.universeplayer.data.settings.SpectrumStyle
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.ChoiceDialog
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun SpectrumStylePicker(
    current: SpectrumStyle,
    onDismiss: () -> Unit,
    onSelect: (SpectrumStyle) -> Unit,
) {
    ChoiceDialog(R.string.spectrum_style, onDismiss) {
        items(SpectrumStyle.entries, key = { it.name }) { style ->
            GlasmioListRow(
                title = stringResource(style.label),
                showDisclosure = false,
                trailing = if (style == current) ({ SfIcon("checkmark", null) }) else null,
                onClick = {
                    onSelect(style)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
internal fun PlayerSpectrumOverlay(
    song: Song,
    service: PlaybackService,
    style: SpectrumStyle,
    colorMode: SpectrumColor,
    modifier: Modifier = Modifier,
) {
    if (style == SpectrumStyle.OFF) return
    var motion by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val scale = coroutineContext[MotionDurationScale]
        snapshotFlow { (scale?.scaleFactor ?: 1f) > 0f }.collect { motion = it }
    }
    if (!motion) return

    val spectrum = service.spectrumLevels.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    val color = if (colorMode == SpectrumColor.ARTWORK) {
        val context = LocalContext.current
        var palette by remember(song.uri, song.artworkRevision) { mutableStateOf(cachedArtworkPalette(song)) }
        LaunchedEffect(song.uri, song.artworkRevision) {
            if (palette == null) palette = loadArtworkPalette(context, song)
        }
        palette?.primary?.let { lerp(it, Color.White, 0.46f) } ?: Color.White
    } else Color.White

    Canvas(modifier) {
        val levels = spectrum.value ?: return@Canvas
        when (style) {
            SpectrumStyle.OFF -> Unit
            SpectrumStyle.BARS -> drawLinearSpectrum(levels, color, bars = true)
            SpectrumStyle.LINE -> drawLinearSpectrum(levels, color, bars = false)
            SpectrumStyle.DOTS -> drawSpectrumDots(levels, color)
        }
    }
}

private fun DrawScope.drawLinearSpectrum(levels: FloatArray, color: Color, bars: Boolean) {
    val maxHeight = size.height * 0.24f
    val edge = size.width * 0.13f
    val bottom = size.height * 0.89f
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.60f)),
            startY = bottom - maxHeight * 1.5f,
            endY = size.height,
        ),
        topLeft = Offset(0f, bottom - maxHeight * 1.5f),
        size = Size(size.width, size.height - (bottom - maxHeight * 1.5f)),
    )
    if (bars) {
        val slot = (size.width - edge * 2) / levels.size
        val width = slot * 0.58f
        val radius = CornerRadius(width / 2)
        for (index in levels.indices) {
            val height = maxOf(1.5.dp.toPx(), levels[index] * maxHeight)
            val left = edge + index * slot + (slot - width) / 2
            drawRoundRect(color, Offset(left, bottom - height), Size(width, height), radius)
        }
    } else {
        val step = (size.width - edge * 2) / levels.lastIndex.coerceAtLeast(1)
        val path = Path().apply {
            moveTo(edge, bottom - levels.first() * maxHeight)
            for (index in 1..levels.lastIndex) {
                lineTo(edge + index * step, bottom - levels[index] * maxHeight)
            }
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawSpectrumDots(levels: FloatArray, color: Color) {
    val scale = size.minDimension
    val shade = Brush.radialGradient(
        colors = listOf(Color.Black.copy(alpha = 0.66f), Color.Transparent),
        center = center,
        radius = scale * 0.49f,
    )
    drawCircle(shade, radius = scale * 0.49f)
    for (index in levels.indices) {
        val angle = -PI / 2 + 2 * PI * index / levels.size
        val level = levels[index]
        val distance = scale * (0.25f + level * 0.16f)
        val dot = center + Offset((cos(angle) * distance).toFloat(), (sin(angle) * distance).toFloat())
        drawCircle(color, radius = (1.4f + level * 2.2f).dp.toPx(), center = dot)
    }
}
