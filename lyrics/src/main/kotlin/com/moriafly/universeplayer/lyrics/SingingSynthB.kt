package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import org.xmlpull.v1.XmlPullParserException

internal const val MAX_SYNTH_B_FILE_BYTES = 16 * 1024 * 1024
private const val SYNTH_SCORE_BYTES = 4 * 1024 * 1024
private const val SYNTH_LIMIT = 12_000
private const val SYNTH_TICKS_LIMIT = 100_000_000L
private data class SynthNote(val start: Long, val end: Long, val text: String)
private data class SynthTempo(val start: Long, val bpm: Double)
private data class SynthScore(val notes: List<SynthNote>, val tempos: List<SynthTempo>, val resolution: Int = 480)

internal fun decodeSingingSynthBLyrics(bytes: ByteArray, extension: String): String? = try {
    if (bytes.size !in 1..MAX_SYNTH_B_FILE_BYTES) null
    else when (extension.lowercase(Locale.ROOT).removePrefix(".")) {
        "tlp" -> readTuneLab(synthJson(bytes))
        "tlpx" -> readTuneLab(SynthCbor(bytes).readRoot())
        "vog" -> synthZipMember(bytes, "chart.json")?.let { readVogen(synthJson(it)) }
        "vfp" -> synthZipMember(bytes, "project.json")?.let { readVoxFactory(synthJson(it)) }
        "vpr", "vprx" -> synthZipMember(bytes, "Project/sequence.json")?.let {
            readVocaloidJson(synthJson(it), extension.endsWith("x", true))
        }
        "tssln", "tsmsln", "tssprj" -> readVoiSona(bytes, extension.lowercase(Locale.ROOT).removePrefix("."))
        "vsqx" -> readVsqx(bytes)
        "vsq" -> readVsq(bytes)
        "ufdata" -> readUfData(synthJson(bytes))
        "ust" -> readUst(bytes)
        "ustx" -> readUstx(bytes)
        else -> null
    }?.let(::renderSynthScore)
} catch (_: IllegalArgumentException) {
    null
} catch (_: JSONException) {
    null
} catch (_: YAMLException) {
    null
} catch (_: XmlPullParserException) {
    null
} catch (_: java.nio.BufferUnderflowException) {
    null
} catch (_: java.io.IOException) {
    null
}

private fun synthFail(): Nothing = throw IllegalArgumentException("Invalid or unsupported singing score")

private fun synthText(bytes: ByteArray, charset: Charset = Charsets.UTF_8): String? {
    if (bytes.size !in 1..SYNTH_SCORE_BYTES) return null
    return try {
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            .removePrefix("\uFEFF").takeIf { '\u0000' !in it }
    } catch (_: CharacterCodingException) {
        null
    }
}

private fun synthJson(bytes: ByteArray): JSONObject {
    val text = synthText(bytes) ?: synthFail()
    var depth = 0
    var quote = false
    var escaped = false
    for (c in text) {
        if (quote) {
            if (escaped) escaped = false
            else if (c == '\\') escaped = true
            else if (c == '"') quote = false
        } else when (c) {
            '"' -> quote = true
            '{', '[' -> require(++depth <= 48)
            '}', ']' -> require(--depth >= 0)
        }
    }
    require(!quote && depth == 0)
    return JSONObject(text)
}

private fun JSONArray.objects(): List<JSONObject> {
    require(length() <= SYNTH_LIMIT)
    return (0 until length()).map { getJSONObject(it) }
}

private fun JSONObject.number(key: String): Long = when (val value = opt(key)) {
    is Number -> if (value.toDouble().isFinite() && value.toDouble() == value.toLong().toDouble()) value.toLong() else synthFail()
    is String -> value.toLongOrNull() ?: synthFail()
    else -> synthFail()
}

private fun synthNote(start: Long, length: Long, text: String): SynthNote? {
    require(start in 0..SYNTH_TICKS_LIMIT && length in 1..SYNTH_TICKS_LIMIT - start)
    require(text.length <= 8192)
    val lyric = text.trim()
    return lyric.takeIf { it.isNotBlank() && it.any { ch -> !ch.isISOControl() } }
        ?.let { SynthNote(start, start + length, it) }
}

