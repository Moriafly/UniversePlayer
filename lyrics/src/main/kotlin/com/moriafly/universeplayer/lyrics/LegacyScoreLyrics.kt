package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

internal val legacyScoreLyricExtensions = setOf("gp", "gp4", "gp5", "gpif", "nwctxt", "capx", "musedata")
private const val MAX_SCORE_BYTES = 24 * 1024 * 1024
private const val MAX_TEXT = 512 * 1024

/** Read explicit lyric records only; score ordering does not imply timestamps in an unrelated recording. */
internal fun decodeLegacyScoreLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 1..MAX_SCORE_BYTES) return null
    return runCatching {
        when (extension.lowercase()) {
            "gp" -> scoreZipMember(bytes, setOf("content/score.gpif", "score.gpif"))?.let(::readGpifLyrics)
            "gpif" -> readGpifLyrics(bytes)
            "gp4" -> readBinaryGuitarLyrics(bytes, 4)
            "gp5" -> readBinaryGuitarLyrics(bytes, 5)
            "nwctxt" -> readNoteWorthyText(bytes)
            "capx" -> scoreZipMember(bytes, setOf("score.xml"))?.let(::readCapellaLyrics)
            "musedata" -> readMuseDataLyrics(bytes)
            else -> null
        }?.takeIf { it.isNotBlank() && it.length <= MAX_TEXT }
    }.getOrNull()
}

internal fun scoreZipMember(bytes: ByteArray, names: Set<String>): ByteArray? {
    if (bytes.size < 4 || bytes[0] != 80.toByte() || bytes[1] != 75.toByte()) return null
    var inflated = 0
    var value: ByteArray? = null
    val chunk = ByteArray(8192)
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        repeat(256) {
            val entry = zip.nextEntry ?: return value
            val isWanted = entry.name.lowercase() in names && !entry.isDirectory
            if (isWanted && value != null) return null
            val result = if (isWanted) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(chunk)
                if (n < 0) break
                inflated += n
                require(inflated <= MAX_SCORE_BYTES)
                if (result != null) {
                    require(result.size() + n <= 8 * 1024 * 1024)
                    result.write(chunk, 0, n)
                }
            }
            if (result != null) value = result.toByteArray()
        }
    }
    return null
}

private fun readGpifLyrics(bytes: ByteArray): String? {
    val verses = linkedSetOf<String>()
    val masterBars = arrayListOf<List<String>>()
    val bars = mutableMapOf<String, List<String>>()
    val voices = mutableMapOf<String, List<String>>()
    val beatLyrics = linkedMapOf<String, MutableList<String>>()
    var parentId: String? = null
    val space = Regex("[ \t\r\n]+")
    fun refs(s: String): List<String> {
        require(s.length <= 262_144)
        return s.trim().split(space)
    }
    readScoreXml(bytes, "GPIF") { p, path ->
        if (path.size == 3 && path[1] in setOf("Bars", "Voices", "Beats")) {
            parentId = p.getAttributeValue(null, "id")?.takeIf { it.length <= 32 }
        }
        when {
            path.takeLast(4) == listOf("Track", "Lyrics", "Line", "Text") -> {
                p.nextText().let(::guitarLyricText).takeIf { it.isNotBlank() }?.let { verses += it }
                true
            }
            path == listOf("GPIF", "MasterBars", "MasterBar", "Bars") -> {
                require(masterBars.size < 32_768)
                masterBars += refs(p.nextText())
                true
            }
            path == listOf("GPIF", "Bars", "Bar", "Voices") -> {
                val values = refs(p.nextText())
                parentId?.let { require(bars.size < 98_304); bars[it] = values }
                true
            }
            path == listOf("GPIF", "Voices", "Voice", "Beats") -> {
                val values = refs(p.nextText())
                parentId?.let { require(voices.size < 98_304); voices[it] = values }
                true
            }
            path == listOf("GPIF", "Beats", "Beat", "Lyrics", "Line") -> {
                val text = p.nextText().let(::guitarLyricText)
                parentId?.let {
                    require(beatLyrics.size < 98_304)
                    val lines = beatLyrics.getOrPut(it) { arrayListOf() }
                    require(lines.size < 128)
                    lines += text
                }
                true
            }
            else -> false
        }
    }
    val tracks = linkedMapOf<Triple<Int, Int, Int>, ScoreWords>()
    var steps = 0
    for (measure in masterBars) for ((staff, bar) in measure.withIndex()) {
        for ((voice, id) in bars[bar].orEmpty().withIndex()) for (beat in voices[id].orEmpty()) {
            require(++steps <= 250_000)
            for ((verse, words) in beatLyrics[beat].orEmpty().withIndex()) {
                if (words.isBlank()) continue
                val key = Triple(staff, voice, verse)
                require(tracks.size < 2048 || tracks.containsKey(key))
                tracks.getOrPut(key, ::ScoreWords).add(words.removeSuffix("-"), words.endsWith('-'))
            }
        }
    }
    return tracks.values.map { it.toString() }.distinct().joinToString("\n").takeIf { it.isNotBlank() }
        ?: verses.joinToString("\n\n").takeIf { it.isNotBlank() }
}

