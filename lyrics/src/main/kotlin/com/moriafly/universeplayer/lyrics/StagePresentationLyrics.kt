package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipInputStream
import java.util.zip.InflaterInputStream
import java.nio.ByteOrder
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val MaxStageBytes = 2 * 1024 * 1024
private const val MaxStageText = 256 * 1024
private const val MaxStageParts = 4096

/** Native static text only, never designs, commands, program objects, or external media. */
fun decodeStagePresentationLyrics(bytes: ByteArray, extension: String): String? = try {
    if (bytes.size !in 1..MaxStageBytes) null else when (extension.lowercase().removePrefix(".")) {
        "show" -> readFreeShow(stageUtf8(bytes))
        "pro4", "pro5", "pro6" -> readLegacyProPresenter(stageUtf8(bytes))
        "probundle", "proplaylist" -> readLegacyProPresenterBundle(bytes)
        "sng" -> readSongBeamer(bytes)
        "ews" -> readEasyWorshipSchedule(bytes)
        else -> null
    }
} catch (_: Exception) {
    null
}

private fun stageUtf8(bytes: ByteArray) =
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")

private fun boundedJson(source: String): Boolean {
    var depth = 0
    var quoted = false
    var escaped = false
    for (ch in source) {
        if (quoted) {
            if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') quoted = false
        } else when (ch) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 40) return false
            '}', ']' -> if (--depth < 0) return false
            '\'', '/', '#', '\u0000' -> return false
        }
    }
    return !quoted && depth == 0
}

private fun readFreeShow(source: String): String? {
    if (!boundedJson(source)) return null
    val tokener = JSONTokener(source)
    val value = tokener.nextValue()
    if (tokener.nextClean() != '\u0000') return null
    val show = when (value) {
        is JSONObject -> value
        is JSONArray -> if (value.length() == 2 && value.opt(0) is String) value.optJSONObject(1) ?: return null else return null
        else -> return null
    }
    if ((show.opt("name") as? String).isNullOrBlank()) return null
    val slides = show.optJSONObject("slides") ?: return null
    if (slides.length() !in 1..MaxStageParts) return null
    val active = show.optJSONObject("settings")?.opt("activeLayout") as? String
    val layouts = show.optJSONObject("layouts")
    val arrangement = (active?.let { layouts?.optJSONObject(it) }
        ?: layouts?.keys()?.asSequence()?.firstOrNull()?.let { layouts.optJSONObject(it) })?.optJSONArray("slides")
    val ids: List<String> = if (arrangement != null) {
        if (arrangement.length() > MaxStageParts) return null
        (0 until arrangement.length()).mapNotNull { arrangement.optJSONObject(it)?.opt("id") as? String }
    } else {
        val childIds = hashSetOf<String>()
        for (id in slides.keys()) {
            val children = slides.optJSONObject(id)?.optJSONArray("children") ?: continue
            if (children.length() > MaxStageParts) return null
            for (j in 0 until children.length()) (children.opt(j) as? String)?.let(childIds::add)
        }
        slides.keys().asSequence().filterNot(childIds::contains).toList()
    }
    val result = StageOutput()
    var visited = 0
    fun slide(id: String, ancestors: Set<String>) {
        require(++visited <= MaxStageParts && ancestors.size <= 24 && id !in ancestors)
        val slide = slides.optJSONObject(id) ?: return
        val items = slide.optJSONArray("items")
        if (items != null) for (i in 0 until items.length().also { require(it <= MaxStageParts) }) {
            val item = items.optJSONObject(i) ?: continue
            if (item.has("type") && item.opt("type") != "text") continue
            if (!(item.opt("language") as? String).isNullOrBlank()) continue
            val lines = item.optJSONArray("lines") ?: continue
            for (j in 0 until lines.length().also { require(it <= MaxStageParts) }) {
                val spans = lines.optJSONObject(j)?.optJSONArray("text") ?: continue
                val line = buildString {
                    for (k in 0 until spans.length().also { require(it <= MaxStageParts) }) {
                        (spans.optJSONObject(k)?.opt("value") as? String)?.let(::append)
                        require(length <= MaxStageText)
                    }
                }
                result.add(line)
            }
        }
        val children = slide.optJSONArray("children") ?: return
        for (i in 0 until children.length().also { require(it <= MaxStageParts) }) {
            (children.opt(i) as? String)?.let { slide(it, ancestors + id) }
        }
    }
    ids.forEach { slide(it, emptySet()) }
    return result.value()
}

