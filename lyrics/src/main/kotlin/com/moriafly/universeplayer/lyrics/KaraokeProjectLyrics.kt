package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

private const val MAX_PROJECT_BYTES = 64 * 1024 * 1024
private const val MAX_TIMING_BYTES = 2 * 1024 * 1024
private const val MAX_ARCHIVE_FILES = 256
private const val MAX_CUES = 10_000
private const val MAX_EVENTS = 100_000

private fun centiseconds(value: String): Long? =
    value.trim().toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 10 }?.times(10)

private const val KBP_SEPARATOR = "-----------------------------"
private val kbpLine = Regex("[LCR]/([A-Za-z])/(-?[0-9]+)/(-?[0-9]+)(/-?[0-9]+){3}")
private val kbpSyllable = Regex("(.*?)/[ \\t]*([0-9]+)/([0-9]+)/[0-9]+")
private val kfnSection = Regex("""\[Eff[0-9]+]""", RegexOption.IGNORE_CASE)
private val kfnField = Regex("(Text|Sync)([0-9]+)", RegexOption.IGNORE_CASE)

internal fun isKaraokeBuilderLyrics(source: String): Boolean {
    val header = source.removePrefix("\uFEFF").take(2048).lineSequence().take(24).toList()
    return "KARAOKE BUILDER STUDIO" in header && "HEADERV2" in header
}

// Karaoke Builder Studio's PAGEV2 display and wipe fields are centisecond timestamps.
// Reference implementation: https://github.com/ItMightBeKaraoke/kbputils/blob/main/src/kbputils/kbp.py
internal fun readKaraokeBuilderLyrics(source: String): List<LyricLine> {
    if (source.length > MAX_TIMING_BYTES || !isKaraokeBuilderLyrics(source)) return emptyList()
    val result = mutableListOf<LyricLine>()
    val text = StringBuilder()
    val words = mutableListOf<LyricWord>()
    var header: MatchResult? = null
    var inPage = false
    var inUntimedLyrics = false
    var events = 0
    fun flush() {
        header?.let { line ->
            val (style, start, stop) = line.destructured
            val display = centiseconds(start) ?: if (start.toLongOrNull()?.let { it < 0 } == true) 0L else null
            val end = centiseconds(stop)
            val value = text.toString()
            if (display != null && end != null && end >= display && value.isNotBlank()) {
                result += LyricLine(
                    display, value, if (style[0].isUpperCase()) words.filter { it.timeMillis in display..end } else emptyList(),
                    endMillis = end.takeIf { it > display },
                )
            }
        }
        header = null
        text.clear()
        words.clear()
    }
    for (line in source.removePrefix("\uFEFF").lineSequence()) {
        if (result.size >= MAX_CUES || ++events > MAX_EVENTS) return emptyList()
        if (inUntimedLyrics) {
            if (line.isNotBlank()) result += LyricLine(-1, line)
            continue
        }
        when (line) {
            KBP_SEPARATOR -> { flush(); inPage = false }
            "PAGEV2" -> { flush(); inPage = true }
            "LYRICSV2" -> { flush(); inUntimedLyrics = true }
            "" -> flush()
            else -> if (inPage) {
                val nextHeader = kbpLine.matchEntire(line)
                if (nextHeader != null) {
                    flush()
                    header = nextHeader
                } else if (header != null) {
                    val syllable = kbpSyllable.matchEntire(line) ?: continue
                    val (raw, start, end) = syllable.destructured
                    val span = raw.replace("{-}", "/")
                    val begin = centiseconds(start)
                    val finish = centiseconds(end)
                    val from = text.length
                    text.append(span)
                    if (span.isNotBlank() && begin != null) {
                        words += LyricWord(begin, from, text.length, finish?.takeIf { it >= begin })
                    }
                }
            }
        }
    }
    flush()
    return result.sortedBy(LyricLine::timeMillis)
}

internal fun isKaraFunSongIni(source: String): Boolean {
    if (source.length > MAX_TIMING_BYTES) return false
    return source.lineSequence().any { kfnSection.matches(it.trim()) } &&
        source.lineSequence().any { line -> kfnField.matchEntire(line.substringBefore('=').trim())?.groupValues?.get(1).equals("Sync", true) }
}

