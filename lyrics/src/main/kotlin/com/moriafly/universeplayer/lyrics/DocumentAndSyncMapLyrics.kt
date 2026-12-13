package com.moriafly.universeplayer.lyrics

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MaxDocumentChars = 1_000_000
private const val MaxDocumentRows = 10_000
private val decimalSeconds = Regex("""([0-9]{1,7})(?:[.]([0-9]{1,9}))?""")
private val formattedSeconds = Regex("""([0-9]{2,4}):([0-5][0-9]):([0-5][0-9])(?:[.]([0-9]{1,9}))?""")
private val quotedFragment = Regex("""^[ \t]*([^ \t"]{1,128})[ \t]+([^ \t]+)[ \t]+([^ \t]+)[ \t]+"(.*)"[ \t]*$""")

/** Aeneas syncmap TXTH/TXTM: ID, start, end, and quoted fragment. */
internal fun readAeneasQuotedLyrics(source: String, humanTime: Boolean): List<LyricLine> {
    val input = limited(source) ?: return emptyList()
    val fragments = ArrayList<LyricLine>()
    for (row in input.lineSequence()) {
        if (row.isBlank()) continue
        if (row.length > 16_384 || fragments.size >= MaxDocumentRows) return emptyList()
        val fields = quotedFragment.matchEntire(row)?.groupValues ?: return emptyList()
        val start = quotedTime(fields[2], humanTime) ?: return emptyList()
        val end = quotedTime(fields[3], humanTime) ?: return emptyList()
        if (end < start) return emptyList()
        val text = fields[4].trim()
        if (text.isNotEmpty()) fragments += LyricLine(timeMillis = start, text = text, endMillis = end)
    }
    return fragments.sortedBy(LyricLine::timeMillis)
}

private fun quotedTime(value: String, human: Boolean): Long? {
    val parts = (if (human) formattedSeconds else decimalSeconds).matchEntire(value)?.groupValues ?: return null
    val whole = if (human) parts[1].toLong() * 3600 + parts[2].toLong() * 60 + parts[3].toLong() else parts[1].toLong()
    val millis = (parts.last().take(3) + "000").take(3).toLong()
    return whole * 1_000 + millis
}

private fun limited(source: String): String? =
    source.takeIf { it.length <= MaxDocumentChars && '\u0000' !in it }?.removePrefix("\uFEFF")

private val lrcPrefix = Regex("""^(?:\[[0-9]{1,5}:[0-5][0-9](?:[.][0-9]{1,3})?])+""")

/** Wordfast Pro TXML, only a segment's visible source/target text. */
internal fun decodeWordfastTxmlLyrics(source: String): String? {
    val input = limited(source) ?: return null
    if ("<!DOCTYPE" in input || "<!ENTITY" in input) return null
    val root = try {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setExpandEntityReferences(false)
        }
        factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw SAXException("External XML is not allowed") }
            setErrorHandler(DefaultHandler())
        }.parse(InputSource(StringReader(input))).documentElement
    } catch (_: Exception) {
        return null
    } ?: return null
    if (root.localName != "txml") return null
    val segments = root.getElementsByTagNameNS(root.namespaceURI ?: "", "segment")
    if (segments.length !in 1..MaxDocumentRows) return null
    val rows = ArrayList<String>()
    for (i in 0 until segments.length) {
        val segment = segments.item(i) as? Element ?: continue
        if (segment.parentNode?.localName != "translatable") continue
        val original = segment.fragment("source")
        val target = segment.fragment("target")
        original?.let(rows::add)
        if (target != null && target != original) {
            val stamp = original?.let { lrcPrefix.find(it)?.value }
            rows += if (stamp != null && !lrcPrefix.containsMatchIn(target)) stamp + target else target
        }
    }
    return rows.joinToString("\n").takeIf { it.isNotBlank() && it.length <= MaxDocumentChars }
}

private fun Element.fragment(local: String): String? {
    var node = firstChild
    while (node != null) {
        if (node is Element && node.localName == local && node.namespaceURI == namespaceURI) {
            return visibleSegment(node)?.replace(Regex("""\s+"""), " ")?.trim()?.takeIf(String::isNotEmpty)
        }
        node = node.nextSibling
    }
    return null
}


private fun visibleSegment(element: Element): String? {
    val out = StringBuilder()
    var node = element.firstChild
    while (node != null) {
        if (node.nodeType in setOf(Node.TEXT_NODE, Node.CDATA_SECTION_NODE)) {
            out.append(node.nodeValue)
            if (out.length > 16_384) return null
        } else if (node is Element && node.localName !in setOf("ut", "ph", "bpt", "ept", "it")) {
            if (node.localName == "br") out.append(' ')
            val child = node.firstChild
            if (child != null) {
                node = child
                continue
            }
        }
        while (node != null && node !== element && node.nextSibling == null) node = node.parentNode
        if (node == null || node === element) break
        node = node.nextSibling
    }
    return out.toString()
}

private val diagramStart = Regex("""^@startuml(?:[ \t]+.*)?$""", RegexOption.IGNORE_CASE)
private val diagramEnd = Regex("""^@enduml[ \t]*$""", RegexOption.IGNORE_CASE)
private val banner = Regex("""^(title|caption|header|footer|legend)(?:[ \t]+(.*))?$""", RegexOption.IGNORE_CASE)
private val note = Regex("""^[rh]?note[ \t]+(?:left|right|over|top|bottom)(?:[ \t][^:]*)?(?:[ \t]*:[ \t]*(.*))?$""", RegexOption.IGNORE_CASE)

/** PlantUML source, literal title/caption/legend and positioned note text. No interpretation. */
internal fun decodePlantUmlLyrics(source: String): String? {
    val input = limited(source) ?: return null
    var active = false
    var ended = false
    var skipComment = false
    var block: String? = null
    val pending = ArrayList<String>()
    val output = ArrayList<String>()
    for (raw in input.lineSequence()) {
        if (raw.length > 16_384) return null
        val row = raw.trim()
        if (row.startsWith("/'") || skipComment) {
            skipComment = !row.contains("'/")
            continue
        }
        if (row.isBlank() || row.startsWith("'") || row.startsWith("!")) continue
        if (!active) {
            if (!diagramStart.matches(row)) return null
            active = true
            continue
        }
        if (diagramEnd.matches(row)) {
            ended = true
            break
        }
        val section = block
        if (section != null) {
            if (row.equals("end$section", true) || row.equals("end $section", true)) {
                output += pending
                pending.clear()
                block = null
            } else {
                pending += row
            }
        } else {
            val match = banner.matchEntire(row)
            if (match != null) {
                val (kind, content) = match.destructured
                if (content.isBlank() || (kind.equals("legend", true) && content.lowercase() in setOf("left", "right", "center"))) {
                    block = kind.lowercase()
                } else output += content
            } else {
                val n = note.matchEntire(row)
                if (n != null) {
                    val text = n.groupValues[1]
                    if (text.isBlank()) block = "note" else output += text
                }
            }
        }
        if (output.size + pending.size > MaxDocumentRows) return null
    }
    if (!ended || block != null) return null
    return output.joinToString("\n").takeIf { it.isNotBlank() }
}
