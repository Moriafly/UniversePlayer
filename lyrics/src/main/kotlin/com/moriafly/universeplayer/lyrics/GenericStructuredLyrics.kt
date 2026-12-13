package com.moriafly.universeplayer.lyrics

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import java.math.BigDecimal
import java.math.RoundingMode
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.events.CollectionStartEvent
import org.yaml.snakeyaml.events.Event
import org.yaml.snakeyaml.events.NodeEvent
import org.yaml.snakeyaml.events.ScalarEvent
import org.yaml.snakeyaml.nodes.NodeId
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver

private const val GENERIC_MAX_CHARS = 1_048_576
private const val GENERIC_MAX_DEPTH = 24
private const val GENERIC_MAX_ITEMS = 50_000
private const val GENERIC_MAX_LINES = 8_000
private const val GENERIC_MAX_STAMP = 1000L * 60 * 60 * 24 * 7

/**
 * Extract only recognized lyric fields/records from local JSON/YAML data. Never scan arbitrary
 * nested strings or interpret tags, aliases, links, templates, or scripting from the document.
 */
internal fun decodeGenericStructuredLyrics(source: String, extension: String): String? {
    if (source.length !in 1..GENERIC_MAX_CHARS || '\u0000' in source) return null
    val clean = source.removePrefix("\uFEFF")
    val ext = extension.trimStart('.').lowercase()
    return try {
        val parsed = when (ext) {
            "json" -> readGenericJson(clean)
            "yaml", "yml" -> readGenericYaml(clean)
            else -> return null
        }
        val map = parsed as? Map<*, *>
        val known = when {
            map == null -> null
            "version" in map && map["metadata"] is Map<*, *> && (map["lines"] is List<*> || map["plain"] is String) ->
                LyricsFormat.LYRICSFILE
            ext == "json" && "version" in map && map["info"] is Map<*, *> &&
                map["tags"] is Map<*, *> && (map["lyrics"] as? Map<*, *>)?.get("orig") is List<*> ->
                LyricsFormat.LDDC
            else -> null
        }
        if (known != null) return clean.takeIf { readStructuredLyrics(it, known).isNotEmpty() }
        val output = when {
            map != null -> readGenericRecord(map)
            parsed is List<*> -> structuredLines(parsed, trusted = false, spotify = false, synced = true)
                ?.let(::karaokeImportSource)
            else -> null
        }
        output?.takeIf { it.length <= GENERIC_MAX_CHARS && '\u0000' !in it && it.isNotBlank() }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: YAMLException) {
        null
    }
}

private fun rejectStructuredData(): Nothing = throw IllegalArgumentException("Malformed or oversized lyric data")

private fun readGenericJson(source: String): Any? {
    JsonReader(StringReader(source)).use { reader ->
        var items = 0
        fun value(depth: Int): Any? {
            if (depth > GENERIC_MAX_DEPTH || ++items > GENERIC_MAX_ITEMS) rejectStructuredData()
            return when (reader.peek()) {
                JsonToken.BEGIN_ARRAY -> buildList {
                    reader.beginArray()
                    while (reader.hasNext()) add(value(depth + 1))
                    reader.endArray()
                }
                JsonToken.BEGIN_OBJECT -> buildMap {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        if (containsKey(key) || key.length > 256) rejectStructuredData()
                        put(key, value(depth + 1))
                    }
                    reader.endObject()
                }
                JsonToken.STRING -> reader.nextString()
                // Keep the representation for lossless decimal handling and distinguish from lyric text.
                JsonToken.NUMBER -> GenericNumber(reader.nextString())
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NULL -> { reader.nextNull(); null }
                else -> rejectStructuredData()
            }
        }
        val result = value(0)
        if (reader.peek() != JsonToken.END_DOCUMENT) rejectStructuredData()
        return result
    }
}

private data class GenericNumber(val value: String)

