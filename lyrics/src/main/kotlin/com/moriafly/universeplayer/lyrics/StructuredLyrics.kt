package com.moriafly.universeplayer.lyrics

import org.json.JSONArray
import org.json.JSONObject
import java.io.StringReader
import java.math.BigInteger
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.AbstractConstruct
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.events.Event
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.NodeId
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver

private val lyricifyHeader = Regex("""^\[type:LyricifyLines]$""", RegexOption.IGNORE_CASE)
private val lylRow = Regex("""^\[(\d+),(\d+)](.*)$""")
private val lysProperty = Regex("""^\[([0-8])]""")
private val lysMark = Regex("""\((\d+),(\d+)\)""")
private val lqeSection = Regex("""^\[(lyrics|translation|pronunciation):([^]]*)]$""", RegexOption.IGNORE_CASE)
private const val LQE_HEADER = "[Lyricify Quick Export]"
private const val MAX_STRUCTURE_SIZE = 1024 * 1024
private const val MAX_STRUCTURE_DEPTH = 24
private val yamlDecimal = Regex("""[+-]?[0-9]+""")
private val yamlOctal = Regex("""0o[0-7]+""")
private val yamlHex = Regex("""0x[0-9a-fA-F]+""")
private val yamlVersionKey = Regex("""(?m)^[ \t]*(?:version|"version"|'version')[ \t]*:""")
private val yamlMetadataKey = Regex("""(?m)^[ \t]*(?:metadata|"metadata"|'metadata')[ \t]*:""")
private val yamlContentKey = Regex("""(?m)^[ \t]*(?:lines|plain|"lines"|"plain"|'lines'|'plain')[ \t]*:""")

private fun newLyricsfileYaml(): Yaml {
    val loader = LoaderOptions().apply {
        isAllowDuplicateKeys = false
        allowRecursiveKeys = false
        maxAliasesForCollections = 0
        codePointLimit = MAX_STRUCTURE_SIZE
        nestingDepthLimit = MAX_STRUCTURE_DEPTH
    }
    val dumper = DumperOptions()
    // The core-schema words "on", "off", "yes", "no", and ISO dates are
    // ordinary text in Lyricsfile; SnakeYAML defaults to YAML 1.1 inference.
    val resolver = object : Resolver() {
        override fun resolve(kind: NodeId, value: String?, implicit: Boolean): Tag {
            val tag = super.resolve(kind, value, implicit)
            if (value == null) return tag
            if (kind == NodeId.scalar && implicit && isYamlInteger(value)) return Tag.INT
            return if (tag == Tag.TIMESTAMP || tag == Tag.INT ||
                (tag == Tag.BOOL && !value.equals("true", true) && !value.equals("false", true))
            ) Tag.STR else tag
        }
    }
    val constructor = object : SafeConstructor(loader) {
        init {
            yamlConstructors[Tag.INT] = object : AbstractConstruct() {
                override fun construct(node: Node): Number {
                    val value = (node as ScalarNode).value
                    val number = when {
                        yamlDecimal.matches(value) -> BigInteger(value)
                        yamlOctal.matches(value) -> BigInteger(value.drop(2), 8)
                        yamlHex.matches(value) -> BigInteger(value.drop(2), 16)
                        else -> throw IllegalArgumentException("Invalid Lyricsfile integer")
                    }
                    return if (number.bitLength() <= 63) number.toLong() else number
                }
            }
        }
    }
    return Yaml(constructor, Representer(dumper), dumper, loader, resolver)
}

private fun isYamlInteger(value: String): Boolean =
    yamlDecimal.matches(value) || yamlOctal.matches(value) || yamlHex.matches(value)

