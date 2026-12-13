package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.w3c.dom.Node
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

private const val WEB_LIMIT = 12 * 1024 * 1024
private const val WEB_OUTPUT = 1024 * 1024
private const val WEB_ITEMS = 1024

/** Reads only supplied bytes and local publication entries. No renderer, CSS, scripts, or URL fetching. */
fun decodeWebBookLyrics(file: File, extension: String): String? = runCatching {
    if (file.length() !in 1L..WEB_LIMIT.toLong()) return null
    val ext = extension.lowercase().trimStart('.')
    val output = when (ext) {
        "epub" -> readEpub(file)
        else -> {
            val bytes = file.inputStream().use { it.readNBytes(WEB_LIMIT + 1) }
            if (bytes.size > WEB_LIMIT) return null
            when (ext) {
                "html", "htm" -> readHtml(bytes)
                "fb2" -> readFb2(bytes)
                "mhtml" -> readMhtml(bytes)
                "webarchive" -> readWebArchive(bytes)
                "mobi" -> readMobi(bytes, ext)
                "azw3" -> readKf8Book(bytes)
                "djvu" -> readDjvuText(bytes)
                "chm" -> readUncompressedChm(bytes)
                else -> null
            }
        }
    }
    output?.trim()?.takeIf(String::isNotBlank)
}.getOrNull()

private fun readKf8Book(bytes: ByteArray): String? {
    val book = extractKf8LyricMarkup(bytes) ?: return null
    return buildString {
        for (part in book.parts) {
            val text = readHtml(part, book.charset, requireMarkup = false) ?: continue
            if (text.length > WEB_OUTPUT - length - 2) return null
            if (isNotEmpty()) append("\n\n")
            append(text)
        }
    }.takeIf(String::isNotBlank)
}

private val htmlBlocks = setOf("address", "article", "aside", "blockquote", "body", "dd", "div", "dl", "dt", "figcaption", "figure", "h1", "h2", "h3", "h4", "h5", "h6", "header", "footer", "hr", "li", "main", "p", "pre", "section", "table", "td", "th", "tr", "ul", "ol")
private val htmlSpacing = Regex("[\\t\\r\\n\\u000c ]+")
private val excludedHtml = "script, style, template, noscript, iframe, object, embed, svg, canvas, [hidden], [aria-hidden=true], rt, rp"
private val cssHide = Regex("(?i)(?:^|;)\\s*(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden)\\s*(?:!important\\s*)?(?:;|$)")

private fun readHtml(bytes: ByteArray, charset: String? = null, requireMarkup: Boolean = true): String? {
    val header = bytes.copyOfRange(0, minOf(2048, bytes.size)).toString(Charsets.ISO_8859_1).replace("\u0000", "")
    if (requireMarkup && !Regex("(?is)<!doctype\\s+html\\b|<(?:html|body|head|main|div|p|li|pre|section|article|br|span)(?:\\s|/?>)").containsMatchIn(header)) return null
    val doc = Jsoup.parse(ByteArrayInputStream(bytes), charset, "")
    val body = doc.body()
    body.select(excludedHtml).remove()
    body.select("[style]").filter { cssHide.containsMatchIn(it.attr("style")) }.forEach(Element::remove)
    val output = StringBuilder()
    // Walk iteratively; no recursion on arbitrary author markup.
    var node: org.jsoup.nodes.Node? = body
    var preDepth = 0
    var tail = false
    while (node != null) {
        if (output.length > WEB_OUTPUT) return null
        val current = node
        if (!tail) {
            if (current is TextNode) {
                val value = current.wholeText
                if (preDepth > 0) output.append(value) else output.append(value.replace(htmlSpacing, " "))
            } else if (current is Element) {
                if (current.normalName() in htmlBlocks || current.normalName() == "br") output.append('\n')
                if (current.normalName() == "pre") preDepth++
            }
            val child = current.firstChild()
            if (child != null) {
                node = child
                continue
            }
        }
        if (current is Element) {
            if (current.normalName() in htmlBlocks) output.append('\n')
            if (current.normalName() == "pre") preDepth--
        }
        if (current === body) break
        val next = current.nextSibling()
        tail = next == null
        node = next ?: current.parent()
    }
    return cleanWebText(output.toString())
}

