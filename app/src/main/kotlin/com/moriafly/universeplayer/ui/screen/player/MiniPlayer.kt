package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueue
import com.moriafly.universeplayer.data.playback.queue.PreviousAction
import com.moriafly.universeplayer.player.PlaybackService
import com.moriafly.universeplayer.ui.component.Cover
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.icons.SfIcon
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val MiniPlayerHeight = 44.dp
internal const val MiniTitleFontSizeSp = 13f
internal const val MiniArtistFontSizeSp = 11f

private class MiniCapture {
    var shellKey: List<Any>? = null
    var rowKey: Any? = null
}

internal enum class MiniSwipeDirection {
    NEXT,
    PREVIOUS,
}

internal data class MiniSwipePlan(
    val direction: MiniSwipeDirection,
    val startKey: Long,
    val targetKey: Long,
)

internal sealed interface MiniSwipeAction {
    data object Cancel : MiniSwipeAction
    data class Next(val index: Int) : MiniSwipeAction
    data class Previous(val action: PreviousAction) : MiniSwipeAction
}

internal fun resolveMiniSwipeCommit(
    plan: MiniSwipePlan,
    queue: PlaybackQueue,
    positionMillis: Long,
    restartOnPrevious: Boolean,
): MiniSwipeAction {
    val active = queue.current ?: return MiniSwipeAction.Cancel
    if (active.key != plan.startKey) return MiniSwipeAction.Cancel
    return when (plan.direction) {
        MiniSwipeDirection.NEXT -> {
            val nextIndex = queue.nextIndex(automatic = false) ?: return MiniSwipeAction.Cancel
            val nextEntry = queue.entries.getOrNull(nextIndex) ?: return MiniSwipeAction.Cancel
            if (nextEntry.key == plan.targetKey) MiniSwipeAction.Next(nextIndex) else MiniSwipeAction.Cancel
        }
        MiniSwipeDirection.PREVIOUS -> {
            val previous = queue.previousAction(positionMillis, restartOnPrevious) ?: return MiniSwipeAction.Cancel
            if (previous.entry.key == plan.targetKey) MiniSwipeAction.Previous(previous) else MiniSwipeAction.Cancel
        }
    }
}

