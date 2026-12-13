package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource
import org.xml.sax.SAXException

// Adobe Photoshop File Formats Specification: layer and mask records, TySh, descriptors.
// https://www.adobe.com/devnet-apps/photoshop/fileformatashtml/
// GIMP XCF layer, property and parasite specifications:
// https://developer.gimp.org/core/standards/xcf/
internal fun decodeRasterDesignLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 14..67_108_864) return null
    return try {
        val texts = when (extension.removePrefix(".").lowercase()) {
            "psd", "psb" -> psdTextLayers(bytes, extension.removePrefix(".").equals("psb", true))
            "xcf" -> xcfTextLayers(bytes)
            else -> return null
        }
        var total = 0
        val visible = ArrayList<String>()
        for (text in texts) {
            val value = text.replace("\r\n", "\n").replace('\r', '\n').trim('\u0000', '\uFEFF', '\n', ' ', '\t')
            if (value.isBlank() || '\u0000' in value) continue
            total += value.length + 1
            if (total > 1_048_576) return null
            visible.add(value)
        }
        visible.joinToString("\n").takeIf { it.isNotBlank() }
    } catch (_: InvalidRasterDesign) {
        null
    }
}

private class InvalidRasterDesign : RuntimeException()
private fun insist(check: Boolean) { if (!check) throw InvalidRasterDesign() }

private class RasterCursor(val data: ByteArray, var pos: Int = 0, val end: Int = data.size) {
    val remaining: Int get() = end - pos
    fun u8(): Int { insist(remaining >= 1); return data[pos++].toInt() and 255 }
    fun u16(): Int = (u8() shl 8) or u8()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun u64(): Long = (u32() shl 32) or u32()
    fun skip(length: Int) { insist(length >= 0 && length <= remaining); pos += length }
    fun length(wide: Boolean = false): Int {
        val n = if (wide) u64() else u32()
        insist(n in 0..remaining.toLong())
        return n.toInt()
    }
    fun chunk(length: Int): RasterCursor {
        val start = pos
        skip(length)
        return RasterCursor(data, start, pos)
    }
    fun ascii(length: Int): String = text(length, Charsets.ISO_8859_1)
    fun text(length: Int, encoding: java.nio.charset.Charset): String {
        val start = pos
        skip(length)
        return String(data, start, length, encoding)
    }
    fun nextFour(): String? = if (remaining < 4) null else String(data, pos, 4, Charsets.US_ASCII)
    fun unicode(maxChars: Int = 524_288): String {
        val chars = u32()
        insist(chars <= maxChars && chars * 2 <= remaining)
        return text((chars * 2).toInt(), Charsets.UTF_16BE).trimEnd('\u0000')
    }
}

private fun psdTextLayers(bytes: ByteArray, large: Boolean): List<String> {
    val file = RasterCursor(bytes)
    if (file.ascii(4) != "8BPS" || file.u16() != (if (large) 2 else 1)) return emptyList()
    file.skip(20)
    repeat(2) { file.skip(file.length()) } // Color mode data and image resources.
    val layerSection = file.chunk(file.length(large))
    if (layerSection.remaining == 0) return emptyList()
    val primary = layerSection.chunk(layerSection.length(large))
    val text = ArrayList<String>()
    if (primary.remaining > 0) text.addAll(readPsdLayerInfo(primary, large))
    if (text.isNotEmpty() || layerSection.remaining < 4) return text
    layerSection.skip(layerSection.length()) // Global layer mask info.
    // 16-/32-bpc PSD may put layer records in Lr16/Lr32 instead of the primary layer info.
    for (block in psdTaggedBlocks(layerSection, large)) {
        if (block.first in listOf("Layr", "Lr16", "Lr32")) {
            text.addAll(readPsdLayerInfo(block.second, large))
            if (text.isNotEmpty()) break
        }
    }
    return text
}

private fun boundedLayerAdd(text: MutableList<String>, value: String, current: Int): Int {
    val total = current + value.length
    insist(total <= 1_048_576)
    text.add(value)
    return total
}