private fun synthNotes(block: (MutableList<SynthNote>) -> Unit): List<SynthNote> =
    mutableListOf<SynthNote>().also(block).also { require(it.size <= SYNTH_LIMIT) }

private fun MutableList<SynthNote>.addSynthNote(note: SynthNote?) {
    if (note != null) {
        require(size < SYNTH_LIMIT)
        add(note)
    }
}

private fun renderSynthScore(score: SynthScore): String? {
    if (score.notes.isEmpty() || score.tempos.isEmpty() || score.resolution !in 1..10000) return null
    val ticks = score.tempos.onEach {
        require(it.start in 0..SYNTH_TICKS_LIMIT && it.bpm.isFinite() && it.bpm in 1.0..10_000.0)
    }.associateBy(SynthTempo::start).values.sortedBy(SynthTempo::start)
    if (ticks.first().start != 0L) return null // Do not guess timing before a declared tempo.
    val accum = DoubleArray(ticks.size)
    for (i in 1 until ticks.size) {
        accum[i] = accum[i - 1] + (ticks[i].start - ticks[i - 1].start) * 60_000.0 / score.resolution / ticks[i - 1].bpm
    }
    fun stamp(tick: Long): Long {
        val bin = ticks.binarySearchBy(tick, selector = SynthTempo::start)
        val i = if (bin >= 0) bin else -bin - 2
        return (accum[i] + (tick - ticks[i].start) * 60_000.0 / score.resolution / ticks[i].bpm).roundToLong()
    }
    return karaokeImportSource(score.notes.sortedBy(SynthNote::start).mapNotNull {
        val start = stamp(it.start)
        val end = stamp(it.end)
        if (start > 86_400_000L) null else LyricLine(start, it.text, endMillis = end.takeIf { t -> t > start })
    })
}

// UtaFormatix Data v1: JSON, 480 ticks per beat, absolute tickOn/tickOff.
private fun readUfData(data: JSONObject): SynthScore? {
    if (data.optInt("formatVersion") != 1) return null
    val project = data.getJSONObject("project")
    val tempos = project.getJSONArray("tempos").objects().map { SynthTempo(it.number("tick"), it.getDouble("bpm")) }
    val notes = synthNotes { out ->
        for (track in project.getJSONArray("tracks").objects()) for (note in track.getJSONArray("notes").objects()) {
            val start = note.number("tickOn")
            val end = note.number("tickOff")
            if (end > start) out.addSynthNote(synthNote(start, end - start, note.getString("lyric")))
        }
    }
    return SynthScore(notes, tempos)
}

// OpenUtau's UTF-8 YAML 1.2 project voice part positions and notes, never external audio/voicebanks.
private fun readUstx(bytes: ByteArray): SynthScore? {
    val text = synthText(bytes) ?: return null
    if (text.lineSequence().take(100).none { it.startsWith("ustx_version:") }) return null
    val options = LoaderOptions().apply {
        isAllowDuplicateKeys = false
        maxAliasesForCollections = 0
        nestingDepthLimit = 32
        codePointLimit = SYNTH_SCORE_BYTES
    }
    val doc = Yaml(SafeConstructor(options)).load<Any>(text) as? Map<*, *> ?: return null
    fun Map<*, *>.integer(key: String): Long = (this[key] as? Number)?.toLong() ?: synthFail()
    fun Map<*, *>.items(key: String): List<Map<*, *>> {
        val list = this[key] as? List<*> ?: synthFail()
        require(list.size <= SYNTH_LIMIT)
        return list.map { it as? Map<*, *> ?: synthFail() }
    }
    val tempos = doc.items("tempos").map {
        SynthTempo(it.integer("position"), (it["bpm"] as? Number)?.toDouble() ?: synthFail())
    }
    val notes = synthNotes { out ->
        for (part in doc.items("voice_parts")) {
            val base = part.integer("position")
            require(base in 0..SYNTH_TICKS_LIMIT)
            for (note in part.items("notes")) {
                val start = note.integer("position")
                require(start in 0..SYNTH_TICKS_LIMIT - base)
                val lyric = note["lyric"] as? String ?: continue
                out.addSynthNote(synthNote(base + start, note.integer("duration"), lyric))
            }
        }
    }
    return SynthScore(notes, tempos, (doc["resolution"] as? Number)?.toInt() ?: 480)
}

