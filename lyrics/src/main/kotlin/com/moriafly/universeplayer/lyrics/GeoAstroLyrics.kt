package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val GEOASTRO_MAX_TEXT = 2 * 1024 * 1024
private const val GEOASTRO_MAX_OUTPUT = 256 * 1024
private val geoAstroLyricNames = setOf("lyric", "lyrics", "lyric_text", "song_lyrics", "歌词", "歌詞")

/** Extract only format-defined user text, without opening links or executing embedded content. */
fun decodeGeoAstroLyrics(bytes: ByteArray, extension: String): String? = try {
    when (extension.lowercase().removePrefix(".")) {
        "fits", "fit", "fts" -> if (bytes.size <= 32 * 1024 * 1024) extractFitsLyricText(bytes) else null
        "kmz" -> if (bytes.size <= 32 * 1024 * 1024) readKmlFromKmz(bytes) else null
        else -> {
            require(bytes.size in 1..GEOASTRO_MAX_TEXT)
            val source = geoAstroDecodeText(bytes)
            when (extension.lowercase().removePrefix(".")) {
                "kml" -> readGeoXmlLyricText(source, true)
                "gpx" -> readGeoXmlLyricText(source, false)
                "geojson" -> readGeoJsonLyricText(source)
                "pdb" -> readPdbLyricText(source)
                "cif" -> readCifLyricText(source)
                "mol", "sdf" -> readMolLyricText(source)
                else -> null
            }
        }
    }
} catch (_: Exception) {
    null
}

private class GeoAstroText {
    private val parts = mutableListOf<String>()
    private var total = 0
    fun add(text: String, html: Boolean = false) {
        val content = (if (html) stripGeoHtml(text) else text).trim()
        if (content.isBlank() || '\u0000' in content) return
        require(content.length + 1 <= GEOASTRO_MAX_OUTPUT - total)
        total += content.length + 1
        parts += content
    }
    fun result() = parts.joinToString("\n").takeIf(String::isNotBlank)
}