private fun readCapellaLyrics(bytes: ByteArray): String? {
    val voices = linkedMapOf<Triple<String, Int, Int>, ScoreWords>()
    val translations = linkedMapOf<Pair<Triple<String, Int, Int>, String>, ScoreWords>()
    var staff = ""
    var staffIndex = 0
    var voiceIndex = 0
    var language: String? = null
    readScoreXml(bytes, "score") { p, path ->
        when {
            path.takeLast(2) == listOf("systems", "system") -> { staffIndex = 0; false }
            path.takeLast(2) == listOf("staves", "staff") -> {
                staff = p.getAttributeValue(null, "layout")?.take(120) ?: "staff-${staffIndex}"
                staffIndex++
                voiceIndex = 0
                false
            }
            path.takeLast(2) == listOf("voices", "voice") -> { voiceIndex++; false }
            path.takeLast(2) == listOf("lyric", "translation") -> {
                language = p.getAttributeValue(null, "lang")?.take(48) ?: ""
                false
            }
            path.takeLast(3) == listOf("chord", "lyric", "verse") ||
                path.takeLast(4) == listOf("chord", "lyric", "translation", "verse") -> {
                val number = p.getAttributeValue(null, "i")?.toIntOrNull() ?: 0
                val joins = p.getAttributeValue(null, "hyphen") in setOf("true", "1")
                val translated = path[path.size - 2] == "translation"
                val text = p.nextText()
                if (text.isNotBlank() && number in 0..99) {
                    val key = Triple(staff, voiceIndex, number)
                    if (translated) {
                        require(translations.size < 2048 || translations.containsKey(key to language.orEmpty()))
                        translations.getOrPut(key to language.orEmpty(), ::ScoreWords).add(text, joins)
                    } else {
                        require(voices.size < 2048 || voices.containsKey(key))
                        voices.getOrPut(key, ::ScoreWords).add(text, joins)
                    }
                }
                true
            }
            else -> false
        }
    }
    return (voices.values + translations.values).map { it.toString() }.distinct().joinToString("\n")
}

internal fun readScoreXml(bytes: ByteArray, expectedRoot: String, start: (XmlPullParser, List<String>) -> Boolean) {
    require(bytes.size <= 8 * 1024 * 1024)
    val p = XmlPullParserFactory.newInstance().newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        if (getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        setInput(ByteArrayInputStream(bytes), null)
    }
    val path = arrayListOf<String>()
    var root = false
    var units = 0
    while (true) {
        require(++units <= 1_000_000)
        when (p.nextToken()) {
            XmlPullParser.DOCDECL -> error("DTD not accepted in notation import")
            XmlPullParser.START_TAG -> {
                if (path.isEmpty()) { require(!root && p.name == expectedRoot); root = true }
                require(path.size < 64)
                path += p.name
                if (start(p, path)) path.removeAt(path.lastIndex)
            }
            XmlPullParser.END_TAG -> path.removeAt(path.lastIndex)
            XmlPullParser.END_DOCUMENT -> { require(root && path.isEmpty()); return }
        }
    }
}

private fun readBinaryGuitarLyrics(bytes: ByteArray, major: Int): String? {
    val reader = GpHeader(bytes)
    val len = reader.u8()
    require(len in 1..30)
    val version = reader.take(30).copyOf(len).decodeToString()
    require(version.matches(Regex("FICHIER GUITAR PRO v${major}\\.[0-9]{1,2}")))
    repeat(if (major == 5) 9 else 8) { reader.skipSizedLabel() }
    val notices = reader.i32()
    require(notices in 0..4096)
    repeat(notices) { reader.skipSizedLabel() }
    if (major == 4) require(reader.u8() in 0..1)
    val track = reader.i32()
    require(track in 0..1024)
    val verses = linkedSetOf<String>()
    repeat(5) {
        val measure = reader.i32()
        require(measure in 0..100_000)
        val textLen = reader.i32()
        require(textLen in 0..MAX_TEXT)
        guitarLyricText(legacyText(reader.take(textLen))).takeIf { it.isNotBlank() }?.let { verses += it }
    }
    return verses.joinToString("\n\n").takeIf { it.isNotBlank() }
}