// UTAU full .ust song, sequential 480-PPQ events and note-local tempo changes.
private val ustNumeric = Regex("""\[#\d{4,8}]""")
private fun readUst(bytes: ByteArray): SynthScore? {
    val text = synthText(bytes) ?: synthText(bytes, Charset.forName("windows-31j")) ?: return null
    var section = ""
    var tick = 0L
    var initialTempo: Double? = null
    val tempos = mutableListOf<SynthTempo>()
    val notes = mutableListOf<SynthNote>()
    val fields = LinkedHashMap<String, String>()
    var score = false
    fun finish() {
        if (section == "[#SETTING]") {
            score = true
            initialTempo = fields["Tempo"]?.toDoubleOrNull()
        }
        if (ustNumeric.matches(section)) {
            val length = fields["Length"]?.toLongOrNull() ?: synthFail()
            require(length in 1..SYNTH_TICKS_LIMIT - tick && notes.size < SYNTH_LIMIT && tempos.size < SYNTH_LIMIT)
            fields["Tempo"]?.toDoubleOrNull()?.let { tempos += SynthTempo(tick, it) }
            val lyric = fields["Lyric"] ?: synthFail()
            if (!lyric.equals("R", true)) notes.addSynthNote(synthNote(tick, length, lyric))
            tick += length
        }
        fields.clear()
    }
    for (item in text.lineSequence()) {
        val row = item.trim()
        if (row.startsWith("[#") && row.endsWith(']')) {
            finish()
            section = row
        } else {
            val assignment = row.indexOf('=')
            if (assignment > 0) {
                val key = row.substring(0, assignment)
                if (key in setOf("Length", "Tempo", "Lyric")) fields[key] = row.substring(assignment + 1)
            }
        }
    }
    finish()
    if (!score) return null
    return SynthScore(notes, listOfNotNull(initialTempo?.let { SynthTempo(0, it) }) + tempos)
}

private fun Float.tick() = toDouble().tick()
private fun Double.tick(): Long {
    require(isFinite() && this in -SYNTH_TICKS_LIMIT.toDouble()..SYNTH_TICKS_LIMIT.toDouble())
    return roundToLong()
}

private fun readTuneLab(project: JSONObject): SynthScore {
    require(project.has("version") && project.optInt("version", -1) >= 0 && project.has("timeSignatures"))
    val tempos = project.getJSONArray("tempos").objects().map { SynthTempo(it.getDouble("pos").tick(), it.getDouble("bpm")) }
    val notes = synthNotes { out ->
        for (track in project.getJSONArray("tracks").objects()) for (part in track.getJSONArray("parts").objects()) {
            if (part.optString("type") != "midi") continue
            val start = part.getDouble("pos")
            for (note in part.getJSONArray("notes").objects()) {
                val pos = note.getDouble("pos")
                val dur = note.getDouble("dur")
                val from = (start + pos).tick()
                val to = (start + pos + dur).tick()
                if (from >= 0 && to > from) out.addSynthNote(synthNote(from, to - from, note.getString("lyric")))
            }
        }
    }
    return SynthScore(notes, tempos)
}

private fun synthZipMember(bytes: ByteArray, path: String): ByteArray? {
    if (bytes.size < 22 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte() ||
        bytes[2] != 3.toByte() || bytes[3] != 4.toByte()) return null
    return ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        var remaining = 8 * 1024 * 1024
        val buffer = ByteArray(8192)
        repeat(512) {
            val entry = zip.nextEntry ?: return@use null
            if (entry.size > remaining || entry.name.length > 1024) return@use null
            val wanted = entry.name == path && !entry.isDirectory
            val body = if (wanted) ByteArrayOutputStream() else null
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                if (count == 0 || count > remaining) return@use null
                remaining -= count
                if (body != null) {
                    if (count > SYNTH_SCORE_BYTES - body.size()) return@use null
                    body.write(buffer, 0, count)
                }
            }
            if (body != null) return@use body.toByteArray()
        }
        null
    }
}