private fun cleanWebText(text: String): String? {
    if (text.length > WEB_OUTPUT) return null
    return text.lineSequence().map(String::trim).filter(String::isNotBlank).joinToString("\n").takeIf(String::isNotBlank)
}

private fun xmlRoot(bytes: ByteArray): Node {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    }
    parser.setInput(ByteArrayInputStream(bytes), null)
    val parents = ArrayDeque<Node>()
    var elements = 0
    while (true) {
        when (parser.nextToken()) {
            XmlPullParser.DOCDECL -> error("unexpected DTD")
            XmlPullParser.START_TAG -> {
                require(parser.depth <= 128 && ++elements <= 65536 && parser.attributeCount <= 128)
                val element = doc.createElementNS(parser.namespace.takeIf(String::isNotEmpty), parser.name)
                for (i in 0 until parser.attributeCount) {
                    val prefix = parser.getAttributePrefix(i)
                    val name = parser.getAttributeName(i)
                    element.setAttributeNS(parser.getAttributeNamespace(i).takeIf(String::isNotEmpty),
                        if (prefix.isNullOrEmpty()) name else "$prefix:$name", parser.getAttributeValue(i))
                }
                (parents.lastOrNull() ?: doc).appendChild(element)
                parents.addLast(element)
            }
            XmlPullParser.END_TAG -> parents.removeLast()
            XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                parser.text?.let { parents.lastOrNull()?.appendChild(doc.createTextNode(it)) }
                    ?: require(parser.eventType != XmlPullParser.ENTITY_REF)
            }
            XmlPullParser.END_DOCUMENT -> return requireNotNull(doc.documentElement)
        }
    }
}

private fun Node.kind(): String = localName ?: nodeName
private fun Node.attr(name: String): String? = attributes?.getNamedItem(name)?.nodeValue
private fun Node.nodes(): Sequence<Node> = generateSequence(firstChild) { it.nextSibling }

private fun readFb2(bytes: ByteArray): String? {
    val root = xmlRoot(bytes)
    if (root.kind() != "FictionBook" || root.namespaceURI != "http://www.gribuser.ru/xml/fictionbook/2.0") return null
    val out = StringBuilder()
    for (body in root.nodes().filter { it.kind() == "body" && it.attr("name") !in setOf("notes", "comments") }) {
        var current: Node? = body
        var tail = false
        while (current != null) {
            if (out.length > WEB_OUTPUT) return null
            val n = current
            if (!tail) {
                if (n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) {
                    val value = n.nodeValue
                    if (value.isNotBlank()) out.append(value) else if (n.parentNode.kind() in setOf("p", "v")) out.append(' ')
                }
                if (n.kind() !in setOf("image", "binary", "a") || n.kind() == "a" && n.attr("type") != "note") {
                    val child = n.firstChild
                    if (child != null) { current = child; continue }
                }
            }
            if (n.kind() in setOf("p", "v", "subtitle", "text-author", "empty-line")) out.append('\n')
            if (n === body) break
            val next = n.nextSibling
            tail = next == null
            current = next ?: n.parentNode
        }
    }
    return cleanWebText(out.toString())
}

