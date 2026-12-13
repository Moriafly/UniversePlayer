package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.cdgSubtitleCues

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CdgBitmapSubtitlesTest {
    @Test fun timesTheTileRedrawAndIgnoresColorOnlyHighlight() {
        val stream = ByteArray(650 * 24)
        fun packet(trackIndex: Int, op: Int, vararg data: Int) {
            val base = trackIndex * 24
            stream[base] = 9
            stream[base + 1] = op.toByte()
            data.forEachIndexed { index, value -> stream[base + 4 + index] = value.toByte() }
        }
        val ink = IntArray(12) { if (it == 0 || it == 11) 0b111111 else 0b100001 }
        packet(0, 1)
        packet(1, 30, 0, 0, 63, 63, 0, 0, 0, 31)
        packet(300, 6, 0, 1, 6, 10, *ink)
        packet(450, 38, 0, 2, 6, 10, *ink)
        packet(600, 1)
        val cue = cdgSubtitleCues(stream).single()
        assertEquals(1000L, cue.startMillis)
        assertEquals(2000L, cue.endMillis)
        assertEquals(14, cue.width)
        assertEquals(20, cue.height)
        assertEquals(32, cue.pixels.count { it == -1 })
    }

    @Test fun ignoresNonGraphicsAndMisalignedData() {
        assertTrue(cdgSubtitleCues(ByteArray(500 * 24)).isEmpty())
        assertTrue(cdgSubtitleCues(ByteArray(25)).isEmpty())
    }
}