internal fun detectStructuredLyrics(source: String): LyricsFormat? {
    val first = source.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
    if (first.equals(LQE_HEADER, true)) return LyricsFormat.LQE
    if (source.lineSequence().takeWhile { !lylRow.matches(it.trim()) }.any { lyricifyHeader.matches(it.trim()) }) {
        return LyricsFormat.LYL
    }
    if (first.startsWith('{') && lddcRoot(source) != null) return LyricsFormat.LDDC
    // Confirm the schema's shape, not the file extension or a single YAML key.
    if (yamlVersionKey.containsMatchIn(source) && yamlMetadataKey.containsMatchIn(source) &&
        (yamlContentKey.containsMatchIn(source) || lyricsfileRoot(source) != null)
    ) return LyricsFormat.LYRICSFILE
    if ((first.startsWith('{') || first.startsWith("---")) && source.contains("metadata") &&
        source.contains("version") && lyricsfileRoot(source) != null
    ) return LyricsFormat.LYRICSFILE
    if (source.lineSequence().any {
            val row = it.trim()
            val property = lysProperty.find(row)
            property != null && lysMark.containsMatchIn(row.substring(property.value.length))
        }
    ) {
        return LyricsFormat.LYS
    }
    return null
}

internal fun readStructuredLyrics(source: String, format: LyricsFormat): List<LyricLine> {
    if (source.length > MAX_STRUCTURE_SIZE) return emptyList()
    return when (format) {
        LyricsFormat.LQE -> readLqe(source)
        LyricsFormat.LYL -> readLyl(source)
        LyricsFormat.LYS -> readLys(source)
        LyricsFormat.LDDC -> readLddc(source)
        LyricsFormat.LYRICSFILE -> readLyricsfile(source)
        else -> emptyList()
    }
}

private fun readLyl(source: String): List<LyricLine> = source.lineSequence().mapNotNull { row ->
    val (start, end, text) = lylRow.matchEntire(row.trim())?.destructured ?: return@mapNotNull null
    val startMs = start.toLongOrNull() ?: return@mapNotNull null
    val endMs = end.toLongOrNull()?.takeIf { it >= startMs } ?: return@mapNotNull null
    text.takeIf(String::isNotBlank)?.let { LyricLine(startMs, it, endMillis = endMs) }
}.sortedBy(LyricLine::timeMillis).toList()

private fun readLys(source: String): List<LyricLine> {
    val result = mutableListOf<LyricLine>()
    var lastMainIndex: Int? = null
    for (raw in source.lineSequence()) {
        val row = raw.trim()
        val property = lysProperty.find(row)?.groupValues?.get(1)?.toIntOrNull() ?: continue
        val body = row.substring(3)
        val text = StringBuilder()
        val ranges = mutableListOf<LyricWord>()
        var cursor = 0
        for (mark in lysMark.findAll(body)) {
            val begin = text.length
            text.append(body, cursor, mark.range.first)
            cursor = mark.range.last + 1
            val start = mark.groupValues[1].toLongOrNull() ?: continue
            val duration = mark.groupValues[2].toLongOrNull()?.takeIf { it <= Long.MAX_VALUE - start } ?: continue
            if (text.length > begin) ranges += LyricWord(start, begin, text.length, start + duration)
        }
        text.append(body, cursor, body.length)
        if (ranges.isEmpty() || text.isBlank()) continue
        val start = ranges.minOf { it.timeMillis }
        val end = ranges.maxOf { it.endMillis ?: it.timeMillis }
        val main = lastMainIndex
        // The existing model has background text but no separate word clock for it.
        if (property in 6..8 && main != null) {
            val prior = result[main]
            result[main] = prior.copy(companions = prior.companions +
                LyricCompanion(LyricCompanionKind.BACKGROUND, text.toString()))
        } else {
            lastMainIndex = result.size
            result += LyricLine(start, text.toString(), ranges, endMillis = end)
        }
    }
    return result.sortedBy(LyricLine::timeMillis)
}

private data class LqeBlock(val kind: String, val format: String, val source: String)