private fun geoAstroDecodeText(bytes: ByteArray): String {
    fun byte(index: Int) = bytes.getOrNull(index)?.toInt()?.and(255)
    val charset = when {
        byte(0) == 0xff && byte(1) == 0xfe || byte(0) == 0x3c && byte(1) == 0 -> Charsets.UTF_16LE
        byte(0) == 0xfe && byte(1) == 0xff || byte(0) == 0 && byte(1) == 0x3c -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}

private val geoHtmlBreaks = setOf("br", "/p", "/div", "/li", "/tr", "/h1", "/h2", "/h3")
private fun stripGeoHtml(source: String): String {
    if ('<' !in source && '&' !in source) return source
    val result = StringBuilder()
    var start = 0
    var hiddenTag: String? = null
    while (start < source.length) {
        val ch = source[start]
        if (ch == '<' && start + 1 < source.length &&
            (source[start + 1].isLetter() || source[start + 1] in "/!?")) {
            var end = start + 1
            var quote = '\u0000'
            while (end < source.length && end - start <= 4096) {
                val current = source[end]
                if (quote == '\u0000') {
                    if (current == '>' || current == '<') break
                    if (current == '\'' || current == '"') quote = current
                } else if (current == quote) quote = '\u0000'
                end++
            }
            if (end < source.length && source[end] == '>') {
                val tag = source.substring(start + 1, end).trim().lowercase().takeWhile { !it.isWhitespace() }.trimEnd('/')
                if (hiddenTag != null && tag == "/$hiddenTag") hiddenTag = null
                else if (hiddenTag == null) {
                    if (tag in setOf("script", "style", "iframe", "object")) hiddenTag = tag
                    else if (tag in geoHtmlBreaks) result.append('\n')
                }
                start = end + 1
                continue
            }
            // Do not repeatedly rescan an unfinished or excessively long tag.
            start = end
            continue
        }
        if (hiddenTag == null) {
            if (ch == '&') {
                var end = start + 1
                while (end < source.length && end <= start + 12 && source[end] != ';' &&
                    (source[end].isLetterOrDigit() || source[end] == '#')) end++
                if (end < source.length && source[end] == ';') {
                    val key = source.substring(start + 1, end)
                    val point = when (key) {
                        "amp" -> '&'.code
                        "lt" -> '<'.code
                        "gt" -> '>'.code
                        "quot" -> '"'.code
                        "apos" -> '\''.code
                        "nbsp" -> ' '.code
                        else -> if (key.startsWith("#x", true)) key.drop(2).toIntOrNull(16)
                            else if (key.startsWith('#')) key.drop(1).toIntOrNull() else null
                    }
                    if (point != null && point in 1..0x10ffff && point !in 0xd800..0xdfff) {
                        result.appendCodePoint(point)
                        start = end + 1
                        continue
                    }
                }
            }
            result.append(ch)
        }
        start++
    }
    return result.toString()
}

private data class GeoXmlFrame(
    val name: String,
    val text: StringBuilder?,
    val namedLyric: Boolean,
    val blocked: Boolean
)
private val kmlGeoFeatures = setOf("document", "folder", "placemark", "groundoverlay", "screenoverlay", "photooverlay", "networklink")
private val gpxGeoFeatures = setOf("metadata", "gpx", "wpt", "rte", "rtept", "trk", "trkpt")

private fun readGeoXmlLyricText(source: String, kml: Boolean): String? {
    if (source.contains("<!DOCTYPE", true) || source.contains("<!ENTITY", true)) return null
    val handler = object : DefaultHandler() {
        val stack = ArrayDeque<GeoXmlFrame>()
        val lyric = GeoAstroText()
        var nodes = 0
        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            require(stack.size < 48 && ++nodes <= 32_768)
            val name = localName.orEmpty().ifEmpty { qName.orEmpty().substringAfter(':') }.lowercase()
            if (stack.isEmpty()) {
                require(if (kml) name == "kml" && (uri.isNullOrEmpty() || uri.startsWith("http://www.opengis.net/kml/") ||
                    uri.startsWith("http://earth.google.com/kml/")) else name == "gpx" && (uri.isNullOrEmpty() || uri.startsWith("http://www.topografix.com/GPX/")))
            }
            val parent = stack.lastOrNull()
            val explicit = attributes.getValue("name")?.lowercase() in geoAstroLyricNames
            val begin = if (kml) {
                name == "description" && parent?.name in kmlGeoFeatures ||
                    name == "value" && parent?.name == "data" && parent.namedLyric ||
                    name == "simpledata" && explicit && parent?.name == "schemadata"
            } else {
                name in setOf("desc", "cmt") && parent?.name in gpxGeoFeatures ||
                    name in geoAstroLyricNames && parent?.name == "extensions"
            }
            val blocked = parent?.blocked == true || name in setOf("script", "style", "iframe", "object")
            val inTag = if (blocked) null else parent?.text
            if (inTag != null && name in setOf("br", "p", "div")) inTag.append('\n')
            stack += GeoXmlFrame(name, if (begin && !blocked && inTag == null) StringBuilder() else inTag, explicit, blocked)
        }
        override fun characters(ch: CharArray, start: Int, length: Int) {
            stack.lastOrNull()?.text?.let {
                require(length <= GEOASTRO_MAX_OUTPUT - it.length)
                it.append(ch, start, length)
            }
        }
        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val frame = stack.removeLast()
            if (frame.text != null && stack.lastOrNull()?.text !== frame.text) lyric.add(frame.text.toString(), html = kml)
        }
    }
    val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
    val reader = factory.newSAXParser().xmlReader
    listOf(
        "http://xml.org/sax/features/external-general-entities",
        "http://xml.org/sax/features/external-parameter-entities",
        "http://apache.org/xml/features/nonvalidating/load-external-dtd"
    ).forEach { feature -> runCatching { reader.setFeature(feature, false) } }
    reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External geodata entity") }
    reader.contentHandler = handler
    reader.errorHandler = handler
    reader.parse(InputSource(StringReader(source)))
    return handler.lyric.result()
}