private fun readVogen(project: JSONObject): SynthScore {
    require(project.getString("timeSig0").matches(Regex("""[1-9]\d?/[1-9]\d?""")))
    val notes = synthNotes { out ->
        for (track in project.getJSONArray("utts").objects()) for (note in track.getJSONArray("notes").objects()) {
            val text = note.optString("lyric", "").takeIf(String::isNotBlank) ?: continue
            out.addSynthNote(synthNote(note.number("on"), note.number("dur"), text))
        }
    }
    return SynthScore(notes, listOf(SynthTempo(0, project.getDouble("bpm0"))))
}

private fun JSONObject.ordered(order: JSONArray): List<JSONObject> {
    require(order.length() <= SYNTH_LIMIT)
    val seen = mutableSetOf<String>()
    return (0 until order.length()).map {
        val key = order.getString(it)
        require(seen.add(key))
        getJSONObject(key)
    }
}

private fun readVoxFactory(project: JSONObject): SynthScore {
    require(project.optString("version").matches(Regex("""\d+\.\d+(?:\.\d+)?""")) && project.has("timeSignature"))
    val notes = synthNotes { out ->
        for (track in project.getJSONObject("trackBank").ordered(project.getJSONArray("trackOrder"))) {
            if (track.optString("type") != "vocal") continue
            for (clip in track.getJSONObject("clipBank").ordered(track.getJSONArray("clipOrder"))) {
                val offset = (clip.getDouble("startQuarter") - clip.optDouble("offsetQuarter", 0.0)) * 480
                for (note in clip.getJSONObject("noteBank").ordered(clip.getJSONArray("noteOrder"))) {
                    val start = (offset + note.getDouble("ticks")).tick()
                    val end = (offset + note.getDouble("ticks") + note.getDouble("durationTicks")).tick()
                    if (start >= 0 && end > start) out.addSynthNote(synthNote(start, end - start, note.getString("name")))
                }
            }
        }
    }
    return SynthScore(notes, listOf(SynthTempo(0, project.getDouble("tempo"))))
}

private fun readVocaloidJson(project: JSONObject, modern: Boolean): SynthScore {
    val major = project.getJSONObject("version").getInt("major")
    require(if (modern) major == 7 else major in 5..6)
    val tempo = project.getJSONObject("masterTrack").getJSONObject("tempo")
    val global = tempo.optJSONObject("global")
    val events = tempo.optJSONArray("events")?.objects().orEmpty()
    val tempos = if (events.isNotEmpty()) events.map { SynthTempo(it.number("pos"), it.getDouble("value") / 100.0) }
    else if (global != null && global.optBoolean("isEnabled", false)) {
        listOf(SynthTempo(0, global.getDouble("value") / 100.0))
    } else emptyList()
    val notes = synthNotes { out ->
        for (track in project.getJSONArray("tracks").objects()) {
            if (track.getInt("type") !in setOf(0, 2)) continue
            for (part in track.getJSONArray("parts").objects()) {
                val base = part.number("pos")
                require(base in 0..SYNTH_TICKS_LIMIT)
                for (note in part.getJSONArray("notes").objects()) {
                    val position = note.number("pos")
                    require(position in 0..SYNTH_TICKS_LIMIT - base)
                    if (!note.optBoolean("isProtected", false)) {
                        out.addSynthNote(synthNote(base + position, note.number("duration"), note.getString("lyric")))
                    }
                }
            }
        }
    }
    return SynthScore(notes, tempos)
}

/** Definite-length RFC 8949 data types emitted as native TuneLabX documents. */
private class SynthCbor(private val bytes: ByteArray) {
    private var offset = 0
    private var budget = 150_000
    fun readRoot(): JSONObject {
        require(bytes.size <= SYNTH_SCORE_BYTES)
        val value = read(0) as? JSONObject ?: synthFail()
        require(offset == bytes.size)
        return value
    }

    private fun uint(size: Int): Long {
        require(size in 0..8 && size <= bytes.size - offset)
        var value = 0L
        repeat(size) { value = (value shl 8) or (bytes[offset++].toLong() and 255) }
        return value
    }

