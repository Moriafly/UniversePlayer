package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MARKUP_MAX_BYTES = 2 * 1024 * 1024
private const val MARKUP_MAX_CHARS = 256 * 1024
private const val MARKUP_MAX_DEPTH = 64

internal fun decodeGenericMarkupLyrics(bytes: ByteArray, extension: String): String? = try {
    if (bytes.size !in 1..MARKUP_MAX_BYTES) null else when (extension.lowercase().removePrefix(".")) {
        "rtf" -> decodeLyricRtf(bytes)
        "svg" -> decodeLyricXml(bytes, svg = true)
        "xml" -> decodeLyricXml(bytes, svg = false)
        else -> null
    }
} catch (_: Exception) {
    null
}

private class VisibleMarkupText {
    private val output = StringBuilder()

    fun add(text: CharSequence) {
        require(text.length <= MARKUP_MAX_CHARS - output.length)
        output.append(text)
    }

    fun add(ch: Char) {
        require(output.length < MARKUP_MAX_CHARS)
        output.append(ch)
    }

    fun line() {
        if (output.isNotEmpty() && output.last() != '\n') add('\n')
    }

    fun finish(): String? = output.toString().lineSequence()
        .map(String::trim)
        .filterNot(String::isBlank)
        .joinToString("\n")
        .takeIf { it.isNotBlank() && '\u0000' !in it }
}

private data class RtfLyricState(
    var omit: Boolean = false,
    var hidden: Boolean = false,
    var fallbackWidth: Int = 1,
    var charset: Charset = Charset.forName("windows-1252")
) {
    val visible get() = !omit && !hidden
}

private val rtfLyricDestinations = setOf(
    "fonttbl", "colortbl", "stylesheet", "info", "generator", "pict", "object", "objdata",
    "filetbl", "listtable", "listoverridetable", "revtbl", "rsidtbl", "themedata", "colorschememapping",
    "datastore", "xmlnstbl", "xmlopen", "xmlclose", "fldinst", "datafield", "header", "headerl",
    "headerr", "headerf", "footer", "footerl", "footerr", "footerf", "footnote", "annotation",
    "atnid", "atnauthor", "comment", "nonshppict", "shppict", "shp", "shpinst", "shprslt",
    "mmathPr", "pntext", "listtext", "pn", "xe", "tc", "tcn", "userprops", "docvar"
)

