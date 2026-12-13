package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.Reader
import java.io.StringReader
import java.util.Base64

internal const val MAX_HAR_LYRIC_BYTES = 64L * 1024 * 1024
private const val BODY_LIMIT = 512 * 1024
private const val CANDIDATE_LIMIT = 24
private const val TOTAL_BODY_LIMIT = 8 * 1024 * 1024

/** Import captured response content only. Never interprets request, URL, header, cookie or credential data. */
internal fun readHarLyricBodies(file: File): List<String> {
    if (!file.isFile || file.length() !in 1..MAX_HAR_LYRIC_BYTES) return emptyList()
    return runCatching {
        val results = linkedSetOf<String>()
        var bodyWork = 0
        file.bufferedReader(Charsets.UTF_8).use { reader ->
            val json = HarJson(reader, MAX_HAR_LYRIC_BYTES)
            json.namedObject { if (it == "log") {
                json.namedObject { field -> if (field == "entries") {
                    json.array { json.namedObject { entry -> if (entry == "response") {
                        var payload: String? = null
                        var encoding: String? = null
                        var mime: String? = null
                        var status: Int? = null
                        json.namedObject { response -> when (response) {
                            "status" -> { status = json.scalar(8)?.toIntOrNull(); true }
                            "content" -> {
                                json.namedObject { name -> when (name) {
                                    "text" -> { payload = json.textOrSkip(BODY_LIMIT); true }
                                    "encoding" -> { encoding = json.textOrSkip(32) ?: "invalid"; true }
                                    "mimeType" -> { mime = json.textOrSkip(200); true }
                                    else -> false
                                } }
                                true
                            }
                            else -> false
                        } }
                        val raw = payload
                        if (status?.let { it in 200..299 } == true && raw != null && results.size < CANDIDATE_LIMIT && raw.length <= TOTAL_BODY_LIMIT - bodyWork) {
                            bodyWork += raw.length
                            val body = when (encoding?.lowercase()) {
                                null, "" -> raw
                                "base64" -> runCatching {
                                    Base64.getDecoder().decode(raw.filterNot { it == ' ' || it in '\t'..'\r' })
                                        .decodeToString(throwOnInvalidSequence = true)
                                }.getOrNull()
                                else -> null
                            }
                            body?.let { recognizeHarLyricBody(it, mime) }?.let(results::add)
                        }
                        true
                    } else false } }
                    true
                } else false }
                true
            } else false }
            json.finish()
        }
        results.toList()
    }.getOrDefault(emptyList())
}

private val timeLrc = Regex("""(?m)^[ \t]*\[\d{1,4}:\d{2}(?:[.:]\d{1,3})?][ \t]*\S""")
private val timeSrt = Regex("""(?m)^[ \t]*\d{1,3}:\d{2}:\d{2}[,.]\d{3}[ \t]+-->[ \t]+\d{1,3}:\d{2}:\d{2}[,.]\d{3}""")
private val timeVtt = Regex("""(?m)^[ \t]*(?:\d{1,3}:)?\d{2}:\d{2}\.\d{3}[ \t]+-->[ \t]+(?:\d{1,3}:)?\d{2}:\d{2}\.\d{3}""")
private val ttmlRoot = Regex("""<(?:(?:[A-Za-z_][\w.-]*):)?tt(?:\s|>)""")
private val ttmlCue = Regex("""<(?:(?:[A-Za-z_][\w.-]*):)?p\s[^>]{0,2048}\bbegin\s*=""")
private val lyricMime = setOf("text/lrc", "application/x-lrc", "application/lrc", "text/x-lrc", "text/lyrics", "application/x-lyrics")

private fun recognizeHarLyricBody(body: String, mime: String?): String? {
    val text = body.trim().trimStart('\uFEFF').trimStart()
    val media = mime?.substringBefore(';')?.trim()?.lowercase()
    if (text.isEmpty() || '\u0000' in text || media in setOf("text/html", "application/xhtml+xml")) return null
    if (text.startsWith("{")) return runCatching { explicitHarLyrics(text) }.getOrNull()
    if (text.startsWith("<")) return text.takeIf(::isSafeHarTtml)
    if (timeLrc.containsMatchIn(text) || timeSrt.containsMatchIn(text) ||
        text.startsWith("WEBVTT") && timeVtt.containsMatchIn(text) ||
        text.startsWith("[Script Info]") && "\n[Events]" in text && "\nDialogue:" in text
    ) return text
    return text.takeIf { !it.startsWith("[") && media in lyricMime }
}

private fun isSafeHarTtml(text: String): Boolean {
    if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) return false
    val header = text.removePrefix("\uFEFF").trimStart().let {
        if (it.startsWith("<?xml")) it.substringAfter("?>", "").trimStart() else it
    }
    return ttmlRoot.matchAt(header, 0) != null && ttmlCue.containsMatchIn(text)
}

