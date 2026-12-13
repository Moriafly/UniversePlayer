package com.moriafly.universeplayer.lyrics

import java.io.StringReader
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MaxProject = 2 * 1024 * 1024
private const val MaxLines = 10_000
private const val MaxResult = 512 * 1024
private const val MaxTime = 7 * 24 * 60 * 60 * 1000L

/** Reads explicit visible project text, never loading project media, scripts, or resources. */
fun decodeEditorProjectLyricSource(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 1..MaxProject) return null
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        return null
    }
    if ('\u0000' in text) return null
    return when (extension.lowercase().removePrefix(".")) {
        "fcpxml" -> karaokeImportSource(readFcpxmlLyrics(text))
        "tscn", "tres" -> readGodotText(text)
        "unity" -> readUnityText(text)
        else -> null
    }
}

private val fcpxmlDoctype = Regex("""<!DOCTYPE[ \t\r\n]+fcpxml[ \t\r\n]*>""")
private val fcpxmlTime = Regex("""(-?\d{1,18})(?:/(\d{1,18}))?s""")
private val timelineContainer = setOf(
    "asset-clip", "audition", "clip", "gap", "mc-clip", "ref-clip", "sync-clip", "video", "audio",
)

internal fun readFcpxmlLyrics(source: String): List<LyricLine> {
    if (source.length > MaxProject || "<!ENTITY" in source || '\u0000' in source) return emptyList()
    val input = source.replace(fcpxmlDoctype, "")
    if ("<!DOCTYPE" in input) return emptyList()
    val root = try {
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setExpandEntityReferences(false)
        }.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw SAXException("External XML not allowed") }
            setErrorHandler(DefaultHandler())
        }.parse(InputSource(StringReader(input))).documentElement
    } catch (_: Exception) {
        return emptyList()
    } ?: return emptyList()
    if (root.tagName != "fcpxml") return emptyList()
    val projects = root.getElementsByTagName("project")
    if (projects.length != 1) return emptyList()
    val project = projects.item(0) as? Element ?: return emptyList()
    val sequence = project.children().singleOrNull { it.tagName == "sequence" } ?: return emptyList()
    val spine = sequence.children().singleOrNull { it.tagName == "spine" } ?: return emptyList()
    val origin = sequence.timeOrZero("tcStart") ?: return emptyList()
    val captions = ArrayList<LyricLine>()
    val titles = ArrayList<LyricLine>()
    var chars = 0
    var seen = 0
    fun schedule(element: Element, base: Long, parentOrigin: Long, depth: Int) {
        if (depth > 48 || ++seen > 50_000 || captions.size + titles.size >= MaxLines || chars > MaxResult) return
        val offset = element.timeOrZero("offset") ?: return
        val installed = base + offset - parentOrigin
        if (installed !in -MaxTime..MaxTime) return
        when (element.tagName) {
            "caption", "title" -> {
                val duration = parseFcpTime(element.getAttribute("duration")) ?: return
                if (duration <= 0 || installed + duration <= 0) return
                val payload = element.children().filter { it.tagName == "text" }.mapNotNull(::visibleFcpText)
                    .joinToString("\n").trim()
                chars += payload.length
                if (payload.isNotEmpty()) {
                    val row = LyricLine(installed.coerceAtLeast(0), payload, endMillis = installed + duration)
                    if (element.tagName == "caption") captions += row else titles += row
                }
            }
            "spine" -> element.children().forEach { schedule(it, base, parentOrigin, depth + 1) }
            in timelineContainer -> {
                val start = element.timeOrZero("start") ?: return
                element.children().forEach { schedule(it, installed, start, depth + 1) }
            }
        }
    }
    schedule(spine, 0L, origin, 0)
    if (chars > MaxResult || seen > 50_000 || captions.size + titles.size >= MaxLines) return emptyList()
    return (captions.ifEmpty { titles }).sortedBy(LyricLine::timeMillis)
}

private fun Element.timeOrZero(key: String): Long? =
    if (hasAttribute(key)) parseFcpTime(getAttribute(key)) else 0L

private fun parseFcpTime(value: String): Long? {
    val groups = fcpxmlTime.matchEntire(value)?.groupValues ?: return null
    val denominator = groups[2].ifBlank { "1" }.toBigInteger()
    if (denominator.signum() == 0) return null
    val scaled = groups[1].toBigInteger() * BigInteger.valueOf(1000) / denominator
    return if (scaled.abs() <= BigInteger.valueOf(MaxTime)) scaled.toLong() else null
}

private fun Element.children(): Sequence<Element> = sequence {
    var node = firstChild
    while (node != null) {
        if (node is Element) yield(node)
        node = node.nextSibling
    }
}

private fun visibleFcpText(text: Element): String? {
    val out = StringBuilder()
    val root = text as Node
    var node = root.firstChild
    while (node != null) {
        if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
            out.append(node.nodeValue)
            if (out.length > 16_384) return null
        } else if (node is Element) {
            if (node.tagName == "br") out.append('\n')
            if (node.tagName == "text-style" && node.firstChild != null) {
                node = node.firstChild
                continue
            }
        }
        while (node != null && node !== root && node.nextSibling == null) node = node.parentNode
        if (node == null || node === root) break
        node = node.nextSibling
    }
    return out.toString().trim().takeIf(String::isNotEmpty)
}

private val godotType = Regex("""(?:^|\s)type="(Label|RichTextLabel|Label3D|TextMesh)"(?:\s|])""")
private val godotTextField = Regex("""^(text|bbcode_text)\s*=\s*(.*)$""")
private val godotNativeTypes = setOf("Label", "RichTextLabel", "Label3D", "TextMesh")