private fun readGenericYaml(source: String): Any? {
    val loader = LoaderOptions().apply {
        isAllowDuplicateKeys = false
        allowRecursiveKeys = false
        maxAliasesForCollections = 0
        codePointLimit = GENERIC_MAX_CHARS
        nestingDepthLimit = GENERIC_MAX_DEPTH
    }
    val dumper = DumperOptions()
    // Scalars remain strings: YAML 1.1 coercions such as "on", dates, sexagesimal,
    // and locale numbers would otherwise silently alter lyric content.
    val resolver = object : Resolver() {
        override fun resolve(kind: NodeId?, value: String?, implicit: Boolean): Tag =
            if (kind == NodeId.scalar) Tag.STR else super.resolve(kind, value, implicit)
    }
    val yaml = Yaml(SafeConstructor(loader), Representer(dumper), dumper, loader, resolver)
    var events = 0
    var depth = 0
    for (event in yaml.parse(StringReader(source))) {
        if (++events > GENERIC_MAX_ITEMS * 2 || event.eventId == Event.ID.Alias ||
            event is NodeEvent && event.anchor != null ||
            event is ScalarEvent && event.tag != null ||
            event is CollectionStartEvent && event.tag != null
        ) rejectStructuredData()
        when (event.eventId) {
            Event.ID.SequenceStart, Event.ID.MappingStart -> if (++depth > GENERIC_MAX_DEPTH) rejectStructuredData()
            Event.ID.SequenceEnd, Event.ID.MappingEnd -> depth--
            else -> Unit
        }
    }
    return yaml.load<Any?>(source)
}

private val genericTimedString = Regex("""(?m)^\s*(?:\[[0-9]{1,6}:[0-9]{1,2}(?:[.:][0-9]{1,3})?]|[0-9]{1,3}:[0-9]{2}:[0-9]{2}[,.][0-9]{3}\s+-->)""")

private fun normalizeGenericString(text: String): String =
    text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').trim()

// LRCLIB's endpoint returns syncedLyrics as LRC and plainLyrics as a fallback:
// https://lrclib.net/docs
private fun readGenericRecord(record: Map<*, *>): String? {
    (record["syncedLyrics"] as? String)?.let { raw ->
        val synced = normalizeGenericString(raw)
        if (genericTimedString.containsMatchIn(synced) && parseLyrics(synced).any { it.timeMillis >= 0 }) return synced
    }
    (record["plainLyrics"] as? String)?.let { normalizeGenericString(it).takeIf(String::isNotBlank)?.let { text -> return text } }

    return when (val lyrics = record["lyrics"]) {
        is String -> normalizeGenericString(lyrics).takeIf(String::isNotBlank)
        is List<*> -> structuredLines(lyrics, trusted = true, spotify = false, synced = true)?.let(::karaokeImportSource)
        is Map<*, *> -> {
            val lines = lyrics["lines"] as? List<*> ?: return null
            val syncType = (lyrics["syncType"] as? String)?.uppercase()
            val spotify = syncType in setOf("LINE_SYNCED", "UNSYNCED", "SYLLABLE_SYNCED")
            structuredLines(lines, trusted = true, spotify = spotify, synced = syncType != "UNSYNCED")
                ?.let(::karaokeImportSource)
        }
        else -> {
            val lines = record["lines"] as? List<*> ?: return null
            val syncType = (record["syncType"] as? String)?.uppercase()
            val spotify = syncType in setOf("LINE_SYNCED", "UNSYNCED", "SYLLABLE_SYNCED")
            structuredLines(lines, trusted = spotify, spotify = spotify, synced = syncType != "UNSYNCED")
                ?.let(::karaokeImportSource)
        }
    }
}

private val explicitStartMs = listOf("startTimeMs", "startTimeMillis", "startMs", "timeMs", "timestampMs", "timeMillis", "startMillis", "start_ms", "time_ms", "start_time_ms")
private val explicitEndMs = listOf("endTimeMs", "endTimeMillis", "endMs", "endMillis", "stopTimeMs", "stopMs", "end_ms", "stop_ms", "end_time_ms")
private val startSeconds = listOf("startSeconds", "timeSeconds", "startTime", "timestamp", "time", "start")
private val endSeconds = listOf("endSeconds", "endTime", "end", "stop")
private val clockTime = Regex("""(?:(\d{1,4}):)?(\d{1,5}):([0-5]?\d)(?:[.,](\d{1,3}))?""")
private val decimalTime = Regex("""[0-9]{1,10}(?:\.[0-9]{1,9})?""")