private fun explicitHarLyrics(text: String): String? {
    val parser = HarJson(StringReader(text), BODY_LIMIT.toLong())
    val explicit = setOf("lyrics", "lyric", "lyrictext", "lyricsbody", "syncedlyrics", "plainlyrics", "lrc", "lrctext")
    val envelope = setOf("data", "result", "response", "song", "track", "content", "payload")
    val cues = mutableListOf<String>()
    var fallback: String? = null
    var timed: String? = null
    fun addCue() {
        var millis: Long? = null
        var value: String? = null
        parser.namedObject { key -> when (key.lowercase().replace("_", "")) {
            "starttimems", "startms", "timems", "timestampms" -> { millis = parser.scalar(24)?.toLongOrNull(); true }
            "words", "lyric", "lyrics", "text" -> { value = parser.textOrSkip(8192); true }
            else -> false
        } }
        val ms = millis ?: return
        val words = value?.trim()?.replace('\n', ' ')?.replace('\r', ' ') ?: return
        if (words.isEmpty() || ms !in 0L..599_999_999L || cues.size >= 4096) return
        cues += "[${ms / 60_000}:${(ms / 1000 % 60).toString().padStart(2, '0')}.${(ms % 1000).toString().padStart(3, '0')}]$words"
    }
    fun readObject(level: Int, inLyrics: Boolean) {
        parser.namedObject { name ->
            val nameKey = name.lowercase().replace("_", "")
            val selected = nameKey in explicit || inLyrics && nameKey in setOf("text", "body", "words", "lines")
            when {
                level < 5 && selected && parser.kind() == '{' -> { readObject(level + 1, true); true }
                selected && parser.kind() == '[' -> { parser.array { addCue() }; true }
                selected && parser.kind() == '"' -> {
                    val raw = parser.textOrSkip(BODY_LIMIT)?.trim()?.takeIf { it.isNotEmpty() && '\u0000' !in it && !it.startsWith("{") }
                    if (raw != null) {
                        if (recognizeHarLyricBody(raw, null) != null) { if (timed == null) timed = raw }
                        else if (!raw.startsWith("<") && fallback == null) fallback = raw
                    }
                    true
                }
                level < 5 && nameKey in envelope && parser.kind() == '{' -> { readObject(level + 1, inLyrics); true }
                else -> false
            }
        }
    }
    readObject(0, false)
    parser.finish()
    return timed ?: cues.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: fallback
}

/** Streaming strict JSON; unrelated strings are scanned without storing payload. */
private class HarJson(private val reader: Reader, private val limit: Long) {
    private var current = -2
    private var remaining = limit + 1
    private var depth = 0

    private fun peek(): Int {
        if (current == -2) {
            current = reader.read()
            if (current >= 0) require(--remaining > 0) { "HAR input limit" }
        }
        return current
    }
    private fun pop(): Int = peek().also { current = -2 }
    private fun ws() { while (peek() == 32 || peek() == 9 || peek() == 10 || peek() == 13) pop() }
    fun kind(): Char { ws(); return peek().toChar() }
    private fun consume(ch: Char) { ws(); require(pop() == ch.code) }
    private var prefix = true
    private fun initialWhitespace() {
        if (prefix) { prefix = false; if (peek() == 0xFEFF) pop() }
        ws()
    }
    private fun string(cap: Int): String? {
        consume('"')
        val result = if (cap > 0) StringBuilder(minOf(256, cap)) else null
        var tooLong = false
        while (true) {
            val ch = when (val token = pop()) {
                -1 -> error("Truncated JSON string")
                34 -> break
                92 -> when (val escaped = pop()) {
                    34, 47, 92 -> escaped
                    98 -> 8
                    102 -> 12
                    110 -> 10
                    114 -> 13
                    116 -> 9
                    117 -> {
                        var code = 0
                        repeat(4) { code = code * 16 + (pop().toChar().digitToIntOrNull(16) ?: error("Invalid Unicode escape")) }
                        code
                    }
                    else -> error("Invalid JSON escape")
                }
                else -> { require(token >= 32); token }
            }
            if (result != null && !tooLong) {
                if (result.length < cap) result.append(ch.toChar()) else tooLong = true
            }
        }
        return result?.takeUnless { tooLong }?.toString()
    }
    private fun literal(word: String) { for (ch in word) require(pop() == ch.code) }
    private fun number(cap: Int): String? {
        val result = if (cap > 0) StringBuilder(cap) else null
        var count = 0
        fun put() { val ch = pop().toChar(); if (++count <= cap) result?.append(ch) }
        fun digits() {
            require(peek() in 48..57)
            while (peek() in 48..57) put()
        }
        if (peek() == 45) put()
        if (peek() == 48) put() else digits()
        if (peek() == 46) { put(); digits() }
        if (peek() == 69 || peek() == 101) {
            put(); if (peek() == 43 || peek() == 45) put(); digits()
        }
        return result?.takeIf { count <= cap }?.toString()
    }
    private inline fun container(open: Char, close: Char, each: () -> Unit) {
        require(++depth <= 64) { "HAR JSON nesting limit" }
        consume(open)
        if (kind() != close) {
            while (true) {
                each()
                if (kind() != ',') break
                pop()
            }
        }
        consume(close)
        --depth
    }
    fun namedObject(handler: (String) -> Boolean) {
        initialWhitespace()
        if (kind() != '{') { skip(); return }
        container('{', '}') {
            val key = string(120)
            consume(':')
            if (key == null || !handler(key)) skip()
        }
    }
    fun array(item: () -> Unit) {
        if (kind() != '[') { skip(); return }
        container('[', ']', item)
    }
    fun textOrSkip(cap: Int): String? = if (kind() == '"') string(cap) else { skip(); null }
    fun scalar(cap: Int): String? = when (kind()) {
        '"' -> string(cap)
        '-', in '0'..'9' -> number(cap)
        else -> { skip(); null }
    }
    private fun skip() {
        when (kind()) {
            '"' -> string(0)
            '{' -> container('{', '}') { string(0); consume(':'); skip() }
            '[' -> container('[', ']') { skip() }
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            '-', in '0'..'9' -> number(0)
            else -> error("Invalid HAR JSON token")
        }
    }
    fun finish() { ws(); require(peek() == -1) }
}
