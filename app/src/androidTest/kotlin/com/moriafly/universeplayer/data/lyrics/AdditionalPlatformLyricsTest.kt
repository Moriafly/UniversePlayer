package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanion
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.decodeBinaryKrc
import com.moriafly.universeplayer.lyrics.hasBinaryKrcHeader
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AdditionalPlatformLyricsTest {
    @Test
    fun krcRelativeWordBoundsAndLocalBinaryWrapper() {
        val fixture = Base64.getDecoder().decode("a3JjMTjb6kFqAkSXUCeAG8joKCn2xrzk4zkYy9AaIh0hO7zUQPdUfYI=")
        assertTrue(hasBinaryKrcHeader(fixture))
        val text = requireNotNull(decodeBinaryKrc(fixture))
        assertEquals("[1000,1000]<0,200,0>你<300,400,0>好", text)
        assertEquals(LyricsFormat.KRC, lyricsFormat(text))
        val line = parseLyrics(text).single()
        assertEquals("你好", line.text)
        assertEquals(listOf(1000L, 1300L), line.words.map { it.timeMillis })
        assertEquals(listOf(1200L, 1700L), line.words.map { it.endMillis })
        assertEquals(2000L, line.endMillis)
        assertNull(decodeBinaryKrc(fixture.copyOf(7)))
        assertFalse(hasBinaryKrcHeader(text.encodeToByteArray()))
    }

    @Test
    fun krcRefusesExcessiveInflatedData() {
        val compressed = ByteArrayOutputStream().apply {
            DeflaterOutputStream(this).use { it.write(ByteArray(1_048_577) { 65 }) }
        }.toByteArray()
        val mask = listOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val fixture = "krc1".encodeToByteArray() + compressed.mapIndexed { i, byte ->
            (byte.toInt() xor mask[i % mask.size]).toByte()
        }.toByteArray()
        assertNull(decodeBinaryKrc(fixture))
    }

    @Test
    fun krcLanguageMetadataDoesNotGetDisplayedAsLyrics() {
        val json = """{"content":[{"type":0,"lyricContent":[["ni","hao"]]},{"type":1,"lyricContent":[["Hello"]]}]}"""
        val tag = Base64.getEncoder().encodeToString(json.encodeToByteArray())
        val source = "[language:$tag]\n[1000,1000]<0,200,0>你<300,400,0>好"
        val line = parseLyrics(source).single()
        assertEquals(listOf(
            LyricCompanion(LyricCompanionKind.PRONUNCIATION, "ni hao"),
            LyricCompanion(LyricCompanionKind.TRANSLATION, "Hello"),
        ), line.companions)
    }

    @Test
    fun yrcAbsoluteWordTimesRespectOffsetsAndKeepUntimedWhitespace() {
        val source = """
            [offset:-50]
            [2200,1000](2250,100,0)Sing (2600,350,0)again
        """.trimIndent()
        assertEquals(LyricsFormat.YRC, lyricsFormat(source))
        val line = parseLyrics(source).single()
        assertEquals("Sing again", line.text)
        assertEquals(2150L, line.timeMillis)
        assertEquals(3150L, line.endMillis)
        assertEquals(listOf(LyricWord(2200, 0, 5, 2300), LyricWord(2550, 5, 10, 2900)), line.words)
    }

    @Test
    fun qrcReadsAnXmlAttributeWithoutFlatteningLyricLines() {
        val source = """
            <?xml version="1.0" encoding="utf-8"?>
            <QrcInfos><LyricInfo LyricCount="2">
            <Lyric_1 LyricContent="[1000,800]A&amp;B(1050,400) C(1500,200)
            [2000,1000]D&#x1F3B5;(2000,900)" LyricType="1"/>
            <Lyric_2 LyricType="0" LyricContent="Other metadata"/>
            </LyricInfo></QrcInfos>
        """.trimIndent()
        assertEquals(LyricsFormat.QRC, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf("A&B C", "D🎵"), lines.map { it.text })
        assertEquals(listOf(LyricWord(1050, 0, 3, 1450), LyricWord(1500, 3, 5, 1700)), lines.first().words)
        assertEquals(3, lines.last().words.single().end)
    }

    @Test
    fun mrcAllowsPostfixTuplesWithAnOptionalThirdField() {
        val source = """
            @migu music@
            [3000,1500]A(3000,200)B(3400,500,0)
            [4600,1000]C(4610,300)D(5000,300)
        """.trimIndent()
        assertEquals(LyricsFormat.MRC, lyricsFormat(source))
        val lines = parseLyrics(source)
        assertEquals(listOf("AB", "CD"), lines.map { it.text })
        assertEquals(listOf(3000L, 3400L), lines.first().words.map { it.timeMillis })
        assertEquals(LyricsFormat.QRC, lyricsFormat("[1000,500]A(1000,100)"))
    }
}