private fun readEpub(file: File): String? = ZipFile(file).use { zip ->
    if (zip.size() > WEB_ITEMS * 4) return@use null
    var bytesLeft = WEB_LIMIT
    fun entry(name: String): ByteArray? {
        val z = zip.getEntry(name) ?: return null
        if (z.isDirectory || z.size !in 1L..bytesLeft.toLong()) return null
        val value = zip.getInputStream(z).use { it.readNBytes(z.size.toInt() + 1) }
        if (value.size.toLong() != z.size) return null
        bytesLeft -= value.size
        return value
    }
    if (entry("mimetype")?.toString(Charsets.US_ASCII) != "application/epub+zip") return@use null
    val container = entry("META-INF/container.xml")?.let(::xmlRoot) ?: return@use null
    if (container.kind() != "container" || container.namespaceURI != "urn:oasis:names:tc:opendocument:xmlns:container") return@use null
    val encryptedEntries = mutableSetOf<String>()
    if (zip.getEntry("META-INF/encryption.xml") != null) {
        val encryption = entry("META-INF/encryption.xml")?.let(::xmlRoot) ?: return@use null
        if (encryption.kind() != "encryption") return@use null
        for (element in encryption.nodes().filter { it.kind() == "EncryptedData" }) {
            val reference = element.nodes().firstOrNull { it.kind() == "CipherData" }
                ?.nodes()?.firstOrNull { it.kind() == "CipherReference" }
                ?.attr("URI")?.let { archiveHref("", it) } ?: return@use null
            encryptedEntries.add(reference)
            if (encryptedEntries.size > WEB_ITEMS) return@use null
        }
    }
    val opfPath = container.nodes().firstOrNull { it.kind() == "rootfiles" }?.nodes()?.firstOrNull {
        it.kind() == "rootfile" && it.attr("media-type") == "application/oebps-package+xml"
    }?.attr("full-path")?.let { archiveHref("", it) } ?: return@use null
    if (opfPath in encryptedEntries) return@use null
    val opf = entry(opfPath)?.let(::xmlRoot) ?: return@use null
    if (opf.kind() != "package" || opf.namespaceURI != "http://www.idpf.org/2007/opf") return@use null
    val manifest = opf.nodes().firstOrNull { it.kind() == "manifest" } ?: return@use null
    val spine = opf.nodes().firstOrNull { it.kind() == "spine" } ?: return@use null
    val paths = mutableMapOf<String, String>()
    val parent = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
    for (item in manifest.nodes().filter { it.kind() == "item" }.take(WEB_ITEMS + 1)) {
        val id = item.attr("id") ?: continue
        if (item.attr("media-type") !in setOf("application/xhtml+xml", "text/html")) continue
        val name = item.attr("href")?.let { archiveHref(parent, it) } ?: continue
        if (paths.put(id, name) != null || paths.size > WEB_ITEMS) return@use null
    }
    val out = StringBuilder()
    var items = 0
    for (item in spine.nodes().filter { it.kind() == "itemref" && it.attr("linear") != "no" }) {
        if (++items > WEB_ITEMS) return@use null
        val name = paths[item.attr("idref")] ?: continue
        if (name in encryptedEntries) return@use null
        val data = entry(name) ?: continue
        readHtml(data, requireMarkup = false)?.let {
            if (out.length + it.length + 1 > WEB_OUTPUT) return@use null
            if (out.isNotEmpty()) out.append('\n')
            out.append(it)
        }
    }
    out.toString().takeIf(String::isNotBlank)
}

private fun archiveHref(parent: String, href: String): String? {
    val uri = URI(href)
    val path = uri.path ?: return null
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || path.isBlank() || path.startsWith('/') ||
        path.any { it == '\\' || it.code < 32 || it == ':' }) return null
    val parts = ArrayDeque<String>()
    for (part in (parent + path).split('/')) when (part) {
        "." -> Unit
        ".." -> if (parts.isEmpty()) return null else parts.removeLast()
        "" -> return null
        else -> parts.addLast(part)
    }
    return parts.joinToString("/").takeIf(String::isNotEmpty)
}

private val headerBreak = Regex("\\r?\\n\\r?\\n")
private val mimeParam = Regex(""";\s*([\w-]+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;\s]+))""")
private fun mimeParameters(value: String): Map<String, String> = mimeParam.findAll(value).associate {
    it.groupValues[1].lowercase() to (it.groups[2]?.value ?: it.groupValues[3])
}

