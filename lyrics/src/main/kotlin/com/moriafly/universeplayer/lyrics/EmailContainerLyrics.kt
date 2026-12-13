package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Base64
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode

private const val MailInputMax = 8 * 1024 * 1024
private const val MailPayloadMax = 1_048_576
private val messageHeader = Regex("^[!-9;-~]+$")
private val likelyMailRoot = setOf("from", "date", "message-id", "subject", "to", "mime-version", "content-type")
private val lyricDesignation = Regex("""(?i)^(?:x-)?(?:lyrics?|歌词|歌詞)(?:[ _.:=：-].*)?$""")
private val markedMailLyrics = Regex("""(?im)^[\t ]*(?:x-)?(?:lyrics?|歌词|歌詞)[\t ]*[:=：][\t ]*""")
private val standardMboxEnvelope = Regex(
    """^From [^ \t]{1,512}[ \t]+(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)[ \t]+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[ \t]+[0-9]{1,2}[ \t]+[0-9]{2}:[0-9]{2}(?::[0-9]{2})?(?:[ \t]+[^ \t]{1,32})?[ \t]+[0-9]{4}(?:[ \t]+[^\r\n]{1,512})?$""",
)
private val hiddenStyle = Regex("""(?i)(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\b""")
private val mailTypes = LyricsFormat.entries.mapTo(HashSet()) { it.extension } +
    setOf("bcc", "alrc", "elrc", "eslrc", "lrcutf8", "txt", "ttml2", "dfxp", "itt", "xml", "json", "yaml", "yml", "lrc", "srt", "vtt", "ttml")
private val structuredMailTypes = setOf("txt", "xml", "json", "yaml", "yml")

/**
 * RFC 5322/MIME, RFC 4155 mbox and Microsoft MS-OXMSG lyric projection. Processes only local
 * decoded text and explicit lyric attachments. No URLs, scripts, remote MIME, OLE or RTF execute.
 * https://www.rfc-editor.org/rfc/rfc2045.html
 * https://www.rfc-editor.org/rfc/rfc4155.html
 * https://learn.microsoft.com/en-us/openspecs/exchange_server_protocols/ms-oxmsg/
 */
internal fun decodeEmailLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 16..MailInputMax) return null
    val result = try {
        when (extension) {
            "msg" -> readCompoundMessageLyrics(bytes)
            "eml", "mbox" -> {
                val wire = bytes.toString(Charsets.ISO_8859_1).replace("\r\n", "\n").replace('\r', '\n')
                if (extension == "eml") parseEmail(wire) else parseMbox(wire)
            }
            else -> null
        }
    } catch (_: InvalidOfficeFile) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
    return result?.takeIf(::usableMailLyrics)
}

private fun parseMbox(wire: String): String? {
    var count = 0
    var present = false
    val message = StringBuilder()
    var firstBody: String? = null
    for (line in wire.lineSequence()) {
        val isEnvelope = line.startsWith("From ") && line.length <= 1024 && standardMboxEnvelope.matches(line)
        if (isEnvelope) {
            if (++count > 64) break
            if (present) {
                val found = parseEmail(message.toString())
                if (found != null && firstBody == null) firstBody = found
                if (firstBody != null) return firstBody
                message.setLength(0)
            }
            present = true
        } else if (!present) {
            if (line.isNotBlank()) return null
        } else {
            var i = 0
            while (i < line.length && line[i] == '>') i++
            if (i > 0 && line.startsWith("From ", i)) message.append(line, 1, line.length)
            else message.append(line)
            message.append('\n')
        }
    }
    return firstBody ?: if (present) parseEmail(message.toString()) else null
}

private fun parseEmail(wire: String): String? {
    val headers = readEmailHeaders(wire) ?: return null
    if (headers.values.keys.none { it in likelyMailRoot }) return null
    val subject = headers.values["subject"]?.let(::decodeEncodedMailWords).orEmpty()
    val findings = EmailLyrics(lyricDesignation.matches(subject.trim()))
    if (!walkMime(wire, headers, findings, 0)) return null
    return findings.attachment ?: findings.plain ?: findings.html
}

private class EmailLyrics(val lyricsSubject: Boolean) {
    var visited = 0
    var bodyBytes = 0
    var attachment: String? = null
    var plain: String? = null
    var html: String? = null
}

private data class HeaderBlock(val values: Map<String, String>, val bodyAt: Int)

