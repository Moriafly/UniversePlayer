package com.moriafly.universeplayer.lyrics

/** Capella 2000+ CAP3 score underlay. Traverse typed score records; discard graphics and score credit text. */
internal fun decodeCapellaBinaryScoreLyrics(bytes: ByteArray): String? = runCatching {
    require(bytes.size in 12..16 * 1024 * 1024)
    CapBinaryInput(bytes).read()
}.getOrNull()

private class CapBinaryInput(private val bytes: ByteArray) {
    private var cursor = 0
    private var outputSize = 0
    private var objects = 0
    private var layoutCount = 0
    private val verses = linkedMapOf<Triple<Int, Int, Int>, Pair<StringBuilder, Boolean>>()

    fun read(): String? {
        require(bytes.copyOfRange(0, 7).decodeToString() == "cap3-v:" && bytes[7].toInt().toChar() in 'a'..'z')
        step(8)
        repeat(3) { sizedBytes() }
        repeat(2) { unsigned() }
        step(1)
        layout()
        step(4)
        extra()
        drawList(0)
        repeat(count(4096)) { sizedBytes() }
        chord(null)
        step(4)
        font()
        repeat(5) { unsigned() }
        repeat(count(32768)) { system() }
        repeat(4) { require(byte() == 0) }
        require(cursor == bytes.size)
        return verses.values.map { it.first.toString() }.distinct().joinToString("\n").takeIf { it.isNotBlank() }
    }

    private fun layout() {
        repeat(4) { signed() }
        step(4)
        signed()
        font()
        layoutCount = count(255)
        repeat(layoutCount) {
            step(1)
            if (byte() !in 1..2) step(11)
            step(1)
            repeat(3) { signed() }
            step(3)
            val percussion = byte()
            for (flag in intArrayOf(2, 4)) {
                if (percussion and flag != 0) {
                    val start = byte()
                    val n = byte()
                    require(n > 0 && start + n <= 128)
                    step(n)
                }
            }
            repeat(3) { signed() }
            repeat(5) { sizedBytes() }
        }
        repeat(count(4096)) { signed(); signed(); step(1) }
    }

    private fun system() {
        require(byte() == 'S'.code)
        signed()
        step(3)
        unsigned()
        color()
        extra()
        step(1)
        repeat(count(255)) {
            require(byte() == 'V'.code)
            step(2)
            val staff = byte()
            require(staff < layoutCount)
            signed()
            signed()
            color()
            extra()
            repeat(count(32)) { voice -> voice(staff, voice) }
        }
    }

    private fun voice(staff: Int, voice: Int) {
        require(byte() == 'C'.code)
        step(2)
        font()
        step(1)
        extra()
        repeat(count(262144)) {
            require(++objects <= 524288)
            val type = byte()
            extra()
            if (type !in 0..1 && type != 7) color()
            when (type) {
                0 -> {
                    duration()
                    val rest = byte()
                    require(rest and 0xF8 == 0)
                    if (rest and 1 != 0) unsigned()
                    if (rest and 4 != 0) signed()
                }
                1 -> chord(staff to voice)
                2, 3, 5 -> step(1)
                4 -> step(2)
                7 -> chord(null)
                else -> error("Unknown Capella score object")
            }
        }
    }

    private fun chord(stream: Pair<Int, Int>?) {
        duration()
        val fields = byte()
        step(Integer.bitCount(fields and 0x13) + Integer.bitCount(fields and 0x2C) * 2)
        if (fields and 64 != 0) {
            repeat(count(128)) { verse ->
                if (byte() != 0) {
                    val attributes = byte()
                    if (attributes and 8 != 0) sizedBytes()
                    if (attributes and 16 != 0) {
                        val lyric = text()
                        if (stream != null && lyric.isNotBlank()) {
                            append(Triple(stream.first, stream.second, verse), lyric, attributes and 4 != 0)
                        }
                    }
                }
            }
        }
        step(count(128) * 2)
    }

    private fun append(key: Triple<Int, Int, Int>, content: String, joinedToNext: Boolean) {
        outputSize += content.length + 1
        require(outputSize <= 524288 && (verses.size < 2048 || key in verses))
        val previous = verses[key]
        val text = previous?.first ?: StringBuilder()
        if (text.isNotEmpty() && previous?.second != true) text.append(' ')
        text.append(content)
        verses[key] = text to joinedToNext
    }

    private fun duration() {
        val flags = byte()
        require(flags < 128)
        if (flags and 64 != 0) color()
        val fields = byte()
        require(fields < 128)
        if (fields and 16 != 0) signed()
        if (fields and 32 != 0) step(1)
        if (fields and 64 != 0) drawList(0)
    }

    // Each item is skipped structurally. No font, drawn text, metafile, or external resource ever renders.
    private fun drawList(depth: Int): Int {
        require(depth <= 32)
        val n = count(32768)
        repeat(n) {
            require(++objects <= 524288)
            val type = byte()
            step(4)
            signed()
            step(2)
            when (type) {
                0 -> { point(); drawList(depth + 1) }
                1 -> {
                    point()
                    val variants = byte()
                    require(drawList(depth + 1) == variants)
                    signed()
                }
                2, 4 -> { repeat(4) { signed() }; sizedBytes() }
                3 -> { point(); step(1); font(); sizedBytes() }
                5 -> { drawLine(); signed(); step(1); color() }
                6 -> drawLine()
                7 -> { repeat(count(32768)) { point() }; step(2); color(); color() }
                8, 13 -> { drawLine(); step(2) }
                9 -> { repeat(4) { point() }; color(); step(4) }
                10 -> { repeat(3) { signed() }; color(); if (byte() !in 1..2) step(11) }
                11 -> { drawLine(); step(1) }
                12 -> { repeat(3) { signed() }; color(); step(2) }
                14 -> { point(); color(); step(6) }
                15 -> { repeat(3) { signed() }; color(); step(1) }
                else -> error("Unknown Capella draw object")
            }
        }
        return n
    }

    private fun drawLine() { point(); point(); color(); step(1) }
    private fun point() { signed(); signed() }
    private fun font() {
        if (unsigned() == 0) {
            step(28)
            color()
            sizedBytes()
        }
    }
    private fun color() {
        val code = byte()
        require(code < 16 || code == 255)
        if (code == 255) step(3)
    }
    private fun extra() { step(byte()) }
    private fun sizedBytes() { step(unsigned()) }
    private fun text(): String {
        val length = count(65536)
        val start = cursor
        step(length)
        val end = bytes.indexOfNull(start, cursor)
        return bytes.copyOfRange(start, end).toString(Charsets.ISO_8859_1).replace("\r", "").trim()
    }

    private fun count(limit: Int): Int = unsigned().also { require(it in 0..limit) }
    private fun unsigned(): Int = when (val tag = byte()) {
        254 -> word()
        255 -> dword().also { require(it >= 0) }
        else -> tag
    }
    private fun signed() {
        when (byte()) {
            128 -> step(2)
            127 -> step(4)
        }
    }
    private fun word(): Int = byte() or (byte() shl 8)
    private fun dword(): Int = word() or (word() shl 16)
    private fun byte(): Int { require(cursor < bytes.size); return bytes[cursor++].toInt() and 255 }
    private fun step(count: Int) { require(count in 0..bytes.size - cursor); cursor += count }
    private fun ByteArray.indexOfNull(from: Int, until: Int): Int {
        for (i in from until until) if (this[i] == 0.toByte()) return i
        return until
    }
}