    private fun read(depth: Int): Any {
        require(depth <= 32 && --budget >= 0)
        val head = uint(1).toInt()
        val major = head ushr 5
        val minor = head and 31
        if (major == 7) return when (minor) {
            20 -> false
            21 -> true
            22 -> JSONObject.NULL
            25 -> {
                val half = uint(2).toInt()
                val sign = if (half and 32768 != 0) -1 else 1
                val e = (half shr 10) and 31
                val fraction = half and 1023
                require(e != 31)
                sign * if (e == 0) Math.scalb(fraction.toDouble(), -24) else Math.scalb(1.0 + fraction / 1024.0, e - 15)
            }
            26 -> Float.fromBits(uint(4).toInt()).also { require(it.isFinite()) }
            27 -> Double.fromBits(uint(8)).also { require(it.isFinite()) }
            else -> synthFail()
        }
        val size = when (minor) {
            in 0..23 -> minor.toLong()
            24 -> uint(1)
            25 -> uint(2)
            26 -> uint(4)
            27 -> uint(8)
            else -> synthFail()
        }
        require(size >= 0)
        return when (major) {
            0 -> size
            1 -> -1L - size
            2, 3 -> {
                require(size <= bytes.size - offset)
                val begin = offset
                offset += size.toInt()
                if (major == 2) JSONObject.NULL
                else if (size == 0L) "" else synthText(bytes.copyOfRange(begin, offset)) ?: synthFail()
            }
            4 -> {
                require(size <= SYNTH_LIMIT)
                JSONArray().apply { repeat(size.toInt()) { put(read(depth + 1)) } }
            }
            5 -> {
                require(size <= SYNTH_LIMIT)
                JSONObject().apply {
                    repeat(size.toInt()) {
                        val key = read(depth + 1) as? String ?: synthFail()
                        require(!has(key))
                        put(key, read(depth + 1))
                    }
                }
            }
            else -> synthFail()
        }
    }
}

private class SynthXmlNode(val name: String) {
    val children = mutableListOf<SynthXmlNode>()
    val text = StringBuilder()
    fun one(key: String): SynthXmlNode = children.singleOrNull { it.name == key } ?: synthFail()
    fun many(key: String): List<SynthXmlNode> = children.filter { it.name == key }
    fun text(key: String): String = one(key).text.toString()
    fun long(key: String): Long = text(key).trim().toLongOrNull() ?: synthFail()
}
private val synthXmlFields = setOf("vsq3", "vsq4", "masterTrack", "tempo", "resolution", "preMeasure", "timeSig",
    "t", "v", "m", "nu", "de", "nume", "denomi", "posTick", "posMes", "bpm", "vsTrack",
    "vsPart", "musicalPart", "note", "dur", "durTick", "y", "lyric")
private fun readVsqx(bytes: ByteArray): SynthScore? {
    if (bytes.size > SYNTH_SCORE_BYTES) return null
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    }
    parser.setInput(ByteArrayInputStream(bytes), null)
    var root: SynthXmlNode? = null
    var ns = ""
    var count = 0
    val path = mutableListOf<SynthXmlNode?>()
    loop@ while (true) when (parser.nextToken()) {
        XmlPullParser.DOCDECL -> return null
        XmlPullParser.START_TAG -> {
            require(path.size < 32 && ++count <= 150_000 && parser.attributeCount <= 64)
            val name = parser.name
            if (path.isEmpty()) {
                if (name !in setOf("vsq3", "vsq4") || parser.namespace != "http://www.yamaha.co.jp/vocaloid/schema/" + name + "/") return null
                ns = parser.namespace
            }
            val node = if (name in synthXmlFields && parser.namespace == ns && (path.isEmpty() || path.last() != null)) {
                SynthXmlNode(name).also { if (path.isEmpty()) root = it else path.last()?.children?.add(it) }
            } else null
            path += node
        }
        XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
            val node = path.lastOrNull()
            if (node != null) {
                val text = parser.text ?: return null
                require(text.length <= 8192 - node.text.length)
                node.text.append(text)
            }
        }
        XmlPullParser.END_TAG -> {
            if (path.isEmpty()) return null
            path.removeAt(path.lastIndex)
        }
        XmlPullParser.END_DOCUMENT -> break@loop
    }
    val doc = root ?: return null
    val newer = doc.name == "vsq4"
    val master = doc.one("masterTrack")
    val resolution = master.long("resolution")
    val preMeasure = master.long("preMeasure")
    require(resolution in 1..10000 && preMeasure in 0..2000)
    val meter = master.many("timeSig").associate {
        val measure = it.long(if (newer) "m" else "posMes")
        val beats = it.long(if (newer) "nu" else "nume")
        val divisor = it.long(if (newer) "de" else "denomi")
        require(measure in 0..100_000 && beats in 1..64 && divisor in 1..64)
        measure to (resolution * 4.0 * beats / divisor).roundToLong()
    }
    var prefix = 0L
    var barLength = resolution * 4
    for (measure in 0 until preMeasure) {
        barLength = meter[measure] ?: barLength
        prefix += barLength
    }
    val tempo = master.many("tempo").map {
        SynthTempo(it.long(if (newer) "t" else "posTick"), it.long(if (newer) "v" else "bpm") / 100.0)
    }.sortedBy(SynthTempo::start)
    val intro = tempo.lastOrNull { it.start <= prefix } ?: return null
    val tempos = listOf(SynthTempo(0, intro.bpm)) + tempo.filter { it.start > prefix }
        .map { SynthTempo(it.start - prefix, it.bpm) }
    val notes = synthNotes { out ->
        for (track in doc.many("vsTrack")) for (part in track.many(if (newer) "vsPart" else "musicalPart")) {
            val base = part.long(if (newer) "t" else "posTick")
            require(base in 0..SYNTH_TICKS_LIMIT)
            for (note in part.many("note")) {
                val local = note.long(if (newer) "t" else "posTick")
                require(local in 0..SYNTH_TICKS_LIMIT - base)
                val from = base + local - prefix
                if (from >= 0) out.addSynthNote(synthNote(from, note.long(if (newer) "dur" else "durTick"),
                    note.text(if (newer) "y" else "lyric")))
            }
        }
    }
    return SynthScore(notes, tempos, resolution.toInt())
}