private fun readEmailHeaders(wire: String): HeaderBlock? {
    val end = wire.indexOf("\n\n").takeIf { it in 0..65_536 } ?: return null
    val headers = LinkedHashMap<String, String>()
    var key: String? = null
    var value = StringBuilder()
    fun finish() {
        key?.let { headers.putIfAbsent(it, value.toString().trim()) }
        value = StringBuilder()
    }
    for (line in wire.substring(0, end).lineSequence()) {
        if (line.length > 8192 || headers.size > 128) return null
        if (line.startsWith(' ') || line.startsWith('\t')) {
            if (key == null) return null
            value.append(' ').append(line.trimStart())
        } else {
            finish()
            val at = line.indexOf(':')
            if (at < 1 || at > 128 || !messageHeader.matches(line.substring(0, at))) return null
            key = line.substring(0, at).lowercase()
            value.append(line.substring(at + 1).trimStart())
        }
    }
    finish()
    return HeaderBlock(headers, end + 2)
}

private class MailParameters(val name: String, val attrs: Map<String, String>)

private fun readMimeParameters(value: String): MailParameters {
    val chunks = ArrayList<String>()
    var begin = 0
    var quoted = false
    var escaped = false
    for ((i, c) in value.withIndex()) {
        if (escaped) escaped = false
        else if (quoted && c == '\\') escaped = true
        else if (c == '"') quoted = !quoted
        else if (!quoted && c == ';') {
            if (chunks.size >= 64) break
            chunks += value.substring(begin, i)
            begin = i + 1
        }
    }
    chunks += value.substring(begin)
    val attributes = LinkedHashMap<String, String>()
    for (chunk in chunks.drop(1)) {
        val eq = chunk.indexOf('=')
        if (eq < 1) continue
        val name = chunk.substring(0, eq).trim().lowercase()
        var raw = chunk.substring(eq + 1).trim()
        if (raw.startsWith('"') && raw.endsWith('"') && raw.length > 1) {
            raw = raw.substring(1, raw.length - 1).replace(Regex("""\\(.)"""), "$1")
        }
        if (raw.length <= 2048) attributes.putIfAbsent(name, raw)
    }
    return MailParameters(chunks.first().trim().lowercase(), attributes)
}

private fun walkMime(wire: String, head: HeaderBlock, result: EmailLyrics, depth: Int): Boolean {
    if (depth > 8 || ++result.visited > 128) return false
    val kind = readMimeParameters(head.values["content-type"] ?: "text/plain")
    val disposition = readMimeParameters(head.values["content-disposition"].orEmpty())
    if (kind.name.startsWith("multipart/")) {
        val boundary = kind.attrs["boundary"]?.takeIf { s -> s.length in 1..70 && s.none { it < ' ' || it > '~' } } ?: return false
        val separator = "--$boundary"
        var start = -1
        var pos = head.bodyAt
        while (pos <= wire.length) {
            val end = wire.indexOf('\n', pos).let { if (it < 0) wire.length else it }
            if (wire.startsWith(separator, pos)) {
                val tail = wire.substring(pos + separator.length, end).trimEnd(' ', '\t')
                if (tail.isEmpty() || tail == "--") {
                    if (start >= 0 && pos > start) {
                        val part = wire.substring(start, if (wire[pos - 1] == '\n') pos - 1 else pos)
                        val child = readEmailHeaders(part) ?: return false
                        if (!walkMime(part, child, result, depth + 1)) return false
                    }
                    if (tail == "--") return true
                    start = end + 1
                }
            }
            if (end == wire.length) break
            pos = end + 1
        }
        return false // incomplete MIME multipart boundary
    }
    val name = mimeFilename(disposition.attrs, "filename") ?: mimeFilename(kind.attrs, "name")
    if (name != null || disposition.name == "attachment") {
        if (name != null && result.attachment == null && lyricMailAttachment(name)) {
            val data = decodeTransfer(wire, head.bodyAt, head.values["content-transfer-encoding"])
            if (data != null && result.bodyBytes <= MailInputMax - data.size) {
                result.bodyBytes += data.size
                result.attachment = decodeLyricFile(data, name)?.takeIf(::usableMailLyrics)
            }
        }
        return true
    }
    if (kind.name != "text/plain" && kind.name != "text/html") return true
    val data = decodeTransfer(wire, head.bodyAt, head.values["content-transfer-encoding"]) ?: return true
    if (result.bodyBytes > MailInputMax - data.size) return false
    result.bodyBytes += data.size
    val charset = kind.attrs["charset"]?.let(::safeMailCharset)
    val source = when {
        charset != null -> strictMailText(data, charset)
        else -> strictMailText(data, Charsets.UTF_8) ?: strictMailText(data, Charsets.ISO_8859_1)
    } ?: return true
    if (kind.name == "text/plain") {
        if (result.plain == null) result.plain = meaningfulMailBody(source, result.lyricsSubject)
    } else if (result.html == null) {
        result.html = htmlMailBody(source)?.let { meaningfulMailBody(it, result.lyricsSubject) }
    }
    return true
}

