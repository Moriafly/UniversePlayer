package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

private const val STAGE_B_FILE_LIMIT = 2 * 1024 * 1024
private const val STAGE_B_ARCHIVE_LIMIT = 32 * 1024 * 1024
private const val STAGE_B_OUTPUT_LIMIT = 256 * 1024
private val stageBChordFiles = setOf("cho", "chopro", "chordpro", "crd", "chord", "pro", "cpm")
private val stageBOpenSongFiles = setOf("ost", "opensong", "ossong", "xml")
private val stageBOpenSetFiles = setOf("osts", "ospres", "osservice", "set", "xml")

/** Static lyrics only; archive entries are never extracted or resolved against the device. */
internal fun decodeStagePresentationBLyrics(bytes: ByteArray, extension: String): String? = runCatching {
    if (bytes.size !in 1..STAGE_B_ARCHIVE_LIMIT) return null
    val ext = extension.lowercase().removePrefix(".")
    val zipped = bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() &&
        bytes[2] == 3.toByte() && bytes[3] == 4.toByte()
    if (!zipped && bytes.size > STAGE_B_FILE_LIMIT) return null
    when (ext) {
        "onsong" -> readStageOnSong(stageBText(bytes))
        "onsongarchive" -> {
            // Only directly readable, explicitly named chart members in ZIP packages;
            // this is not a decoder for OnSong's proprietary binary export.
            if (!zipped) return null
            val entries = stageBZip(bytes) { path -> stageBExtension(path) in stageBChordFiles + "onsong" }
            stageBJoin(entries.map { (path, data) ->
                val suffix = stageBExtension(path)
                if (suffix == "onsong") readStageOnSong(stageBText(data)) else decodeTextChordSheet(stageBText(data), suffix)
            })
        }
        "osj" -> decodeOpenLpSongs(bytes)
        "ossong" -> if (zipped) readStageOpenSongZip(bytes) else decodeWorshipSongLyrics(bytes, "opensong")
        "ospres", "osservice" -> if (zipped) readStageOpenSongZip(bytes) else {
            decodeWorshipSongLyrics(bytes, "opensong") ?: stageBJoin(readStageOpenSet(stageBText(bytes)).map { it.body })
        }
        "sbs" -> decodeWorshipSongLyrics(bytes, "sbsong") // Same recognized binary content; not arbitrary .sbs files.
        "sbp", "sbpbackup" -> if (zipped) readStageSongbookPro(bytes, ext) else null
        "songpro" -> readStageSongPro(stageBText(bytes, legacy = true))
        else -> null
    }
}.getOrNull()