private fun readKmlFromKmz(bytes: ByteArray): String? {
    val results = mutableListOf<Pair<String, ByteArray>>()
    var remaining = 32 * 1024 * 1024
    var retained = 0
    val buffer = ByteArray(8192)
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        repeat(2048) {
            val entry = zip.nextEntry ?: return@use
            val path = entry.name
            val safe = path.length in 1..1024 && !path.contains('\\') &&
                path.none { it.isISOControl() || it == ':' } &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }
            var destination = if (safe && !entry.isDirectory && path.endsWith(".kml", true) &&
                results.size < 16 && entry.size <= GEOASTRO_MAX_TEXT) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(buffer, 0, minOf(buffer.size, remaining + 1))
                if (n < 0) break
                remaining -= n
                require(remaining >= 0)
                if (destination != null) {
                    if (destination.size() + n > GEOASTRO_MAX_TEXT || retained + destination.size() + n > 4 * GEOASTRO_MAX_TEXT) {
                        destination = null
                    } else destination.write(buffer, 0, n)
                }
            }
            if (destination != null && destination.size() > 0) {
                val content = destination.toByteArray()
                retained += content.size
                results += path to content
            }
        }
    }
    return results.sortedWith(compareBy({ !it.first.equals("doc.kml", true) }, { it.first.lowercase() }))
        .firstNotNullOfOrNull { runCatching { readGeoXmlLyricText(geoAstroDecodeText(it.second), true) }.getOrNull() }
}

private fun readGeoJsonLyricText(source: String): String? {
    // Prevent pathological nesting before invoking the platform's recursive JSON parser.
    var depth = 0
    var string = false
    var escaped = false
    for (ch in source) {
        if (string) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == '"') string = false
        } else when (ch) {
            '"' -> string = true
            '[', '{' -> require(++depth <= 40)
            ']', '}' -> require(--depth >= 0)
            '/', '#', '\'' -> return null
        }
    }
    if (depth != 0 || string) return null
    val root = JSONObject(source)
    val output = GeoAstroText()
    fun addFeature(feature: JSONObject) {
        if (feature.optString("type") != "Feature") return
        val properties = feature.optJSONObject("properties") ?: return
        for (key in geoAstroLyricNames) {
            when (val value = properties.opt(key)) {
                is String -> output.add(value)
                is JSONArray -> for (i in 0 until minOf(value.length(), 4096)) {
                    (value.opt(i) as? String)?.let { output.add(it) }
                }
            }
        }
        if (geoAstroLyricNames.none { properties.has(it) }) {
            (properties.opt("description") as? String)?.let { output.add(it) }
        }
    }
    when (root.optString("type")) {
        "Feature" -> addFeature(root)
        "FeatureCollection" -> {
            val features = root.optJSONArray("features") ?: return null
            require(features.length() <= 16_384)
            for (i in 0 until features.length()) features.optJSONObject(i)?.let(::addFeature)
        }
        else -> return null
    }
    return output.result()
}

private val geoAstroLyricMarker = Regex("""^\s*(?:lyrics?|lyric_text|song_lyrics|歌词|歌詞)\s*[:=]\s*(.*)$""", RegexOption.IGNORE_CASE)
private val geoAstroTimedLine = Regex("""^\s*\[\d{1,4}:\d{2}(?:[.:]\d{1,3})?\]\S?.*$""")

private fun readPdbLyricText(source: String): String? {
    val output = GeoAstroText()
    var recognizable = false
    var group: String? = null
    for (line in source.lineSequence()) {
        val record = line.take(6).trim()
        if (record in setOf("HEADER", "TITLE", "ATOM", "HETATM", "MODEL", "END", "CRYST1")) recognizable = true
        if (record != "REMARK" || line.length < 11) {
            group = null
            continue
        }
        val number = line.substring(7, 10).trim()
        if (number.toIntOrNull() == null) continue
        val text = line.substring(11).trimEnd()
        val label = geoAstroLyricMarker.matchEntire(text)
        when {
            label != null -> {
                if (label.groupValues[1].isNotBlank()) output.add(label.groupValues[1])
                group = number
            }
            geoAstroTimedLine.matches(text) -> output.add(text)
            group == number && text.isNotBlank() -> output.add(text)
            else -> group = null
        }
    }
    return if (recognizable) output.result() else null
}

