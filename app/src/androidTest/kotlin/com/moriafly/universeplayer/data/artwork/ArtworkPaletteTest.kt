package com.moriafly.universeplayer.data.artwork

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import io.github.neoruaa.glasmio.core.defaultGlassColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPaletteTest {
    @Test
    fun readsTwoArtworkColorsWithoutUsingTransparentPixels() {
        val artwork = Bitmap.createBitmap(24, 4, Bitmap.Config.ARGB_8888).apply {
            val row = IntArray(24) { column ->
                when {
                    column < 6 -> AndroidColor.TRANSPARENT
                    column < 18 -> AndroidColor.RED
                    else -> AndroidColor.BLUE
                }
            }
            repeat(height) { y -> setPixels(row, 0, width, 0, y, width, 1) }
        }

        assertEquals(ArtworkPalette(Color.Red, Color.Blue), extractArtworkPalette(artwork))
    }

    @Test
    fun neutralAndMissingArtworkDoNotInheritAPreviousPalette() {
        val artwork = Bitmap.createBitmap(6, 6, Bitmap.Config.ARGB_8888)
        assertNull(extractArtworkPalette(artwork))

        val monochrome = Color(0xFF505050)
        artwork.eraseColor(AndroidColor.rgb(80, 80, 80))
        assertEquals(ArtworkPalette(monochrome, monochrome), extractArtworkPalette(artwork))
    }

    @Test
    fun saturatedCoversStayDistinctWithReadableTextInBothThemes() {
        for (dark in listOf(false, true)) {
            val colors = defaultGlassColors(dark, Color.Magenta)
            val base = colors.groupedBackground
            val requested = listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Magenta, Color.Cyan)
            val tints = requested.map { source ->
                artworkTint(source, base, colors.content, colors.secondaryContent, if (dark) 0.56f else 0.40f)
            }

            assertEquals(requested.size, tints.distinct().size)
            for (first in tints) {
                assertNotEquals(base, first)
                for (second in tints) {
                    for (fraction in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                        val background = lerp(first, second, fraction)
                        listOf(colors.content, colors.secondaryContent).forEach { foreground ->
                            val text = foreground.compositeOver(background).luminance()
                            val surface = background.luminance()
                            val contrast = (maxOf(text, surface) + 0.05f) / (minOf(text, surface) + 0.05f)
                            assertTrue("dark=$dark contrast=$contrast", contrast >= 4.45f)
                        }
                    }
                }
            }
        }
    }
}
