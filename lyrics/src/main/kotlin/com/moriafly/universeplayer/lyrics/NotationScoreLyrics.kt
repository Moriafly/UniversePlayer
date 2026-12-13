package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

private const val NOTATION_INPUT = 8 * 1024 * 1024
private const val NOTATION_OUTPUT = 1024 * 1024
private const val NOTATION_ELEMENTS = 160_000
private const val NOTATION_STREAMS = 1024
private const val NOTATION_MEINS = "http://www.music-encoding.org/ns/mei"
private const val NOTATION_OCFNS = "urn:oasis:names:tc:opendocument:xmlns:container"

fun decodeNotationScoreLyrics(file: File, extension: String): String? = runCatching {
    if (file.length() !in 1L..NOTATION_INPUT.toLong()) return null
    val ext = extension.lowercase().trimStart('.')
    if (ext in setOf("mxl", "mscz")) return readNotationZip(file, ext)
    val bytes = file.inputStream().use { it.readNBytes(NOTATION_INPUT + 1) }
    if (bytes.size > NOTATION_INPUT) return null
    when (ext) {
        "musicxml" -> readMusicXmlNotation(notationXml(bytes, true))
        "mscx" -> readMuseScoreNotation(notationXml(bytes))
        "mei" -> readMeiNotation(notationXml(bytes))
        "abc", "ly", "ily", "hum", "krn", "kern" -> readNotationText(
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF"),
            ext,
        )
        else -> null
    }
}.getOrNull()

private class NotationTag(val name: String, val namespace: String, val attributes: Map<String, String>) {
    val parts = mutableListOf<Any>()
    val tags get() = parts.filterIsInstance<NotationTag>()
    fun children(name: String) = tags.filter { it.name == name && it.namespace == namespace }
    fun child(name: String) = children(name).firstOrNull()
    fun content(): String = buildString {
        for (part in parts) when (part) {
            is String -> append(part)
            is NotationTag -> if (part.namespace == namespace) append(part.content())
        }
    }
}

private val notationMusicDtd = Regex(
    """<!DOCTYPE\s+score-(partwise|timewise)\s+PUBLIC\s+["']-//(?:Recordare|W3C)//DTD MusicXML [0-9.]+ (?:Partwise|Timewise)//EN["']\s+["']https?://(?:www\.)?musicxml\.org/dtds/(?:partwise|timewise)\.dtd["']\s*>""",
)
private fun notationXml(bytes: ByteArray, allowMusicDtd: Boolean = false): NotationTag {
    val prefix = String(bytes, 0, minOf(4096, bytes.size), Charsets.ISO_8859_1)
    val standardDoctype = allowMusicDtd && notationMusicDtd.findAll(prefix).count() == 1 &&
        prefix.indexOf("<!DOCTYPE") == notationMusicDtd.find(prefix)?.range?.first
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(ByteArrayInputStream(bytes), null)
    val stack = ArrayDeque<NotationTag>()
    var root: NotationTag? = null
    var elements = 0
    var events = 0
    var declarations = 0
    while (true) {
        require(++events <= NOTATION_ELEMENTS * 5)
        when (parser.nextToken()) {
            XmlPullParser.DOCDECL -> require(standardDoctype && ++declarations == 1)
            XmlPullParser.START_TAG -> {
                require(++elements <= NOTATION_ELEMENTS && parser.depth <= 64 && parser.attributeCount <= 64)
                val attrs = buildMap {
                    repeat(parser.attributeCount) { i ->
                        if (parser.getAttributeNamespace(i).isNullOrEmpty()) put(parser.getAttributeName(i), parser.getAttributeValue(i))
                    }
                }
                val node = NotationTag(parser.name, parser.namespace.orEmpty(), attrs)
                stack.lastOrNull()?.parts?.add(node) ?: run { require(root == null); root = node }
                stack.addLast(node)
            }
            XmlPullParser.END_TAG -> stack.removeLast()
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                val text = parser.text
                if (text == null) require(parser.eventType != XmlPullParser.ENTITY_REF)
                else if (stack.isNotEmpty()) stack.last().parts.add(text)
            }
            XmlPullParser.END_DOCUMENT -> return requireNotNull(root)
        }
    }
}