private fun mimeEntity(raw: String, start: Int, end: Int): Pair<Map<String, String>, Int>? {
    val remainder = raw.substring(start, minOf(end, start + 16384))
    val split = headerBreak.find(remainder) ?: return null
    val fields = linkedMapOf<String, StringBuilder>()
    var field: StringBuilder? = null
    for (line in remainder.substring(0, split.range.first).lineSequence()) {
        if (line.startsWith(' ') || line.startsWith('\t')) {
            (field ?: return null).append(' ').append(line.trim())
        } else {
            val colon = line.indexOf(':')
            if (colon <= 0) return null
            val name = line.substring(0, colon).lowercase()
            field = StringBuilder(line.substring(colon + 1).trim())
            if (fields.put(name, field) != null) return null
        }
    }
    return fields.mapValues { it.value.toString() } to (start + split.range.last + 1)
}

private fun readMhtml(bytes: ByteArray): String? {
    val raw = bytes.toString(Charsets.ISO_8859_1)
    val (outer, rootStart) = mimeEntity(raw, 0, raw.length) ?: return null
    val type = outer["content-type"] ?: return null
    if (!type.substringBefore(';').trim().equals("multipart/related", true)) return null
    return readMimeParts(raw, rootStart, raw.length, type, 0)
}

private fun readMimeParts(raw: String, start: Int, end: Int, type: String, depth: Int): String? {
    if (depth > 3) return null
    val params = mimeParameters(type)
    val boundary = params["boundary"]?.takeIf { it.length in 1..70 && it.all { c -> c.code in 32..126 } } ?: return null
    val delimiter = Regex("(?m)^--" + Regex.escape(boundary) + "(--)?[ \\t]*(?:\\r?\\n|\\z)")
    var mark = delimiter.find(raw, start) ?: return null
    val wanted = params["start"]?.trim()?.trim('<', '>')
    val alternative = type.substringBefore(';').trim().equals("multipart/alternative", true)
    repeat(256) {
        if (mark.range.first >= end || mark.groups[1] != null) return null
        val a = mark.range.last + 1
        val next = delimiter.find(raw, a) ?: return null
        if (next.range.first >= end && end != raw.length) return null
        val b = next.range.first
        val (fields, bodyStart) = mimeEntity(raw, a, b) ?: return null
        if ((wanted == null || fields["content-id"]?.trim()?.trim('<', '>') == wanted)) {
            val inner = fields["content-type"] ?: ""
            when (inner.substringBefore(';').trim().lowercase()) {
                "multipart/alternative", "multipart/related" -> return readMimeParts(raw, bodyStart, b, inner, depth + 1)
                "text/html", "application/xhtml+xml" -> {
                    val data = mimeBody(raw.substring(bodyStart, b).removeSuffix("\n").removeSuffix("\r"), fields["content-transfer-encoding"]) ?: return null
                    return readHtml(data, mimeParameters(inner)["charset"], requireMarkup = false)
                }
                else -> if (!alternative) return null
            }
        }
        mark = next
    }
    return null
}

private fun mimeBody(value: String, transfer: String?): ByteArray? { return when (transfer?.trim()?.lowercase()) {
    null, "7bit", "8bit", "binary" -> value.toByteArray(Charsets.ISO_8859_1)
    "base64" -> java.util.Base64.getDecoder().decode(value.filterNot { it in " \t\r\n" })
    "quoted-printable" -> {
        val out = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pos < value.length) {
            val ch = value[pos++]
            if (ch != '=') out.write(ch.code)
            else if (value.startsWith("\r\n", pos)) pos += 2
            else if (value.startsWith("\n", pos)) pos++
            else {
                val hi = value.getOrNull(pos)?.digitToIntOrNull(16) ?: return null
                val lo = value.getOrNull(pos + 1)?.digitToIntOrNull(16) ?: return null
                out.write(hi * 16 + lo)
                pos += 2
            }
        }
        out.toByteArray()
    }
    else -> null
}

}