private fun readPsdLayerInfo(info: RasterCursor, large: Boolean): List<String> {
    val count = kotlin.math.abs(info.u16().toShort().toInt())
    insist(count <= 4096)
    val layers = ArrayList<String>()
    var total = 0
    repeat(count) {
        info.skip(16) // bounding rectangle
        val channels = info.u16()
        insist(channels <= 64)
        info.skip(channels * (if (large) 10 else 6) + 12) // channel descriptors, blend/flags metadata
        val extra = info.chunk(info.length())
        extra.skip(extra.length()) // mask
        extra.skip(extra.length()) // blending ranges
        val nameBytes = extra.u8()
        extra.skip(nameBytes)
        extra.skip((4 - (1 + nameBytes) % 4) % 4)
        var layerText: String? = null
        for ((key, block) in psdTaggedBlocks(extra, large)) {
            if (key != "TySh") continue
            val candidate = readPsdTypeTool(block)
            if (!candidate.isNullOrBlank()) layerText = candidate
        }
        layerText?.let { total = boundedLayerAdd(layers, it, total) }
    }
    return layers
}

private val psbWideKeys = setOf(
    "LMsk", "Lr16", "Lr32", "Layr", "Mt16", "Mt32", "Mtrn", "Alph", "FMsk", "lnk2", "FEid", "FXid", "PxSD",
)

private fun psdTaggedBlocks(cursor: RasterCursor, large: Boolean): Sequence<Pair<String, RasterCursor>> = sequence {
    var count = 0
    while (cursor.remaining >= 12) {
        insist(++count <= 16_384)
        val sig = cursor.nextFour()
        if (sig != "8BIM" && sig != "8B64") break
        cursor.skip(4)
        val key = cursor.ascii(4)
        val length = if (sig == "8B64" || large && key in psbWideKeys) cursor.u64() else cursor.u32()
        insist(length in 0..cursor.remaining.toLong())
        val child = cursor.chunk(length.toInt())
        yield(key to child)
        // Some writers pad to 2, some group blocks to 4, and some include padding in length.
        repeat(3) {
            if (cursor.remaining > 0 && cursor.data[cursor.pos] == 0.toByte()) cursor.skip(1)
        }
    }
}

private fun readPsdTypeTool(cursor: RasterCursor): String? {
    if (cursor.u16() != 1) return null
    cursor.skip(48) // Affine transform (six doubles).
    if (cursor.u16() != 50 || cursor.u32() != 16L) return null
    var fallback: String? = null
    return try {
        cursor.psdClass()
        val items = cursor.u32()
        insist(items <= 4096)
        repeat(items.toInt()) {
            val key = cursor.psdId()
            val type = cursor.ascii(4)
            if (key == "Txt " && type == "TEXT") {
                val value = cursor.unicode()
                if (value.isNotBlank()) return value
            } else if (key == "EngineData" && type == "tdta") {
                val engine = cursor.chunk(cursor.length())
                if (engine.remaining <= 524_288) fallback = engineText(engine)
            } else {
                cursor.skipPsdValue(type, 0)
            }
        }
        fallback
    } catch (_: InvalidRasterDesign) {
        fallback
    }
}

private fun RasterCursor.psdId(): String {
    val n = u32()
    insist(n <= 256)
    return ascii(if (n == 0L) 4 else n.toInt())
}
private fun RasterCursor.psdClass() {
    val c = u32()
    insist(c <= 4096)
    skip(c.toInt() * 2)
    psdId()
}
private fun RasterCursor.skipPsdValue(type: String, depth: Int) {
    insist(depth < 16)
    when (type) {
        "Objc", "GlbO" -> {
            psdClass()
            val count = u32()
            insist(count <= 4096)
            repeat(count.toInt()) { psdId(); skipPsdValue(ascii(4), depth + 1) }
        }
        "VlLs" -> {
            val count = u32()
            insist(count <= 8192)
            repeat(count.toInt()) { skipPsdValue(ascii(4), depth + 1) }
        }
        "doub", "comp" -> skip(8)
        "UntF" -> skip(12)
        "UnFl" -> skip(8)
        "long" -> skip(4)
        "bool" -> skip(1)
        "TEXT" -> { val chars = u32(); insist(chars <= 524_288); skip(chars.toInt() * 2) }
        "enum" -> { psdId(); psdId() }
        "type", "GlbC", "Clss" -> psdClass()
        "tdta", "alis", "Pth " -> skip(length())
        else -> throw InvalidRasterDesign()
    }
}

