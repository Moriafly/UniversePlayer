package com.moriafly.universeplayer.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChordSheetImportTest {
    @Test fun chordProAliasesAndLegacyCpmProjectOnlyTheVoice() {
        val input = """
            {title: An authored song}
            {subtitle: Not lyric text}
            # not the song either
            {start_of_verse}
            [Cmaj7(#11)]The rain [G/B]runs [*slowly]down
            [F♯sus4]夜歌 [aside]
            {end_of_verse}
            {sot}
            e|----0---2---|
            {eot}
            {start_of_grid}
            | G D | D7 G |
            {end_of_grid}
            [Am]Sing [Fadd9]again
        """.trimIndent()
        val expected = "The rain runs down\n夜歌 [aside]\nSing again"
        for (extension in listOf("cho", "chopro", "chordpro", "cpm", "pro", "chord")) {
            assertEquals(extension, expected, decodeLyricFile(input.encodeToByteArray(), "song.$extension"))
        }
    }

    @Test fun chordRowsAndPlainLinesMergeWithoutInventingTiming() {
        val input = """
            [Verse 1]
            | C     G/B | Am   Fadd9 |
            The rain runs down

             Dm         G7
            | C |
            A
            and the moon comes up
            e|-----0----2----|
        """.trimIndent()
        val expected = "The rain runs down\n\nA\nand the moon comes up"
        for (extension in listOf("crd", "chordtxt", "chord", "pro")) {
            val output = decodeLyricFile(input.encodeToByteArray(), "song.$extension")
            assertEquals(extension, expected, output)
        }
        for (extension in listOf("crd", "chordtxt")) {
            assertEquals("Rain runs down\nThe moon comes up", decodeLyricFile(
                "Rain runs down\nThe moon comes up".encodeToByteArray(), "song.$extension",
            ))
        }
    }

    @Test fun ambiguousProjectAndIncompleteInstrumentalMarkupAreNotLyrics() {
        val qmake = "QT += core\nSOURCES += main.cpp\n# [C] protects against accidental chord classification"
        assertNull(decodeLyricFile(qmake.encodeToByteArray(), "songs.pro"))
        assertNull(decodeLyricFile("untimed arbitrary note".encodeToByteArray(), "song.chord"))
        assertNull(decodeLyricFile("untimed arbitrary note".encodeToByteArray(), "song.pro"))
        assertNull(decodeLyricFile("| C G Am F |".encodeToByteArray(), "song.crd"))
        assertNull(decodeLyricFile("{title: Music}\n[C]sung\n{sot}\ne|---|".encodeToByteArray(), "song.cho"))
        assertNull(decodeLyricFile("{title: Music}\n[C]sung\u0000".encodeToByteArray(), "song.cho"))
    }
}