private fun readWebArchive(bytes: ByteArray): String? {
    val keys = setOf("WebResourceMIMEType", "WebResourceData", "WebResourceTextEncodingName")
    val fields: Map<String, Any?> = if (bytes.take(8).toByteArray().toString(Charsets.US_ASCII) == "bplist00") {
        val plist = BinaryWebPlist(bytes)
        val top = plist.dictionary(plist.top)
        plist.dictionary(top["WebMainResource"] ?: return null).filterKeys { it in keys }.mapValues { (key, index) ->
            if (key == "WebResourceData") plist.data(index) else plist.string(index)
        }
    } else {
        // Apple's standard XML plist DOCTYPE declares known keys; strip only that exact public declaration, never load it.
        val xml = bytes.toString(Charsets.UTF_8).replaceFirst(
            """<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">""", "")
        val root = xmlRoot(xml.toByteArray())
        if (root.kind() != "plist") return null
        fun dictionary(node: Node): Map<String, Node> {
            require(node.kind() == "dict")
            val entries = node.nodes().filter { it.nodeType == Node.ELEMENT_NODE }.take(WEB_ITEMS).toList()
            require(entries.size % 2 == 0 && entries.size < WEB_ITEMS)
            return entries.chunked(2).associate { (k, v) -> require(k.kind() == "key"); k.textContent to v }
        }
        val dict = root.nodes().firstOrNull { it.kind() == "dict" } ?: return null
        val main = dictionary(dict)["WebMainResource"] ?: return null
        dictionary(main).filterKeys { it in keys }.mapValues { (key, node) ->
            if (key == "WebResourceData") {
                require(node.kind() == "data")
                java.util.Base64.getDecoder().decode(node.textContent.filterNot(Char::isWhitespace))
            } else {
                require(node.kind() == "string")
                node.textContent
            }
        }
    }
    if (fields["WebResourceMIMEType"] !in setOf("text/html", "application/xhtml+xml")) return null
    return readHtml(fields["WebResourceData"] as? ByteArray ?: return null, (fields["WebResourceTextEncodingName"] as? String)?.takeIf(String::isNotBlank), false)
}

private class BinaryWebPlist(private val bytes: ByteArray) {
    private val end = bytes.size - 32
    private val offsetSize = bytes[end + 6].toInt() and 255
    private val refSize = bytes[end + 7].toInt() and 255
    private val count = num(end + 8, 8)
    val top = num(end + 16, 8)
    private val table = num(end + 24, 8)
    init {
        require(end >= 8 && offsetSize in 1..8 && refSize in 1..8 && count in 1..65536)
        require(top < count && table >= 8 && table.toLong() + count.toLong() * offsetSize <= end)
    }

    private fun num(offset: Int, size: Int): Int {
        require(size in 1..8 && offset >= 0 && offset <= bytes.size - size)
        var value = 0L
        repeat(size) {
            value = (value shl 8) + (bytes[offset + it].toInt() and 255)
            require(value in 0..Int.MAX_VALUE.toLong())
        }
        return value.toInt()
    }

    private fun layout(index: Int, type: Int, stride: Int): Pair<Int, Int> {
        require(index in 0 until count)
        val offset = num(table + index * offsetSize, offsetSize)
        require(offset in 8 until table)
        val marker = bytes[offset].toInt() and 255
        require(marker ushr 4 == type)
        var body = offset + 1
        var size = marker and 15
        if (size == 15) {
            require(body < table)
            val integer = bytes[body++].toInt() and 255
            require(integer ushr 4 == 1 && integer and 15 in 0..3)
            val width = 1 shl (integer and 15)
            size = num(body, width)
            body += width
        }
        require(body.toLong() + size.toLong() * stride <= table)
        return body to size
    }