@Composable
internal fun MiniPlayer(
    song: Song,
    service: PlaybackService,
    compactProgress: State<Float>,
    transition: PlayerExpansion,
    modifier: Modifier = Modifier,
) {
    val queue by service.queue.collectAsStateWithLifecycle()
    val currentKey = queue.current?.key ?: song.id
    val nextIndex = queue.nextIndex(automatic = false)
    val nextEntry = nextIndex?.let { queue.entries.getOrNull(it) }
    val nextSong = nextEntry?.song
    var previousPreview by remember(currentKey) { mutableStateOf<PreviousAction?>(null) }
    val previousSong = previousPreview?.entry?.song
    val next = nextIndex != null
    val hasArtist = song.artist.isNotBlank()
    SideEffect {
        if (!hasArtist) {
            transition.artistDock = Rect.Zero
            transition.artistMetrics = HeadingMetrics()
        }
    }
    val colors = GlasmioTheme.colors
    val headingType = GlasmioTheme.typography.titleMedium
    val titleStyle = playerHeadingStyle(headingType, MiniTitleFontSizeSp, bold = true)
    val artistStyle = playerHeadingStyle(headingType, MiniArtistFontSizeSp, bold = false)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val limit = with(density) { 48.dp.toPx() }
    val maxEdge = with(density) { 20.dp.toPx() }
    val flingVelocity = with(density) { 420.dp.toPx() }
    var slotWidth by remember { mutableFloatStateOf(0f) }
    var rawEdgeDrag by remember(currentKey) { mutableFloatStateOf(0f) }
    val swipeOffset = remember(currentKey) { Animatable(0f) }
    var swipeSettleJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(currentKey) {
        onDispose { swipeSettleJob?.cancel() }
    }
    val showPrevious by remember(swipeOffset) { derivedStateOf { swipeOffset.value > 0.5f } }
    val showNext by remember(swipeOffset) { derivedStateOf { swipeOffset.value < -0.5f } }
    val swipe = rememberDraggableState { delta ->
        val width = slotWidth.coerceAtLeast(1f)
        val candidate = swipeOffset.value + delta
        val activePrevious = if (candidate > 0f && (swipeOffset.value <= 0f || previousPreview == null)) {
            service.previousAction().also { previousPreview = it }
        } else {
            previousPreview
        }
        val target = when {
            candidate < 0f && nextSong == null -> {
                rawEdgeDrag = (rawEdgeDrag + delta).coerceAtMost(0f)
                rubberBand(rawEdgeDrag, maxEdge)
            }
            candidate > 0f && activePrevious == null -> {
                rawEdgeDrag = (rawEdgeDrag + delta).coerceAtLeast(0f)
                rubberBand(rawEdgeDrag, maxEdge)
            }
            else -> {
                rawEdgeDrag = 0f
                candidate.coerceIn(-width, width)
            }
        }
        scope.launch { swipeOffset.snapTo(target) }
    }
    val row = rememberGraphicsLayer()
    val shell = rememberGraphicsLayer()
    // The captured layers only feed the expansion morph. Recording them on every draw
    // re-rasterized the glass shell and the row each frame while scrolling Home, so
    // capture once when expansion starts and draw the live content while resting.
    val capture = remember { MiniCapture() }
    val expanding = transition.visible
    SideEffect {
        // Only rasterize shell offscreen during the 9-patch transition; keep Auto while scrolling Home.
        shell.compositingStrategy = if (expanding) LayerCompositingStrategy.Offscreen else LayerCompositingStrategy.Auto
    }
    val shellPadPx = with(density) { 20.dp.roundToPx() }
    DisposableEffect(transition, row, shell) {
        transition.miniContent = row
        transition.miniShell = shell
        onDispose {
            transition.miniContent = null
            transition.miniShell = null
            transition.miniShellSize = Size.Zero
            transition.miniShellPadding = 0f
        }
    }
    Box(
        modifier = modifier.height(MiniPlayerHeight)
            .onGloballyPositioned { transition.dock = it.boundsInRoot() }
            .graphicsLayer { alpha = if (expanding) 0f else 1f }
            .dragPlayer(transition),
    ) {
        // Capture the resting GlassSurface (blur, tint, rim bevel, and exterior shadow) without the Row
        // so ExpansionLayer can morph the exact same real glass bubble as a single layer with zero shader cost.
        Box(
            Modifier.matchParentSize().drawWithContent {
                if (!expanding) {
                    capture.shellKey = null
                    drawContent()
                } else {
                    val key = listOf(size.width, size.height, colors.isDark)
                    if (capture.shellKey != key) {
                        capture.shellKey = key
                        val w = size.width.roundToInt().coerceAtLeast(1)
                        val h = size.height.roundToInt().coerceAtLeast(1)
                        transition.miniShellSize = size
                        transition.miniShellPadding = shellPadPx.toFloat()
                        transition.miniShellIsDark = colors.isDark
                        shell.record(size = IntSize(w + shellPadPx * 2, h + shellPadPx * 2)) {
                            translate(shellPadPx.toFloat(), shellPadPx.toFloat()) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    }
                    translate(-shellPadPx.toFloat(), -shellPadPx.toFloat()) {
                        drawLayer(shell)
                    }
                }
            },
        ) {
            GlassSurface(shape = CircleShape, modifier = Modifier.matchParentSize()) {}
        }
        Row(
            Modifier.fillMaxSize().drawWithContent {
                if (!expanding) {
                    capture.rowKey = null
                    drawContent()
                } else {
                    if (capture.rowKey != currentKey) {
                        capture.rowKey = currentKey
                        row.record { this@drawWithContent.drawContent() }
                    }
                    drawLayer(row)
                }
            }.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f).height(MiniPlayerHeight)
                    .onGloballyPositioned { transition.trackSlotBounds = it.boundsInRoot() }
                    .onSizeChanged { slotWidth = it.width.toFloat() }
                    .clipToBounds()
                    .draggable(
                        state = swipe,
                        orientation = Orientation.Horizontal,
                        onDragStarted = {
                            rawEdgeDrag = 0f
                            swipeSettleJob?.cancel()
                            previousPreview = service.previousAction()
                            scope.launch { swipeOffset.stop() }
                        },
                        onDragStopped = { velocity ->
                            rawEdgeDrag = 0f
                            val width = slotWidth
                            val current = swipeOffset.value
                            val threshold = (width * 0.28f).coerceIn(limit, width.coerceAtLeast(limit))
                            val startKey = queue.current?.key
                            val nextTargetKey = nextEntry?.key
                            val prevTargetKey = previousPreview?.entry?.key
                            val commitNext = startKey != null && nextTargetKey != null && width > 0f &&
                                (current <= -threshold || (current < -6f && velocity <= -flingVelocity))
                            val commitPrev = startKey != null && prevTargetKey != null && width > 0f &&
                                (current >= threshold || (current > 6f && velocity >= flingVelocity))
                            val candidatePlan = when {
                                commitNext -> MiniSwipePlan(MiniSwipeDirection.NEXT, startKey, nextTargetKey)
                                commitPrev -> MiniSwipePlan(MiniSwipeDirection.PREVIOUS, startKey, prevTargetKey)
                                else -> null
                            }
                            val commitPlan = candidatePlan?.takeIf {
                                resolveMiniSwipeCommit(
                                    plan = it,
                                    queue = service.queue.value,
                                    positionMillis = service.currentRelativePosition(),
                                    restartOnPrevious = service.restartOnPrevious,
                                ) != MiniSwipeAction.Cancel
                            }
                            val target = when (commitPlan?.direction) {
                                MiniSwipeDirection.NEXT -> -width
                                MiniSwipeDirection.PREVIOUS -> width
                                null -> 0f
                            }
                            val initialVelocity = when (commitPlan?.direction) {
                                MiniSwipeDirection.NEXT -> velocity.coerceAtMost(0f)
                                MiniSwipeDirection.PREVIOUS -> velocity.coerceAtLeast(0f)
                                null -> velocity
                            }
                            swipeSettleJob?.cancel()
                            swipeSettleJob = scope.launch {
                                swipeOffset.animateTo(
                                    targetValue = target,
                                    animationSpec = spring(dampingRatio = 1f, stiffness = 460f, visibilityThreshold = 0.5f),
                                    initialVelocity = initialVelocity,
                                )
                                if (commitPlan != null) {
                                    // Re-verify both current and previewed target entries against the latest queue.
                                    when (
                                        val confirmed = resolveMiniSwipeCommit(
                                            plan = commitPlan,
                                            queue = service.queue.value,
                                            positionMillis = service.currentRelativePosition(),
                                            restartOnPrevious = service.restartOnPrevious,
                                        )
                                    ) {
                                        is MiniSwipeAction.Next -> service.next()
                                        is MiniSwipeAction.Previous -> service.performPrevious(confirmed.action)
                                        MiniSwipeAction.Cancel -> Unit
                                    }
                                    if (service.queue.value.current?.key == commitPlan.startKey) swipeOffset.snapTo(0f)
                                }
                            }
                        },
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = stringResource(R.string.now_playing),
                    ) { transition.expand() },
                contentAlignment = Alignment.CenterStart,
            ) {
                MiniTrackRow(song, titleStyle, artistStyle, colors.content, colors.secondaryContent, { swipeOffset.value }, transition)
                if (showPrevious && previousSong != null) {
                    MiniTrackRow(previousSong, titleStyle, artistStyle, colors.content, colors.secondaryContent, { swipeOffset.value - slotWidth })
                }
                if (showNext && nextSong != null) {
                    MiniTrackRow(nextSong, titleStyle, artistStyle, colors.content, colors.secondaryContent, { swipeOffset.value + slotWidth })
                }
            }
            PlaybackToggle(service, small = true)
            MiniNextButton(compactProgress = compactProgress, enabled = next, onClick = service::next)
        }
    }
}