// KaraFun distributes timing across numbered INI chunks, per effect/voice; '/' divides
// syllables without adding visible whitespace. Effects/media paths are never interpreted.
// https://www.ulduzsoft.com/2012/10/reverse-engineering-the-karafun-file-format-part-3-the-song-ini-file/
// https://github.com/mazsibazsi/kfn-rs/blob/master/src/kfn_ini.rs
internal fun readKaraFunSongIni(source: String): List<LyricLine> {
    if (!isKaraFunSongIni(source)) return emptyList()
    val result = mutableListOf<LyricLine>()
    val lyrics = sortedMapOf<Int, String>()
    val sync = sortedMapOf<Int, String>()
    var inEffect = false
    var events = 0
    val fragments = Regex("""[^/\s]+\s*""")
    fun flush(): Boolean {
        if (lyrics.isEmpty() || sync.isEmpty()) return true
        val times = sync.values.asSequence().flatMap { it.splitToSequence(',') }.filter { it.isNotBlank() }
            .map { centiseconds(it) }.take(MAX_EVENTS + 1).toList()
        if (times.size > MAX_EVENTS || times.any { it == null }) return false
        var index = 0
        val lines = mutableListOf<LyricLine>()
        for (line in lyrics.values) {
            if (line.isBlank()) continue
            val text = StringBuilder()
            val words = mutableListOf<LyricWord>()
            for (fragment in fragments.findAll(line)) {
                val begin = times.getOrNull(index) ?: return true // Skip an unmatched effect, not guessed timings.
                val end = times.getOrNull(index + 1)?.takeIf { it > begin }
                val from = text.length
                text.append(fragment.value)
                words.add(LyricWord(begin, from, text.length, end))
                index++
            }
            val first = words.firstOrNull() ?: continue
            val value = text.toString().trimEnd()
            val adjusted = words.dropLast(1) + words.last().copy(end = value.length)
            lines += LyricLine(first.timeMillis, value, adjusted, endMillis = words.last().endMillis)
            if (lines.size + result.size > MAX_CUES) return false
        }
        result.addAll(lines)
        return true
    }
    for (line in source.removePrefix("\uFEFF").lineSequence()) {
        if (++events > MAX_EVENTS) return emptyList()
        val key = line.substringBefore('=').trim()
        if (key.startsWith('[') && key.endsWith(']')) {
            if (inEffect && !flush()) return emptyList()
            lyrics.clear()
            sync.clear()
            inEffect = kfnSection.matches(key)
            continue
        }
        if (!inEffect || '=' !in line) continue
        val field = kfnField.matchEntire(key) ?: continue
        val index = field.groupValues[2].toIntOrNull() ?: continue
        val map = if (field.groupValues[1].equals("text", true)) lyrics else sync
        if (map.put(index, line.substringAfter('=').trim()) != null) return emptyList()
    }
    if (inEffect && !flush()) return emptyList()
    return result.sortedBy(LyricLine::timeMillis)
}

internal fun readKaraFunLyrics(bytes: ByteArray): List<LyricLine> {
    if (bytes.size !in 4..MAX_PROJECT_BYTES) return emptyList()
    val ini = when {
        bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(80, 75, 3, 4)) -> readZippedSongIni(bytes)
        bytes.copyOfRange(0, 4).decodeToString() == "KFNB" -> readNativeSongIni(bytes)
        bytes.size <= MAX_TIMING_BYTES -> bytes
        else -> null
    } ?: return emptyList()
    val text = when {
        ini.size >= 2 && ini[0] == 0xff.toByte() && ini[1] == 0xfe.toByte() -> ini.toString(Charsets.UTF_16LE)
        ini.size >= 2 && ini[0] == 0xfe.toByte() && ini[1] == 0xff.toByte() -> ini.toString(Charsets.UTF_16BE)
        else -> ini.decodeToString()
    }
    return readKaraFunSongIni(text)
}

private fun readZippedSongIni(bytes: ByteArray): ByteArray? {
    return try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            val buffer = ByteArray(8192)
            var scanned = 0
            repeat(MAX_ARCHIVE_FILES) {
                val entry = zip.nextEntry ?: return null
                val wanted = !entry.isDirectory && entry.name.equals("Song.ini", true)
                val song = if (wanted) ByteArrayOutputStream() else null
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    scanned += n
                    if (scanned > MAX_PROJECT_BYTES || (song != null && song.size() + n > MAX_TIMING_BYTES)) return null
                    song?.write(buffer, 0, n)
                }
                if (song != null) return song.toByteArray()
            }
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private class KfnCursor(val bytes: ByteArray) {
    var at = 4
        private set
    fun skip(n: Int): Int {
        if (n < 0 || n > bytes.size - at) throw IllegalArgumentException("Truncated KaraFun package")
        val start = at
        at += n
        return start
    }
    fun byte(): Int = bytes[skip(1)].toInt() and 255
    fun int(): Int {
        val start = skip(4)
        return (0..3).fold(0) { value, i -> value or ((bytes[start + i].toInt() and 255) shl (i * 8)) }
    }
    fun ascii(n: Int): String {
        val start = skip(n)
        return bytes.decodeToString(start, start + n)
    }
}

private data class KfnSongEntry(val offset: Int, val length: Int)

private fun readNativeSongIni(bytes: ByteArray): ByteArray? {
    val cursor = KfnCursor(bytes)
    return try {
        // Typed header cells followed by a little-endian directory. Entry offsets are
        // relative to the end of that directory. Encrypted Song.ini is not supported.
        // https://www.ulduzsoft.com/2012/10/reverse-engineering-the-karafun-file-format-part-2-the-directory/
        var ended = false
        for (i in 0 until MAX_ARCHIVE_FILES) {
            val tag = cursor.ascii(4)
            val type = cursor.byte()
            val operand = cursor.int()
            when (type) {
                1 -> Unit
                2 -> cursor.skip(operand.takeIf { it in 0..MAX_TIMING_BYTES } ?: return null)
                else -> return null
            }
            if (tag == "ENDH") { ended = true; break }
        }
        if (!ended) return null
        val files = cursor.int().takeIf { it in 1..MAX_ARCHIVE_FILES } ?: return null
        var selected: KfnSongEntry? = null
        repeat(files) {
            val name = cursor.ascii(cursor.int().takeIf { it in 1..4096 } ?: return null)
            val kind = cursor.int()
            val length = cursor.int()
            val offset = cursor.int()
            val diskLength = cursor.int()
            val flags = cursor.int()
            if (kind == 1 && name.equals("Song.ini", true)) {
                if (selected != null || flags != 0 || length != diskLength || length !in 1..MAX_TIMING_BYTES || offset < 0) return null
                selected = KfnSongEntry(offset, length)
            }
        }
        val song = selected ?: return null
        if (song.offset > bytes.size - cursor.at || song.length > bytes.size - cursor.at - song.offset) return null
        val start = cursor.at + song.offset
        bytes.copyOfRange(start, start + song.length)
    } catch (_: IllegalArgumentException) {
        null
    }
}
