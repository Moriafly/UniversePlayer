package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

// DEL MP3 KOK: https://www.delmp3karaoke.com/manu-v5_synchro_en.htm
// Native text layout documented in https://github.com/gyunaev/karlyriceditor/blob/master/src/project.cpp
private val kokTime = Regex("[0-9]{1,5}(?:[,.][0-9]{1,12})?")

fun decodeDelKokLyrics(source: String): String? {
    if (source.length > 1024 * 1024 || '\u0000' in source) return null
    val out = StringBuilder()
    var previous = -1L
    for (line in source.removePrefix("\uFEFF").lineSequence()) {
        if (line.isBlank()) continue
        val parts = line.split(';').let { if (it.size % 2 == 1 && it.last().isEmpty()) it.dropLast(1) else it }
        if (parts.size < 2 || parts.size % 2 != 0) return null
        val times = ArrayList<Long>(parts.size / 2)
        val syllables = ArrayList<String>(parts.size / 2)
        for (i in parts.indices step 2) {
            val time = parts[i + 1].trim()
            if (!kokTime.matches(time)) return null
            val ms = decimalMillis(time.replace(',', '.')) ?: return null
            if (ms < previous) return null
            previous = ms
            times.add(ms)
            syllables.add(parts[i])
        }
        val text = syllables.joinToString("")
        if (text.isNotBlank()) appendKaraokeLrcLine(out, times.first(), text)
    }
    return out.toString().takeIf { it.isNotBlank() }
}

// Kary's authoring ZIP format: https://github.com/calico32/kary/blob/main/src/lib/kary/storage.ts
// Writer's project.kdl timing subset: https://github.com/calico32/kary/blob/main/src/lib/kary/kdl.ts
fun decodeKaryLyrics(bytes: ByteArray): String? {
    // Music/video is irrelevant to lyric import. Never write ZIP content to disk.
    if (bytes.size !in 4..(32 * 1024 * 1024) || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte()) return null
    return try {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            // A previous ZIP entry must be drained before the next local header, so bound **all** inflation.
            var total = 0
            val buffer = ByteArray(8192)
            repeat(128) {
                val entry = zip.nextEntry ?: return null
                val retain = entry.name == "project.kdl" && !entry.isDirectory
                val manifest = if (retain) ByteArrayOutputStream() else null
                while (true) {
                    val size = zip.read(buffer)
                    if (size < 0) break
                    total += size
                    if (total > 32 * 1024 * 1024) return null
                    if (manifest != null) {
                        if (manifest.size() + size > 1024 * 1024) return null
                        manifest.write(buffer, 0, size)
                    }
                }
                if (manifest != null) return decodeKaryManifest(manifest.toByteArray().decodeToString(throwOnInvalidSequence = true))
            }
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private val karyLyrics = Regex("""(?m)^lyrics[ \t]+"([^"\r\n]*(?:\\.[^"\r\n]*)*)"[ \t]*\r?$""")
private val karyMultiLyrics = Regex("""(?ms)^lyrics[ \t]+""" + "\"\"\"" + """\r?\n(.*?)\r?\n[ \t]*""" + "\"\"\"" + """[ \t]*\r?$""")
private val karyTimings = Regex("""(?ms)^timings[ \t]*\{[ \t]*\r?\n(.*?)^}[ \t]*\r?$""")
private val karyRow = Regex("""[ \t]*line[ \t]+([0-9]+)[ \t]+([0-9]+(?:\.[0-9]+)?)(?:[ \t]+.*)?""")

private fun decodeKaryManifest(source: String): String? {
    if ('\u0000' in source) return null
    val text = karyMultiLyrics.find(source)?.groupValues?.get(1)
        ?: karyLyrics.find(source)?.groupValues?.get(1)?.let(::decodeKdlQuoted)
        ?: return null
    val lines = text.lines()
    val timings = karyTimings.find(source)?.groupValues?.get(1) ?: return null
    val rows = ArrayList<Pair<Long, String>>()
    for (row in timings.lineSequence()) {
        if (row.isBlank() || row.trimStart().startsWith("//")) continue
        val match = karyRow.matchEntire(row) ?: return null
        val index = match.groupValues[1].toIntOrNull() ?: return null
        val time = decimalMillis(match.groupValues[2]) ?: return null
        val line = lines.getOrNull(index - 1)?.trim() ?: continue
        if (line.isEmpty() || line.startsWith("//") || line.startsWith('[') && line.endsWith(']')) continue
        rows.add(time to unescapeKaryLyrics(line))
    }
    return buildString {
        for ((time, textLine) in rows.sortedBy { it.first }) appendKaraokeLrcLine(this, time, textLine)
    }.takeIf { it.isNotBlank() }
}

// Escapes accepted by the Kary lyric editor. Visual control nodes are not lyrics.
private val karyEscape = Regex("""\\([\[\]\\/])""")
private fun unescapeKaryLyrics(text: String): String = karyEscape.replace(text) { it.groupValues[1] }

private val kdlEscape = Regex("""\\(.)""")
private fun decodeKdlQuoted(text: String): String = kdlEscape.replace(text) {
    when (it.groupValues[1]) {
        "n" -> "\n"
        "r" -> "\r"
        "t" -> "\t"
        "\"", "\\" -> it.groupValues[1]
        else -> it.value
    }
}

private fun decimalMillis(text: String): Long? {
    val seconds = text.substringBefore('.').toLongOrNull() ?: return null
    if (seconds !in 0..86_400) return null
    val fraction = text.substringAfter('.', "").take(3).padEnd(3, '0').toIntOrNull() ?: return null
    return (seconds * 1000L + fraction).takeIf { it <= 86_400_000 }
}