private fun readGodotText(source: String): String? {
    val rows = ArrayList<String>()
    var hasHeader = false
    var acceptedType = false
    var rootTextMesh = false
    var chars = 0
    for (physical in source.lineSequence()) {
        if (physical.length > 16_384) return null
        val row = physical.trim()
        if (row.isEmpty() || row.startsWith(";") || row.startsWith("#")) continue
        if (!hasHeader) {
            if (!row.startsWith("[gd_scene ") && !row.startsWith("[gd_resource ")) return null
            hasHeader = true
            rootTextMesh = row.startsWith("[gd_resource ") && godotType.find(row)?.groupValues?.get(1) == "TextMesh"
            acceptedType = rootTextMesh
            continue
        }
        if (row.startsWith("[") && row.endsWith("]")) {
            val type = godotType.find(row)?.groupValues?.get(1)
            acceptedType = (row.startsWith("[node ") && type in godotNativeTypes && type != "TextMesh") ||
                (row.startsWith("[sub_resource ") && type == "TextMesh") ||
                (row == "[resource]" && rootTextMesh)
            continue
        }
        if (!acceptedType) continue
        val match = godotTextField.matchEntire(row) ?: continue
        val text = literalQuoted(match.groupValues[2]) ?: continue
        if (text.isNotBlank()) {
            chars += text.length
            rows += text
            if (rows.size > MaxLines || chars > MaxResult) return null
        }
    }
    return rows.joinToString("\n").takeIf(String::isNotBlank)
}

private val unityDocument = Regex("""^--- !u!(\d+) &-?\d+(?: stripped)?$""")
private val unityGuid = Regex("""^  m_Script: \{fileID: 11500000, guid: ([0-9a-fA-F]{32}), type: 3}$""")
private val unityUiScripts = setOf(
    "5f7201a12d95ffc409449d95f23cf332", // UnityEngine.UI.Text
    "f4688fdb7df04437aeb418b961361dc5", // TextMeshProUGUI
    "9541d86e2fd84c1d9990edf0852d74ab", // TextMeshPro
)
private val unityField = Regex("""^  (?:m_Text|m_text):[ \t]*(.*)$""")

private fun readUnityText(source: String): String? {
    val physical = source.lineSequence().toList()
    if (physical.firstOrNull() != "%YAML 1.1" || physical.getOrNull(1) != "%TAG !u! tag:unity3d.com,2011:") return null
    val rows = ArrayList<String>()
    var chars = 0
    var start = 2
    while (start < physical.size) {
        if (physical[start].length > 16_384) return null
        val cls = unityDocument.matchEntire(physical[start])?.groupValues?.get(1)
        if (cls == null) { start++; continue }
        var end = start + 1
        while (end < physical.size && !physical[end].startsWith("--- ")) {
            if (physical[end].length > 16_384) return null
            end++
        }
        val block = physical.subList(start + 1, end)
        start = end
        val valid = (cls == "102" && block.firstOrNull() == "TextMesh:") ||
            (cls == "114" && block.firstOrNull() == "MonoBehaviour:" &&
                block.firstNotNullOfOrNull { unityGuid.matchEntire(it)?.groupValues?.get(1) }?.lowercase() in unityUiScripts)
        if (!valid) continue
        val field = block.indexOfFirst { unityField.matches(it) }
        if (field < 0) continue
        val literal = unityField.matchEntire(block[field])!!.groupValues[1]
        val continuation = block.drop(field + 1).takeWhile { it.startsWith("    ") || it.isEmpty() }
        val text = when {
            literal.startsWith("\"") -> literalQuoted((listOf(literal) + continuation.map(String::trim)).joinToString(" ").trim())
            literal.startsWith("'") && literal.endsWith("'") -> literal.drop(1).dropLast(1).replace("''", "'")
            literal in setOf("|", "|-", "|+", ">", ">-", ">+") ->
                continuation.joinToString(if (literal.startsWith("|")) "\n" else " ") { it.dropIfIndent() }.trimEnd()
            literal.isBlank() || literal.startsWith(("*")) || literal.startsWith("&") || literal.startsWith("!") ||
                literal.startsWith("{") || literal.startsWith("[") -> null
            else -> literal.substringBefore(" #").trimEnd()
        }
        if (!text.isNullOrBlank()) {
            chars += text.length
            rows += text
            if (rows.size > MaxLines || chars > MaxResult) return null
        }
    }
    return rows.joinToString("\n").takeIf(String::isNotBlank)
}

private fun String.dropIfIndent() = if (startsWith("    ")) drop(4) else this

private fun literalQuoted(input: String): String? {
    if (input.length < 2 || input.first() != '"' || input.last() != '"') return null
    val raw = input.substring(1, input.length - 1)
    return buildString {
        var index = 0
        while (index < raw.length) {
            val c = raw[index++]
            if (c == '"') return null
            if (c != '\\') { append(c); continue }
            if (index >= raw.length) return null
            when (val escaped = raw[index++]) {
                'n' -> append('\n')
                'r' -> append('\r')
                't' -> append('\t')
                'b' -> append('\b')
                'f' -> append('\u000c')
                '"', '\\', '/' -> append(escaped)
                'u', 'U' -> {
                    val size = if (escaped == 'u') 4 else 8
                    if (raw.length - index < size) return null
                    val value = raw.substring(index, index + size).toIntOrNull(16) ?: return null
                    if (value == 0 || !Character.isValidCodePoint(value)) return null
                    appendCodePoint(value)
                    index += size
                }
                else -> return null
            }
        }
    }
}