private fun readLqe(source: String): List<LyricLine> {
    val blocks = mutableListOf<LqeBlock>()
    var section: MatchResult? = null
    val content = StringBuilder()
    fun finish() {
        val match = section ?: return
        val format = match.groupValues[2].splitToSequence(',')
            .map { it.trim().split('@', limit = 2) }
            .firstOrNull { it.first().equals("format", true) }?.getOrNull(1)?.trim()?.lowercase() ?: "lrc"
        blocks += LqeBlock(match.groupValues[1].lowercase(), format, content.toString())
        content.setLength(0)
    }
    for (line in source.lineSequence()) {
        val next = lqeSection.matchEntire(line.trim())
        if (next != null) {
            finish()
            section = next
        } else if (section != null) {
            content.appendLine(line)
        } else if (line.trim().startsWith("[version:", true) && !line.trim().equals("[version:1.0]", true)) {
            return emptyList()
        }
    }
    finish()
    fun parseBlock(block: LqeBlock): List<LyricLine> = when (block.format) {
        "lyricify syllable", "lyricify syllables", "lys" -> readLys(block.source)
        "lyricify lines", "lyl" -> readLyl(block.source)
        else -> {
            val actualFormat = lyricsFormat(block.source)
            val expected = when (block.format) {
                "lrc", "lrc a2", "alrc", "enhanced lrc" -> LyricsFormat.LRC
                "spl" -> LyricsFormat.SPL
                "ttml" -> LyricsFormat.TTML
                "qrc" -> LyricsFormat.QRC
                "yrc" -> LyricsFormat.YRC
                "krc" -> LyricsFormat.KRC
                else -> null
            }
            // Do not recursively decode another container hidden in a section.
            when {
                expected == LyricsFormat.SPL && actualFormat == LyricsFormat.LRC -> readSpl(block.source)
                actualFormat == expected || (expected == LyricsFormat.LRC && actualFormat == LyricsFormat.TEXT) ->
                    parseLyrics(block.source)
                else -> emptyList()
            }
        }
    }
    var lines = blocks.firstOrNull { it.kind == "lyrics" }?.let(::parseBlock).orEmpty()
    for (track in blocks.filter { it.kind != "lyrics" }) {
        val kind = if (track.kind == "translation") LyricCompanionKind.TRANSLATION else LyricCompanionKind.PRONUNCIATION
        lines = addTrack(lines, parseBlock(track), kind)
    }
    return lines
}

private fun addTrack(
    lines: List<LyricLine>,
    track: List<LyricLine>,
    kind: LyricCompanionKind,
): List<LyricLine> {
    if (track.isEmpty()) return lines
    val byTime = track.filter { it.timeMillis >= 0 }.groupBy(LyricLine::timeMillis)
    val mainCounts = lines.groupingBy(LyricLine::timeMillis).eachCount()
    return lines.mapIndexed { index, line ->
        val row = track.getOrNull(index).takeIf {
            track.size == lines.size && it != null &&
                (it.timeMillis == line.timeMillis || it.timeMillis < 0)
        } ?: byTime[line.timeMillis]?.singleOrNull().takeIf { mainCounts[line.timeMillis] == 1 }
        if (row == null || row.text.isBlank()) line else {
            line.copy(companions = (line.companions + LyricCompanion(kind, row.text)).distinct())
        }
    }
}

private fun lyricsfileRoot(source: String): Map<*, *>? {
    if (source.length > MAX_STRUCTURE_SIZE) return null
    return runCatching {
        val yaml = newLyricsfileYaml()
        // No alias expansion (including scalar aliases) in an imported file.
        if (yaml.parse(StringReader(source)).any { it.eventId == Event.ID.Alias }) return null
        (yaml.load<Any?>(source) as? Map<*, *>)?.takeIf {
            it["metadata"] is Map<*, *> && "version" in it &&
                (it["lines"] is List<*> || it["plain"] is String || (it["metadata"] as Map<*, *>)["instrumental"] == true)
        }
    }.getOrNull()
}

private fun timestamp(value: Any?): Long? = when (value) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}?.takeIf { it >= 0 }