private class StageOutput {
    private val out = StringBuilder()
    private var items = 0
    fun add(value: String?) {
        val text = value?.trim()?.takeIf { it.isNotEmpty() && '\u0000' !in it } ?: return
        require(++items <= MaxStageParts && out.length + text.length + 1 <= MaxStageText)
        if (out.isNotEmpty()) out.append('\n')
        out.append(text)
    }
    fun value() = out.toString().takeIf(String::isNotBlank)
}

private fun readLegacyProPresenter(source: String): String? {
    if ("<!DOCTYPE" in source || "<!ENTITY" in source || '\u0000' in source) return null
    val root = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setExpandEntityReferences(false)
    }.newDocumentBuilder().apply {
        setEntityResolver { _, _ -> throw SAXException("External project resources are not read") }
        setErrorHandler(DefaultHandler())
    }.parse(InputSource(StringReader(source))).documentElement ?: return null
    if (root.tagName != "RVPresentationDocument") return null
    val slides = root.getElementsByTagName("RVDisplaySlide")
    if (slides.length !in 1..MaxStageParts) return null
    val result = StageOutput()
    for (i in 0 until slides.length) {
        val slide = slides.item(i) as? Element ?: continue
        val elements = slide.getElementsByTagName("RVTextElement")
        if (elements.length > MaxStageParts) return null
        for (j in 0 until elements.length) {
            val element = elements.item(j) as? Element ?: continue
            val payload = element.getElementsByTagName("RTFData").item(0)?.textContent?.trim()
                ?: element.getAttribute("RTFData").takeIf(String::isNotBlank)
                ?: element.stageField("RTFData")
            if (payload == null) {
                val plain = element.stageField("PlainText") ?: continue
                if (plain.length > MaxStageText) return null
                val text = runCatching { stageUtf8(Base64.getMimeDecoder().decode(plain)) }.getOrNull()
                if (text != null && text.none { it.isISOControl() && it !in "\r\n\t" }) result.add(text)
                continue
            }
            if (payload.length > MaxStageText) return null
            val rtf = if (payload.startsWith("{\\rtf")) payload.toByteArray(Charsets.ISO_8859_1)
                else runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull() ?: continue
            result.add(decodeGenericMarkupLyrics(rtf, "rtf"))
        }
    }
    return result.value()
}

/** Only self-contained ZIP variants with an actual legacy RV document entry. */
private fun Element.stageField(field: String): String? {
    var child = firstChild
    while (child != null) {
        if (child is Element && child.tagName == "NSString" && child.getAttribute("rvXMLIvarName") == field) {
            return child.textContent?.trim()?.takeIf(String::isNotBlank)
        }
        child = child.nextSibling
    }
    return null
}

private fun readLegacyProPresenterBundle(bytes: ByteArray): String? {
    if (bytes.size < 4 || bytes[0] != 80.toByte() || bytes[1] != 75.toByte() ||
        bytes[2] != 3.toByte() || bytes[3] != 4.toByte()
    ) return null
    val result = StageOutput()
    ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
        val buffer = ByteArray(8192)
        var entries = 0
        var inflated = 0
        while (true) {
            val entry = input.nextEntry ?: break
            require(++entries <= 128)
            val name = entry.name.substringAfterLast('/').lowercase()
            val candidate = !entry.isDirectory && name.substringAfterLast('.', "") in setOf("pro4", "pro5", "pro6")
            val output = if (candidate) java.io.ByteArrayOutputStream() else null
            while (true) {
                val got = input.read(buffer)
                if (got < 0) break
                inflated += got
                require(inflated <= 8 * MaxStageBytes)
                if (output != null) {
                    require(output.size() + got <= MaxStageBytes)
                    output.write(buffer, 0, got)
                }
            }
            if (output != null) result.add(readLegacyProPresenter(stageUtf8(output.toByteArray())))
        }
    }
    return result.value()
}