private fun engineText(engine: RasterCursor): String? {
    // EngineData is PostScript-like; only decode the UTF-16 literal on the text key.
    while (engine.remaining >= 8) {
        val same = engine.data[engine.pos] == '/'.code.toByte() &&
            String(engine.data, engine.pos, 5, Charsets.US_ASCII) == "/Text"
        engine.skip(if (same) 5 else 1)
        if (!same) continue
        while (engine.remaining > 0 && (engine.data[engine.pos].toInt() and 255) in listOf(9, 10, 13, 32)) engine.skip(1)
        if (engine.remaining < 3 || engine.u8() != '('.code) continue
        val payload = ByteArrayOutputStream()
        var escaped = false
        while (engine.remaining > 0) {
            val b = engine.u8()
            if (!escaped && b == ')'.code) break
            if (!escaped && b == '\\'.code) { escaped = true; continue }
            payload.write(b)
            escaped = false
        }
        val data = payload.toByteArray()
        if (data.size < 2 || data.size % 2 != 0) continue
        val big = data[0] == 0xfe.toByte() && data[1] == 0xff.toByte()
        val little = data[0] == 0xff.toByte() && data[1] == 0xfe.toByte()
        if (big || little) return String(data, 2, data.size - 2, if (big) Charsets.UTF_16BE else Charsets.UTF_16LE)
    }
    return null
}

private fun RasterCursor.xcfString(max: Int): String {
    val length = length()
    insist(length <= max)
    if (length == 0) return ""
    val read = text(length, Charsets.UTF_8)
    insist(read.endsWith('\u0000'))
    return read.dropLast(1)
}

private fun RasterCursor.xcfProperties(imageVersion: Int? = null, read: (Long, RasterCursor) -> Unit) {
    repeat(8192) {
        val type = u32()
        val length = length()
        if (type == 0L) {
            insist(length == 0)
            return
        }
        // Some GIMP writers declared n+4 rather than 3*n+4. Version 0
        // actually stored one byte per palette index; later versions store RGB.
        if (type == 1L && imageVersion != null) {
            val colors = u32()
            insist(colors <= 256)
            skip(colors.toInt() * if (imageVersion == 0) 1 else 3)
        } else {
            read(type, chunk(length))
        }
    }
    throw InvalidRasterDesign()
}

private fun xcfTextLayers(bytes: ByteArray): List<String> {
    val file = RasterCursor(bytes)
    if (file.ascii(9) != "gimp xcf ") return emptyList()
    val versionTag = file.ascii(4)
    if (file.u8() != 0) return emptyList()
    val version = if (versionTag == "file") 0 else {
        if (!versionTag.startsWith('v')) return emptyList()
        versionTag.substring(1).toIntOrNull() ?: return emptyList()
    }
    if (version !in 0..27) return emptyList()
    file.skip(12 + if (version >= 4) 4 else 0)
    file.xcfProperties(imageVersion = version) { _, _ -> }
    val pointers = ArrayList<Int>()
    val seen = HashSet<Long>()
    while (true) {
        val at = if (version >= 11) file.u64() else file.u32()
        if (at == 0L) break
        insist(at in 0L until file.end && pointers.size < 4096 && seen.add(at))
        pointers.add(at.toInt())
    }
    val minLayer = file.pos + if (version >= 11) 8 else 4 // at least the channel terminator follows.
    val text = ArrayList<String>()
    val ordered = pointers.sorted()
    var total = 0
    for (at in pointers) {
        insist(at >= minLayer)
        val layer = RasterCursor(bytes, at, ordered.getOrElse(ordered.binarySearch(at) + 1) { bytes.size })
        layer.skip(12) // layer size and color mode
        layer.xcfString(65_536) // layer name is not a lyric.
        var data: String? = null
        layer.xcfProperties { type, payload ->
            if (type == 21L) {
                var count = 0
                while (payload.remaining > 0) {
                    insist(++count <= 8192)
                    val name = payload.xcfString(16_384)
                    payload.skip(4) // flags
                    val size = payload.length()
                    if (name == "gimp-text-layer" && size <= 524_288) {
                        // If GIMP wrote a duplicate parasite, the final value wins.
                        data = xcfTextParasite(payload.text(size, Charsets.UTF_8).trimEnd('\u0000'))
                    } else payload.skip(size)
                }
            }
        }
        data?.let { total = boundedLayerAdd(text, it, total) }
    }
    return text
}

