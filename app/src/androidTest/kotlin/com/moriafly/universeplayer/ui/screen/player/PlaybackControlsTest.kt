package com.moriafly.universeplayer.ui.screen.player

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackControlsTest {
    @Test
    fun scrubbingClampsBothEndsAndHonorsDirection() {
        assertEquals(0.25f, scrubPosition(80f, 320, false), 0f)
        assertEquals(0.75f, scrubPosition(80f, 320, true), 0f)
        assertEquals(1f, scrubPosition(-4f, 320, true), 0f)
        assertEquals(1f, scrubPosition(350f, 320, false), 0f)
        assertEquals(0f, scrubPosition(-4f, 320, false), 0f)
        assertEquals(0f, scrubPosition(350f, 320, true), 0f)
        assertEquals(0f, scrubPosition(0f, 0, false), 0f)
    }

    @Test
    fun expansionFillsTheWindowWithoutLeavingTheDockBounds() {
        val dock = Rect(20f, 700f, 380f, 744f)
        val screen = Size(400f, 800f)
        fun outline(progress: Float) = PlayerWindow(dock, progress).createOutline(
            screen, LayoutDirection.Ltr, Density(1f),
        )
        assertEquals(dock, outline(0f).bounds)
        assertEquals(Rect(10f, 350f, 390f, 772f), outline(0.5f).bounds)
        assertEquals(Rect(0f, 0f, 400f, 800f), outline(1f).bounds)
        assertTrue(outline(1f) is Outline.Rectangle)
        var previous = dock
        for (i in 1..120) {
            val frame = outline(i / 120f).bounds
            assertTrue(frame.left <= previous.left && frame.top <= previous.top)
            assertTrue(frame.right >= previous.right && frame.bottom >= previous.bottom)
            previous = frame
        }
    }
}