private fun readNotationZip(file: File, ext: String): String? = ZipFile(file).use { zip ->
    if (zip.size() > 4096) return null
    fun entry(name: String): ByteArray? {
        val item = zip.getEntry(name) ?: return null
        if (item.isDirectory || item.size !in 1L..NOTATION_INPUT.toLong()) return null
        val data = zip.getInputStream(item).use { it.readNBytes(item.size.toInt() + 1) }
        return data.takeIf { it.size.toLong() == item.size }
    }
    val manifest = entry("META-INF/container.xml")
    val path = when {
        manifest != null -> {
            val container = notationXml(manifest)
            if (container.name != "container" || container.namespace !in setOf("", NOTATION_OCFNS)) return null
            val rootfiles = container.child("rootfiles")?.children("rootfile").orEmpty()
            rootfiles.firstNotNullOfOrNull { it.attributes["full-path"]?.takeIf { path ->
                ext == "mxl" && it.attributes["media-type"] in setOf(null, "", "application/vnd.recordare.musicxml+xml") ||
                    ext == "mscz" && path.endsWith(".mscx", true)
            } } ?: return null
        }
        ext == "mscz" -> zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".mscx", true) && !it.name.contains('/') }
            .map { it.name }.toList().singleOrNull() ?: return null
        else -> return null
    }
    val uri = URI(path)
    val safe = uri.path ?: return null
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null ||
        safe.split('/').any { it in setOf("", ".", "..") || it.any { c -> c == '\\' || c.code < 32 || c == ':' } }) return null
    val bytes = entry(safe) ?: return null
    if (ext == "mxl") readMusicXmlNotation(notationXml(bytes, true)) else readMuseScoreNotation(notationXml(bytes))
}

internal class NotationWords {
    private val output = StringBuilder()
    private var joining = false
    fun add(value: String, connect: Boolean = false, noSpace: Boolean = false) {
        val text = value.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return
        require(output.length + text.length + 1 <= NOTATION_OUTPUT)
        if (output.isNotEmpty() && output.last() != '\n' && !joining && !noSpace) output.append(' ')
        output.append(text)
        joining = connect
    }
    fun breakLine() {
        if (output.isNotEmpty() && output.last() != '\n') output.append('\n')
        joining = false
    }
    fun result() = output.toString().trim()
}

internal fun assembleNotationWords(streams: Iterable<NotationWords>): String? {
    val out = StringBuilder()
    val distinct = hashSetOf<String>()
    for (stream in streams) {
        val value = stream.result()
        if (value.isEmpty() || !distinct.add(value)) continue
        if (out.length + value.length + 1 > NOTATION_OUTPUT) return null
        if (out.isNotEmpty()) out.append('\n')
        out.append(value)
    }
    return out.toString().takeIf(String::isNotEmpty)
}

private fun readMusicXmlNotation(root: NotationTag): String? {
    if (root.name !in setOf("score-partwise", "score-timewise") || root.namespace.isNotEmpty()) return null
    val streams = linkedMapOf<List<String>, NotationWords>()
    fun readMeasure(part: String, measure: NotationTag) {
        for (note in measure.children("note")) {
            if (note.child("rest") != null) continue
            val voice = note.child("voice")?.content()?.trim().orEmpty()
            val staff = note.child("staff")?.content()?.trim().orEmpty()
            for (lyric in note.children("lyric")) {
                val print = lyric.attributes["print-object"]
                if (print == "no" || print != "yes" && (note.attributes["print-lyric"] == "no" ||
                        note.attributes["print-object"] == "no" && note.attributes["print-lyric"] != "yes")) continue
                val name = lyric.attributes["number"] ?: lyric.attributes["name"] ?: "1"
                val parts = lyric.tags.filter { it.namespace == lyric.namespace }
                if (parts.none { it.name == "text" }) continue
                require(streams.size <= NOTATION_STREAMS)
                val word = streams.getOrPut(listOf(part, voice, staff, name), ::NotationWords)
                var connect = false
                var sep: String? = null
                var first = true
                for (segment in parts) when (segment.name) {
                    "syllabic" -> connect = segment.content().trim() in setOf("begin", "middle")
                    "elision" -> sep = segment.content().ifBlank { " " }
                    "text" -> {
                        if (first) word.add(segment.content(), connect)
                        else {
                            sep?.trim()?.takeIf(String::isNotEmpty)?.let { word.add(it, true, true) }
                            word.add(segment.content(), connect, sep?.isBlank() != true)
                        }
                        first = false
                        sep = null
                    }
                    "end-line", "end-paragraph" -> word.breakLine()
                }
            }
        }
    }
    if (root.name == "score-partwise") {
        root.children("part").forEachIndexed { i, part ->
            part.children("measure").forEach { readMeasure(part.attributes["id"] ?: "$i", it) }
        }
    } else {
        root.children("measure").forEach { measure ->
            measure.children("part").forEachIndexed { i, part -> readMeasure(part.attributes["id"] ?: "$i", part) }
        }
    }
    return assembleNotationWords(streams.values)
}

