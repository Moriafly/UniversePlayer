package com.moriafly.universeplayer.ui.screen.player.queue

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.playback.PlaybackPreferences
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.QueueEntry
import com.moriafly.universeplayer.data.playback.queue.RepeatMode
import com.moriafly.universeplayer.playback.PlaybackMix
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.MenuAction
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import com.moriafly.universeplayer.ui.screen.player.LocalPlayerMenuAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu

@Composable
internal fun QueuePane(
    queue: PlaybackQueue,
    service: PlaybackService,
    playback: PlaybackPreferences,
    onChange: (PlaybackPreferences) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val past = queue.index.coerceAtLeast(0)
    val upcomingStart = (queue.index + 1).coerceIn(0, queue.entries.size)
    val remaining = queue.entries.size - upcomingStart
    val heading = if (past > 0) past + 1 else 0
    val list = rememberLazyListState(heading)
    val output = service.state.collectAsStateWithLifecycle()
    val mix by remember(output) { derivedStateOf { output.value.mix } }
    val suggestion by service.autoplaySuggestion.collectAsStateWithLifecycle()
    LaunchedEffect(queue.current?.key, heading) { list.scrollToItem(heading) }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Mode("shuffle", if (queue.shuffled) R.string.shuffle_on else R.string.shuffle_off, queue.shuffled, service::toggleShuffle)
            Mode(if (queue.repeat == RepeatMode.ONE) "repeat.1" else "repeat", queue.repeat.label, queue.repeat != RepeatMode.OFF, service::cycleRepeat)
            Mode("infinity", R.string.local_autoplay, playback.localAutoplay) {
                onChange(playback.copy(localAutoplay = !playback.localAutoplay))
            }
            Mode("circlebadge.2", playback.transitionStyle.label, playback.transitionsEnabled) {
                onChange(playback.copy(transitionsEnabled = !playback.transitionsEnabled))
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (past > 0) {
                item("history") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlayerText(stringResource(R.string.queue_history), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        GlasmioButton(service::clearQueueHistory) { PlayerText(stringResource(R.string.clear_queue_history)) }
                    }
                }
                items(past, key = { queue.entries[it].key }) { index ->
                    val item = queue.entries[index]
                    Track(item, Modifier.animateItem().fillMaxWidth()) { service.playEntry(item.key) }
                }
            }
            item("next") {
                val note = when (mix) {
                    PlaybackMix.TEMPO_MATCH -> R.string.tempo_matching_active
                    PlaybackMix.SMART -> R.string.smart_mix_active
                    PlaybackMix.CROSSFADE -> R.string.crossfade_active
                    null -> R.string.queue_from_local_library
                }
                Column(Modifier.padding(vertical = 10.dp)) {
                    PlayerText(stringResource(R.string.up_next), style = GlasmioTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Secondary(stringResource(note))
                }
            }
            if (playback.localAutoplay && queue.repeat != RepeatMode.OFF) {
                item("suspended") { Secondary(stringResource(R.string.local_autoplay_suspended)) }
            }
            if (remaining > 0) {
                items(remaining, key = { queue.entries[upcomingStart + it].key }) { index ->
                    val item = queue.entries[upcomingStart + index]
                    Upcoming(item, service, index > 0, index + 1 < remaining, Modifier.animateItem())
                }
            } else {
                val recommended = suggestion
                if (recommended != null && playback.localAutoplay && queue.repeat == RepeatMode.OFF) {
                    item("suggestion") {
                        Secondary(stringResource(R.string.local_autoplay_suggestion))
                        Track(recommended, Modifier.fillMaxWidth()) { service.playAutoplaySuggestion(recommended.key) }
                    }
                } else {
                    item("empty") { Secondary(stringResource(R.string.queue_empty)) }
                }
            }
            item("add") {
                GlasmioListRow(
                    title = stringResource(R.string.add_songs_to_queue), systemName = "plus",
                    onClick = onAdd, showDisclosure = false,
                )
            }
        }
    }
}

