package com.moriafly.universeplayer.data.artwork

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance

internal data class ArtworkPalette(val primary: Color, val secondary: Color)

internal fun extractArtworkPalette(artwork: Bitmap): ArtworkPalette? {
    val chromatic = List(12) { ArtworkColorSample() }
    val neutral = ArtworkColorSample()
    val hsv = FloatArray(3)
    val columns = artwork.width.coerceAtMost(24)
    val rows = artwork.height.coerceAtMost(24)

    for (row in 0 until rows) {
        val y = ((row + 0.5f) * artwork.height / rows).toInt().coerceAtMost(artwork.height - 1)
        for (column in 0 until columns) {
            val x = ((column + 0.5f) * artwork.width / columns).toInt().coerceAtMost(artwork.width - 1)
            val pixel = artwork.getPixel(x, y)
            val opacity = AndroidColor.alpha(pixel) / 255f
            if (opacity < 0.2f) continue

            AndroidColor.colorToHSV(pixel, hsv)
            val hasHue = hsv[1] >= 0.16f && hsv[2] >= 0.14f
            if (hasHue) {
                val bin = ((hsv[0] + 15f) / 30f).toInt() % chromatic.size
                chromatic[bin].include(pixel, opacity * (0.45f + hsv[1]) * hsv[2])
            } else {
                neutral.include(pixel, opacity)
            }
        }
    }

    val strongest = chromatic.maxBy { it.weight }
    val primary = if (strongest.weight > neutral.weight * 0.12f) strongest else neutral
    if (primary.weight == 0f) return null
    val second = chromatic.filter { it !== primary }.maxBy { it.weight }
    val secondary = if (second.weight >= primary.weight * 0.22f) second.color() else primary.color()
    return ArtworkPalette(primary.color(), secondary)
}

internal fun artworkTint(
    source: Color,
    background: Color,
    content: Color,
    secondaryContent: Color,
    strength: Float,
): Color {
    fun contrast(background: Color, foreground: Color): Float {
        val a = background.luminance()
        val b = foreground.compositeOver(background).luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }

    var highestStrength = strength
    var lowestStrength = 0f
    var tint = background
    repeat(7) {
        val blend = if (it == 0) highestStrength else (highestStrength + lowestStrength) / 2f
        val candidate = source.copy(alpha = blend).compositeOver(background)
        if (contrast(candidate, content) >= 4.5f && contrast(candidate, secondaryContent) >= 4.5f) {
            if (it == 0) return candidate
            tint = candidate
            lowestStrength = blend
        } else {
            highestStrength = blend
        }
    }
    return tint
}

private class ArtworkColorSample {
    var weight = 0f
        private set
    private var red = 0f
    private var green = 0f
    private var blue = 0f

    fun include(pixel: Int, weight: Float) {
        red += AndroidColor.red(pixel) / 255f * weight
        green += AndroidColor.green(pixel) / 255f * weight
        blue += AndroidColor.blue(pixel) / 255f * weight
        this.weight += weight
    }

    fun color(): Color = Color((red / weight).coerceIn(0f, 1f), (green / weight).coerceIn(0f, 1f), (blue / weight).coerceIn(0f, 1f))
}
