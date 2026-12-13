package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.bitmapSubtitleCues

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PgsBitmapSubtitlesTest {
    @Test
    fun decodesFragmentedObjectAndUsesClearCompositionAsTheEnd() {
        val cue = bitmapSubtitleCues(display + clear).single()
        assertEquals(1000L, cue.startMillis)
        assertEquals(2000L, cue.endMillis)
        assertEquals(2, cue.width)
        assertEquals(1, cue.height)
        assertArrayEquals(intArrayOf(-1, -1), cue.pixels)
        assertNull(bitmapSubtitleCues(display).single().endMillis)
    }

    @Test
    fun keepsOneCueForIdenticalRefreshAndSplitsWhenPaletteChanges() {
        val refresh = composition(120000, layer = layer) + packet(120000, 0x80)
        val paletteChange = composition(135000, layer = layer) +
            packet(135000, 0x14, b(0, 1, 1, 16, 128, 128, 255)) + packet(135000, 0x80)
        val cues = bitmapSubtitleCues(display + refresh + paletteChange + clear)
        assertEquals(listOf(1000L, 1500L), cues.map { it.startMillis })
        assertEquals(listOf(1500L, 2000L), cues.map { it.endMillis })
        assertArrayEquals(IntArray(2) { 0xff000000.toInt() }, cues.last().pixels)
    }

    @Test
    fun rejectsTruncatedDisplaySetsAndIncompleteFragments() {
        assertTrue(bitmapSubtitleCues(display + clear.copyOf(clear.size - 1)).isEmpty())
        assertTrue(bitmapSubtitleCues(header + firstFragment + packet(90000, 0x80)).isEmpty())
        assertTrue(bitmapSubtitleCues(b(0, 1, 2)).isEmpty())
    }

    @Test
    fun cropAndWindowClipToTheVisibleIntersection() {
        val crop = b(0, 1, 0, 0x80, 0, 10, 0, 20, 0, 1, 0, 0, 0, 1, 0, 1)
        val pds = packet(90000, 0x14, b(0, 0, 1, 16, 128, 128, 255, 2, 235, 128, 128, 255))
        val image = packet(90000, 0x15, b(0, 1, 0, 0xc0, 0, 0, 8, 0, 2, 0, 1, 1, 2, 0, 0))
        val cue = bitmapSubtitleCues(
            composition(90000, 0x80, crop) + pds + image + packet(90000, 0x80) + clear,
        ).single()
        assertEquals(1, cue.width)
        assertArrayEquals(intArrayOf(-1), cue.pixels)
    }

    private val layer = b(0, 1, 0, 0, 0, 10, 0, 20)
    private val header = composition(90000, 0x80, layer) +
        packet(90000, 0x17, b(1, 0, 0, 10, 0, 20, 0, 2, 0, 1)) +
        packet(90000, 0x14, b(0, 0, 0, 16, 128, 128, 0, 1, 235, 128, 128, 255))
    private val firstFragment = packet(90000, 0x15, b(0, 1, 0, 0x80, 0, 0, 8, 0, 2, 0, 1, 1, 1))
    private val display = header + firstFragment +
        packet(90000, 0x15, b(0, 1, 0, 0x40, 0, 0)) + packet(90000, 0x80)
    private val clear = composition(180000) + packet(180000, 0x80)

    private fun b(vararg values: Int) = values.map(Int::toByte).toByteArray()

    private fun packet(time: Int, type: Int, data: ByteArray = byteArrayOf()) =
        b(80, 71, time ushr 24, time ushr 16, time ushr 8, time, 0, 0, 0, 0, type, data.size ushr 8, data.size) + data

    private fun composition(time: Int, state: Int = 0, layer: ByteArray = byteArrayOf()) =
        packet(time, 0x16, b(7, 128, 4, 56, 0, 0, 0, state, 0, 0, if (layer.isEmpty()) 0 else 1) + layer)
}