private fun htmlMailBody(source: String): String? {
    if (source.length > MailPayloadMax || source.count { it == '<' } > 20_000) return null
    val doc = Jsoup.parse(source)
    val body = doc.body()
    body.select("script, style, template, noscript, head, iframe, object, embed, input, textarea, button, svg, math, [hidden], [aria-hidden=true], blockquote, .gmail_quote").remove()
    body.select("[style]").filter { hiddenStyle.containsMatchIn(it.attr("style")) }.forEach { it.remove() }
    body.select("br, p, div, li, tr, section, article, h1, h2, h3, h4, h5, h6").forEach {
        it.after(TextNode("\n"))
        if (it.tagName() == "br") it.remove()
    }
    return body.wholeText().takeIf { it.length <= MailPayloadMax }
}

private fun meaningfulMailBody(source: String, lyricsSubject: Boolean): String? {
    val text = source.removePrefix("\uFEFF").trim()
    val label = markedMailLyrics.find(text)
    val extracted = if (label != null) text.substring(label.range.last + 1).trim() else text
    if (!usableMailLyrics(extracted)) return null
    if (label != null || lyricsSubject || lyricsFormat(extracted) != LyricsFormat.TEXT) return extracted
    return null
}

private fun usableMailLyrics(text: String): Boolean =
    text.isNotBlank() && text.length <= MailPayloadMax &&
        text.none { it < ' ' && it != '\r' && it != '\n' && it != '\t' } && canSaveLyrics(text)

private fun lyricMailAttachment(name: String): Boolean {
    if (name.length !in 1..255 || name.any { it < ' ' || it == '/' || it == '\\' || it == ':' } || name.startsWith('.')) return false
    val suffix = name.substringAfterLast('.', "").lowercase()
    val stem = name.substringBeforeLast('.')
    return suffix in mailTypes && (suffix !in structuredMailTypes || lyricDesignation.matches(stem))
}

private fun mimeFilename(attrs: Map<String, String>, key: String): String? {
    val encoded = attrs["$key*"]
    if (encoded != null) {
        val split = encoded.split('\'', limit = 3)
        if (split.size == 3) {
            val charset = safeMailCharset(split[0])
            val data = percentMailBytes(split[2])
            if (charset != null && data != null) strictMailText(data, charset)?.let { return it }
        }
    }
    return attrs[key]?.let(::decodeEncodedMailWords)
}

private fun percentMailBytes(source: String): ByteArray? {
    val out = ByteArrayOutputStream(source.length)
    var i = 0
    while (i < source.length) {
        val c = source[i++]
        if (c == '%') {
            if (i + 1 >= source.length) return null
            val a = source[i++].digitToIntOrNull(16) ?: return null
            val b = source[i++].digitToIntOrNull(16) ?: return null
            out.write(a * 16 + b)
        } else {
            if (c > '~') return null
            out.write(c.code)
        }
    }
    return out.toByteArray()
}

private val encodedMailWord = Regex("""=\?([^? \t]{1,50})\?([BbQq])\?([^?\r\n]{1,4096})\?=""")
private fun decodeEncodedMailWords(header: String): String = encodedMailWord.replace(header) {
    val charset = safeMailCharset(it.groupValues[1])
    val raw = if (it.groupValues[2].equals("B", true)) boundedMailBase64(it.groupValues[3])
        else quotedMailBytes(it.groupValues[3].replace('_', ' '), 0)
    if (charset == null || raw == null) it.value else strictMailText(raw, charset) ?: it.value
}

private fun decodeTransfer(wire: String, from: Int, label: String?): ByteArray? = when (label?.trim()?.lowercase()) {
    null, "", "7bit", "8bit", "binary" -> if (wire.length - from <= MailPayloadMax)
        wire.substring(from).toByteArray(Charsets.ISO_8859_1) else null
    "quoted-printable" -> quotedMailBytes(wire, from)
    "base64" -> if (wire.length - from <= MailPayloadMax * 2) boundedMailBase64(wire.substring(from)) else null
    else -> null
}

