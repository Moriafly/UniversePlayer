package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.Cover
import com.moriafly.universeplayer.ui.component.PlayerIcon
import com.moriafly.universeplayer.ui.component.PlayerText
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurface

internal val MiniPlayerHeight = 44.dp

@Composable
internal fun MiniPlayer(
    song: Song,
    service: PlaybackService,
    compactProgress: State<Float>,
    transition: PlayerExpansion,
    modifier: Modifier = Modifier,
) {
    val queue by service.queue.collectAsStateWithLifecycle()
    val next = queue.nextIndex(automatic = false) != null
    val room = 1f - compactProgress.value.coerceIn(0f, 1f)
    val limit = with(LocalDensity.current) { 48.dp.toPx() }
    var travel by remember { mutableFloatStateOf(0f) }
    val swipe = rememberDraggableState { travel += it }
    GlassSurface(
        shape = CircleShape,
        modifier = modifier.height(MiniPlayerHeight)
            .onGloballyPositioned { transition.dock = it.boundsInRoot() }
            .graphicsLayer { alpha = (1f - transition.sheet.progress * 3).coerceAtLeast(0f) }
            .dragPlayer(transition),
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).height(MiniPlayerHeight)
                    .draggable(
                        state = swipe,
                        orientation = Orientation.Horizontal,
                        onDragStarted = { travel = 0f },
                        onDragStopped = {
                            when {
                                travel >= limit -> service.previous()
                                next && travel <= -limit -> service.next()
                            }
                            travel = 0f
                        },
                    )
                    .clickable(onClickLabel = stringResource(R.string.now_playing)) { transition.sheet.expandSoft() }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Cover(
                    song, Modifier.size(28.dp).onGloballyPositioned { transition.thumbnail = it.boundsInRoot() },
                    radius = 5.dp, pixels = 144,
                )
                Column {
                    PlayerText(
                        song.title, style = GlasmioTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 16.sp),
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (song.artist.isNotBlank()) {
                        PlayerText(
                            song.artist, color = GlasmioTheme.colors.secondaryContent,
                            style = GlasmioTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            PlaybackToggle(service, small = true)
            if (room > 0f) {
                PlayerIcon(
                    R.drawable.ic_next, R.string.next, service::next,
                    modifier = Modifier.width(40.dp * room).graphicsLayer { alpha = room },
                    size = 40.dp, iconSize = 19.dp, enabled = next,
                )
            }
        }
    }
}