private val beamerSection = Regex("""(?i)(?:verse|vers|strophe|chorus|refrain|bridge|intro|outro|interlude|pre-?chorus|coda|tag|ending)(?:[ \t]*[0-9A-Z]{1,5})?:?""")
private val beamerVisual = Regex("""(?i)</?(?:b|i|u|s|sup|sub|font|color|size)(?:[ =][^<>]{0,80})?>""")

private fun readSongBeamer(bytes: ByteArray): String? {
    val text = when {
        bytes.size > 2 && ((bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
            (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())) -> Charsets.UTF_16.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        else -> runCatching { stageUtf8(bytes) }.getOrElse { bytes.toString(Charset.forName("windows-1252")) }
    }.removePrefix("\uFEFF")
    if (text.any { it.isISOControl() && it !in "\r\n\t" }) return null
    var hasHeading = false
    var content = false
    var sectionFirst = false
    val result = StageOutput()
    for (raw in text.lineSequence()) {
        if (raw.length > 16_384) return null
        val row = raw.trim()
        when {
            row.startsWith("#Title=", true) && !content -> hasHeading = row.substringAfter('=').isNotBlank()
            row == "---" || row == "--" -> {
                if (!hasHeading) return null
                content = true
                sectionFirst = true
            }
            row.isEmpty() || row.startsWith("#") -> Unit
            content -> {
                if (!(sectionFirst && beamerSection.matches(row))) result.add(row.replace(beamerVisual, ""))
                sectionFirst = false
            }
        }
    }
    return if (content) result.value() else null
}

/** EasyWorship schedules 1.6/3/5: only song records' actual zlib-compressed RTF body. */
private fun readEasyWorshipSchedule(bytes: ByteArray): String? {
    if (bytes.size < 62 || !String(bytes, 0, 38, Charsets.US_ASCII).startsWith("EasyWorship Schedule File Version ")) return null
    val versionOffset = when (String(bytes, 35, 3, Charsets.US_ASCII)) {
        "1.6" -> 40; "  3" -> 48; "  5" -> 56; else -> return null
    }
    val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val count = input.getInt(versionOffset)
    val width = input.getShort(versionOffset + 4).toInt() and 65535
    val index = versionOffset + 6
    if (count !in 1..256 || width < 824 || count.toLong() * width > bytes.size - index) return null
    val result = StageOutput()
    var decoded = 0
    for (i in 0 until count) {
        val item = index + width * i
        if (input.getInt(item + 820) != 1) continue
        val descriptor = input.getInt(item + 800)
        if (descriptor !in (index + width * count)..(bytes.size - 14)) return null
        val recordLength = input.getInt(descriptor)
        if (recordLength !in 14..bytes.size - descriptor - 2) return null
        val expected = input.getInt(descriptor + recordLength - 2)
        if (expected !in 1..MaxStageBytes || decoded + expected > 4 * MaxStageBytes) return null
        val body = InflaterInputStream(ByteArrayInputStream(bytes, descriptor + 4, recordLength - 10)).use { stream ->
            val store = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (store.size() + n > expected) return null
                store.write(buffer, 0, n)
            }
            store.toByteArray()
        }
        if (body.size != expected) return null
        decoded += body.size
        result.add(decodeGenericMarkupLyrics(body, "rtf"))
    }
    return result.value()
}
