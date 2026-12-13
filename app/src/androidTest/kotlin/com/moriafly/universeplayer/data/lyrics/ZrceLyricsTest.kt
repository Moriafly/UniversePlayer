package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.decodeBinaryZrce
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ZrceLyricsTest {
    @Test
    fun decodesTheBinaryWrapperAndKeepsNativeRelativeWordBounds() {
        val original = Base64.getDecoder().decode(
            "lbIcUzQ/EgMDOC8zOAzR2b2nM2MbLg4DP15Oc2EGleHEiF9bcGpNT24CKXthGpeM/v9eVwFmUkduHkF3YRqVgow=",
        )
        val input = original.copyOf()
        val source = requireNotNull(decodeBinaryZrce(input))
        assertEquals(LyricsFormat.ZRCE, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals("AB", line.text)
        assertEquals(1200L, line.timeMillis)
        assertEquals(2000L, line.endMillis)
        assertEquals(listOf(LyricWord(1200, 0, 1, 1400), LyricWord(1500, 1, 2, 2000)), line.words)
        assertArrayEquals(original, input)
    }

    @Test
    fun rejectsMalformedOrUnrecognizedBinaryFiles() {
        assertNull(decodeBinaryZrce(ByteArray(0)))
        assertNull(decodeBinaryZrce(ByteArray(1_048_577)))
        assertNull(decodeBinaryZrce("not a ZRCE file".encodeToByteArray()))
    }
}