    fun dictionary(index: Int): Map<String, Int> {
        val (pos, size) = layout(index, 13, 2 * refSize)
        require(size <= WEB_ITEMS)
        return buildMap {
            repeat(size) { i ->
                val key = string(num(pos + i * refSize, refSize))
                val value = num(pos + (size + i) * refSize, refSize)
                require(value < count && put(key, value) == null)
            }
        }
    }

    fun string(index: Int): String {
        require(index in 0 until count)
        val offset = num(table + index * offsetSize, offsetSize)
        require(offset in 8 until table)
        val type = (bytes[offset].toInt() and 255) ushr 4
        val width = if (type == 6) 2 else 1
        require(type in 5..7)
        val (pos, size) = layout(index, type, width)
        require(size <= 8192)
        return String(bytes, pos, size * width, when (type) { 5 -> Charsets.US_ASCII; 6 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 })
    }

    fun data(index: Int): ByteArray {
        val (start, size) = layout(index, 4, 1)
        return bytes.copyOfRange(start, start + size)
    }
}

private fun ByteArray.ident(at: Int, name: String): Boolean =
    at >= 0 && at <= size - name.length && name.indices.all { (this[at + it].toInt() and 255) == name[it].code }

private fun ByteArray.uint(at: Int, width: Int, little: Boolean = false): Long {
    require(at >= 0 && at <= size - width && width in 1..8)
    var result = 0L
    repeat(width) {
        val i = if (little) width - 1 - it else it
        require(result <= Long.MAX_VALUE ushr 8)
        result = (result shl 8) or (this[at + i].toLong() and 255L)
    }
    return result
}

private fun readMobi(bytes: ByteArray, ext: String): String? {
    if (!bytes.ident(60, "BOOKMOBI")) return null
    val count = bytes.uint(76, 2).toInt()
    if (count !in 2..4096 || 78 + count * 8 > bytes.size) return null
    val offsets = (0 until count).map { bytes.uint(78 + it * 8, 4).toInt() } + bytes.size
    if (offsets.first() < 78 + count * 8 || offsets.zipWithNext().any { (a, b) -> a > b }) return null
    val h = offsets[0]
    val hEnd = offsets[1]
    if (hEnd - h < 40 || !bytes.ident(h + 16, "MOBI")) return null
    val compression = bytes.uint(h, 2).toInt()
    val textLength = bytes.uint(h + 4, 4)
    val records = bytes.uint(h + 8, 2).toInt()
    val recordSize = bytes.uint(h + 10, 2).toInt()
    if (compression !in 1..2 || textLength !in 1L..WEB_LIMIT.toLong() ||
        records !in 1 until count || recordSize !in 1..16384 || bytes.uint(h + 12, 2) != 0L) return null
    val headerSize = bytes.uint(h + 20, 4)
    val encoding = bytes.uint(h + 28, 4)
    val version = bytes.uint(h + 36, 4)
    if (headerSize !in 24..(hEnd - h - 16).toLong()) return null
    // KF8 text may be split among skeleton/div/flow indexes. Until reassembly exists,
    // never expose orphaned fragments in raw storage order.
    if (ext == "azw3" || version > 7 || version == 0L) return null
    val charset = when (encoding) { 65001L -> "UTF-8"; 1252L -> "windows-1252"; else -> return null }
    val flags = if (headerSize >= 0xe4) bytes.uint(h + 0xf2, 2).toInt() else 0
    val out = java.io.ByteArrayOutputStream(minOf(textLength.toInt(), 64 * 1024))
    for (i in 1..records) {
        val start = offsets[i]
        var stop = offsets[i + 1]
        var extras = flags ushr 1
        while (extras != 0) {
            if (extras and 1 != 0) {
                var pos = stop
                var size = 0
                var done = false
                for (shift in 0..21 step 7) {
                    if (pos <= start) return null
                    val b = bytes[--pos].toInt() and 255
                    size = size or ((b and 127) shl shift)
                    if (b and 128 != 0) { done = true; break }
                }
                if (!done || size < stop - pos || size > stop - start) return null
                stop -= size
            }
            extras = extras ushr 1
        }
        if (flags and 1 != 0) {
            if (stop <= start) return null
            stop -= (bytes[stop - 1].toInt() and 3) + 1
        }
        if (stop < start) return null
        val record = if (compression == 1) {
            if (stop - start > recordSize) return null
            bytes.copyOfRange(start, stop)
        } else palmDocRecord(bytes, start, stop, recordSize) ?: return null
        if (out.size().toLong() + record.size > textLength + recordSize) return null
        out.write(record)
    }
    if (out.size() < textLength) return null
    return readHtml(out.toByteArray().copyOf(textLength.toInt()), charset, false)
}

