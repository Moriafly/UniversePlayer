package com.moriafly.universeplayer.ui.screen.player

import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.PlaybackFormat
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.component.playbackTime
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioProgressIndicator
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

internal fun scrubPosition(pixel: Float, span: Int, rtl: Boolean): Float {
    if (span <= 0) return 0f
    val distance = if (rtl) span - pixel else pixel
    return distance.coerceIn(0f, span.toFloat()) / span
}

@Composable
internal fun PlaybackToggle(service: PlaybackService, small: Boolean) {
    val state = service.state.collectAsStateWithLifecycle()
    val phase by remember(state) { derivedStateOf { state.value.phase } }
    val pause by remember(state) { derivedStateOf { state.value.canPause } }
    val label = stringResource(if (pause) R.string.pause else R.string.play)
    val waiting = phase == PlaybackPhase.WAITING_FOR_AUDIO_FOCUS
    val explanation = if (waiting) stringResource(R.string.waiting_for_audio_focus) else null
    Box(
        Modifier.size(if (small) 40.dp else 64.dp).clip(CircleShape)
            .semantics {
                contentDescription = label
                if (explanation != null) stateDescription = explanation
            }
            .clickable(role = Role.Button, onClick = service::togglePlayback),
        contentAlignment = Alignment.Center,
    ) {
        if (waiting) {
            GlasmioProgressIndicator(size = if (small) 20.dp else 32.dp)
        } else {
            val symbol = when {
                phase == PlaybackPhase.ENDED -> "arrow.clockwise"
                pause -> "pause.fill"
                else -> "play.fill"
            }
            SfIcon(symbol, null, size = if (small) 18.dp else 44.dp, weight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun Transport(
    song: Song,
    service: PlaybackService,
    entryKey: Long?,
    waveform: PlayerWaveform?,
    sleepUntil: Long?,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val state = service.state.collectAsStateWithLifecycle()
    val mediaVolume by remember(state) {
        derivedStateOf { state.value.format.let { it == null || it is PlaybackFormat.Pcm } }
    }
    val height = if (compact) 160.dp else 208.dp
    Box(modifier.widthIn(max = 480.dp).fillMaxWidth().height(height)) {
        key(entryKey) {
            Scrubber(song, service, entryKey, waveform, Modifier.align(Alignment.TopCenter))
        }
        Row(
            Modifier.align(Alignment.Center).fillMaxWidth(0.88f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PlayerIcon(R.drawable.ic_previous, R.string.previous, service::previous, size = 60.dp, iconSize = 36.dp)
            PlaybackToggle(service, small = false)
            PlayerIcon(R.drawable.ic_next, R.string.next, service::next, size = 60.dp, iconSize = 36.dp)
        }
        Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            if (sleepUntil != null) SleepCountdown(sleepUntil)
            VolumeControl(mediaVolume)
        }
    }
}

@Composable
private fun Scrubber(
    song: Song,
    service: PlaybackService,
    entryKey: Long?,
    waveform: PlayerWaveform?,
    modifier: Modifier,
) {
    val playback by service.state.collectAsStateWithLifecycle()
    val length = if (song.durationMillis > 0) song.durationMillis else {
        (playback.durationMillis - song.startPositionMillis).coerceAtLeast(0)
    }
    val elapsed = (playback.positionMillis - song.startPositionMillis).coerceIn(0, length)
    var preview by remember { mutableFloatStateOf(Float.NaN) }
    val position = if (preview.isNaN()) elapsed else (preview.toDouble() * length).roundToLong()
    val amount = position.toFloat() / length.coerceAtLeast(1)
    val style = GlasmioTheme.typography.labelSmall
    val ink = GlasmioTheme.colors.content.copy(alpha = if (preview.isNaN()) 0.64f else 1f)
    Column(modifier.fillMaxWidth()) {
        LevelBar(
            amount, length > 0, stringResource(R.string.progress), waveform = waveform,
            onPreview = { preview = it },
            onCommit = {
                if (service.queue.value.current?.key == entryKey) {
                    service.seekTo((length * it.toDouble()).roundToLong())
                }
            },
        )
        val start = remember(position / 1000) { playbackTime(position) }
        val end = remember((length - position) / 1000, length > 0) {
            if (length > 0) "-" + playbackTime(length - position) else "-:--"
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(start, color = ink, style = style, fontWeight = FontWeight.Bold)
            PlayerText(end, color = ink, style = style, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun LevelBar(
    amount: Float,
    enabled: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    waveform: PlayerWaveform? = null,
    onPreview: (Float) -> Unit = {},
    onCommit: (Float) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val commit by rememberUpdatedState(onCommit)
    val preview by rememberUpdatedState(onPreview)
    var pressed by remember { mutableStateOf(false) }
    val thickness by animateDpAsState(if (pressed) 12.dp else 7.dp, label = "Scrub thickness")
    val tint = GlasmioTheme.colors.content.copy(alpha = if (pressed) 1f else if (enabled) 0.68f else 0.32f)
    Box(
        modifier.fillMaxWidth().height(30.dp).progressSemantics(amount)
            .semantics {
                contentDescription = label
                if (enabled) {
                    setProgress {
                        commit(it.coerceIn(0f, 1f))
                        true
                    }
                } else disabled()
            }
            .pointerInput(enabled, rtl) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    pressed = true
                    try {
                        preview(scrubPosition(down.position.x, size.width, rtl))
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            val ratio = scrubPosition(change.position.x, size.width, rtl)
                            change.consume()
                            if (!change.pressed) {
                                commit(ratio)
                                break
                            }
                            preview(ratio)
                        }
                    } finally {
                        preview(Float.NaN)
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (waveform != null) {
            PlayerWaveformTrack(waveform, amount, rtl, tint, Modifier.fillMaxWidth().height(26.dp))
        } else {
            Box(Modifier.fillMaxWidth().height(thickness).clip(CircleShape).background(tint.copy(alpha = 0.20f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(amount).background(tint, CircleShape))
            }
        }
    }
}

@Composable
private fun VolumeControl(supported: Boolean) {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AudioManager::class.java) } ?: return
    val stream = AudioManager.STREAM_MUSIC
    val minimum = remember(manager, supported) { manager.getStreamMinVolume(stream) }
    val maximum = remember(manager, supported) { manager.getStreamMaxVolume(stream) }
    val enabled = supported && maximum > minimum && !manager.isVolumeFixed
    val steps = (maximum - minimum).coerceAtLeast(1)
    var level by remember(manager) { mutableIntStateOf(manager.getStreamVolume(stream)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, manager, enabled) {
        if (enabled) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                level = manager.getStreamVolume(stream)
                delay(350)
            }
        }
    }
    val setLevel: (Float) -> Unit = { value ->
        if (value.isFinite() && enabled) {
            val target = minimum + (value * steps).roundToInt()
            if (target != level) {
                try {
                    manager.setStreamVolume(stream, target, 0)
                    level = manager.getStreamVolume(stream)
                } catch (_: SecurityException) {
                    level = manager.getStreamVolume(stream)
                }
            }
        }
    }
    val color = GlasmioTheme.colors.secondaryContent
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SfIcon("speaker.fill", null, size = 16.dp, tint = color)
        LevelBar(
            amount = ((level - minimum).toFloat() / steps).coerceIn(0f, 1f),
            enabled = enabled,
            label = stringResource(R.string.player_media_volume),
            modifier = Modifier.weight(1f),
            onPreview = setLevel,
            onCommit = setLevel,
        )
        SfIcon("speaker.wave.3.fill", null, size = 16.dp, tint = color)
    }
}

@Composable
internal fun SleepCountdown(until: Long) {
    var seconds by remember(until) { mutableLongStateOf((until - SystemClock.elapsedRealtime() + 999) / 1000) }
    LaunchedEffect(until) {
        do {
            val remaining = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            seconds = (remaining + 999) / 1000
            if (remaining > 0) delay((remaining - 1) % 1000 + 1)
        } while (seconds > 0)
    }
    PlayerText(
        stringResource(R.string.timer_remaining, playbackTime(seconds * 1000)),
        style = GlasmioTheme.typography.labelMedium,
        color = GlasmioTheme.colors.secondaryContent,
    )
}