private fun readMuseScoreNotation(root: NotationTag): String? {
    if (root.name != "museScore" || root.namespace.isNotEmpty() || root.attributes["version"].isNullOrBlank()) return null
    val score = root.child("Score") ?: root
    val streams = linkedMapOf<List<String>, NotationWords>()
    for ((staffIndex, staff) in score.children("Staff").withIndex()) {
        val id = staff.attributes["id"] ?: "$staffIndex"
        for (measure in staff.children("Measure")) {
            val voices = measure.children("voice").ifEmpty { listOf(measure) }
            for ((i, voice) in voices.withIndex()) {
                for (chord in voice.children("Chord")) for (lyric in chord.children("Lyrics")) {
                    val text = lyric.child("text")?.content()?.takeIf(String::isNotBlank) ?: continue
                    if (lyric.child("visible")?.content()?.trim() == "0") continue
                    val verse = lyric.child("no")?.content()?.trim() ?: "0"
                    val connect = lyric.child("syllabic")?.content()?.trim() in setOf("begin", "middle", "1", "3")
                    require(streams.size <= NOTATION_STREAMS)
                    streams.getOrPut(listOf(id, "$i", verse), ::NotationWords).add(text, connect)
                }
            }
        }
    }
    return assembleNotationWords(streams.values)
}

private fun readMeiNotation(root: NotationTag): String? {
    if (root.name !in setOf("mei", "meiCorpus") || root.namespace != NOTATION_MEINS) return null
    val streams = linkedMapOf<List<String>, NotationWords>()
    fun visit(node: NotationTag, song: String, staff: String, layer: String, verse: String?, inMusic: Boolean, vocal: Boolean) {
        if (node.namespace != NOTATION_MEINS || node.name in setOf("meiHead", "app", "choice", "annot", "rdg")) return
        val inside = inMusic || node.name == "music"
        val songKey = if (node.name == "mdiv") "$song.${node.attributes["n"].orEmpty()}" else song
        val staffKey = if (node.name == "staff") node.attributes["n"] ?: staff else staff
        val layerKey = if (node.name == "layer") node.attributes["n"] ?: layer else layer
        val verseKey = if (node.name == "verse" || node.name == "refrain") node.attributes["n"] ?: "1" else verse
        val isVocal = vocal || node.name in setOf("note", "verse", "refrain", "chord", "layer", "measure")
        val text = when {
            !inside || !isVocal -> null
            node.name == "syl" -> node.content()
            node.name == "note" -> node.attributes["syl"]
            else -> null
        }
        text?.takeIf(String::isNotBlank)?.let {
            require(streams.size <= NOTATION_STREAMS)
            streams.getOrPut(listOf(songKey, staffKey, layerKey, verseKey ?: "1"), ::NotationWords)
                .add(it, node.attributes["wordpos"] in setOf("i", "m"))
        }
        if (node.name != "syl") for (child in node.tags) visit(child, songKey, staffKey, layerKey, verseKey, inside, isVocal)
    }
    visit(root, "", "1", "1", null, false, false)
    return assembleNotationWords(streams.values)
}
