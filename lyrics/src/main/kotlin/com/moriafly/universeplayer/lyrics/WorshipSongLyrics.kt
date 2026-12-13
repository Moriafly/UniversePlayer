package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

private const val WORSHIP_LIMIT = 1024 * 1024
private const val WORSHIP_ITEMS = 4096
private const val OPENLYRICS = "http://openlyrics.info/namespace/2009/song"
private const val XML_NAMESPACE = "http://www.w3.org/XML/1998/namespace"

/** Reads only static words from a recognized song document, never external style, scripts, or media. */
fun decodeWorshipSongLyrics(bytes: ByteArray, extension: String): String? = runCatching {
    if (bytes.size !in 1..WORSHIP_LIMIT) return null
    when (extension.lowercase().trimStart('.')) {
        "ost", "opensong" -> readOpenSong(worshipXml(bytes))
        "openlyrics" -> readOpenLyrics(worshipXml(bytes))
        "sbsong" -> readSongShowPlus(bytes)
        else -> null
    }
}.getOrNull()

private data class SongTag(
    val name: String, val namespace: String, val attrs: Map<String, String>,
    val xmlLang: String?, val parts: MutableList<Any> = mutableListOf(),
) {
    fun children(tag: String) = parts.filterIsInstance<SongTag>().filter { it.namespace == namespace && it.name == tag }
    fun only(tag: String) = children(tag).singleOrNull()
    fun text() = parts.filterIsInstance<String>().joinToString("")
}

private fun worshipXml(bytes: ByteArray): SongTag {
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    parser.setInput(ByteArrayInputStream(bytes), null)
    val stack = ArrayDeque<SongTag>()
    var root: SongTag? = null
    var parts = 0
    while (true) {
        require(++parts < WORSHIP_ITEMS * 8)
        when (parser.nextToken()) {
            XmlPullParser.DOCDECL -> error("Unexpected DTD")
            XmlPullParser.START_TAG -> {
                require(parser.depth <= 32 && parser.attributeCount <= 32)
                val attrs = buildMap {
                    repeat(parser.attributeCount) { i ->
                        if (parser.getAttributeNamespace(i).isNullOrEmpty()) put(parser.getAttributeName(i), parser.getAttributeValue(i))
                    }
                }
                val tag = SongTag(parser.name, parser.namespace.orEmpty(), attrs, parser.getAttributeValue(XML_NAMESPACE, "lang"))
                val parent = stack.lastOrNull()
                if (parent != null) parent.parts += tag else {
                    require(root == null)
                    root = tag
                }
                stack.addLast(tag)
            }
            XmlPullParser.END_TAG -> stack.removeLast()
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                val value = parser.text
                if (value == null) require(parser.eventType != XmlPullParser.ENTITY_REF)
                else stack.lastOrNull()?.parts?.add(value)
            }
            XmlPullParser.END_DOCUMENT -> return requireNotNull(root)
        }
    }
}

private fun orderedSong(sections: List<Pair<String, String>>, order: List<String>): String? {
    if (sections.isEmpty()) return null
    val named = sections.groupBy({ it.first }, { it.second })
    val sequence = if (order.isNotEmpty() && order.any { it in named }) order.flatMap { named[it].orEmpty() }
        else sections.map { it.second }
    val output = StringBuilder()
    for (text in sequence) {
        if (text.isBlank()) continue
        if (output.length + text.length + 1 > WORSHIP_LIMIT) return null
        if (output.isNotEmpty()) output.append('\n')
        output.append(text)
    }
    return output.toString().takeIf(String::isNotBlank)
}

private val openSection = Regex("""^\[([\p{L}0-9][^]\r\n]{0,63})]$""")
private val oldVerse = Regex("""([0-9]{1,2})([^0-9].*)""")
private val songSpace = Regex("""\s+""")

private fun readOpenSong(root: SongTag): String? {
    if (root.name != "song" || root.namespace.isNotEmpty() || root.only("title")?.text().isNullOrBlank()) return null
    val body = root.only("lyrics") ?: return null
    if (body.parts.any { it is SongTag }) return null
    val sections = mutableListOf<Pair<String, String>>()
    val group = linkedMapOf<String, MutableList<String>>()
    var name = ""
    fun finish() {
        for ((section, lines) in group) {
            if (lines.isNotEmpty()) sections += section to lines.joinToString("\n")
        }
        group.clear()
    }
    fun words(section: String, line: String) {
        line.split("||").forEach { part ->
            part.replace("|", "").replace("_", "").trim().replace(songSpace, " ")
                .takeIf(String::isNotEmpty)?.let { group.getOrPut(section) { mutableListOf() }.add(it) }
        }
    }
    for (raw in body.text().lineSequence()) {
        val line = raw.trim()
        val section = openSection.matchEntire(line)
        val numbered = if (name.matches(Regex("[a-z]+"))) oldVerse.matchEntire(raw) else null
        when {
            line.isEmpty() || line.startsWith('.') || line.startsWith(';') || line.startsWith('#') -> Unit
            section != null -> {
                finish()
                name = section.groupValues[1].trim().lowercase()
            }
            numbered != null -> words(name + numbered.groupValues[1], numbered.groupValues[2])
            raw.firstOrNull()?.isWhitespace() == true -> words(name, line)
            // Other unprefixed lines are directives, not standard OpenSong lyrics.
        }
    }
    finish()
    val presentation = root.only("presentation")?.text().orEmpty().trim().lowercase().split(songSpace)
    return orderedSong(sections, presentation)
}