private class GimpConfig(private val source: String) {
    var pos = 0
    fun gap() {
        while (pos < source.length) when {
            source[pos].isWhitespace() -> pos++
            source[pos] == '#' -> while (pos < source.length && source[pos] != '\n') pos++
            else -> return
        }
    }
    fun word(): String {
        val at = pos
        while (pos < source.length && (source[pos].isLetterOrDigit() || source[pos] in "_-")) pos++
        return source.substring(at, pos)
    }
    fun quoted(): String {
        insist(pos < source.length && source[pos++] == '"')
        // GIMP uses C scanner escapes, with octal sequences representing UTF-8 bytes.
        val out = ByteArrayOutputStream()
        val part = StringBuilder()
        fun flush() {
            out.write(part.toString().encodeToByteArray())
            part.clear()
        }
        while (pos < source.length) {
            val c = source[pos++]
            if (c == '"') {
                flush()
                return String(out.toByteArray(), Charsets.UTF_8)
            }
            if (c != '\\') { part.append(c); continue }
            insist(pos < source.length)
            val esc = source[pos++]
            when (esc) {
                'n' -> part.append('\n')
                'r' -> part.append('\r')
                't' -> part.append('\t')
                'b' -> part.append('\b')
                'f' -> part.append('\u000c')
                in '0'..'7' -> {
                    var octal = esc - '0'
                    repeat(2) {
                        if (pos < source.length && source[pos] in '0'..'7') {
                            octal = octal * 8 + (source[pos++] - '0')
                        }
                    }
                    flush()
                    out.write(octal)
                }
                else -> part.append(esc)
            }
        }
        throw InvalidRasterDesign()
    }

    fun skipQuoted() {
        insist(pos < source.length && source[pos++] == '"')
        while (pos < source.length) {
            val c = source[pos++]
            if (c == '"') return
            if (c == '\\') { insist(pos < source.length); pos++ }
        }
        throw InvalidRasterDesign()
    }

    fun discardTail() {
        var depth = 1
        while (pos < source.length) {
            gap()
            if (pos == source.length) break
            when (source[pos]) {
                '(' -> { insist(++depth <= 64); pos++ }
                ')' -> { pos++; if (--depth == 0) return }
                '"' -> skipQuoted()
                else -> pos++
            }
        }
        throw InvalidRasterDesign()
    }
}

private fun xcfTextParasite(source: String): String? {
    val config = GimpConfig(source)
    var plain: String? = null
    var styled: String? = null
    while (true) {
        config.gap()
        if (config.pos == source.length) break
        insist(source[config.pos++] == '(')
        config.gap()
        val key = config.word()
        config.gap()
        if ((key == "text" || key == "markup") && config.pos < source.length && source[config.pos] == '"') {
            val value = config.quoted()
            if (key == "text") plain = value else styled = value
        }
        config.discardTail()
    }
    return styled?.let(::gimpPlainMarkup)?.takeIf { it.isNotBlank() } ?: plain
}

private fun gimpPlainMarkup(markup: String): String? {
    if ("<!DOCTYPE" in markup || "<!ENTITY" in markup || '\u0000' in markup) return null
    return try {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; setExpandEntityReferences(false) }
        val parser = factory.newDocumentBuilder()
        parser.setEntityResolver { _, _ -> throw SAXException("External markup resources are not allowed") }
        parser.setErrorHandler(org.xml.sax.helpers.DefaultHandler())
        val node = parser.parse(InputSource(StringReader("<gimp-text>" + markup + "</gimp-text>"))).documentElement
        val out = StringBuilder()
        val pending = ArrayDeque<org.w3c.dom.Node>()
        pending.add(node)
        var count = 0
        while (pending.isNotEmpty()) {
            if (++count > 100_000) return null
            val child = pending.removeLast()
            if (child.nodeType == org.w3c.dom.Node.TEXT_NODE || child.nodeType == org.w3c.dom.Node.CDATA_SECTION_NODE) {
                out.append(child.nodeValue)
            } else if (child.nodeType == org.w3c.dom.Node.ELEMENT_NODE) {
                if (child.localName == "br") out.append('\n')
                var sibling = child.lastChild
                while (sibling != null) {
                    pending.add(sibling)
                    sibling = sibling.previousSibling
                }
            }
        }
        out.toString()
    } catch (_: RuntimeException) {
        null
    } catch (_: SAXException) {
        null
    } catch (_: java.io.IOException) {
        null
    } catch (_: javax.xml.parsers.ParserConfigurationException) {
        null
    }
}
