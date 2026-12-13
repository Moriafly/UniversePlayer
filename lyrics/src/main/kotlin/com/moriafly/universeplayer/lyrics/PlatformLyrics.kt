package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.InflaterInputStream
import org.json.JSONObject

private val platformLine = Regex("""^\[([0-9]{1,12}),([0-9]{1,12})]""")
private val krcUnit = Regex("""<([0-9]{1,12}),([0-9]{1,12}),[0-9]+>""")
private val yrcUnit = Regex("""\(([0-9]{1,12}),([0-9]{1,12}),[0-9]+\)""")
private val qrcUnit = Regex("""\(([0-9]{1,12}),([0-9]{1,12})\)""")
private val mrcUnit = Regex("""\(([0-9]{1,12}),([0-9]{1,12})(?:,[0-9]+)?\)""")
private val miguHeader = Regex("""^(?:@migu music@|(?:歌曲名|歌手名)\s*[:：].*)$""", RegexOption.IGNORE_CASE)
private val qrcRoot = Regex("""(?is)^(?:<\?xml[^>]*>\s*)?<(?:QrcInfos|LyricInfo|Lyric_[0-9]+)(?=[\s>/])""")
private val xmlTagStart = Regex("""<Lyric_[0-9]+(?=[\s>/])""")
private val xmlAttr = Regex("""\s+([A-Za-z_][A-Za-z0-9_:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
private val xmlEntity = Regex("""&(?:amp|lt|gt|quot|apos|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});""")

internal fun detectPlatformLyrics(source: String): LyricsFormat? {
    if (qrcRoot.containsMatchIn(source.trimStart())) return LyricsFormat.QRC
    var foundPostfix: LyricsFormat? = null
    var migu = false
    for (raw in source.lineSequence()) {
        val line = raw.trim()
        if (miguHeader.matches(line)) migu = true
        val marker = platformLine.find(line) ?: continue
        val body = line.substring(marker.range.last + 1).trimStart()
        if (krcUnit.matchAt(body, 0) != null) return LyricsFormat.KRC
        if (yrcUnit.matchAt(body, 0) != null) return LyricsFormat.YRC
        if (mrcUnit.containsMatchIn(body)) {
            if (yrcUnit.containsMatchIn(body)) return LyricsFormat.MRC
            foundPostfix = LyricsFormat.QRC
        }
    }
    return if (migu && foundPostfix != null) LyricsFormat.MRC else foundPostfix
}

internal fun readPlatformLyrics(source: String, format: LyricsFormat): List<LyricLine> {
    val text = if (format == LyricsFormat.QRC && qrcRoot.containsMatchIn(source.trimStart())) {
        qrcAttributePayloads(source).firstOrNull { content ->
            content.lineSequence().any { platformLine.containsMatchIn(it.trimStart()) }
        } ?: return emptyList()
    } else {
        source
    }
    val unit = when (format) {
        LyricsFormat.KRC -> krcUnit
        LyricsFormat.YRC -> yrcUnit
        LyricsFormat.QRC -> qrcUnit
        LyricsFormat.MRC -> mrcUnit
        else -> return emptyList()
    }
    val prefix = format == LyricsFormat.KRC || format == LyricsFormat.YRC
    val offset = lrcOffset(text)
    val lines = text.lineSequence().mapNotNull { raw ->
        val line = raw.trimEnd().trimStart()
        val header = platformLine.find(line) ?: return@mapNotNull null
        val start = header.groupValues[1].toLong()
        val end = start + header.groupValues[2].toLong()
        if (end <= start || end + offset <= 0L) return@mapNotNull null
        val body = line.substring(header.range.last + 1)
        val displayed = StringBuilder()
        val words = mutableListOf<LyricWord>()
        var cursor = 0
        var preceding: MatchResult? = null
        var lastStart = start
        fun appendSegment(until: Int, timing: MatchResult?) {
            if (cursor == until) return
            val startIndex = displayed.length
            displayed.append(body, cursor, until)
            if (timing == null) return
            val stamp = timing.groupValues[1].toLong()
            val wordStart = if (format == LyricsFormat.KRC) start + stamp else stamp
            val wordEnd = wordStart + timing.groupValues[2].toLong()
            val shiftedStart = (wordStart + offset).coerceAtLeast(0)
            val shiftedEnd = wordEnd + offset
            if (wordStart < lastStart || wordEnd > end || shiftedEnd <= shiftedStart) return
            if ((cursor until until).all { body[it].isWhitespace() }) return
            words += LyricWord(shiftedStart, startIndex, displayed.length, shiftedEnd)
            lastStart = wordStart
        }
        for (marker in unit.findAll(body)) {
            appendSegment(marker.range.first, if (prefix) preceding else marker)
            preceding = marker
            cursor = marker.range.last + 1
        }
        appendSegment(body.length, if (prefix) preceding else null)
        LyricLine((start + offset).coerceAtLeast(0), displayed.toString(), words, endMillis = end + offset)
    }.toList()
    val withCompanions = if (format == LyricsFormat.KRC) addKrcCompanions(text, lines) else lines
    return withCompanions.filter { it.text.isNotBlank() }.sortedBy(LyricLine::timeMillis)
}

private fun qrcAttributePayloads(source: String): Sequence<String> = sequence {
    for (element in xmlTagStart.findAll(source)) {
        var type: String? = null
        var content: String? = null
        var at = element.range.last + 1
        while (true) {
            val attr = xmlAttr.matchAt(source, at) ?: break
            val value = attr.groups[2]?.value ?: attr.groups[3]?.value ?: ""
            when (attr.groupValues[1]) {
                "LyricType" -> type = value
                "LyricContent" -> content = value
            }
            at = attr.range.last + 1
        }
        if (content != null && (type == null || type == "1")) {
            // Preserve literal newlines in QQ's XML attribute instead of XML whitespace normalization.
            yield(xmlEntity.replace(content) { match ->
                when (match.value) {
                    "&amp;" -> "&"
                    "&lt;" -> "<"
                    "&gt;" -> ">"
                    "&quot;" -> "\""
                    "&apos;" -> "'"
                    else -> {
                        val value = match.value.substring(2, match.value.lastIndex)
                        val code = if (value.startsWith('x')) value.drop(1).toIntOrNull(16) else value.toIntOrNull()
                        if (code != null && code in 1..0x10ffff && code !in 0xd800..0xdfff) {
                            String(Character.toChars(code))
                        } else match.value
                    }
                }
            })
        }
    }
}

private fun addKrcCompanions(source: String, lines: List<LyricLine>): List<LyricLine> {
    val tag = source.lineSequence().map(String::trim).firstOrNull {
        it.startsWith("[language:", ignoreCase = true) && it.endsWith(']')
    } ?: return lines
    val content = runCatching {
        val bytes = Base64.getDecoder().decode(tag.substring(10, tag.lastIndex).trim())
        JSONObject(bytes.toString(Charsets.UTF_8)).getJSONArray("content")
    }.getOrNull() ?: return lines
    val companions = Array(lines.size) { mutableListOf<LyricCompanion>() }
    for (i in 0 until content.length()) {
        val item = content.optJSONObject(i) ?: continue
        val kind = when (item.optInt("type", -1)) {
            0 -> LyricCompanionKind.PRONUNCIATION
            1 -> LyricCompanionKind.TRANSLATION
            else -> continue
        }
        val rows = item.optJSONArray("lyricContent") ?: continue
        val candidates = when (rows.length()) {
            lines.size -> lines.indices.toList()
            else -> lines.indices.filter { lines[it].text.isNotBlank() }.takeIf { it.size == rows.length() } ?: continue
        }
        for ((j, index) in candidates.withIndex()) {
            val row = rows.optJSONArray(j) ?: continue
            val companion = (0 until row.length()).map { row.optString(it) }
                .joinToString(if (kind == LyricCompanionKind.PRONUNCIATION) " " else "").trim()
            if (companion.isNotEmpty()) companions[index] += LyricCompanion(kind, companion)
        }
    }
    return lines.mapIndexed { index, line -> line.copy(companions = companions[index].distinct()) }
}

private val krcHeader = "krc1".encodeToByteArray()
// Fixed bytes of the publicly documented krc1 file wrapper (Kugou XOR + zlib).
private val krcMask = byteArrayOf(0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47,
    0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69)
private const val maxKrcBytes = 1_048_576

fun hasBinaryKrcHeader(bytes: ByteArray): Boolean =
    bytes.size >= krcHeader.size && krcHeader.indices.all { bytes[it] == krcHeader[it] }

fun decodeBinaryKrc(bytes: ByteArray): String? {
    if (!hasBinaryKrcHeader(bytes) || bytes.size > maxKrcBytes) return null
    val compressed = ByteArray(bytes.size - krcHeader.size) { i ->
        (bytes[i + krcHeader.size].toInt() xor krcMask[i % krcMask.size].toInt()).toByte()
    }
    return try {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        InflaterInputStream(ByteArrayInputStream(compressed)).use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > maxKrcBytes) return null
                output.write(buffer, 0, count)
            }
        }
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString().removePrefix("\uFEFF")
    } catch (_: IOException) {
        null
    }
}
