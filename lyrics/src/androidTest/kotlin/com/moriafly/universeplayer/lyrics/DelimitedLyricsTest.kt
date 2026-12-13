package com.moriafly.universeplayer.lyrics

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DelimitedLyricsTest {
    @Test fun rfc4180QuotedRowsPreserveDelimiterEscapesAndMultilineField() {
        val rows = readDelimitedLyricRows("time,lyrics,translation\r\n01:20,\"A, \"\"quoted\"\" line\r\nSecond line\",\"译文,也有标点\"\r\n", ',')
        assertEquals(listOf(listOf("time", "lyrics", "translation"),
            listOf("01:20", "A, \"quoted\" line\nSecond line", "译文,也有标点")), rows)
        assertEquals(listOf(listOf("a", "b", "")), readDelimitedLyricRows("a,b,", ','))
        assertNull(readDelimitedLyricRows("a,b\nx,\"bad quote", ','))
        assertNull(readDelimitedLyricRows("a,b\nx,\"quoted\"trailing", ','))
    }

    @Test fun csvDecodesLyricsCompanionsAndActualTimestamps() {
        val csv = "start_ms,end,lyrics,translation,romanization\r\n" +
            "1530,00:03.005,\"A & < tag\r\nB\",\"译\",roman\r\n" +
            "oops,,=SUM(3),,\r\n"
        val source = decodeDelimitedLyrics(csv.encodeToByteArray(), "csv")!!
        assertTrue(source.contains("begin=\"1530ms\" end=\"3005ms\""))
        assertTrue(source.contains("A &amp; &lt; tag<br/>B"))
        assertTrue(source.contains("<span role=\"x-translation\">译</span>"))
        assertTrue(source.contains("<span role=\"x-roman\">roman</span>"))
        assertTrue(source.contains("<p>=SUM(3)</p>"))
    }

    @Test fun utf16TsvAndChineseLegacyCsvWorkWithoutGuessingTimes() {
        val unicode = "时间\t歌词\t拼音\r\n00:01.25\t你好\tni hao\r\n".toByteArray(Charsets.UTF_16)
        val tsv = decodeDelimitedLyrics(unicode, ".tsv")!!
        assertTrue(tsv.contains("begin=\"1250ms\""))
        assertTrue(tsv.contains("你好"))
        assertTrue(tsv.contains("<span role=\"x-roman\">ni hao</span>"))
        val legacy = "歌词,翻译\n你好,Hello".toByteArray(Charset.forName("GB18030"))
        assertTrue(decodeDelimitedLyrics(legacy, "csv")!!.contains("你好"))
        assertEquals("café", decodeDelimitedLyrics("lyrics\r\ncafé".toByteArray(Charset.forName("windows-1252")), "csv"))
    }

    @Test fun quotesCanBeLiteralInPlainTsvAndNoGenericTableFallback() {
        val text = "lyrics\tartist\n\"Unpaired quote\tArtist";
        assertEquals("\"Unpaired quote", decodeDelimitedLyrics(text.encodeToByteArray(), "tsv"))
        assertNull(decodeDelimitedLyrics("artist,id\r\nName,1".encodeToByteArray(), "csv"))
        assertNull(decodeDelimitedLyrics("time,lyrics\n1,\"never closes".encodeToByteArray(), "csv"))
        assertNull(decodeDelimitedLyrics("lyrics\n!".plus("x".repeat(8192)).encodeToByteArray(), "csv"))
    }

    @Test fun untimedMultilineRemainsOneLogicalLyricWithLineBreak() {
        val text = "lyrics\n\"My first verse\nand its continuation\"\n"
        val source = decodeDelimitedLyrics(text.encodeToByteArray(), "csv")!!
        assertTrue(source.contains("<p>My first verse<br/>and its continuation</p>"))
        assertTrue(!source.contains("begin="))
    }
}