private fun decodeLyricRtf(bytes: ByteArray): String? {
    // RTF's grammar is ASCII. ISO-8859-1 preserves byte positions for ANSI and binary payloads.
    val source = bytes.toString(Charsets.ISO_8859_1)
    var pos = if (source.startsWith("\u00EF\u00BB\u00BF")) 3 else 0
    while (pos < source.length && source[pos] in " \r\n\t") pos++
    if (!source.startsWith("{\\rtf", pos) || source.getOrNull(pos + 5)?.let { it in '0'..'9' } != true) return null
    val visible = VisibleMarkupText()
    var state = RtfLyricState()
    val stack = ArrayDeque<RtfLyricState>()
    val ansi = ByteArrayOutputStream()
    var fallback = 0
    var complete = false

    fun flush() {
        if (ansi.size() > 0) {
            visible.add(ansi.toByteArray().toString(state.charset))
            ansi.reset()
        }
    }

    fun ansiByte(ch: Int) {
        if (fallback > 0) fallback--
        else if (state.visible && ansi.size() < MARKUP_MAX_CHARS) ansi.write(ch)
        else if (state.visible) error("RTF text too large")
    }

    fun glyph(ch: Char) {
        flush()
        if (fallback > 0) fallback-- else if (state.visible) visible.add(ch)
    }

    while (pos < source.length) {
        val ch = source[pos++]
        when (ch) {
            '{' -> {
                flush()
                require(stack.size < MARKUP_MAX_DEPTH)
                stack.addLast(state)
                state = state.copy()
            }
            '}' -> {
                flush()
                if (stack.isEmpty()) return null
                state = stack.removeLast()
                fallback = 0
                if (stack.isEmpty()) {
                    complete = true
                    break
                }
            }
            '\r', '\n' -> Unit
            '\\' -> {
                if (pos >= source.length) return null
                val control = source[pos++]
                when (control) {
                    '\\', '{', '}' -> ansiByte(control.code)
                    '\'' -> {
                        if (pos + 2 > source.length) return null
                        val a = source[pos++].digitToIntOrNull(16) ?: return null
                        val b = source[pos++].digitToIntOrNull(16) ?: return null
                        ansiByte(a * 16 + b)
                    }
                    '*' -> { flush(); state.omit = true }
                    '~' -> glyph('\u00a0')
                    '-' -> if (fallback > 0) fallback-- // discretionary hyphen
                    '_' -> glyph('\u2011')
                    '\r', '\n' -> glyph('\n')
                    else -> {
                        if (!(control in 'A'..'Z' || control in 'a'..'z')) continue
                        val start = pos - 1
                        while (pos < source.length && (source[pos] in 'A'..'Z' || source[pos] in 'a'..'z')) pos++
                        val word = source.substring(start, pos)
                        val parameterStart = pos
                        if (pos + 1 < source.length && source[pos] == '-' && source[pos + 1] in '0'..'9') pos++
                        while (pos < source.length && source[pos] in '0'..'9') pos++
                        val parameter = if (parameterStart == pos) null
                            else source.substring(parameterStart, pos).toIntOrNull() ?: return null
                        if (pos < source.length && source[pos] == ' ') pos++
                        flush()
                        when {
                            word == "bin" -> {
                                val count = parameter ?: return null
                                if (count < 0 || count > source.length - pos) return null
                                pos += count
                            }
                            word in rtfLyricDestinations -> state.omit = true
                            word == "uc" -> state.fallbackWidth = parameter?.takeIf { it in 0..16 } ?: return null
                            word == "u" -> {
                                val code = parameter?.takeIf { it in -32768..65535 } ?: return null
                                if (state.visible) visible.add((code and 65535).toChar())
                                fallback = state.fallbackWidth
                            }
                            word == "v" -> state.hidden = parameter != 0
                            word == "plain" -> state.hidden = false
                            word == "ansi" -> state.charset = rtfCharset(1252) ?: state.charset
                            word == "mac" -> state.charset = Charset.forName("x-MacRoman")
                            word == "pc" -> state.charset = rtfCharset(437) ?: state.charset
                            word == "pca" -> state.charset = rtfCharset(850) ?: state.charset
                            word == "ansicpg" -> state.charset = parameter?.let(::rtfCharset) ?: return null
                            word == "par" || word == "line" || word == "page" || word == "row" -> glyph('\n')
                            word == "tab" || word == "cell" -> glyph('\t')
                            word == "emdash" -> glyph('\u2014')
                            word == "endash" -> glyph('\u2013')
                            word == "bullet" -> glyph('\u2022')
                            word == "lquote" -> glyph('\u2018')
                            word == "rquote" -> glyph('\u2019')
                            word == "ldblquote" -> glyph('\u201c')
                            word == "rdblquote" -> glyph('\u201d')
                        }
                    }
                }
            }
            else -> ansiByte(ch.code)
        }
    }
    if (!complete || source.substring(pos).any { !it.isWhitespace() && it != '\u0000' }) return null
    return visible.finish()
}

private fun rtfCharset(codePage: Int): Charset? {
    val known = when (codePage) {
        65001 -> listOf("UTF-8")
        10000 -> listOf("x-MacRoman")
        932 -> listOf("windows-31j", "Shift_JIS")
        936 -> listOf("GBK")
        949 -> listOf("x-windows-949", "EUC-KR")
        950 -> listOf("Big5")
        in 1250..1258 -> listOf("windows-$codePage")
        else -> listOf("IBM$codePage", "cp$codePage")
    }
    return known.firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() }
}

private val xmlLyricRoots = setOf("lyrics", "lyric", "songlyrics", "song-lyrics", "lyrictext", "lyric-text")
private val xmlLyricLines = setOf("lyrics", "lyric", "line", "l", "verse", "chorus", "stanza", "p", "br", "lines")
private val xmlQuietElements = setOf(
    "metadata", "meta", "head", "title", "desc", "description", "author", "artist",
    "copyright", "script", "style", "properties", "credits", "ccli", "notes", "keywords",
    "album", "language", "comment", "timestamp", "start", "end", "time", "duration", "offset"
)
private val svgTextContainers = setOf("svg", "g", "a", "text", "tspan", "textpath")
private val svgTextElements = setOf("text", "tspan", "textpath", "a")