private fun readLyricsfile(source: String): List<LyricLine> {
    val root = lyricsfileRoot(source) ?: return emptyList()
    if (root["version"] != "1.0") return emptyList()
    val metadata = root["metadata"] as Map<*, *>
    if (metadata["instrumental"] == true) return emptyList()
    val lines = (root["lines"] as? List<*>)?.mapNotNull { entry ->
        val row = entry as? Map<*, *> ?: return@mapNotNull null
        val text = row["text"] as? String ?: return@mapNotNull null
        val start = timestamp(row["start_ms"]) ?: return@mapNotNull null
        val end = timestamp(row["end_ms"])?.takeIf { it >= start }
        val words = mutableListOf<LyricWord>()
        val joined = StringBuilder()
        for (word in (row["words"] as? List<*>).orEmpty()) {
            val fields = word as? Map<*, *> ?: continue
            val segment = fields["text"] as? String ?: continue
            val begin = joined.length
            joined.append(segment)
            val time = timestamp(fields["start_ms"]) ?: continue
            if (joined.length > begin) {
                words += LyricWord(time, begin, joined.length, timestamp(fields["end_ms"])?.takeIf { it >= time })
            }
        }
        // Use the specified full text; mismatching word offsets cannot highlight it safely.
        LyricLine(start, text, words.takeIf { joined.toString() == text && words.size == (row["words"] as? List<*>)?.size }.orEmpty(),
            endMillis = end)
    }.orEmpty().sortedBy(LyricLine::timeMillis)
    if (lines.isNotEmpty()) return lines
    return (root["plain"] as? String).orEmpty().lineSequence().filterNot(String::isBlank)
        .map { LyricLine(-1, it) }.toList()
}

private fun lddcRoot(source: String): JSONObject? {
    if (!source.trimStart().startsWith('{') || source.length > MAX_STRUCTURE_SIZE || !hasBoundedJsonDepth(source)) return null
    return runCatching { JSONObject(source) }.getOrNull()?.takeIf {
        it.opt("version") is Int && it.optJSONObject("info") != null && it.optJSONObject("tags") != null &&
            it.optJSONObject("lyrics") != null
    }
}

private fun hasBoundedJsonDepth(source: String): Boolean {
    var depth = 0
    var quote: Char? = null
    var escaped = false
    for (char in source) {
        if (quote != null) {
            if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == quote) quote = null
        } else when (char) {
            '"' -> quote = char
            // Android's JSON tokenizer also accepts comments and single quotes.
            // LDDC writes strict JSON; reject those so they cannot hide nesting.
            '#', '/', '\'' -> return false
            '{', '[' -> if (++depth > MAX_STRUCTURE_DEPTH) return false
            '}', ']' -> if (--depth < 0) return false
        }
    }
    return depth == 0 && quote == null
}

private fun readLddc(source: String): List<LyricLine> {
    val root = lddcRoot(source) ?: return emptyList()
    if (root.optInt("version", -1) !in 0..1) return emptyList()
    val tracks = root.optJSONObject("lyrics") ?: return emptyList()
    var lines = readLddcTrack(tracks.optJSONArray("orig"))
    lines = addTrack(lines, readLddcTrack(tracks.optJSONArray("ts")), LyricCompanionKind.TRANSLATION)
    lines = addTrack(lines, readLddcTrack(tracks.optJSONArray("roma")), LyricCompanionKind.PRONUNCIATION)
    return lines.sortedBy(LyricLine::timeMillis)
}

private fun readLddcTrack(track: JSONArray?): List<LyricLine> = buildList {
    if (track == null) return@buildList
    for (i in 0 until track.length()) {
        val line = track.optJSONArray(i) ?: continue
        val source = line.optJSONArray(2) ?: continue
        val text = StringBuilder()
        val words = mutableListOf<LyricWord>()
        for (j in 0 until source.length()) {
            val word = source.optJSONArray(j) ?: continue
            val segment = word.opt(2) as? String ?: continue
            val begin = text.length
            text.append(segment)
            val time = timestamp(word.opt(0)) ?: continue
            if (text.length > begin) {
                words += LyricWord(time, begin, text.length, timestamp(word.opt(1))?.takeIf { it >= time })
            }
        }
        if (text.isBlank()) continue
        val start = timestamp(line.opt(0)) ?: words.minOfOrNull(LyricWord::timeMillis) ?: -1
        val end = timestamp(line.opt(1))?.takeIf { start >= 0 && it >= start }
        add(LyricLine(start, text.toString(), words, endMillis = end))
    }
}
