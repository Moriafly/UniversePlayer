package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricSyncDocument
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.exportedLyricSource
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsFormatBoundaryTest {
    private val colon = "[00:01:23]A\n[00:03:21]\n[00:05:00]B"
    private val dot = "[00:01.00]A\n[00:03.00]\n[00:05.00]B"

    @Test
    fun blankInterludeDoesNotChangeLrcPlaybackSyncOrExport() {
        for ((source, times) in listOf(
            colon to listOf(1230L, 3210L, 5000L),
            dot to listOf(1000L, 3000L, 5000L),
        )) {
            val imported = requireNotNull(decodeLyricFile(source.encodeToByteArray(), "test.lrc"))
            assertEquals(source, imported)
            assertEquals(source, exportedLyricSource(imported))
            val format = lyricsFormat(imported)
            assertEquals(LyricsFormat.LRC, format)
            assertTrue(format.supportsLrcSynchronization)
            assertEquals("lrc", format.extension)
            val lines = parseLyrics(imported)
            assertEquals(times, lines.map { it.timeMillis })
            assertEquals(listOf("A", "", "B"), lines.map { it.text })
            val sync = LyricSyncDocument(imported)
            val edited = requireNotNull(sync.stamp(sync.rows.first(), 1500L))
            assertEquals(LyricsFormat.LRC, lyricsFormat(edited))
            assertEquals(listOf(1500L, times[1], times[2]), parseLyrics(edited).map { it.timeMillis })
        }
    }

    @Test
    fun explicitSplSectionStillTreatsBlankStampAsLineEnd() {
        val lqe = "[Lyricify Quick Export]\n[lyrics: format@SPL]\n$dot"
        assertEquals(LyricsFormat.LQE, lyricsFormat(lqe))
        val lines = parseLyrics(lqe)
        assertEquals(listOf("A", "B"), lines.map { it.text })
        assertEquals(3000L, lines.first().endMillis)
    }

    @Test
    fun explicitDksAndSplKeepTheirOwnEndMarkersAfterImport() {
        val dks = requireNotNull(decodeLyricFile(colon.encodeToByteArray(), "track.DKS"))
        assertEquals(LyricsFormat.DKS, lyricsFormat(dks))
        assertEquals(colon, exportedLyricSource(dks))
        assertEquals(listOf(83000L, 300000L), parseLyrics(dks).map { it.timeMillis })
        assertEquals(201000L, parseLyrics(dks).first().endMillis)
        val spl = requireNotNull(decodeLyricFile(dot.encodeToByteArray(), "track.SPL"))
        assertEquals(LyricsFormat.SPL, lyricsFormat(spl))
        assertEquals(dot, exportedLyricSource(spl))
        assertEquals(listOf(1000L, 5000L), parseLyrics(spl).map { it.timeMillis })
        assertEquals(3000L, parseLyrics(spl).first().endMillis)
    }

    @Test
    fun repeatedLrcStampsAreNotInlineSplWords() {
        val repeated = "[00:01.00] [00:04.00]chorus"
        assertEquals(LyricsFormat.LRC, lyricsFormat(repeated))
        assertEquals(listOf(1000L, 4000L), parseLyrics(repeated).map { it.timeMillis })
        assertEquals(LyricsFormat.SPL, lyricsFormat("[00:01.00]A[00:02.00]B"))
        assertEquals(LyricsFormat.SPL, lyricsFormat("[00:01.123456]A"))
    }

    @Test
    fun explicitLrcDoesNotTurnLiteralBreakTextIntoHours() {
        val raw = "[00:01:23]A[br]B\n[00:03:21]"
        val imported = requireNotNull(decodeLyricFile(raw.encodeToByteArray(), "test.LRC"))
        assertEquals(LyricsFormat.LRC, lyricsFormat(imported))
        assertEquals("A[br]B", parseLyrics(imported).first().text)
        assertEquals(1230L, parseLyrics(imported).first().timeMillis)
        assertEquals(raw, exportedLyricSource(imported))
    }
}