private fun decodeLyricXml(bytes: ByteArray, svg: Boolean): String? {
    val unicode = strictMarkupXml(bytes).removePrefix("\uFEFF")
    // Parser capabilities vary across Android/JVM. Reject DOCTYPE before handing text to SAX.
    if (unicode.contains("<!DOCTYPE", ignoreCase = true) || unicode.contains("<!ENTITY", ignoreCase = true)) return null
    val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
    val reader = factory.newSAXParser().xmlReader.apply {
        for (feature in listOf(
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd"
        )) {
            // DOCTYPE rejection and the resolver also protect parsers lacking these features.
            runCatching { setFeature(feature, false) }
        }
        entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External markup entity") }
    }
    val handler = VisibleMarkupHandler(svg)
    reader.contentHandler = handler
    reader.errorHandler = handler
    reader.parse(InputSource(StringReader(unicode)))
    return handler.finish()
}

private fun strictMarkupXml(bytes: ByteArray): String {
    fun byte(index: Int) = bytes.getOrNull(index)?.toInt()?.and(255)
    val charset = when {
        byte(0) == 0xff && byte(1) == 0xfe -> Charsets.UTF_16LE
        byte(0) == 0xfe && byte(1) == 0xff -> Charsets.UTF_16BE
        byte(0) == 0 && byte(1) == 0x3c -> Charsets.UTF_16BE
        byte(0) == 0x3c && byte(1) == 0 -> Charsets.UTF_16LE
        else -> Charsets.UTF_8
    }
    return charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
}

private data class MarkupLyricFrame(val blocked: Boolean, val active: Boolean, val breakAfter: Boolean)

private class VisibleMarkupHandler(private val svg: Boolean) : DefaultHandler() {
    private val frames = ArrayDeque<MarkupLyricFrame>()
    private val text = VisibleMarkupText()
    private var elements = 0
    private var rootSeen = false

    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
        val name = localName.orEmpty().ifBlank { qName.orEmpty().substringAfter(':') }.lowercase()
        require(frames.size < MARKUP_MAX_DEPTH && ++elements <= 32_768)
        if (!rootSeen) {
            rootSeen = true
            if (svg && (name != "svg" || !uri.isNullOrEmpty() && uri != "http://www.w3.org/2000/svg")) {
                throw SAXException("Expected SVG root")
            }
        }
        val parent = frames.lastOrNull()
        val blocked = parent?.blocked == true || name in xmlQuietElements ||
            svg && (name !in svgTextContainers || hiddenSvgElement(attributes) ||
                !uri.isNullOrEmpty() && uri != "http://www.w3.org/2000/svg")
        val active = !blocked && if (svg) {
            name == "text" || parent?.active == true && name in svgTextElements
        } else {
            name in xmlLyricRoots || parent?.active == true
        }
        val separate = active && if (svg) {
            name == "text" || name == "tspan" && (
                attributes.getValue("y") != null || attributes.getValue("dy") != null ||
                    attributes.getValue("http://sodipodi.sourceforge.net/DTD/sodipodi-0.dtd", "role") == "line"
                )
        } else {
            name in xmlLyricLines
        }
        if (separate) text.line()
        frames.addLast(MarkupLyricFrame(blocked, active, separate))
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (frames.lastOrNull()?.active != true || length == 0) return
        if (svg) {
            for (i in start until start + length) {
                val value = ch[i]
                text.add(if (value == '\n' || value == '\r' || value == '\t') ' ' else value)
            }
        } else {
            text.add(String(ch, start, length))
        }
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
        if (frames.removeLast().breakAfter) text.line()
    }

    fun finish(): String? = text.finish()
}

private fun hiddenSvgElement(attributes: Attributes): Boolean {
    fun hidden(property: String, value: String?): Boolean {
        val normalized = value?.trim()?.substringBefore('!')?.trim()?.lowercase()
        return when (property) {
            "display" -> normalized == "none"
            "visibility" -> normalized == "hidden" || normalized == "collapse"
            "opacity", "fill-opacity" -> normalized?.removeSuffix("%")?.toDoubleOrNull() == 0.0
            else -> false
        }
    }
    val style = attributes.getValue("style").orEmpty()
        .split(';')
        .mapNotNull { rule ->
            val colon = rule.indexOf(':')
            if (colon <= 0) null else rule.substring(0, colon).trim().lowercase() to rule.substring(colon + 1)
        }.toMap()
    return listOf("display", "visibility", "opacity", "fill-opacity").any { property ->
        hidden(property, style[property] ?: attributes.getValue(property))
    }
}
