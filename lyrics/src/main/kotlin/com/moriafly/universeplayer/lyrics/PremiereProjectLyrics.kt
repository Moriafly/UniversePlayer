package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.zip.GZIPInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MaxXml = 16 * 1024 * 1024
private const val MaxText = 512 * 1024
private const val TicksPerMillisecond = 254_016_000L

/** Premiere's native (optionally gzip-compressed) project, one referenced native caption track. */
fun decodePremiereProjectLyricSource(bytes: ByteArray): String? =
    karaokeImportSource(readPremiereProjectLyrics(bytes))

internal fun readPremiereProjectLyrics(bytes: ByteArray): List<LyricLine> {
    if (bytes.size !in 12..MaxXml) return emptyList()
    val root = try {
        val raw = if (bytes[0] == 31.toByte() && bytes[1] == 139.toByte()) {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (out.size() + count > MaxXml) return emptyList()
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
        } else bytes
        if (raw.size > MaxXml) return emptyList()
        val xml = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString().removePrefix("\uFEFF")
        if ("<!DOCTYPE" in xml || "<!ENTITY" in xml || '\u0000' in xml) return emptyList()
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setExpandEntityReferences(false)
        }.newDocumentBuilder().apply {
            setErrorHandler(DefaultHandler())
            setEntityResolver { _, _ -> throw SAXException("External project XML not allowed") }
        }.parse(InputSource(StringReader(xml))).documentElement
    } catch (_: Exception) {
        return emptyList()
    } ?: return emptyList()
    if (root.tagName != "PremiereData") return emptyList()
    val top = root.ppChildren().take(50_001).toList()
    if (top.size > 50_000) return emptyList()
    val ids = top.filter { it.hasAttribute("ObjectID") }.associateBy { it.getAttribute("ObjectID") }
    val uuids = top.filter { it.hasAttribute("ObjectUID") }.associateBy { it.getAttribute("ObjectUID") }
    fun resolve(ref: Element): Element? = ids[ref.getAttribute("ObjectRef")] ?: uuids[ref.getAttribute("ObjectURef")]
    val payloads = hashMapOf<String, String>()
    val blocks = root.getElementsByTagName("FormattedTextData")
    if (blocks.length > 50_000) return emptyList()
    for (i in 0 until blocks.length) {
        val block = blocks.item(i) as? Element ?: continue
        val hash = block.getAttribute("BinaryHash")
        val text = block.ppText()
        if (hash.length in 1..128 && text.length in 1..262_144) payloads.putIfAbsent(hash, text)
    }
    fun time(element: Element?, name: String): Long? = element?.ppChild(name)?.ppText()
        ?.toLongOrNull()?.takeIf { it >= 0 }?.div(TicksPerMillisecond)
    val dataGroups = top.asSequence().filter { it.tagName == "Sequence" }.flatMap { sequence ->
        sequence.ppChild("TrackGroups")?.ppChildren() ?: emptySequence()
    }.mapNotNull { entry ->
        entry.ppChild("Second")?.let(::resolve)?.takeIf { it.tagName == "DataTrackGroup" }
    }.distinct()
    for (group in dataGroups) {
        val tracks = group.ppPath("TrackGroup", "Tracks") ?: continue
        for (ref in tracks.ppChildren().filter { it.tagName == "Track" }) {
            val track = resolve(ref)?.takeIf { it.tagName == "CaptionDataClipTrack" } ?: continue
            val trackItems = track.ppPath("DataClipTrack", "ClipTrack", "ClipItems", "TrackItems") ?: continue
            val out = ArrayList<LyricLine>()
            var chars = 0
            var seen = 0
            for (itemRef in trackItems.ppChildren().filter { it.tagName == "TrackItem" }) {
                if (++seen > 10_000) return emptyList()
                val item = resolve(itemRef)?.takeIf { it.tagName == "CaptionDataClipTrackItem" } ?: continue
                val range = item.ppPath("DataClipTrackItem", "ClipTrackItem", "TrackItem")
                val start = time(range, "Start") ?: continue
                val finish = time(range, "End") ?: continue
                if (finish <= start) continue
                val segments = item.ppChild("BlockVector")?.ppChildren()
                    ?.filter { it.tagName == "BlockVectorItem" }?.take(64) ?: continue
                val lines = segments.mapNotNull { blockRef ->
                    val data = resolve(blockRef)?.ppChild("FormattedTextData") ?: return@mapNotNull null
                    val b64 = data.ppText().ifBlank { payloads[data.getAttribute("BinaryHash")] ?: "" }
                    if (b64.length !in 1..262_144) return@mapNotNull null
                    val encoded = try { Base64.getMimeDecoder().decode(b64) } catch (_: IllegalArgumentException) { return@mapNotNull null }
                    premiereFormattedText(encoded)
                }.joinToString("\n").trim()
                if (lines.isEmpty()) continue
                chars += lines.length
                if (chars > MaxText) return emptyList()
                out += LyricLine(start, lines, endMillis = finish)
            }
            if (out.isNotEmpty()) return out.sortedBy(LyricLine::timeMillis)
        }
    }
    return emptyList()
}