private fun boundedMailBase64(source: String): ByteArray? {
    val compact = source.filterNot { it == ' ' || it == '\t' || it == '\r' || it == '\n' }
    if (compact.length > (MailPayloadMax + 2) / 3 * 4) return null
    return try { Base64.getDecoder().decode(compact).takeIf { it.size <= MailPayloadMax } }
        catch (_: IllegalArgumentException) { null }
}

private fun quotedMailBytes(source: String, from: Int): ByteArray? {
    if (source.length - from > MailPayloadMax * 3) return null
    val out = ByteArrayOutputStream(minOf(source.length - from, 8192))
    var i = from
    while (i < source.length) {
        val c = source[i++]
        if (c == '=') {
            if (i < source.length && source[i] == '\n') { i++; continue }
            if (i + 1 >= source.length) return null
            val a = source[i++].digitToIntOrNull(16) ?: return null
            val b = source[i++].digitToIntOrNull(16) ?: return null
            out.write(a * 16 + b)
        } else out.write(c.code)
        if (out.size() > MailPayloadMax) return null
    }
    return out.toByteArray()
}

private fun strictMailText(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) { null }

private fun safeMailCharset(name: String): Charset? {
    if (name.isEmpty() || name.length > 64 || name.any { !it.isLetterOrDigit() && it !in "-_.:" }) return null
    return try { Charset.forName(name) } catch (_: IllegalArgumentException) { null }
}

private fun readCompoundMessageLyrics(bytes: ByteArray): String? {
    val message = ReadOnlyCompoundFile(bytes)
    val props = message.stream("__properties_version1.0") ?: return null
    if (props.size !in 32..MailPayloadMax || (props.size - 32) % 16 != 0) return null
    fun ByteArray.property32(at: Int): Int =
        (0..3).fold(0) { last, i -> last or ((this[at + i].toInt() and 255) shl (i * 8)) }
    val nextId = props.property32(12)
    val attachmentCount = props.property32(20)
    if (nextId !in 0..256 || attachmentCount !in 0..128 || attachmentCount > nextId) return null
    val codePages = (32 until props.size step 16).mapNotNull { pos ->
        val tag = props.property32(pos)
        if (tag == 0x3FFD0003 || tag == 0x3FDE0003) props.property32(pos + 8) else null
    }
    val charset = codePages.asSequence().mapNotNull { page -> safeMailCharset(when (page) {
        65001 -> "UTF-8"; 936 -> "GBK"; 950 -> "Big5"; 932 -> "Shift_JIS"; else -> "windows-$page"
    }) }.firstOrNull() ?: safeMailCharset("windows-1252") ?: Charsets.ISO_8859_1
    fun property(id: String, storage: String? = null): String? {
        val unicode = message.stream("__substg1.0_${id}001F", storage)?.takeIf { it.size <= MailPayloadMax }
        if (unicode != null) return strictMailText(unicode, Charsets.UTF_16LE)?.trimEnd('\u0000')
        val ansi = message.stream("__substg1.0_${id}001E", storage)?.takeIf { it.size <= MailPayloadMax }
        return ansi?.let { strictMailText(it, charset)?.trimEnd('\u0000') }
    }
    if (attachmentCount > 0) {
        for (id in 0 until nextId) {
            val storage = "__attach_version1.0_#" + id.toString(16).padStart(8, '0').uppercase()
            val name = property("3707", storage) ?: property("3704", storage) ?: continue
            if (!lyricMailAttachment(name)) continue
            val payload = message.stream("__substg1.0_37010102", storage)?.takeIf { it.size <= MailPayloadMax } ?: continue
            decodeLyricFile(payload, name)?.takeIf(::usableMailLyrics)?.let { return it }
        }
    }
    val lyricSubject = property("0037")?.trim()?.let(lyricDesignation::matches) == true
    property("1000")?.let { meaningfulMailBody(it, lyricSubject) }?.let { return it }
    val html = property("1013") ?: message.stream("__substg1.0_10130102")?.takeIf { it.size <= MailPayloadMax }?.let {
        strictMailText(it, Charsets.UTF_8) ?: strictMailText(it, charset)
    }
    return html?.let(::htmlMailBody)?.let { meaningfulMailBody(it, lyricSubject) }
}