private fun stageBExtension(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

private fun stageBText(bytes: ByteArray, legacy: Boolean = false): String {
    require(bytes.size in 1..STAGE_B_FILE_LIMIT)
    val charset = when {
        bytes.size >= 2 && (
            (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()) ||
                (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())
            ) -> Charsets.UTF_16
        else -> Charsets.UTF_8
    }
    val text = runCatching { charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        .getOrElse { if (legacy) bytes.toString(Charset.forName("windows-1252")) else throw it }
    return text.removePrefix("\uFEFF").also { require('\u0000' !in it) }
}

private fun stageBJoin(text: Iterable<String?>): String? {
    val buffer = StringBuilder()
    for (value in text) {
        if (value.isNullOrBlank()) continue
        require(value.length + 2 <= STAGE_B_OUTPUT_LIMIT - buffer.length)
        if (buffer.isNotEmpty()) buffer.append("\n\n")
        buffer.append(value.trim())
    }
    return buffer.toString().takeIf(String::isNotBlank)
}

private val stageBOnsongMeta = Regex("""^(?:title|artist|author|composer|key|original key|capo|tempo|bpm|time(?: signature)?|flow|duration|book|number|topic|keywords|ccli|copyright|notes|midi|pitch|restrictions|transposition|album)\s*:""", RegexOption.IGNORE_CASE)
private val stageBOnsongSection = Regex("""^(?:\[?(?:verse|chorus|bridge|intro|outro|ending|instrumental|interlude|pre[ -]?chorus|refrain|solo|tag|vamp|hook)(?:\s*\d{1,2})?]?\s*:?|[VCBIE]\d{0,2}:)$""", RegexOption.IGNORE_CASE)
private val stageBChord = Regex("""(?:[A-G](?:[#b♯♭])?(?:(?:maj|min|dim|aug|sus|add|m|M)?[0-9]{0,2}){0,2}(?:\([^()]{1,14}\))?(?:/[A-G](?:[#b♯♭])?)?|N\.?C\.?)""")
private val stageBInlineBracket = Regex("""\[([^]\r\n]{1,30})]""")
private val stageBCommentLine = Regex("""^\([^()]*\)$""")
private val stageBWhite = Regex("""\s+""")

private fun readStageOnSong(source: String): String? {
    val first = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
    if (first.startsWith('{')) {
        decodeTextChordSheet(source, "cpm")?.let { return it }
    }
    val result = mutableListOf<String>()
    var started = false
    var afterPrelude = false
    var sawTitle = false
    for (raw in source.lineSequence()) {
        var text = raw.trim()
        if (text.isEmpty()) {
            if (sawTitle) afterPrelude = true
            continue
        }
        if (stageBOnsongMeta.containsMatchIn(text)) {
            sawTitle = true
            continue
        }
        if (stageBOnsongSection.matches(text) || (afterPrelude || started) &&
            text.endsWith(':') && text.length < 45 && text.count { it == ':' } == 1) {
            started = true
            continue
        }
        // The first section is metadata; the first ordinary line is the title.
        if (!afterPrelude && !started) {
            sawTitle = true
            continue
        }
        if (text.startsWith('#') || stageBCommentLine.matches(text) ||
            (text.startsWith('{') && text.endsWith('}'))) continue
        if (text.trim('|').trim().split(stageBWhite).all { it == "|" || stageBChord.matches(it) }) continue
        text = stageBInlineBracket.replace(text) { if (stageBChord.matches(it.groupValues[1])) "" else it.value }
        if (text.isNotBlank()) result += text.trim()
        require(result.size <= 16_384)
    }
    return result.joinToString("\n").takeIf(String::isNotBlank)
}

private fun readStageSongPro(source: String): String? {
    val lyricTags = setOf("1", "2", "3", "4", "5", "6", "7", "B", "C", "D")
    val allowedTags = lyricTags + setOf("A", "E", "G", "M", "N", "R", "O", "T")
    val songs = mutableListOf<String>()
    val verses = linkedMapOf<String, String>()
    var title = false
    var current = ""
    var order = emptyList<String>()
    val chunk = StringBuilder()
    fun writeChunk() {
        val content = chunk.toString().trim()
        chunk.setLength(0)
        when {
            current == "T" -> title = content.isNotBlank()
            current == "O" -> order = content.uppercase().split(Regex("""[\s,;-]+""")).filter { it in lyricTags }
            current in lyricTags && title && content.isNotBlank() -> {
                val words = if (content.startsWith("{\\rtf")) {
                    decodeGenericMarkupLyrics(content.toByteArray(Charset.forName("windows-1252")), "rtf")
                } else content
                if (!words.isNullOrBlank()) verses[current] = words
            }
        }
    }
    fun writeSong() {
        if (title && verses.isNotEmpty()) {
            val sequence = if (order.any { it in verses }) order.mapNotNull(verses::get) else verses.values.toList()
            stageBJoin(sequence)?.let { songs += it }
        }
        require(songs.size <= 256)
        title = false
        order = emptyList()
        verses.clear()
    }
    for (raw in source.lineSequence()) {
        val line = raw.trimEnd()
        if (line.startsWith('#')) {
            writeChunk()
            current = line.drop(1).trim().uppercase()
            if (current == "T" || current == "E") writeSong()
        } else if (current in allowedTags) {
            require(raw.length + 1 <= STAGE_B_OUTPUT_LIMIT - chunk.length)
            if (chunk.isNotEmpty()) chunk.append('\n')
            chunk.append(raw)
        }
    }
    writeChunk()
    writeSong()
    return stageBJoin(songs)
}

private fun stageBSafePath(path: String): Boolean = path.length in 1..1024 &&
    path.none { it == '\\' || it == ':' || it.isISOControl() } &&
    path.split('/').none { it.isEmpty() || it == "." || it == ".." }

private fun stageBZip(bytes: ByteArray, candidate: (String) -> Boolean): List<Pair<String, ByteArray>> {
    val entries = linkedMapOf<String, ByteArray>()
    val buffer = ByteArray(8192)
    var budget = 64 * 1024 * 1024
    var retained = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        repeat(4096) {
            val entry = zip.nextEntry ?: return@use
            val path = entry.name
            var data = if (!entry.isDirectory && stageBSafePath(path) && candidate(path) &&
                entry.size <= STAGE_B_FILE_LIMIT && entries.size < 256 && path !in entries) ByteArrayOutputStream() else null
            while (true) {
                val n = zip.read(buffer, 0, minOf(buffer.size, budget + 1))
                if (n < 0) break
                budget -= n
                require(budget >= 0)
                if (data != null) {
                    if (data.size() + n > STAGE_B_FILE_LIMIT || retained + data.size() + n > 8 * STAGE_B_FILE_LIMIT) {
                        data = null
                    } else data.write(buffer, 0, n)
                }
            }
            if (data != null && data.size() > 0) {
                retained += data.size()
                entries[path] = data.toByteArray()
            }
        }
    }
    return entries.toList()
}

private data class StageOpenSongGroup(val name: String?, val body: String?)
private fun readStageOpenSet(xml: String): List<StageOpenSongGroup> {
    if (xml.contains("<!DOCTYPE", true) || xml.contains("<!ENTITY", true)) return emptyList()
    val handler = object : DefaultHandler() {
        val route = ArrayDeque<String>()
        val groups = mutableListOf<StageOpenSongGroup>()
        private var groupOpen = false
        private var groupName: String? = null
        private var groupBody = StringBuilder()
        private var bodyOpen = false
        private var parts = 0

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = localName.orEmpty().ifBlank { qName.orEmpty() }
            require(uri.isNullOrEmpty() && route.size < 48 && ++parts < 32_768)
            route += name
            when (route.size) {
                1 -> require(name == "set")
                3 -> if (route[1] == "slide_groups" && name == "slide_group" && attributes.getValue("type") == "song") {
                    groupOpen = true
                    groupName = attributes.getValue("name")
                    groupBody = StringBuilder()
                }
                6 -> if (groupOpen && route[3] == "slides" && route[4] == "slide" && name == "body") {
                    bodyOpen = true
                    if (groupBody.isNotEmpty()) groupBody.append('\n')
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (bodyOpen && route.size == 6) {
                require(length <= STAGE_B_OUTPUT_LIMIT - groupBody.length)
                groupBody.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (route.size == 6) bodyOpen = false
            if (route.size == 3 && groupOpen) {
                groups += StageOpenSongGroup(groupName?.takeIf(String::isNotBlank), groupBody.toString().trim().takeIf(String::isNotBlank))
                groupOpen = false
                require(groups.size <= 256)
            }
            route.removeLast()
        }
    }
    return runCatching {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val reader = factory.newSAXParser().xmlReader
        listOf(
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd"
        ).forEach { name -> runCatching { reader.setFeature(name, false) } }
        reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External OpenSong resource") }
        reader.contentHandler = handler
        reader.errorHandler = handler
        reader.parse(InputSource(StringReader(xml)))
        handler.groups
    }.getOrDefault(emptyList())
}

private fun readStageOpenSongZip(bytes: ByteArray): String? {
    val entries = stageBZip(bytes) { path ->
        val ext = stageBExtension(path)
        ext in stageBOpenSongFiles || ext in stageBOpenSetFiles ||
            path.split('/').dropLast(1).any { it.equals("songs", true) || it.equals("sets", true) }
    }
    val songs = linkedMapOf<String, String>()
    val ambiguous = mutableSetOf<String>()
    val sets = mutableListOf<List<StageOpenSongGroup>>()
    for ((name, data) in entries) {
        val ext = stageBExtension(name)
        val text = decodeWorshipSongLyrics(data, "opensong")
        if (text != null) {
            val song = name.substringAfterLast('/').let { if (ext in stageBOpenSongFiles) it.substringBeforeLast('.') else it }
            val key = song.lowercase()
            if (songs.putIfAbsent(key, text) != null) ambiguous += key
        } else if (ext in stageBOpenSetFiles || name.split('/').dropLast(1).any { it.equals("sets", true) }) {
            val groups = runCatching { readStageOpenSet(stageBText(data)) }.getOrDefault(emptyList())
            if (groups.isNotEmpty()) sets += groups
        }
    }
    if (sets.isEmpty()) return stageBJoin(songs.values)
    for (key in ambiguous) songs.remove(key)
    // Resolve only unambiguous bundled basenames; never look up device paths or URLs.
    return stageBJoin(sets.flatten().map { group ->
        group.body ?: group.name?.takeUnless { it.any { ch -> ch == '/' || ch == '\\' || ch == ':' } }?.lowercase()?.let(songs::get)
    })
}

private val sbpVersion = Regex("""\d{1,6}(?:\.\d{1,6}){1,4}""")
private fun readStageSongbookPro(bytes: ByteArray, extension: String): String? {
    val members = stageBZip(bytes) { path ->
        path == "dataFile.txt" || extension == "sbp" && '/' !in path && stageBExtension(path) in setOf("txt", "json")
    }
    for ((_, data) in members.sortedBy { it.first != "dataFile.txt" }) {
        val source = runCatching { stageBText(data) }.getOrNull() ?: continue
        val line = source.substringBefore('\n').trim()
        val json = if (sbpVersion.matches(line)) source.substringAfter('\n', "").trim() else {
            if (extension != "sbp") continue
            source.trim()
        }
        if (!json.startsWith('{') || !json.endsWith('}') || !stageBBoundedJson(json)) continue
        val root = runCatching { JSONObject(json) }.getOrNull() ?: continue
        val songs = root.optJSONArray("songs") ?: continue
        if (songs.length() > 4096) continue
        val found = linkedMapOf<String, String>()
        val ambiguous = mutableSetOf<String>()
        for (i in 0 until songs.length()) {
            val row = songs.optJSONObject(i) ?: continue
            if (row.optBoolean("Deleted") || row.optInt("type", 1) != 1) continue
            val key = row.opt("Id")?.takeIf { it is String || it is Number }?.toString()?.takeIf(String::isNotBlank) ?: continue
            val content = row.opt("content") as? String ?: continue
            val text = decodeTextChordSheet(content, "chordtxt") ?: continue
            if (found.putIfAbsent(key, text) != null) ambiguous += key
        }
        for (id in ambiguous) found.remove(id)
        if (found.isEmpty()) continue
        if (extension == "sbp") {
            val sets = root.optJSONArray("sets")
            if (sets != null && sets.length() in 1..256) {
                val order = mutableListOf<String>()
                for (index in 0 until sets.length()) {
                    val set = sets.optJSONObject(index) ?: continue
                    if (set.optJSONObject("details")?.optBoolean("Deleted") == true) continue
                    val items = set.optJSONArray("contents") ?: continue
                    if (items.length() > 4096) continue
                    val current = (0 until items.length()).mapNotNull { i ->
                        items.optJSONObject(i)?.takeUnless { it.optBoolean("Deleted") || it.optInt("ItemType", 1) != 1 }
                            ?.let { row -> row.opt("SongId")?.toString()?.let(found::get)?.let { row.optInt("Order", i) to it } }
                    }.sortedBy { it.first }.map { it.second }
                    require(current.size <= 16_384 - order.size)
                    order += current
                }
                if (order.isNotEmpty()) return stageBJoin(order)
            }
        }
        return stageBJoin(found.values)
    }
    return null
}

// Android's JSON APIs may accept comments and parse containers recursively.
private fun stageBBoundedJson(json: String): Boolean {
    var escaped = false
    var string = false
    var depth = 0
    for (ch in json) {
        if (string) {
            if (escaped) escaped = false
            else if (ch == '\\') escaped = true
            else if (ch == '"') string = false
        } else when (ch) {
            '"' -> string = true
            '{', '[' -> if (++depth > 48) return false
            '}', ']' -> if (--depth < 0) return false
            '/', '#', '\'' -> return false
        }
    }
    return !string && depth == 0
}