private fun PlaybackService.playEntry(key: Long) {
    val position = queue.value.entries.indexOfFirst { it.key == key }
    if (position >= 0) select(position)
}

@Composable
private fun RowScope.Mode(symbol: String, label: Int, active: Boolean, action: () -> Unit) {
    val base = GlasmioTheme.colors.content
    val shape = RoundedCornerShape(11.dp)
    Box(
        Modifier.weight(1f).height(40.dp).clip(shape).background(base.copy(alpha = if (active) 0.92f else 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        PlayerIcon(
            R.drawable.ic_repeat, label, action,
            modifier = Modifier.fillMaxSize().semantics { selected = active },
            systemName = symbol, iconSize = 19.dp,
            tint = if (active) GlasmioTheme.colors.groupedBackground else base,
        )
    }
}

@Composable
private fun Secondary(text: String) {
    PlayerText(
        text, color = GlasmioTheme.colors.secondaryContent, style = GlasmioTheme.typography.bodySmall,
        maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Track(entry: QueueEntry, modifier: Modifier, more: (() -> Unit)? = null, play: () -> Unit) {
    val song = entry.song
    Row(
        modifier.height(60.dp).clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = play, onLongClick = more, onLongClickLabel = stringResource(R.string.more)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Cover(song, Modifier.size(44.dp), radius = 8.dp, pixels = 144)
        Column(Modifier.weight(1f)) {
            PlayerText(song.title, style = GlasmioTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Secondary(song.artist.ifBlank { stringResource(R.string.unknown_artist) })
        }
    }
}

@Composable
private fun Upcoming(entry: QueueEntry, service: PlaybackService, up: Boolean, down: Boolean, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var displacement by remember { mutableFloatStateOf(0f) }
    val stride = with(LocalDensity.current) { 60.dp.toPx() }
    fun move(direction: Int): Boolean {
        val queue = service.queue.value
        val from = queue.entries.indexOfFirst { it.key == entry.key }
        val to = from + direction
        if (from <= queue.index || to <= queue.index || to > queue.entries.lastIndex) return false
        service.moveEntry(from, to)
        return true
    }
    val reorder = rememberDraggableState { dy ->
        displacement += dy
        val step = (displacement / stride).toInt()
        if (step != 0) {
            val direction = step.coerceIn(-1, 1)
            if (move(direction)) displacement -= direction * stride else displacement = 0f
        }
    }
    Row(
        modifier.fillMaxWidth().zIndex(if (dragging) 1f else 0f)
            .graphicsLayer { translationY = displacement },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Track(entry, Modifier.weight(1f), more = { open = true }) { service.playEntry(entry.key) }
        CompositionLocalProvider(LocalGlassAppearance provides LocalPlayerMenuAppearance.current) {
            GlasmioMenu(
                expanded = open, onExpandedChange = { open = it },
                itemCount = 1 + (if (up) 1 else 0) + (if (down) 1 else 0),
                anchor = { expand ->
                    Box(
                        Modifier.size(42.dp).draggable(
                            state = reorder, orientation = Orientation.Vertical,
                            onDragStarted = { dragging = true },
                            onDragStopped = {
                                displacement = 0f
                                dragging = false
                            },
                        ).combinedClickable(onClick = expand, onLongClick = expand),
                        contentAlignment = Alignment.Center,
                    ) {
                        SfIcon("line.3.horizontal", stringResource(R.string.reorder_queue), size = 18.dp)
                    }
                },
            ) { _, close ->
                if (up) MenuAction(R.string.move_up, close, "arrow.up") { move(-1) }
                if (down) MenuAction(R.string.move_down, close, "arrow.down") { move(1) }
                MenuAction(R.string.remove, close, "trash", true) {
                    val queue = service.queue.value
                    val index = queue.entries.indexOfFirst { it.key == entry.key }
                    if (index > queue.index) service.removeEntry(index)
                }
            }
        }
    }
}
