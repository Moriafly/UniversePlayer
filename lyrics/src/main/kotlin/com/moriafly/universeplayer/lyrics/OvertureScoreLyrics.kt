package com.moriafly.universeplayer.lyrics

import java.nio.charset.Charset

/** Overture 3 LYRC and Overture 4 BDAT lyric records; these do not imply a recording sync. */
internal fun decodeOvertureScoreLyrics(bytes: ByteArray): String? = runCatching {
    require(bytes.size in 9..24 * 1024 * 1024)
    val root = OveBytes(bytes)
    val version = root.chunk("OVSC").u8()
    require(version == 3 || version == 4)
    var tracks = 0
    val texts = linkedMapOf<Triple<Int, Int, Int>, StringBuilder>()
    var budget = 0
    fun append(track: Int, voice: Int, verse: Int, text: String) {
        if (text.isBlank()) return
        budget += text.length + 1
        require(budget < 524_288)
        val dest = texts.getOrPut(Triple(track, voice, verse), ::StringBuilder)
        if (dest.isNotEmpty() && dest.last() != '-') dest.append(' ')
        if (dest.lastOrNull() == '-') dest.setLength(dest.length - 1)
        dest.append(text)
    }
    var blocks = 0
    while (root.left >= 4) {
        require(++blocks < 65_536)
        when (val name = root.tag()) {
            "TRKL" -> {
                tracks = root.u16()
                require(tracks in 1..1024)
                repeat(tracks) { if (version == 4) root.chunk("TRAK") else root.advance(314) }
            }
            "PAGL" -> repeat(root.u16()) { root.chunk("PAGE") }
            "LINL" -> repeat(root.u16()) {
                val line = root.chunk("LINE")
                line.advance(6)
                repeat(line.u16()) { root.chunk("STAF") }
            }
            "BARL" -> {
                val bars = root.u16()
                require(bars in 1..16_384 && tracks in 1..1024 && tracks * bars <= 262_144)
                repeat(bars) { root.chunk("MEAS") }
                repeat(bars) { root.chunk("COND") }
                repeat(tracks * bars) { index ->
                    val measure = root.chunk("BDAT")
                    if (version == 4) {
                        repeat(measure.u16()) {
                            val size = measure.u16()
                            require(size >= 7)
                            val type = measure.u8()
                            val record = measure.slice(size - 7)
                            if (type == 0x18 && record.left > 29) {
                                record.advance(2)
                                val voice = record.u8() and 7
                                record.advance(19)
                                val verse = record.u8()
                                record.advance(6)
                                append(index / bars, voice, verse, record.text(record.left))
                            }
                        }
                    }
                }
            }
            "LYRC" -> {
                val lyrics = root.sized()
                if (version == 3) {
                    lyrics.advance(4)
                    repeat(lyrics.u16()) {
                        lyrics.advance(4)
                        val voice = lyrics.u8()
                        val verse = lyrics.u8()
                        val track = lyrics.u8()
                        lyrics.advance(3)
                        val words = lyrics.u16()
                        val size = lyrics.u16()
                        lyrics.advance(38)
                        if (size > 0) {
                            append(track, voice, verse, lyrics.text(size))
                            lyrics.advance(10 + words * 8)
                        }
                    }
                }
            }
            "PACH", "FNTS", "ODEV", "TITL", "ALOT", "ENGR", "FMAP", "PCPR" -> root.sized()
            "\u00FF\u00FF\u00FF\u00FF" -> {
                require(root.left == 4 && root.u32() == 0)
                break
            }
            else -> { require(name.all { it in 'A'..'Z' }); root.sized() }
        }
    }
    require(root.left == 0)
    texts.values.map { it.toString() }.distinct().joinToString("\n").takeIf { it.isNotBlank() }
}.getOrNull()

private class OveBytes(private val bytes: ByteArray, private var pos: Int = 0, private val end: Int = bytes.size) {
    val left get() = end - pos
    fun u8(): Int { require(left > 0); return bytes[pos++].toInt() and 255 }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Int = (u16() shl 16) or u16()
    fun advance(size: Int) { require(size in 0..left); pos += size }
    fun slice(size: Int): OveBytes {
        val start = pos
        advance(size)
        return OveBytes(bytes, start, pos)
    }
    fun tag(): String = buildString { repeat(4) { append(u8().toChar()) } }
    fun sized(): OveBytes = slice(u32())
    fun chunk(expect: String): OveBytes { require(tag() == expect); return sized() }
    fun text(size: Int): String {
        val start = pos
        advance(size)
        var stop = start
        while (stop < pos && bytes[stop] != 0.toByte()) stop++
        val encoded = bytes.copyOfRange(start, stop)
        return runCatching { encoded.decodeToString(throwOnInvalidSequence = true) }
            .getOrElse { encoded.toString(Charset.forName("windows-1252")) }.trim()
    }
}