private fun readOpenLyrics(root: SongTag): String? {
    if (root.name != "song" || root.namespace != OPENLYRICS || root.attrs["version"] !in setOf("0.6", "0.7", "0.8", "0.9")) return null
    val properties = root.only("properties") ?: return null
    if (properties.only("titles")?.children("title")?.any { it.text().isNotBlank() } != true) return null
    val lyrics = root.only("lyrics") ?: return null
    val pool = lyrics.children("verse").filter { it.attrs["translit"].isNullOrEmpty() }
    val defaultLang = root.xmlLang ?: "en"
    val chosen = pool.groupBy { it.attrs["name"]?.lowercase() ?: return null }.mapValues { (_, alternatives) ->
        alternatives.firstOrNull { it.attrs["lang"].isNullOrEmpty() }
            ?: alternatives.firstOrNull { it.attrs["lang"].equals(defaultLang, true) }
            ?: alternatives.first()
    }
    fun appendVisible(tag: SongTag, out: StringBuilder) {
        for (part in tag.parts) when (part) {
            is String -> out.append(part.replace(songSpace, " "))
            is SongTag -> if (part.namespace == OPENLYRICS) when (part.name) {
                "br" -> out.append('\n')
                "line" -> { appendVisible(part, out); out.append('\n') }
                "tag" -> appendVisible(part, out)
                // chord, comment, beat, etc. carry no original lyric text.
            }
        }
    }
    val sections = chosen.map { (name, verse) ->
        val verseText = StringBuilder()
        for (lines in verse.children("lines")) {
            val out = StringBuilder()
            appendVisible(lines, out)
            val text = out.lineSequence().map(String::trim).filter(String::isNotEmpty).joinToString("\n")
            val times = lines.attrs["repeat"]?.toIntOrNull()?.takeIf { it in 2..32 } ?: 1
            if (verseText.length + (text.length.toLong() + 1) * times > WORSHIP_LIMIT) return null
            if (text.isNotEmpty()) repeat(times) {
                if (verseText.isNotEmpty()) verseText.append('\n')
                verseText.append(text)
            }
        }
        name to verseText.toString()
    }
    return orderedSong(sections, properties.only("verseOrder")?.text().orEmpty().trim().lowercase().split(songSpace))
}

private class SspBytes(private val bytes: ByteArray, var at: Int = 0, val end: Int = bytes.size) {
    fun byte(): Int {
        require(at < end)
        return bytes[at++].toInt() and 255
    }
    fun word(): Int {
        val lo = byte() or (byte() shl 8) or (byte() shl 16)
        val high = byte()
        require(high < 128)
        return lo or (high shl 24)
    }
    fun text(count: Int): String {
        require(count in 0..end - at)
        val input = ByteBuffer.wrap(bytes, at, count)
        at += count
        val value = runCatching { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(input).toString() }
            .getOrElse { input.position(at - count); Charset.forName("windows-1252").decode(input).toString() }
        require(value.none { it.code < 32 && it !in "\t\n\r" || it.code == 127 })
        return value.replace("\r\n", "\n").replace('\r', '\n')
    }
    fun payload(): String {
        val descriptor = byte()
        val size = when (descriptor) { 12, 20 -> word(); 2 -> 1; 9 -> 0; else -> byte() }
        return text(size)
    }
}

private val sspName = Regex("""(verse|chorus|bridge)(?:\s*([0-9]+))?""")
private fun sspTag(raw: String): String {
    val normalized = raw.lowercase().trim().replace(songSpace, " ")
    val tag = sspName.matchEntire(normalized) ?: return normalized
    return tag.groupValues[1] + (tag.groupValues[2].toIntOrNull() ?: 1)
}

// Independently reads the records documented by OpenLP's SongShow Plus interoperability importer.
private fun readSongShowPlus(bytes: ByteArray): String? {
    val input = SspBytes(bytes)
    val sections = mutableListOf<Pair<String, String>>()
    val order = mutableListOf<String>()
    var title = false
    var records = 0
    while (true) {
        if (++records > WORSHIP_ITEMS) return null
        val field = input.word()
        if (field == 0) {
            if (input.at != bytes.size || !title) return null
            return orderedSong(sections, order)
        }
        val size = input.word()
        if (field !in 1..4096 || size !in 1..bytes.size - input.at - 4) return null
        val stop = input.at + size
        val payload = SspBytes(bytes, input.at, stop)
        when (field) {
            1 -> {
                if (title || payload.payload().isBlank()) return null
                title = true
            }
            12, 20, 24 -> {
                if (payload.byte() !in setOf(0, 2, 6)) return null
                val number = payload.byte()
                val type = when (field) { 12 -> "verse"; 20 -> "chorus"; else -> "bridge" }
                sections += "$type$number" to payload.payload().trim()
            }
            31 -> order.add(sspTag(payload.payload()))
            37 -> {
                if (payload.byte() !in setOf(0, 2, 6)) return null
                val name = sspTag(payload.text(payload.byte()))
                sections += name to payload.payload().trim()
            }
        }
        if (field in setOf(1, 12, 20, 24, 31, 37) && payload.at != stop) return null
        input.at = stop
    }
}
