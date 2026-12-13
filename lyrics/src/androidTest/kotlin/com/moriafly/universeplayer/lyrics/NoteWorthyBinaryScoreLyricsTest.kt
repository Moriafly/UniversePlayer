package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoteWorthyBinaryScoreLyricsTest {
    @Test fun readsVersion275EmbeddedStaffLyricsRawAndCompressed() {
        val text = """
            !NoteWorthyComposer(2.75)
            |SongInfo|Title:"Irrelevant metadata"
            |AddStaff|Name:"Voice"
            |Lyric1|Text:"Written lyrics\r\nAnother line"
            !NoteWorthyComposer-End
        """.trimIndent()
        val score = ByteArrayOutputStream().apply {
            prefix(0x024B)
            nil(8); le(36); write(text.toByteArray()); write(10)
        }.toByteArray()
        assertEquals("Written lyrics\nAnother line", decodeNoteWorthyBinaryScoreLyrics(score))
        assertEquals("Written lyrics\nAnother line", decodeNoteWorthyBinaryScoreLyrics(compress(score)))
        assertNull(decodeNoteWorthyBinaryScoreLyrics(score.copyOf(score.size - 4)))
    }

    @Test fun readsVersion175FirstStaffBlockRatherThanHeaderMetadata() {
        val data = ByteArrayOutputStream().apply {
            prefix(0x014B)
            le(20)
            cstring("Not song lyric")
            repeat(4) { cstring("") }
            nil(11)
            write("0 0 0 0".toByteArray()); write(0)
            nil(3 + 33); le(18)
            repeat(12) { cstring("Font"); nil(4) }
            nil(4); le(1)
            cstring("Opening vocal"); cstring("Standard")
            nil(31) // staff ending bar, MIDI setup, layout, colors, and syllable alignment
            le(1); nil(4)
            val block = ByteArrayOutputStream().apply {
                nil(2); cstring("Vis-"); cstring("ible"); cstring(" sal"); cstring("-va"); cstring("-tion"); cstring("")
            }.toByteArray()
            le(block.size); le(block.size - 2); write(block); nil(6)
        }.toByteArray()
        assertEquals("Visible salvation", decodeNoteWorthyBinaryScoreLyrics(data))
        assertEquals("Visible salvation", decodeNoteWorthyBinaryScoreLyrics(compress(data)))
        assertNull(decodeNoteWorthyBinaryScoreLyrics(data.copyOf(data.size - 16)))
    }

    private fun compress(raw: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write("[NWZ]\u0000".toByteArray())
        DeflaterOutputStream(this).use { it.write(raw) }
    }.toByteArray()
    private fun ByteArrayOutputStream.prefix(v: Int) {
        write("[NoteWorthy ArtWare]\u0000\u0000\u0000[NoteWorthy Composer]\u0000".toByteArray())
        le(v); write(2); nil(3); cstring("User"); cstring("Unknown")
    }
    private fun ByteArrayOutputStream.le(n: Int) { write(n and 255); write(n ushr 8) }
    private fun ByteArrayOutputStream.nil(n: Int) = write(ByteArray(n))
    private fun ByteArrayOutputStream.cstring(t: String) { write(t.toByteArray()); write(0) }
}

fun main(args: Array<String>) {
    args.forEach { file ->
        val bytes = java.io.File(file).readBytes()
        val result = decodeNoteWorthyBinaryScoreLyrics(bytes)
        println("$file => ${result?.take(130)}")
        if (file == "ABabeIsBorn.nwc") check(result?.contains("bring salvation") == true)
        if (file == "AngelsWeHaveHeardOnHigh.nwc") check(result?.contains("our plains") == true)
        if (file == "feste-pages.nwc") check(result == null)
    }
}