private class GpHeader(private val bytes: ByteArray) {
    private var index = 0
    fun u8(): Int = bytes[index++].toInt() and 255
    fun i32(): Int = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)
    fun take(size: Int): ByteArray {
        require(size in 0..bytes.size - index)
        val start = index
        index += size
        return bytes.copyOfRange(start, index)
    }
    fun skipSizedLabel() {
        val size = i32()
        require(size in 1..MAX_TEXT && size <= bytes.size - index)
        // The inner byte is capped at 255; the enclosing record size covers the full padded field.
        require((bytes[index].toInt() and 255) < size)
        index += size
    }
}

private val guitarComment = Regex("""\[[^\[\]]*]""")
private fun guitarLyricText(text: String): String = text.replace(guitarComment, "")
    .replace('+', ' ').lineSequence()
    .map { it.trim().replace(Regex("[ \\t]+"), " ") }
    .filter { it.any { ch -> ch.isLetterOrDigit() } }.joinToString("\n")

internal fun readNoteWorthyText(bytes: ByteArray): String? {
    val raw = when {
        bytes.size >= 2 && bytes[0] == 255.toByte() && bytes[1] == 254.toByte() -> bytes.toString(Charsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 254.toByte() && bytes[1] == 255.toByte() -> bytes.toString(Charsets.UTF_16BE)
        else -> legacyText(bytes)
    }.removePrefix("\uFEFF")
    require(raw.lineSequence().firstOrNull()?.let { it.startsWith("!NoteWorthyComposer(") && it.endsWith(")") } == true)
    val texts = linkedSetOf<String>()
    var staff = false
    for (line in raw.lineSequence()) {
        if (line.startsWith("|AddStaff|")) staff = true
        if (!staff || !nwcLyricLine.containsMatchIn(line)) continue
        val field = line.indexOf("|Text:\"")
        if (field < 0) continue
        parseNwcQuoted(line, field + 7)?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()?.takeIf { it.isNotBlank() }?.let { texts += it }
    }
    return texts.joinToString("\n\n").takeIf { it.isNotBlank() }
}
private val nwcLyricLine = Regex("""^\|Lyric[1-8]\|""")
private fun parseNwcQuoted(line: String, start: Int): String? = buildString {
    var index = start
    while (index < line.length) {
        require(length <= MAX_TEXT)
        when (val ch = line[index++]) {
            '"' -> if (index == line.length || line[index] == '|') return toString() else return null
            '\\' -> when (val escaped = line.getOrNull(index++) ?: return null) {
                'r' -> append('\r')
                'n' -> append('\n')
                't' -> append('\t')
                '\\', '"', '\'' -> append(escaped)
                else -> { append('\\'); append(escaped) }
            }
            else -> append(ch)
        }
    }
    return null
}

private fun readMuseDataLyrics(bytes: ByteArray): String? {
    val attrs = Regex("""^\$\s+.*\b(?:Q|K|T|C):""")
    val pitch = Regex("""^(?:[gcf]\s?| )?[A-G][#fn]{0,2}[0-9]""")
    val verses = linkedMapOf<Int, ScoreWords>()
    val parts = linkedSetOf<String>()
    var started = false
    fun finishPart() { parts += verses.values.map { it.toString() }.filter { it.isNotBlank() }; verses.clear() }
    for (line in legacyText(bytes).lineSequence()) {
        if (attrs.containsMatchIn(line)) started = true
        if (line.startsWith("/END")) { finishPart(); started = false }
        if (!started || line.length < 44 || !pitch.containsMatchIn(line)) continue
        if (line.substring(5, 8).trim().toIntOrNull() == null && line.first() in 'A'..'G') continue
        line.substring(43, minOf(80, line.length)).split('|').forEachIndexed { index, raw ->
            val text = raw.trim().trimEnd('-', '_')
            if (text.isNotBlank() && text.any { it.isLetterOrDigit() }) {
                verses.getOrPut(index, ::ScoreWords).add(text, raw.trimEnd().endsWith('-'))
            }
        }
    }
    finishPart()
    return parts.joinToString("\n").takeIf { it.isNotBlank() }
}

private class ScoreWords {
    private val text = StringBuilder()
    private var attached = false
    fun add(word: String, joinsNext: Boolean) {
        require(text.length + word.length < MAX_TEXT)
        if (text.isNotEmpty() && !attached) text.append(' ')
        text.append(word.trim())
        attached = joinsNext
    }
    override fun toString() = text.toString()
}

private fun legacyText(bytes: ByteArray): String = runCatching {
    bytes.decodeToString(throwOnInvalidSequence = true)
}.getOrElse { bytes.toString(Charset.forName("windows-1252")) }