private fun palmDocRecord(bytes: ByteArray, start: Int, end: Int, recordSize: Int): ByteArray? {
    val out = ByteArray(recordSize)
    var pos = start
    var n = 0
    while (pos < end) {
        val item = bytes[pos++].toInt() and 255
        when (item) {
            in 1..8 -> {
                if (pos > end - item || n > out.size - item) return null
                bytes.copyInto(out, n, pos, pos + item)
                pos += item
                n += item
            }
            in 0x80..0xBF -> {
                if (pos >= end) return null
                val pair = (item shl 8) or (bytes[pos++].toInt() and 255)
                val delta = (pair ushr 3) and 0x7FF
                val repeat = (pair and 7) + 3
                if (delta !in 1..n || n > out.size - repeat) return null
                repeat(repeat) { out[n] = out[n - delta]; n++ }
            }
            in 0xC0..0xFF -> {
                if (n > out.size - 2) return null
                out[n++] = 32
                out[n++] = (item xor 0x80).toByte()
            }
            else -> {
                if (n >= out.size) return null
                out[n++] = item.toByte()
            }
        }
    }
    return out.copyOf(n)
}

private fun readDjvuText(bytes: ByteArray): String? {
    if (!bytes.ident(0, "AT&TFORM")) return null
    val topSize = bytes.uint(8, 4)
    if (topSize !in 4L..(bytes.size - 12).toLong()) return null
    val out = StringBuilder()
    var found = 0
    fun scan(start: Int, end: Int, pages: Boolean): Boolean {
        var chunk = start
        var seen = 0
        while (chunk <= end - 8) {
            if (++seen > WEB_ITEMS * 4) return false
            val size = bytes.uint(chunk + 4, 4)
            val body = chunk + 8
            if (size > end - body) return false
            val stop = body + size.toInt()
            if (pages && bytes.ident(chunk, "FORM") && size >= 4 && bytes.ident(body, "DJVU")) {
                if (++found > WEB_ITEMS || !scan(body + 4, stop, false)) return false
            } else if (!pages && bytes.ident(chunk, "TXTa") && size >= 3) {
                val len = bytes.uint(body, 3).toInt()
                if (len > stop - body - 3 || out.length + len + 1 > WEB_OUTPUT) return false
                val page = String(bytes, body + 3, len, Charsets.UTF_8)
                for (c in page) when (c) {
                    '\u0000' -> Unit
                    '\u000b', '\u000c', '\u001d', '\u001e' -> out.append('\n')
                    '\u001f' -> out.append(' ')
                    else -> out.append(c)
                }
                out.append('\n')
            }
            chunk = stop + (size and 1L).toInt()
        }
        return chunk in end..end + 1
    }
    val pages = bytes.ident(12, "DJVM")
    if (!pages && !bytes.ident(12, "DJVU")) return null
    if (pages) return null // DIRM/BZZ is required for a trustworthy bundled logical reading order.
    return if (scan(16, 12 + topSize.toInt(), false)) cleanWebText(out.toString()) else null
}