private data class SynthJuceNode(val name: String, val props: Map<String, Any>, val children: List<SynthJuceNode>) {
    fun childrenNamed(wanted: String) = children.filter { it.name == wanted }
    fun sub(wanted: String): List<SynthJuceNode> = childrenNamed(wanted) + listOfNotNull(
        (props[wanted] as? SynthJuceNode)?.takeIf { it.name == wanted }
    )
    fun long(wanted: String): Long = (props[wanted] as? Number)?.toLong() ?: synthFail()
}
private class SynthJuce(private val data: ByteArray) {
    private var nodes = 0
    private val retained = setOf("Clock", "Duration", "Lyric", "Tempo", "Type", "PluginData", "ModileSingerData", "StateInformation")
    private class Cursor(val data: ByteArray, var pos: Int, val end: Int) {
        fun byte(): Int {
            require(pos < end)
            return data[pos++].toInt() and 255
        }
        fun number(width: Int): Long {
            require(width in 0..8 && width <= end - pos)
            var result = 0L
            repeat(width) { result = result or (byte().toLong() shl (it * 8)) }
            return result
        }
        fun compressed(): Int {
            val size = byte()
            require(size in 0..4)
            val count = number(size)
            require(count <= Int.MAX_VALUE)
            return count.toInt()
        }
        fun section(size: Int): Cursor {
            require(size in 0..end - pos)
            return Cursor(data, pos, pos + size).also { pos += size }
        }
        fun string(limit: Int): String {
            val start = pos
            while (pos < end && data[pos] != 0.toByte() && pos - start < limit) ++pos
            require(pos < end && data[pos] == 0.toByte())
            val raw = if (pos == start) "" else synthText(data.copyOfRange(start, pos)) ?: synthFail()
            ++pos
            return raw
        }
    }

    fun read(): SynthJuceNode {
        val c = Cursor(data, 0, data.size)
        val root = node(c, 0)
        require(c.pos == c.end)
        return root
    }

    private fun node(c: Cursor, depth: Int): SynthJuceNode {
        require(depth <= 30 && ++nodes <= 120_000)
        val name = c.string(128)
        require(name.isNotEmpty())
        val properties = c.compressed()
        require(properties <= 256)
        val fields = mutableMapOf<String, Any>()
        repeat(properties) {
            val key = c.string(128)
            val varSize = c.compressed()
            val payload = c.section(varSize)
            if (varSize > 0 && key in retained) {
                val type = payload.byte()
                val value = when (type) {
                    1 -> payload.number(4).toInt()
                    4 -> Double.fromBits(payload.number(8)).also { require(it.isFinite()) }
                    5 -> payload.string(8192)
                    6 -> payload.number(8)
                    8 -> if (key in setOf("PluginData", "ModileSingerData", "StateInformation")) {
                        node(payload, depth + 1).also { require(payload.pos == payload.end) }
                    } else null
                    else -> null
                }
                if (value != null) require(fields.put(key, value) == null)
            }
        }
        val children = c.compressed()
        require(children <= 16_384)
        return SynthJuceNode(name, fields, List(children) { node(c, depth + 1) })
    }
}

