package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricWord
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Test
import org.junit.runner.RunWith

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private val kbpFixture = """
    -----------------------------
    KARAOKE BUILDER STUDIO
    www.KaraokeBuilder.com

    -----------------------------
    HEADERV2
    '--- Track Information ---
    Status=1
    -----------------------------
    PAGEV2
    FX/F/

    C/A/80/290/0/0/0
    Hel/    100/128/0
    lo /    130/199/0
    world{-}one/    200/278/0

    C/a/300/400/0/0/0
    Fixed/    0/0/0

    -----------------------------
    IMAGE
    ../../unread.png
""".trimIndent()

private val iniFixture = """
    [General]
    EffectCount=3
    [MP3Music]
    Source=../../unread.mp3
    [Eff1]
    Text1=
    Text2=Good night
    Text0=Hel/lo world
    Sync1=400,430
    Sync0=100,120,150,360
    [Eff2]
    Text0=Other voice
    Sync0=125,140,370
    [Eff3]
    Text0=No correct timing
    Sync0=520
""".trimIndent()

private fun decodeProject(bytes: ByteArray, name: String = "music.kfn"): List<LyricLine> =
    decodeLyricFile(bytes, name)?.let(::parseLyrics).orEmpty()

private fun packed(version: String, content: ByteArray, locked: Boolean = false): ByteArray {
    val out = ByteArrayOutputStream()
    if (version == "ZIP") {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("../Song.ini"))
            zip.write("[Eff1]\nText0=Wrong\nSync0=10,20".encodeToByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("SONG.INI"))
            zip.write(content)
        }
    } else {
        fun tag(value: String) { out.write(value.encodeToByteArray()) }
        fun u32(value: Int) { repeat(4) { out.write(value ushr (it * 8) and 255) } }
        tag("KFNB")
        tag("ENDH"); out.write(1); u32(-1); u32(2)
        u32(6); tag("bg.png"); u32(3); u32(3); u32(0); u32(3); u32(0)
        u32(8); tag("Song.ini"); u32(1); u32(content.size); u32(3); u32(content.size); u32(if (locked) 1 else 0)
        out.write(byteArrayOf(1, 2, 3)); out.write(content)
    }
    return out.toByteArray()
}

@RunWith(AndroidJUnit4::class)
class KaraokeProjectLyricsTest {
    @Test fun parsesKbpPagesAndUnsyncedProjects() {
        check(decodeProject(kbpFixture.encodeToByteArray(), "music.kbp") == listOf(
            LyricLine(800, "Hello world/one", listOf(
                LyricWord(1000, 0, 3, 1280), LyricWord(1300, 3, 6, 1990), LyricWord(2000, 6, 15, 2780),
            ), endMillis = 2900),
            LyricLine(3000, "Fixed", endMillis = 4000),
        ))
        check(decodeLyricFile((kbpFixture.substringBefore("PAGEV2") + "LYRICSV2\nOnly text").encodeToByteArray(), "music.kbp") == "Only text")
        check(decodeLyricFile("PAGEV2\nC/A/80/290/0/0/0".encodeToByteArray(), "music.kbp") == null)
    }

    @Test fun parsesKfnEffectsAndNumberedSyncChunks() {
        val lyrics = decodeProject(iniFixture.encodeToByteArray(), "music.kfn")
        check(lyrics.map { it.timeMillis to it.text } == listOf(1000L to "Hello world", 1250L to "Other voice", 3600L to "Good night"))
        check(lyrics.first().words == listOf(LyricWord(1000, 0, 3, 1200), LyricWord(1200, 3, 6, 1500), LyricWord(1500, 6, 11, 3600)))
        check(lyrics.last().endMillis == 4300L)
    }

    @Test fun boundsKfnArchivesAndNeverFollowsReferences() {
        val lyrics = decodeProject(iniFixture.encodeToByteArray(), "music.kfn")
        val songBytes = iniFixture.encodeToByteArray()
        check(decodeProject(packed("ZIP", songBytes)) == lyrics)
        check(decodeProject(packed("KFNB", songBytes)) == lyrics)
        check(decodeProject(packed("KFNB", songBytes, locked = true)).isEmpty())
        check(decodeProject(packed("KFNB", songBytes).copyOf(42)).isEmpty())
        check(decodeProject(packed("ZIP", ByteArray(2 * 1024 * 1024 + 1) { 'x'.code.toByte() })).isEmpty())
    }
}