private fun normalizeGenericTime(value: Any?, millis: Boolean): Long? {
    val text = (if (value is GenericNumber) value.value else value as? String) ?: return null
    if (text.length !in 1..32) return null
    val body = text.trim().removeSurrounding("[", "]")
    clockTime.matchEntire(body)?.let { clock ->
        val hours = clock.groupValues[1].toLongOrNull()
        val minutes = clock.groupValues[2].toLong()
        if (hours != null && minutes >= 60) return null
        val seconds = clock.groupValues[3].toLong()
        val fraction = clock.groupValues[4].padEnd(3, '0').toLongOrNull() ?: 0
        return (((hours ?: 0) * 60 + minutes) * 60_000 + seconds * 1_000 + fraction)
            .takeIf { it <= GENERIC_MAX_STAMP }
    }
    if (!decimalTime.matches(body)) return null
    val time = (BigDecimal(body) * if (millis) BigDecimal.ONE else BigDecimal("1000"))
        .setScale(0, RoundingMode.HALF_UP).longValueExact()
    return time.takeIf { it <= GENERIC_MAX_STAMP }
}

private fun readGenericTime(line: Map<*, *>, millis: List<String>, seconds: List<String>): Long? =
    millis.firstNotNullOfOrNull { normalizeGenericTime(line[it], true) }
        ?: seconds.firstNotNullOfOrNull { normalizeGenericTime(line[it], false) }

private fun readGenericText(line: Map<*, *>, vararg candidates: String): String? =
    candidates.firstNotNullOfOrNull { name ->
        (line[name] as? String)?.let(::normalizeGenericString)?.takeIf(String::isNotBlank)
    }

private fun structuredLines(raw: List<*>, trusted: Boolean, spotify: Boolean, synced: Boolean): List<LyricLine>? {
    if (raw.size !in 1..GENERIC_MAX_LINES) return null
    val result = ArrayList<LyricLine>()
    var chars = 0
    for (entry in raw) {
        if (trusted && !spotify && entry is String) {
            val text = normalizeGenericString(entry)
            if (text.isNotBlank()) {
                chars += text.length
                if (chars > GENERIC_MAX_CHARS) return null
                result += LyricLine(-1, text)
            }
            continue
        }
        val row = entry as? Map<*, *> ?: continue
        val stamp = if (synced) readGenericTime(row, explicitStartMs, startSeconds) else null
        if (spotify && synced && stamp == null) continue
        val end = if (stamp == null) null else readGenericTime(row, explicitEndMs, endSeconds)?.takeIf { it > stamp }
        val primaryField = if (spotify) readGenericText(row, "words")
            else readGenericText(row, "lyric", "lyrics", "original", "text", "words", "line")
        val text = primaryField ?: continue
        val translation = readGenericText(row, "translation", "translated", "translatedText")
        val pronunciation = readGenericText(row, "romanization", "pronunciation", "transliteration", "pinyin")
        val explicitlyLyric = listOf("lyric", "lyrics", "original", "words").any { row[it] is String }
        if (!trusted && stamp == null && translation == null && pronunciation == null && !explicitlyLyric) continue
        chars += text.length + (translation?.length ?: 0) + (pronunciation?.length ?: 0)
        if (chars > GENERIC_MAX_CHARS) return null
        val companions = buildList {
            translation?.takeIf { it != text }?.let { add(LyricCompanion(LyricCompanionKind.TRANSLATION, it)) }
            pronunciation?.takeIf { it != text }?.let { add(LyricCompanion(LyricCompanionKind.PRONUNCIATION, it)) }
        }
        result += LyricLine(stamp ?: -1, text, companions = companions, endMillis = end)
    }
    return result.takeIf { it.isNotEmpty() }
}
