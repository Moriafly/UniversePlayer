package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.moriafly.universeplayer.data.artwork.artworkTint
import com.moriafly.universeplayer.data.artwork.cachedArtworkPalette
import com.moriafly.universeplayer.data.artwork.loadArtworkPalette
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.settings.PlayerBackgroundMode
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.player.PlaybackService
import io.github.neoruaa.glasmio.core.GlasmioTheme
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun PlayerBackdrop(
    song: Song,
    service: PlaybackService,
    mode: PlayerBackgroundMode,
    speed: Int,
    expanded: Boolean,
) {
    val context = LocalContext.current
    val usesArtwork = mode != PlayerBackgroundMode.THEME
    var palette by remember(song.uri, song.artworkRevision, usesArtwork) {
        mutableStateOf(if (usesArtwork) cachedArtworkPalette(song) else null)
    }
    LaunchedEffect(song.uri, song.artworkRevision, usesArtwork) {
        if (usesArtwork && palette == null) palette = loadArtworkPalette(context, song)
    }

    val colors = GlasmioTheme.colors
    val background = colors.groupedBackground
    val strength = if (colors.isDark) 0.56f else 0.40f
    val current = palette
    val primaryTarget = artworkTint(
        current?.primary ?: colors.prominentContainer, background, colors.content, colors.secondaryContent, strength,
    )
    val secondaryTarget = artworkTint(
        current?.secondary ?: background, background, colors.content, colors.secondaryContent, strength * 0.76f,
    )
    val primary = animateColorAsState(primaryTarget, tween(620), label = "Backdrop primary color")
    val secondary = animateColorAsState(secondaryTarget, tween(620), label = "Backdrop secondary color")

    val playing = if (mode == PlayerBackgroundMode.WHILE_PLAYING) {
        val playback = remember(service) { service.state.map { it.phase == PlaybackPhase.PLAYING }.distinctUntilChanged() }
        playback.collectAsStateWithLifecycle(service.state.value.phase == PlaybackPhase.PLAYING).value
    } else false
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = expanded && current != null && lifecycle.isAtLeast(Lifecycle.State.RESUMED) &&
        (mode == PlayerBackgroundMode.ALWAYS || mode == PlayerBackgroundMode.WHILE_PLAYING && playing)
    val orbit = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animate, speed) {
        if (!animate) return@LaunchedEffect
        val durationScale = coroutineContext[MotionDurationScale]
        snapshotFlow { durationScale?.scaleFactor ?: 1f }.collectLatest { scale ->
            if (scale <= 0f) return@collectLatest
            var previous = withFrameNanos { it }
            while (true) {
                val frame = withFrameNanos { it }
                val elapsed = frame - previous
                if (elapsed >= 30_000_000L) {
                    val turns = elapsed.coerceAtMost(150_000_000L) / 22_000_000_000f * (speed / 100f) / scale
                    orbit.floatValue = (orbit.floatValue + turns) % 1f
                    previous = frame
                }
            }
        }
    }

    Box(
        Modifier.fillMaxSize().drawWithCache {
            val radius = maxOf(size.width, size.height).coerceAtLeast(1f) * 0.78f
            val upperColor = primary.value
            val lowerColor = secondary.value
            val upper = Brush.radialGradient(
                0f to upperColor,
                0.5f to upperColor.copy(alpha = 0.75f),
                1f to upperColor.copy(alpha = 0f),
                center = Offset.Zero,
                radius = radius,
            )
            val lower = Brush.radialGradient(
                0f to lowerColor,
                1f to lowerColor.copy(alpha = 0f),
                center = Offset.Zero,
                radius = radius,
            )
            val width = size.width
            val height = size.height
            onDrawBehind {
                val angle = orbit.floatValue * 2.0 * PI
                val x = sin(angle).toFloat() * width * 0.20f
                val y = (1f - cos(angle).toFloat()) * height * 0.10f
                drawRect(background)
                translate(left = width * 0.27f + x, top = height * 0.12f + y) {
                    drawCircle(upper, radius, center = Offset.Zero)
                }
                translate(left = width * 0.89f - x, top = height * 0.73f - y) {
                    drawCircle(lower, radius, center = Offset.Zero)
                }
            }
        },
    )
}
