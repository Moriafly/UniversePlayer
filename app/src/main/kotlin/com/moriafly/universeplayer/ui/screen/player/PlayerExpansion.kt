package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import io.github.neoruaa.glasmio.scaffold.GlasmioBottomSheetState

// Both endpoints are measured in the root. Dragging only changes layer properties.
internal class PlayerExpansion(val sheet: GlasmioBottomSheetState) {
    var dock by mutableStateOf(Rect.Zero)
    var thumbnail by mutableStateOf(Rect.Zero)

    val expanded by derivedStateOf { sheet.isExpanded }
    val reveal: Float get() = ((sheet.progress - 0.16f) / 0.84f).coerceIn(0f, 1f)
}

internal data class PlayerWindow(val dock: Rect, val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val full = Rect(0f, 0f, size.width, size.height)
        if (dock.isEmpty || progress >= 1f) return Outline.Rectangle(full)
        val radius = (1f - progress) * dock.height / 2
        return Outline.Rounded(RoundRect(lerp(dock, full, progress), CornerRadius(radius)))
    }
}

@Composable
internal fun ExpansionLayer(expansion: PlayerExpansion, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().dragPlayer(expansion).graphicsLayer {
            val fraction = expansion.sheet.progress
            clip = fraction < 1f
            shape = PlayerWindow(expansion.dock, fraction)
        },
        content = content,
    )
}

@Composable
internal fun Modifier.dragPlayer(expansion: PlayerExpansion): Modifier {
    val sheet = expansion.sheet
    return draggable(
        state = rememberDraggableState { sheet.dispatchRawDelta(it) },
        orientation = Orientation.Vertical,
        onDragStarted = { sheet.beginDrag() },
        onDragStopped = { velocity -> sheet.performFling(-velocity, null) },
    )
}

@Composable
internal fun Modifier.coverTravel(expansion: PlayerExpansion): Modifier {
    var destination by remember { mutableStateOf(Rect.Zero) }
    return onGloballyPositioned {
        destination = Rect(it.localToRoot(Offset.Zero), it.size.toSize())
    }
        .graphicsLayer {
            val t = expansion.sheet.progress
            val source = expansion.thumbnail
            val end = destination
            if (t < 1f && !source.isEmpty && !end.isEmpty) {
                val tile = lerp(source, end, t)
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = tile.width / end.width
                scaleY = tile.height / end.height
                translationX = tile.left - end.left
                translationY = tile.top - end.top
                shape = RoundedCornerShape((16 - 11 * t).toInt())
                clip = true
            } else {
                scaleX = 1f
                scaleY = 1f
                translationX = 0f
                translationY = 0f
                clip = false
            }
        }
}