private val sdfLyricField = Regex("""^>[^<]*<([^>]+)>.*$""")
private fun readMolLyricText(source: String): String? {
    val output = GeoAstroText()
    val lines = source.lines()
    var start = 0
    while (start < lines.size) {
        if (lines.size - start < 5) break
        val countLine = lines[start + 3].trimEnd()
        val v2000 = countLine.endsWith("V2000")
        if (!v2000 && !countLine.endsWith("V3000")) return null
        if (countLine.length < 10) return null
        val atoms = countLine.substring(0, 3).trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val bonds = countLine.substring(3, 6).trim().toIntOrNull()?.takeIf { it >= 0 } ?: return null
        var end = start + 4
        while (end < lines.size && lines[end].trimEnd() != "M  END" && lines[end] != "$$$$") end++
        if (end == lines.size || lines[end] == "$$$$") return null
        if (v2000 && end - start - 4 < atoms + bonds) return null
        if (!v2000 && (lines[start + 4].trimEnd() != "M  V30 BEGIN CTAB" ||
                    !lines.subList(start + 4, end).any { it.trimEnd() == "M  V30 END CTAB" })) return null
        val comment = lines[start + 2]
        output.add(geoAstroLyricMarker.matchEntire(comment)?.groupValues?.get(1) ?: comment)
        var offset = end + 1
        while (offset < lines.size && lines[offset] != "$$$$") {
            val tag = sdfLyricField.matchEntire(lines[offset++])?.groupValues?.get(1)?.trim()?.lowercase()
            if (tag !in geoAstroLyricNames) continue
            while (offset < lines.size && lines[offset].isNotBlank() && lines[offset] != "$$$$") {
                if (sdfLyricField.matches(lines[offset])) break
                output.add(lines[offset++])
            }
        }
        start = offset + 1
    }
    return output.result()
}

private val cifLyricTags = setOf("_lyrics", "_lyric", "_lyric_text", "_song_lyrics", "_song.lyrics",
    "_lyric.text", "_lyrics.text", "_lyrics.line", "_lyric.line")
private data class GeoCifToken(val text: String, val literal: Boolean)
private fun readCifLyricText(source: String): String? {
    val lines = source.lines()
    val tokens = mutableListOf<GeoCifToken>()
    var lineIndex = 0
    while (lineIndex < lines.size) {
        val line = lines[lineIndex++]
        if (line.startsWith(';')) {
            val text = StringBuilder(line.substring(1))
            while (lineIndex < lines.size && !lines[lineIndex].startsWith(';')) {
                val next = lines[lineIndex++]
                require(next.length < GEOASTRO_MAX_OUTPUT - text.length)
                text.append('\n').append(next)
            }
            if (lineIndex >= lines.size) return null
            lineIndex++
            tokens += GeoCifToken(text.toString().trim(), literal = true)
        } else {
            var at = 0
            while (at < line.length) {
                while (at < line.length && line[at].isWhitespace()) at++
                if (at >= line.length || line[at] == '#') break
                val begin = at
                val quote = line[at++]
                if (quote == '\'' || quote == '"') {
                    while (at < line.length && !(line[at] == quote &&
                                (at + 1 == line.length || line[at + 1].isWhitespace()))) at++
                    if (at == line.length) return null
                    tokens += GeoCifToken(line.substring(begin + 1, at++), literal = true)
                } else {
                    while (at < line.length && !line[at].isWhitespace()) at++
                    tokens += GeoCifToken(line.substring(begin, at), literal = false)
                }
                require(tokens.size <= 65_536)
            }
        }
    }
    if (tokens.firstOrNull()?.takeUnless { it.literal }?.text?.startsWith("data_", true) != true) return null
    val output = GeoAstroText()
    fun keyword(t: GeoCifToken) = !t.literal && (t.text.startsWith('_') ||
        t.text.startsWith("data_", true) || t.text.startsWith("save_", true) ||
        t.text.equals("loop_", true) || t.text.equals("stop_", true))
    fun add(value: GeoCifToken) {
        if (value.literal || value.text != "." && value.text != "?") output.add(value.text)
    }
    var i = 1
    while (i < tokens.size) {
        val current = tokens[i++]
        if (current.literal) continue
        if (current.text.equals("loop_", true)) {
            val flags = mutableListOf<Boolean>()
            while (i < tokens.size && !tokens[i].literal && tokens[i].text.startsWith('_')) {
                flags += tokens[i++].text.lowercase() in cifLyricTags
            }
            if (flags.isEmpty()) return null
            var col = 0
            while (i < tokens.size && !keyword(tokens[i])) {
                val value = tokens[i++]
                if (flags[col]) add(value)
                col = (col + 1) % flags.size
            }
            if (col != 0) return null
        } else if (current.text.lowercase() in cifLyricTags && i < tokens.size && !keyword(tokens[i])) {
            add(tokens[i++])
        }
    }
    return output.result()
}