private fun Element.ppChildren(): Sequence<Element> = sequence {
    var node = firstChild
    while (node != null) {
        if (node is Element) yield(node)
        node = node.nextSibling
    }
}

private fun Element.ppText(): String = buildString {
    var node = firstChild
    while (node != null) {
        if (node.nodeType == 3.toShort() || node.nodeType == 4.toShort()) {
            append(node.nodeValue)
            if (length > 262_144) return ""
        }
        node = node.nextSibling
    }
}.trim()

private fun Element.ppChild(name: String): Element? = ppChildren().firstOrNull { it.tagName == name }
private fun Element.ppPath(vararg names: String): Element? = names.fold(this as Element?) { node, name -> node?.ppChild(name) }

private fun premiereFormattedText(bytes: ByteArray): String? {
    if (bytes.size !in 16..196_608) return null
    val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    if (b.getInt(8) != 0x11223344) return null
    fun int(at: Int): Int? = at.takeIf { it in 12..bytes.size - 4 }?.let(b::getInt)
    fun short(at: Int): Int? = at.takeIf { it in 12..bytes.size - 2 }?.let { b.getShort(it).toInt() and 65535 }
    fun reference(at: Int): Int? {
        val offset = int(at) ?: return null
        return if (offset in 4..bytes.size - at - 4) at + offset else null
    }
    fun slotZero(table: Int): Int? {
        val distance = int(table) ?: return null
        val vtable = table.toLong() - distance
        if (distance == 0 || vtable !in 12L..(bytes.size - 6L)) return null
        val v = vtable.toInt()
        val vsize = short(v) ?: return null
        val size = short(v + 2) ?: return null
        val field = short(v + 4) ?: return null
        return (table + field).takeIf { vsize in 6..bytes.size - v && size in 4..bytes.size - table && field in 4..size - 4 }
    }
    val root = reference(12) ?: return null
    val document = reference(slotZero(root) ?: return null) ?: return null
    val vector = reference(slotZero(document) ?: return null) ?: return null
    val count = int(vector) ?: return null
    if (count !in 1..256 || count > (bytes.size - vector - 4) / 4) return null
    val text = StringBuilder()
    for (index in 0 until count) {
        val run = reference(vector + 4 + 4 * index) ?: return null
        val string = reference(slotZero(run) ?: return null) ?: return null
        val length = int(string) ?: return null
        if (length !in 0..(bytes.size - string - 5) || length > 16_384 || bytes[string + 4 + length] != 0.toByte()) return null
        val fragment = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, string + 4, length)).toString() }
            catch (_: java.nio.charset.CharacterCodingException) { return null }
        if (fragment.any { it.isISOControl() && it !in "\r\n\t" }) return null
        text.append(fragment)
        if (text.length > 16_384) return null
    }
    return text.toString().replace("\r\n", "\n").replace('\r', '\n')
}