private fun readVoiSona(bytes: ByteArray, extension: String): SynthScore? {
    val root = SynthJuce(bytes).read()
    val expected = when (extension) {
        "tssprj" -> "StateInformation"
        "tsmsln" -> "MobileSongEditor"
        "tssln" -> "TSSolution"
        else -> return null
    }
    if (root.name != expected) return null
    // VoiSona's single-song export is the raw StateInformation ValueTree.
    val states = if (extension == "tssprj") listOf(root) else if (extension == "tsmsln") {
        root.childrenNamed("MobileSinger").flatMap { singer ->
            singer.sub("ModileSingerData").flatMap { child ->
                child.sub("StateInformation") + if (child.name == "StateInformation") listOf(child) else emptyList()
            } + listOfNotNull((singer.props["ModileSingerData"] as? SynthJuceNode)?.takeIf { it.name == "StateInformation" })
        }
    } else {
        root.childrenNamed("Tracks").flatMap { it.childrenNamed("Track") }.filter {
            (it.props["Type"] as? Number)?.toInt() == 0
        }.flatMap { track ->
            track.childrenNamed("PluginData").flatMap { it.sub("StateInformation") } +
                listOfNotNull((track.props["PluginData"] as? SynthJuceNode)?.takeIf { it.name == "StateInformation" })
        }
    }
    val songs = states.flatMap { it.childrenNamed("Song") }
    if (songs.isEmpty()) return null
    val tempos = mutableListOf<SynthTempo>()
    val notes = synthNotes { out ->
        for (song in songs) {
            for (tempo in song.childrenNamed("Tempo")) for (sound in tempo.childrenNamed("Sound")) {
                require(tempos.size < SYNTH_LIMIT)
                tempos += SynthTempo(sound.long("Clock"), (sound.props["Tempo"] as? Number)?.toDouble() ?: synthFail())
            }
            for (part in song.childrenNamed("Score")) for (note in part.childrenNamed("Note")) {
                val lyric = note.props["Lyric"] as? String ?: continue
                out.addSynthNote(synthNote(note.long("Clock"), note.long("Duration"), lyric))
            }
        }
    }
    val tempoList = tempos.ifEmpty { mutableListOf(SynthTempo(0, 120.0)) }
    if (tempoList.groupBy(SynthTempo::start).values.any { values -> values.map(SynthTempo::bpm).distinct().size > 1 }) return null
    return SynthScore(notes, tempoList, 960)
}