private val fitsAsciiString = Regex("""^A([1-9][0-9]{0,5})$""", RegexOption.IGNORE_CASE)
private val fitsAsciiNumber = Regex("""^[IFED]([1-9][0-9]{0,5})(?:\.[0-9]{1,4})?$""", RegexOption.IGNORE_CASE)
private val fitsLyricHeaders = setOf("LYRIC", "LYRICS", "LYRICTXT", "LYRIC_TEXT")
private val fitsTimedMsHeaders = setOf("START_MS", "TIME_MS", "TIMESTAMP_MS")
private val fitsTimedSecondsHeaders = setOf("START_SECONDS", "TIME_SECONDS", "TIMESTAMP_SECONDS")

private fun extractFitsLyricText(bytes: ByteArray): String? {
    val block = 2880
    if (bytes.size < block || bytes.size % block != 0) return null
    val output = GeoAstroText()
    var pos = 0
    var headerBudget = 128
    repeat(32) { hdu ->
        if (pos == bytes.size) return output.result()
        val headers = mutableMapOf<String, String>()
        var cardPos = pos
        var ended = false
        while (cardPos < bytes.size) {
            if ((cardPos - pos) % block == 0 && --headerBudget < 0) return null
            val text = bytes.copyOfRange(cardPos, cardPos + 80).toString(Charsets.US_ASCII)
            val keyword = text.substring(0, 8).trim()
            if (cardPos == pos && keyword != if (hdu == 0) "SIMPLE" else "XTENSION") return null
            cardPos += 80
            if (keyword == "END" && text.substring(8).isBlank()) {
                ended = true
                break
            }
            if (keyword == "COMMENT") {
                val comment = text.substring(8).trim()
                val marker = geoAstroLyricMarker.matchEntire(comment)
                if (marker != null) output.add(marker.groupValues[1])
                else if (geoAstroTimedLine.matches(comment)) output.add(comment)
            } else if (keyword == "HIERARCH") {
                val key = text.substring(8).substringBefore('=').trim().uppercase()
                if (key in fitsLyricHeaders && '=' in text) readFitsValue(text.substringAfter('='))?.let { output.add(it) }
            } else if (keyword.isNotEmpty() && text[8] == '=' && text[9] == ' ') {
                val value = readFitsValue(text.substring(10)) ?: continue
                if (keyword in fitsLyricHeaders) output.add(value)
                if (headers.size < 2048) headers.putIfAbsent(keyword, value)
            }
        }
        if (!ended || (hdu == 0 && headers["SIMPLE"] != "T")) return null
        val dataStart = pos + ((cardPos - pos + block - 1) / block) * block
        val dims = headers["NAXIS"]?.toIntOrNull()?.takeIf { it in 0..16 } ?: return null
        val bpp = when (headers["BITPIX"]?.toIntOrNull()) {
            8 -> 1
            16 -> 2
            32, -32 -> 4
            64, -64 -> 8
            else -> return null
        }
        var dataPoints = if (dims == 0) 0L else 1L
        for (i in 1..dims) {
            val axis = headers["NAXIS$i"]?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
            dataPoints = Math.multiplyExact(dataPoints, axis)
        }
        val parameters = headers["PCOUNT"]?.toLongOrNull() ?: 0
        val groups = headers["GCOUNT"]?.toLongOrNull() ?: 1
        require(parameters >= 0 && groups >= 1)
        val dataSize = Math.multiplyExact(Math.multiplyExact(Math.addExact(dataPoints, parameters), groups), bpp.toLong())
        if (dataStart > bytes.size || dataSize > bytes.size - dataStart) return null
        if (headers["XTENSION"]?.trim() == "TABLE" && dims == 2 && bpp == 1 && parameters == 0L && groups == 1L) {
            readFitsAsciiLyrics(bytes, dataStart, headers, output)
        }
        pos = dataStart + ((dataSize.toInt() + block - 1) / block) * block
        if (pos > bytes.size) return null
    }
    return output.result()
}