// ITSF / ITSP parameter ranges and PMGL entry framing follow the CHMLib format reader.
// Section 0 is stored; LZX section 1 is deliberately not treated as plaintext.
private fun readUncompressedChm(bytes: ByteArray): String? {
    if (!bytes.ident(0, "ITSF")) return null
    fun le(pos: Int, width: Int = 4) = bytes.uint(pos, width, true)
    val version = le(4)
    val header = le(8)
    if (version !in 2L..3L || header < if (version == 3L) 0x60 else 0x58) return null
    val directory = le(0x48, 8)
    val size = le(0x50, 8)
    if (directory < header || directory > bytes.size || size !in 0x54L..(bytes.size - directory)) return null
    val dir = directory.toInt()
    val data = if (version == 3L) le(0x58, 8) else directory + size
    if (data !in directory + size..bytes.size.toLong() || !bytes.ident(dir, "ITSP") || le(dir + 4) != 1L) return null
    val dirHead = le(dir + 8)
    val block = le(dir + 16)
    val first = le(dir + 0x20)
    if (dirHead !in 0x54L..size || block !in 64L..65536L || first >= (size - dirHead) / block) return null
    val entries = linkedMapOf<String, Pair<Int, Int>>()
    val visited = hashSetOf<Long>()
    var current = first
    while (current != 0xffffffffL) {
        if (current >= (size - dirHead) / block || !visited.add(current) || visited.size > WEB_ITEMS) return null
        val p = (directory + dirHead + current * block).toInt()
        if (!bytes.ident(p, "PMGL")) return null
        val free = le(p + 4)
        if (free !in 2L..(block - 20)) return null
        val end = (p + block - free).toInt()
        var q = p + 20
        fun number(): Long {
            var n = 0L
            repeat(8) {
                require(q < end)
                val b = bytes[q++].toInt() and 255
                n = (n shl 7) or (b and 127).toLong()
                if (b < 128) return n
            }
            error("invalid CHM encoded integer")
        }
        while (q < end) {
            val length = number()
            if (length !in 1L..minOf(end - q, 1024).toLong()) return null
            val name = String(bytes, q, length.toInt(), Charsets.UTF_8)
            q += length.toInt()
            val section = number()
            val offset = number()
            val lengthBytes = number()
            if (section == 0L && name.startsWith('/') &&
                name.substringAfterLast('.').lowercase() in setOf("htm", "html", "xhtml", "hhc") &&
                offset <= bytes.size - data && lengthBytes in 1L..bytes.size - data - offset
            ) {
                if (entries.size >= WEB_ITEMS || entries.put(name.lowercase(), (data + offset).toInt() to lengthBytes.toInt()) != null) return null
            }
        }
        current = le(p + 16)
    }
    fun read(position: Pair<Int, Int>): ByteArray = bytes.copyOfRange(position.first, position.first + position.second)
    val contents = entries.entries.firstOrNull { it.key.endsWith(".hhc") }
    val links = contents?.let { (path, region) ->
        val base = path.drop(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        Jsoup.parse(ByteArrayInputStream(read(region)), null, "").select("object[type=\"text/sitemap\"] > param[name=Local]")
            .asSequence().take(WEB_ITEMS).mapNotNull { archiveHref(base, it.attr("value")) }.map { "/${it.lowercase()}" }.distinct().toList()
    }.orEmpty()
    val chosen = if (links.isNotEmpty()) links else entries.keys.filterNot { it.endsWith(".hhc") }
    val out = StringBuilder()
    var bytesLeft = WEB_LIMIT
    for (name in chosen) {
        val region = entries[name] ?: continue
        if (region.second > bytesLeft) return null
        bytesLeft -= region.second
        val html = readHtml(read(region), requireMarkup = false) ?: continue
        if (out.length + html.length + 1 > WEB_OUTPUT) return null
        out.append(html).append('\n')
    }
    return out.toString().takeIf(String::isNotBlank)
}
