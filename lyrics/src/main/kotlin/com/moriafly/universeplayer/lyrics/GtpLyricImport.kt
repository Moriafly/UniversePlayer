package com.moriafly.universeplayer.lyrics

import java.nio.charset.Charset

/** Native .gtp layouts (1, 1.01–1.04, 2.20–2.21), independently interpreted from
 * the format facts in TuxGuitar GP1InputStream and GP2InputStream.
 * These editions do not distinguish words from other beat text; accept only a
 * designated vocal/lyric track or an explicit "Lyrics:" marker.
 */
internal fun decodeNativeGtpLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 31..8 * 1024 * 1024) return null
    return try {
        GtpReader(bytes).decode()
    } catch (_: IllegalArgumentException) {
        null
    }
}

private class GtpReader(private val bytes: ByteArray) {
    private var offset = 0
    private val ansi = Charset.forName("windows-1252")

    private fun skip(count: Int) {
        require(count in 0..bytes.size - offset)
        offset += count
    }

    private fun byte(): Int {
        skip(1)
        return bytes[offset - 1].toInt() and 255
    }

    private fun int() = byte() or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)

    private fun text(width: Int? = null): String {
        val length = byte()
        require(width == null || length <= width)
        val start = offset
        skip(width ?: length)
        return String(bytes, start, length, ansi)
    }

    private fun sizedText(): String {
        val size = byte()
        return text(if (size > 1) size - 1 else null)
    }

    fun decode(): String? {
        val version = when (text(30)) {
            "FICHIER GUITARE PRO v1" -> 100
            "FICHIER GUITARE PRO v1.01" -> 101
            "FICHIER GUITARE PRO v1.02" -> 102
            "FICHIER GUITARE PRO v1.03" -> 103
            "FICHIER GUITARE PRO v1.04" -> 104
            "FICHIER GUITAR PRO v2.20" -> 220
            "FICHIER GUITAR PRO v2.21" -> 221
            else -> return null
        }
        val multi = version >= 103
        val gp2 = version >= 220
        val tracks = if (multi) 8 else 1
        repeat(3) { sizedText() }
        skip(if (multi) 12 else 8)
        repeat(tracks) {
            val strings = if (version >= 102) int() else 6
            require(strings in 0..7)
            skip(strings * 4)
        }
        val measures = int().also { require(it in 1..8192) }
        val vocal = BooleanArray(tracks)
        repeat(tracks) { track ->
            skip(4)
            if (multi) {
                skip(4)
                vocal[track] = VOCAL.matches(sizedText().trim())
                skip(21)
            }
        }
        if (multi) skip(10)
        var beatBudget = 300_000
        var characterBudget = 256 * 1024
        val lines = Array(tracks) { ArrayList<String>() }
        repeat(measures) {
            skip(8)
            val sizes = IntArray(tracks) {
                skip(2)
                val count = byte()
                skip(9)
                if (count > 127) 0 else count
            }
            skip(2)
            val repeatFlags = byte()
            skip(Integer.bitCount(repeatFlags and 6))
            for (track in 0 until tracks) {
                require(sizes[track] <= beatBudget)
                beatBudget -= sizes[track]
                repeat(sizes[track]) {
                    val beatText = readBeat(version, gp2)
                    if (beatText != null) {
                        val prefix = LYRIC_PREFIX.find(beatText)
                        val line = when {
                            prefix != null -> beatText.substring(prefix.range.last + 1).trim()
                            vocal[track] -> beatText
                            else -> ""
                        }
                        if (line.isNotEmpty() && line.length <= characterBudget) {
                            lines[track].add(line)
                            characterBudget -= line.length
                        }
                    }
                }
            }
        }
        return lines.firstOrNull { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun readBeat(version: Int, gp2: Boolean): String? {
        skip(5)
        val flags = byte()
        if (gp2) {
            val extra = byte()
            if (extra and 2 != 0) {
                val mix = byte()
                skip(Integer.bitCount(mix and 30) * 2 + (mix and 1) + if (mix and 32 != 0) 5 else 0)
            }
            if (extra and 1 != 0) skip(2)
        }
        if (flags and 32 != 0) skip(1)
        if (flags and 4 != 0 && byte() == 3) skip(8)
        if (flags and 2 != 0) {
            if (version >= 104) {
                text()
                skip(1)
                if (int() < 12) skip(32)
                if (int() != 0) skip(24)
            } else {
                sizedText()
            }
        }
        val label = if (flags and 1 != 0) text().trim() else null
        if (flags and 0x48 == 0) {
            val notes = byte()
            val effects = byte()
            val graces = if (gp2) byte() else 0
            for (string in 5 downTo 0) {
                val mask = 1 shl string
                if (notes and mask != 0) {
                    skip(if (gp2) 2 else 1)
                    if (effects and mask != 0 && byte() in 5..6) skip(8)
                }
                if (graces and mask != 0) skip(3)
            }
        }
        return label
    }

    companion object {
        private val VOCAL = Regex("(?:(?:lead|back(?:ing)?|main)\\s+)?(?:vocal(?:s)?|lyrics?|singer)(?:\\s+\\d+)?", RegexOption.IGNORE_CASE)
        private val LYRIC_PREFIX = Regex("^(?:\\[lyrics?]|lyrics?\\s*:)\\s*", RegexOption.IGNORE_CASE)
    }
}