@Composable
private fun MiniTrackRow(
    song: Song,
    titleStyle: TextStyle,
    artistStyle: TextStyle,
    titleColor: Color,
    artistColor: Color,
    translationX: () -> Float,
    transition: PlayerExpansion? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.translationX = translationX() }
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Box(
            Modifier.size(28.dp).let { base ->
                if (transition != null) base.onGloballyPositioned { transition.thumbnail = it.boundsInRoot().translate(-translationX(), 0f) }
                else base
            }.clip(RoundedCornerShape(5.dp)),
        ) {
            Cover(song, Modifier.matchParentSize(), radius = 5.dp, pixels = 144)
            if (transition != null) AnimatedArtwork(Modifier.matchParentSize())
        }
        Column {
            BasicText(
                song.title,
                modifier = if (transition != null) {
                    Modifier.onGloballyPositioned { transition.titleDock = it.boundsInRoot().translate(-translationX(), 0f) }
                } else {
                    Modifier
                },
                style = titleStyle,
                color = { titleColor },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (transition != null) transition.titleMetrics = it.toHeadingMetrics() },
            )
            if (song.artist.isNotBlank()) {
                BasicText(
                    song.artist,
                    modifier = if (transition != null) {
                        Modifier.onGloballyPositioned { transition.artistDock = it.boundsInRoot().translate(-translationX(), 0f) }
                    } else {
                        Modifier
                    },
                    style = artistStyle,
                    color = { artistColor },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (transition != null) transition.artistMetrics = it.toHeadingMetrics() },
                )
            }
        }
    }
}

@Composable
private fun MiniNextButton(
    compactProgress: State<Float>,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.next)
    val contentColor = GlasmioTheme.colors.content
    val tint = if (enabled) contentColor else contentColor.copy(alpha = 0.38f)
    Box(
        modifier = Modifier
            .layout { measurable, constraints ->
                val room = 1f - compactProgress.value.coerceIn(0f, 1f)
                val fullSize = 40.dp.roundToPx()
                val width = (fullSize * room).roundToInt()
                if (width <= 0) {
                    layout(0, 0) {}
                } else {
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = fullSize, maxWidth = fullSize, minHeight = fullSize, maxHeight = fullSize),
                    )
                    val eased = room * room * (3f - 2f * room)
                    layout(width, placeable.height) {
                        placeable.placeRelativeWithLayer(0, 0) {
                            alpha = eased
                            val scale = 0.78f + 0.22f * room
                            scaleX = scale
                            scaleY = scale
                        }
                    }
                }
            }
            .size(40.dp)
            .clip(CircleShape)
            .semantics { contentDescription = label }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SfIcon("forward.fill", null, tint = tint, size = 19.dp)
    }
}