// VOCALOID2 VSQ is SMF type 1 carrying numbered DM:nnnn: text chunks, not MIDI lyric events.
private fun readVsq(bytes: ByteArray): SynthScore? {
    if (bytes.size !in 22..SYNTH_SCORE_BYTES) return null
    val b = ByteBuffer.wrap(bytes)
    fun short(): Int = b.short.toInt() and 65535
    require(b.int == 0x4D546864 && b.int == 6 && short() == 1)
    val tracks = short()
    val resolution = short()
    require(tracks in 2..128 && resolution in 1..10000)
    val tempoEvents = mutableListOf(SynthTempo(0, 120.0))
    val songs = mutableListOf<Map<String, Map<String, String>>>()
    var startMeter = 4L * resolution
    repeat(tracks) { track ->
        require(b.int == 0x4D54726B)
        val size = b.int
        require(size in 1..b.remaining())
        val end = b.position() + size
        fun octet(): Int {
            require(b.position() < end)
            return b.get().toInt() and 255
        }
        fun delta(): Int {
            var result = 0
            repeat(4) {
                val x = octet()
                result = (result shl 7) or (x and 127)
                if (x < 128) return result
            }
            synthFail()
        }
        val data = ByteArrayOutputStream()
        var lastChunk = -1
        var tick = 0L
        var running = 0
        var events = 0
        while (b.position() < end) {
            require(++events <= 100_000)
            tick += delta()
            require(tick <= SYNTH_TICKS_LIMIT)
            val first = octet()
            val status = if (first < 128) running else first
            when (status) {
                in 0x80..0xEF -> {
                    running = status
                    val count = if (status and 0xF0 in 0xC0..0xDF) 1 else 2
                    repeat(count - if (first < 128) 1 else 0) { require(octet() < 128) }
                }
                0xFF -> {
                    require(first == 0xFF)
                    val type = octet()
                    val length = delta()
                    val p = b.position()
                    require(length <= end - p)
                    when {
                        track == 0 && type == 0x51 && length == 3 -> {
                            val period = (octet() shl 16) or (octet() shl 8) or octet()
                            require(period > 0 && tempoEvents.size < SYNTH_LIMIT)
                            tempoEvents += SynthTempo(tick, 60_000_000.0 / period)
                        }
                        track == 0 && type == 0x58 && length == 4 && tick == 0L -> {
                            val beats = octet()
                            val pow = octet()
                            require(beats in 1..64 && pow in 0..6)
                            startMeter = (4L * resolution * beats) / (1 shl pow)
                        }
                        track > 0 && type == 1 && length >= 8 &&
                            bytes[p] == 68.toByte() && bytes[p + 1] == 77.toByte() && bytes[p + 2] == 58.toByte() -> {
                            require(bytes[p + 7] == 58.toByte())
                            var number = 0
                            for (i in 3..6) {
                                val digit = bytes[p + i].toInt() - 48
                                require(digit in 0..9)
                                number = number * 10 + digit
                            }
                            require(lastChunk < 0 && number in 0..1 || number == lastChunk + 1)
                            lastChunk = number
                            data.write(bytes, p + 8, length - 8)
                        }
                    }
                    b.position(p + length)
                }
                0xF0, 0xF7 -> {
                    require(first == status)
                    val length = delta()
                    require(length <= end - b.position())
                    b.position(b.position() + length)
                }
                else -> synthFail()
            }
        }
        if (data.size() > 0) {
            val raw = data.toByteArray()
            val src = synthText(raw) ?: synthText(raw, Charset.forName("windows-31j")) ?: synthFail()
            val groups = linkedMapOf<String, MutableMap<String, String>>()
            var group: MutableMap<String, String>? = null
            for (row in src.lineSequence()) {
                val trimmed = row.trim()
                if (trimmed.startsWith('[') && trimmed.endsWith(']')) {
                    group = groups.getOrPut(trimmed.substring(1, trimmed.length - 1)) { linkedMapOf() }
                } else {
                    val split = trimmed.indexOf('=')
                    if (split > 0) group?.set(trimmed.substring(0, split).trim(), trimmed.substring(split + 1).trim())
                }
            }
            if (groups.containsKey("EventList")) songs += groups
        }
    }
    if (b.hasRemaining() || songs.isEmpty()) return null
    val measures = songs.first()["Master"]?.get("PreMeasure")?.toLongOrNull() ?: 1
    require(measures in 0..2000 && startMeter > 0)
    val prefix = startMeter * measures
    val active = tempoEvents.lastOrNull { it.start <= prefix } ?: tempoEvents.first()
    val tempos = listOf(SynthTempo(0, active.bpm)) + tempoEvents.filter { it.start > prefix }.map { it.copy(start = it.start - prefix) }
    val notes = synthNotes { out ->
        for (song in songs) for ((key, ids) in song.getValue("EventList")) {
            val tick = key.toLongOrNull() ?: continue
            if (tick < prefix) continue
            for (id in ids.split(',')) {
                val event = song[id.trim()] ?: continue
                if (event["Type"] != "Anote") continue
                val lyric = song[event["LyricHandle"]]?.get("L0") ?: continue
                require(lyric.startsWith('"'))
                val word = buildString {
                    var i = 1
                    while (i < lyric.length) {
                        val c = lyric[i++]
                        if (c == '"') {
                            if (i < lyric.length && lyric[i] == '"') i++ else break
                        }
                        append(c)
                    }
                }
                out.addSynthNote(synthNote(tick - prefix, event["Length"]?.toLongOrNull() ?: synthFail(), word))
            }
        }
    }
    return SynthScore(notes, tempos, resolution)
}
