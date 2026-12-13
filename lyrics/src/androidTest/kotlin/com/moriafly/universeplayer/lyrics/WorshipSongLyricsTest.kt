package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorshipSongLyricsTest {
    @Test
    fun openSongUsesPresentationOrderAndOnlyLyricLines() {
        val text = """<song><title>Test</title><presentation>V2 V1 V2</presentation><lyrics><![CDATA[[V]
. C G
1This is an old-style line
2Second verse
1Con_tinue||Another slide
;skip comment
]]></lyrics></song>"""
        val expected = "Second verse\nThis is an old-style line\nContinue\nAnother slide\nSecond verse"
        assertEquals(expected, decodeWorshipSongLyrics(text.toByteArray(), "opensong"))
        assertEquals(expected, decodeWorshipSongLyrics(text.toByteArray(), "ost"))
        assertNull(decodeWorshipSongLyrics(text.toByteArray(), "openlyrics"))
    }

    @Test
    fun openLyricsReadsLineBreaksPartsAndPreferredOriginalLanguage() {
        val text = """
            <song xmlns="http://openlyrics.info/namespace/2009/song" xml:lang="zh" version="0.9">
              <properties><titles><title>Test</title></titles><verseOrder>v1 i c v1</verseOrder></properties>
              <lyrics>
                <verse name="v1" lang="en"><lines>Wrong language</lines></verse>
                <verse name="v1" lang="zh" translit="en"><lines>Wrong script</lines></verse>
                <verse name="v1" lang="zh"><lines>第<chord root="G"/>一行<br/><comment>hidden</comment><tag name="x">第二行</tag></lines></verse>
                <instrument name="i"><lines><chord root="G"/></lines></instrument>
                <verse name="c"><lines repeat="2"><line>副歌</line></lines></verse>
              </lyrics>
            </song>
        """.trimIndent()
        assertEquals("第一行\n第二行\n副歌\n副歌\n第一行\n第二行", decodeWorshipSongLyrics(text.toByteArray(), "openlyrics"))
        assertNull(decodeWorshipSongLyrics(text.toByteArray(), "ost"))
        val hostile = """<!DOCTYPE song SYSTEM "https://example.invalid/never.dtd">$text"""
        assertNull(decodeWorshipSongLyrics(hostile.toByteArray(), "openlyrics"))
    }

    @Test
    fun songShowPlusTypedBlocksAndTruncation() {
        val result = ByteArrayOutputStream()
        fun u32(value: Int) { repeat(4) { result.write((value ushr (8 * it)) and 255) } }
        fun block(key: Int, bytes: ByteArray) {
            u32(key); u32(bytes.size); result.write(bytes)
        }
        fun str(text: String): ByteArray = byteArrayOf(6, text.toByteArray().size.toByte()) + text.toByteArray()
        block(1, str("Song"))
        block(12, byteArrayOf(2, 1) + str("First\r\nStill first"))
        block(37, byteArrayOf(6, 4) + "Lift".toByteArray() + str("Second"))
        block(31, str("Lift"))
        block(31, str("Verse 1"))
        u32(0)
        assertEquals("Second\nFirst\nStill first", decodeWorshipSongLyrics(result.toByteArray(), "sbsong"))
        assertNull(decodeWorshipSongLyrics(result.toByteArray().dropLast(1).toByteArray(), "sbsong"))
        assertNull(decodeWorshipSongLyrics("not a song".toByteArray(), "sbsong"))
    }
}
