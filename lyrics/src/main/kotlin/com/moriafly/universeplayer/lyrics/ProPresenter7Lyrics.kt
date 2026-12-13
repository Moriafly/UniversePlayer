package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val MAX_PP7 = 32 * 1024 * 1024
private const val MAX_PP7_DOCUMENT = 2 * 1024 * 1024
private const val MAX_PP7_TEXT = 256 * 1024

/** ProPresenter 7 archive's embedded-only presentations. No playback actions are executed. */
fun decodeProPresenter7LyricSource(bytes: ByteArray, extension: String): String? = try {
    if (bytes.size !in 4..MAX_PP7) null else when (extension.lowercase().removePrefix(".")) {
        "pro" -> parseProPresentation(bytes)
        "probundle", "proplaylist" -> readProPackage(bytes, extension.endsWith("playlist", true))
        else -> null
    }
} catch (_: IllegalArgumentException) { null } catch (_: DataFormatException) { null }

private fun ByteArray.ppLe(at: Int, count: Int): Long {
    require(at >= 0 && count in 1..8 && at <= size - count)
    var out = 0L
    for (i in count - 1 downTo 0) out = (out shl 8) or (this[at + i].toLong() and 255)
    return out
}

private fun ByteArray.ppUtf(start: Int, end: Int): String? = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this, start, end - start)).toString()
} catch (_: java.nio.charset.CharacterCodingException) { null }

private fun readProPackage(bytes: ByteArray, playlist: Boolean): String? {
    val documents = linkedMapOf<String, String>()
    var data: ByteArray? = null
    var pos = 0
    var entries = 0
    var totalInflated = 0
    var outputChars = 0
    while (pos <= bytes.size - 4 && bytes.ppLe(pos, 4) == 0x04034B50L) {
        require(++entries <= 512 && pos <= bytes.size - 30)
        val flags = bytes.ppLe(pos + 6, 2).toInt()
        val method = bytes.ppLe(pos + 8, 2).toInt()
        val crc = bytes.ppLe(pos + 14, 4)
        var compressed = bytes.ppLe(pos + 18, 4)
        var inflated = bytes.ppLe(pos + 22, 4)
        val nameLen = bytes.ppLe(pos + 26, 2).toInt()
        val extraLen = bytes.ppLe(pos + 28, 2).toInt()
        val extra = pos + 30 + nameLen
        val body = extra + extraLen
        require(nameLen in 1..1024 && body <= bytes.size && flags and 0x0009 == 0)
        val name = bytes.ppUtf(pos + 30, extra) ?: return null
        if (compressed == 0xFFFFFFFFL || inflated == 0xFFFFFFFFL) {
            var at = extra
            var found = false
            while (at + 4 <= body) {
                val tag = bytes.ppLe(at, 2)
                val len = bytes.ppLe(at + 2, 2).toInt()
                at += 4
                require(len <= body - at)
                if (tag == 1L) {
                    var loc = at
                    if (inflated == 0xFFFFFFFFL) { require(loc + 8 <= at + len); inflated = bytes.ppLe(loc, 8); loc += 8 }
                    if (compressed == 0xFFFFFFFFL) { require(loc + 8 <= at + len); compressed = bytes.ppLe(loc, 8) }
                    found = true
                    break
                }
                at += len
            }
            require(found)
        }
        require(compressed in 0..(bytes.size - body).toLong())
        val next = body + compressed.toInt()
        val safeName = !name.contains('/') && !name.contains('\\') && '\u0000' !in name
        if (safeName && (name.endsWith(".pro", true) || (playlist && name == "data"))) {
            require(inflated in 1..MAX_PP7_DOCUMENT.toLong() && method in setOf(0, 8))
            totalInflated += inflated.toInt()
            require(totalInflated <= 4 * MAX_PP7_DOCUMENT)
            val payload = if (method == 0) {
                require(inflated == compressed)
                bytes.copyOfRange(body, next)
            } else {
                val unpack = Inflater(true)
                try {
                    unpack.setInput(bytes, body, compressed.toInt())
                    val output = ByteArray(inflated.toInt())
                    var written = 0
                    while (!unpack.finished() && written < output.size) {
                        val got = unpack.inflate(output, written, output.size - written)
                        require(got > 0)
                        written += got
                    }
                    require(unpack.finished() && unpack.remaining == 0 && written == output.size)
                    output
                } finally {
                    unpack.end()
                }
            }
            require(CRC32().apply { update(payload) }.value == crc)
            if (name == "data") {
                require(data == null)
                data = payload
            } else {
                val text = parseProPresentation(payload)
                if (text != null) {
                    require(documents.put(name, text) == null)
                    outputChars += text.length
                    require(outputChars <= MAX_PP7_TEXT)
                }
            }
        }
        pos = next
    }
    if (entries == 0 || documents.isEmpty()) return null
    val manifest = data?.let { PpProto(it, 0, it.size) }
    val order = if (manifest != null) playlistNames(manifest, documents.keys) else emptyList()
    val out = StringBuilder()
    for (key in order.ifEmpty { documents.keys.toList() }) {
        val text = documents[key] ?: continue
        require(out.length + text.length + 1 <= MAX_PP7_TEXT)
        if (out.isNotEmpty()) out.append('\n')
        out.append(text)
    }
    return out.toString().takeIf(String::isNotBlank)
}

