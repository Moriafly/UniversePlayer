package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.runner.RunWith

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class BroadcastSubtitleLyricsTest {
    @Test fun scannableSccPopOnUsesDisplayAndEraseFrames() {
        val source = """
            Scenarist_SCC V1.0

            00:00:01:00  9420 9420 94ae 94ae c8e9 942f 942f

            00:00:02:00  942c 942c
        """.trimIndent()
        assertEquals(LyricsFormat.SCC, lyricsFormat(source))
        assertEquals(listOf(LyricLine(1167, "Hi", endMillis = 2002)), parseLyrics(source))
    }

    @Test fun sccRejectsInvalidDropFrameAndDoesNotPretendPaintOnIsPopOn() {
        val source = """
            Scenarist_SCC V1.0
            00:00:01:00  9429 c8e9 942f
            00:01:00;00  9420 c8e9 942f
            00:01:00;02  9420 c8e9 942f
        """.trimIndent()
        assertEquals(listOf(LyricLine(60126, "Hi")), parseLyrics(source))
    }

    @Test fun turboTitlerPreservesCentiSecondsAndLineBreaks() {
        val source = "0:01:37.89,0:01:40.52,NTP Example|second line"
        assertEquals(LyricsFormat.TTS, lyricsFormat(source))
        assertEquals(listOf(LyricLine(97890, "Example\nsecond line", endMillis = 100520)), parseLyrics(source))
    }

    @Test fun spruceRequiresDeclaredRateAndPreservesLineBreaks() {
        val row = "00:00:01:12,00:00:03:02,^IExample|second line^I"
        assertEquals(LyricsFormat.TEXT, lyricsFormat(row))
        val source = "//${'$'}SMPTEFormat = 25\n$row"
        assertEquals(LyricsFormat.STL, lyricsFormat(source))
        assertEquals(listOf(LyricLine(1480, "Example\nsecond line", endMillis = 3080)), parseLyrics(source))
    }

    @Test fun macCaptionCdpExtractsOnly608CompatibilityWords() {
        fun packet(a: Int, b: Int, cc: Int = 0xfc): String {
            val cdp = listOf(0x96, 0x69, 16, 0x4f, 0x43, 0, 0, 0x72, 0xe1, cc, a, b, 0x74, 0, 0)
            val checksum = -cdp.sum() and 255
            return "T10S" + (cdp.drop(2) + checksum).joinToString("") { it.toString(16).padStart(2, '0') }
        }
        val source = listOf(
            "File Format=MacCaption_MCC V1.0",
            "Time Code Rate=30DF",
            "00:00:01:00\t${packet(0x94, 0x25)}", // roll-up two
            "00:00:01:01\t${packet(0xc8, 0xe9)}", // Hi
            "00:00:01:02\t${packet(0xc8, 0xe9, 0xfe)}", // DTVCC, not CC1
            "00:00:01:03\t${packet(0x94, 0xad)}", // carriage return ends the line
        ).joinToString("\n")
        assertEquals(LyricsFormat.MCC, lyricsFormat(source))
        assertEquals(listOf(LyricLine(1034, "Hi", endMillis = 1101)), parseLyrics(source))
    }

    @Test fun ebuUsesProgrammeStartCharsetNewlineAndInclusiveOutFrame() {
        val bytes = ByteArray(1024 + 128) { 0x8f.toByte() }
        "437STL25.01000".toByteArray().copyInto(bytes)
        bytes[255] = '1'.code.toByte()
        "01000000".toByteArray().copyInto(bytes, 256)
        byteArrayOf(0, 1, 0, -1, 0, 1, 0, 2, 0, 1, 0, 2, 24, 1, 1, 0,
            'C'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xc2.toByte(), 'e'.code.toByte(),
            0x8a.toByte(), 'X'.code.toByte()).copyInto(bytes, 1024)
        assertEquals("1\n00:00:02,000 --> 00:00:03,000\nCafé\nX", decodeLyricFile(bytes, "test.stl"))
        assertNull(decodeLyricFile(bytes.copyOf(bytes.size - 1), "test.stl"))
        bytes[1028] = 1 // Cumulative compositing is intentionally not supported.
        assertNull(decodeLyricFile(bytes, "test.stl"))
    }
}