private fun readFitsValue(raw: String): String? {
    val value = raw.trimStart()
    if (!value.startsWith('\'')) return value.substringBefore('/').trim()
    val decoded = StringBuilder()
    var i = 1
    while (i < value.length) {
        val ch = value[i++]
        if (ch != '\'') decoded.append(ch)
        else if (i < value.length && value[i] == '\'') {
            decoded.append('\'')
            i++
        } else return decoded.toString().trimEnd()
    }
    return null
}

private data class FitsLyricColumn(val offset: Int, val size: Int, val unit: String)
private fun readFitsAsciiLyrics(bytes: ByteArray, position: Int, headers: Map<String, String>, output: GeoAstroText) {
    val rowSize = headers["NAXIS1"]?.toIntOrNull()?.takeIf { it in 1..131_072 } ?: return
    val rows = headers["NAXIS2"]?.toIntOrNull()?.takeIf { it in 1..16_384 } ?: return
    val fields = headers["TFIELDS"]?.toIntOrNull()?.takeIf { it in 1..256 } ?: return
    val lyricTable = headers["EXTNAME"]?.trim()?.uppercase() in fitsLyricHeaders
    var lyric: FitsLyricColumn? = null
    var time: FitsLyricColumn? = null
    for (field in 1..fields) {
        val name = headers["TTYPE$field"]?.trim()?.uppercase() ?: continue
        val form = headers["TFORM$field"]?.trim() ?: continue
        val offset = (headers["TBCOL$field"]?.toIntOrNull() ?: continue) - 1
        if (offset !in 0 until rowSize) continue
        if (name in fitsLyricHeaders || lyricTable && name in setOf("TEXT", "LINE", "ORIGINAL")) {
            val width = fitsAsciiString.matchEntire(form)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (width <= rowSize - offset && lyric == null) lyric = FitsLyricColumn(offset, width, "")
        } else if (name in fitsTimedMsHeaders || name in fitsTimedSecondsHeaders) {
            val width = fitsAsciiNumber.matchEntire(form)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (width <= rowSize - offset && time == null) {
                time = FitsLyricColumn(offset, width, if (name in fitsTimedMsHeaders) "ms" else "s")
            }
        }
    }
    val textColumn = lyric ?: return
    repeat(rows) { row ->
        val base = position + row * rowSize
        fun field(c: FitsLyricColumn) = String(bytes, base + c.offset, c.size, Charsets.US_ASCII).trim()
        val line = field(textColumn)
        if (line.isBlank() || line.any { it !in ' '..'~' }) return@repeat
        val ms = time?.let { col ->
            val number = field(col).replace('D', 'E', ignoreCase = true).toDoubleOrNull()
            val value = number?.times(if (col.unit == "ms") 1.0 else 1000.0)
            value?.takeIf { it.isFinite() && it in 0.0..359_999_999.0 }?.let { kotlin.math.round(it).toLong() }
        }
        if (ms == null) output.add(line) else output.add("[${(ms / 60000).toString().padStart(2, '0')}:" +
            "${(ms / 1000 % 60).toString().padStart(2, '0')}.${(ms % 1000).toString().padStart(3, '0')}]$line")
    }
}
