package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapellaBinaryScoreLyricsTest {
    @Test fun readsBinaryUnderlaidLyricsNotHeaderCreditOrDrawings() {
        val score = ByteArrayOutputStream().apply {
            write("cap3-v:a".toByteArray())
            capText("Metadata"); nil(2); write(75); write(16); nil(1)
            nil(9); nil(29); nil(2)
            write(1); write(0); write(2); nil(11); nil(5)
            nil(1)
            nil(4); nil(1); nil(1); nil(1)
            nil(4); nil(4); write(1); nil(5)
            write(1)
            write('S'.code); nil(8); write(1)
            write('V'.code); write(4); write(3); nil(5); write(1)
            write('C'.code); nil(2); write(1); nil(2); write(2)
            chord("Can", 20); chord("tus", 16)
            nil(4)
        }.toByteArray()
        assertEquals("Cantus", decodeCapellaBinaryScoreLyrics(score))
        assertNull(decodeCapellaBinaryScoreLyrics(score.copyOf(score.size - 1)))
        assertNull(decodeCapellaBinaryScoreLyrics("Random lyrics".toByteArray()))
    }
    private fun ByteArrayOutputStream.nil(size: Int) = write(ByteArray(size))
    private fun ByteArrayOutputStream.capText(text: String) { val data = text.toByteArray(); write(data.size); write(data) }
    private fun ByteArrayOutputStream.chord(text: String, attributes: Int) {
        write(1); nil(2); write(2); write(64); write(1); write(1); write(attributes)
        capText(text); write(1); nil(2)
    }
}

fun main(args: Array<String>) {
    if (args.isEmpty()) return
    val actual = decodeCapellaBinaryScoreLyrics(java.io.File(args[0]).readBytes())
    check(!actual.isNullOrBlank()) { "Expected lyrics in native CAP fixture" }
    println(actual.take(240))
}