private fun playlistNames(manifest: PpProto, keys: Set<String>): List<String> {
    val root = manifest.first(3) ?: return emptyList()  // PlaylistDocument.root_node
    val sequence = ArrayList<String>()
    var visited = 0
    fun walk(group: PpProto, depth: Int) {
        require(depth <= 32 && ++visited <= 1024)
        for (item in group.first(13)?.all(1).orEmpty()) {
            val presentation = item.first(4) ?: continue
            val url = presentation.first(1)
            val local = url?.first(4)?.first(2)?.text() ?: url?.first(2)?.text()
            val name = local?.substringAfterLast('/')?.substringAfterLast('\\')
            val label = item.first(2)?.text()
            val match = when {
                name != null && name in keys -> name
                label != null && "$label.pro" in keys -> "$label.pro"
                else -> null
            }
            if (match != null) sequence += match
            require(sequence.size <= 2048)
        }
        (group.all(9) + group.first(12)?.all(1).orEmpty()).forEach { walk(it, depth + 1) }
    }
    walk(root, 0)
    return sequence
}

private fun parseProPresentation(bytes: ByteArray): String? {
    if (bytes.size !in 1..MAX_PP7_DOCUMENT) return null
    val doc = PpProto(bytes, 0, bytes.size)
    if (doc.first(1) == null || doc.first(2)?.first(1)?.text().isNullOrBlank()) return null
    val cues = doc.all(13)
    if (cues.isEmpty()) return null
    val byId = cues.mapNotNull { cue -> cue.id()?.let { it to cue } }.toMap()
    val selected = doc.first(10)?.first(1)?.text()
    val arrangement = doc.all(11).firstOrNull { it.id() == selected && selected != null }
    val groups = doc.all(12).mapNotNull { group -> group.first(1)?.id()?.let { it to group } }.toMap()
    val ordered = arrangement?.all(3)?.flatMap { id ->
        groups[id.first(1)?.text()]?.all(2).orEmpty().mapNotNull { byId[it.first(1)?.text()] }
    }.orEmpty().ifEmpty { cues }
    require(ordered.size <= 4096)
    val out = StringBuilder()
    for (cue in ordered) for (action in cue.all(10)) {
        val slide = action.first(23)?.first(2)?.first(1) ?: continue
        for (element in slide.all(1)) {
            val rtf = element.first(1)?.first(13)?.first(5) ?: continue
            if (rtf.length > MAX_PP7_TEXT) return null
            val line = decodeGenericMarkupLyrics(rtf.bytes(), "rtf") ?: continue
            require(out.length + line.length + 1 <= MAX_PP7_TEXT)
            if (out.isNotEmpty()) out.append('\n')
            out.append(line)
        }
    }
    return out.toString().takeIf(String::isNotBlank)
}

private class PpProto(private val input: ByteArray, private val from: Int, private val until: Int) {
    val length get() = until - from
    private val fields: Map<Int, List<PpProto>> by lazy(LazyThreadSafetyMode.NONE) { read() }
    fun all(tag: Int): List<PpProto> = fields[tag].orEmpty()
    fun first(tag: Int): PpProto? = all(tag).firstOrNull()
    fun id(): String? = first(1)?.first(1)?.text()
    fun text(): String? = if (length <= 4096) input.ppUtf(from, until)?.takeUnless { '\u0000' in it } else null
    fun bytes(): ByteArray = input.copyOfRange(from, until)
    private fun read(): Map<Int, MutableList<PpProto>> {
        var at = from
        fun number(): Long {
            var value = 0L
            for (i in 0 until 10) {
                require(at < until)
                val b = input[at++].toInt() and 255
                require(i != 9 || b <= 1)
                value = value or ((b and 127).toLong() shl (7 * i))
                if (b < 128) return value
            }
            throw IllegalArgumentException("Invalid protobuf varint")
        }
        val result = hashMapOf<Int, MutableList<PpProto>>()
        var count = 0
        while (at < until) {
            require(++count <= 24_000)
            val tag = number()
            val field = tag ushr 3
            require(field in 1..536870911)
            when ((tag and 7).toInt()) {
                0 -> number()
                1 -> at += 8
                2 -> {
                    val n = number()
                    require(n in 0..(until - at).toLong())
                    result.getOrPut(field.toInt()) { mutableListOf() }.add(PpProto(input, at, at + n.toInt()))
                    at += n.toInt()
                }
                5 -> at += 4
                else -> throw IllegalArgumentException("Unsupported protobuf wire type")
            }
            require(at <= until)
        }
        return result
    }
}
