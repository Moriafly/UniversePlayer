package com.moriafly.universeplayer.lyrics

import com.github.luben.zstd.ZstdInputStreamNoFinalizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal const val SynthABytes = 8 * 1024 * 1024
internal const val SynthANotes = 12_000
private const val SynthATimeLimit = 86_400_000L
private const val BlicksPerQuarter = 705_600_000.0

/**
 * Lyric projection of actual singing-score layouts. No synthesizer, audio or referenced resources
 * are loaded. Schema references: https://github.com/SoulMelody/LibreSVIP/tree/main/libresvip/plugins
 * and https://github.com/openvpi/DiffSinger (DS), https://github.com/diffscope/dspx (DSPX), and
 * https://resource.dreamtonics.com/scripting/SV.html (Synthesizer V blicks). These are musical note timings, not phoneme audio.
 */
internal fun decodeSingingSynthALyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 12..SynthABytes) return null
    return try {
        when (extension) {
            "ds" -> dsLyricSource(bytes)
            "dspx" -> dspxLyricSource(bytes)
            "nn" -> nnLyricSource(bytes)
            "s5p", "svp" -> synthvLyricSource(bytes, extension == "svp")
            "ppsf" -> piaproNtLyricSource(bytes)
            else -> null
        }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: LinkageError) {
        null
    }
}

internal data class SynthANote(val start: Long, val end: Long, val text: String)
internal data class SynthATempo(val position: Double, val bpm: Double)

/** Bounded piecewise MIDI-style quarter-note clock. */
internal class SynthAClock(tempos: List<SynthATempo>, unitsPerQuarter: Double, fallback: Double = 120.0) {
    private val points: List<SynthATempo>
    private val bases: DoubleArray
    private val quarter = unitsPerQuarter
    init {
        require(quarter > 0 && fallback in 10.0..2_000.0 && tempos.size <= 4096)
        val valid = tempos.filter { it.position.isFinite() && it.position >= 0 && it.bpm in 10.0..2_000.0 }
            .associateBy(SynthATempo::position).values.sortedBy(SynthATempo::position)
        points = if (valid.firstOrNull()?.position == 0.0) valid else listOf(SynthATempo(0.0, fallback)) + valid
        bases = DoubleArray(points.size)
        for (i in 1 until points.size) {
            val previous = points[i - 1]
            bases[i] = bases[i - 1] + (points[i].position - previous.position) * 60_000 / (quarter * previous.bpm)
        }
    }
    fun at(position: Double): Long? {
        if (!position.isFinite() || position < 0) return null
        val search = points.binarySearchBy(position, selector = SynthATempo::position)
        val i = if (search >= 0) search else (-search - 2).coerceAtLeast(0)
        val t = bases[i] + (position - points[i].position) * 60_000 / (quarter * points[i].bpm)
        return t.takeIf { it.isFinite() && it in 0.0..SynthATimeLimit.toDouble() }?.roundToLong()
    }
    fun note(start: Double, end: Double, lyric: String): SynthANote? {
        val left = at(start) ?: return null
        val right = at(end)?.takeIf { it > left } ?: return null
        return SynthANote(left, right, lyric)
    }
}

/** Preserve context of each clip/track; never interleave unrelated singers into one line. */
internal fun synthATimedSource(tracks: List<List<SynthANote>>): String? {
    if (tracks.size > 256 || tracks.sumOf { it.size } > SynthANotes) return null
    val lines = ArrayList<LyricLine>()
    var used = 0
    for (segment in tracks) {
        val text = StringBuilder()
        val words = ArrayList<LyricWord>()
        var lastEnd = -1L
        fun finish() {
            if (words.isNotEmpty()) {
                lines += LyricLine(words.first().timeMillis, text.toString(), words.toList(), endMillis = lastEnd)
            }
            words.clear()
            text.setLength(0)
            lastEnd = -1L
        }
        for (n in segment.sortedBy(SynthANote::start)) {
            if (n.start !in 0L until SynthATimeLimit || n.end !in (n.start + 1)..SynthATimeLimit) continue
            val lyric = n.text.trim()
            if (lyric.length > 1024 || lyric.any { it < ' ' } || lyric.isEmpty()) continue
            if (lyric in setOf("SP", "AP", "sil", "pau")) { finish(); continue }
            if (lastEnd >= 0 && (n.start - lastEnd > 400L || n.start < lastEnd - 40L || words.size >= 24)) finish()
            if (lyric in setOf("-", "+", "++", "_")) {
                val previous = words.lastOrNull()
                if (previous != null) {
                    lastEnd = maxOf(lastEnd, n.end)
                    words[words.lastIndex] = previous.copy(endMillis = lastEnd)
                }
                continue
            }
            if (used > 110_000 - lyric.length) return null
            used += lyric.length
            val prev = text.lastOrNull()
            if (prev != null && !synthACompactScript(prev) && !synthACompactScript(lyric.first()) &&
                lyric.first() !in ".,!?;:’'" && prev !in "–-’'" && !prev.isWhitespace()
            ) text.append(' ')
            val from = text.length
            text.append(lyric)
            words += LyricWord(n.start, from, text.length, n.end)
            lastEnd = maxOf(lastEnd, n.end)
        }
        finish()
    }
    return karaokeImportSource(lines.sortedBy(LyricLine::timeMillis))
}

private fun synthACompactScript(c: Char): Boolean = c in '\u2e80'..'\u9fff' || c in '\uf900'..'\ufaff'

private fun dsLyricSource(bytes: ByteArray): String? {
    val raw = synthAUtf8(bytes) ?: return null
    if (!synthAJsonDepth(raw) || !raw.trimStart().startsWith('[')) return null
    val rows = JSONArray(raw)
    if (rows.length() !in 1..256) return null
    val segments = ArrayList<List<SynthANote>>()
    val untimed = ArrayList<LyricLine>()
    var used = 0
    for (row in rows.synthAObjects(256)) {
        val words = row.synthAVector("text") ?: return null
        val phones = row.synthAVector("ph_seq") ?: return null
        val keys = row.synthAVector("note_seq") ?: return null
        if (phones.isEmpty() || keys.isEmpty()) return null
        val durations = row.synthAVector("note_dur")?.map { it.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..600.0 } ?: return null }
        val slur = row.synthAVector("note_slur")?.map { it.toIntOrNull()?.takeIf { it in 0..1 } ?: return null }
        val base = row.opt("offset")?.let { it.toString().toDoubleOrNull() }?.takeIf { it.isFinite() && it in 0.0..86_400.0 }
        if (base == null || durations == null || durations.size != keys.size ||
            (slur != null && (slur.size != keys.size || slur.count { it == 0 } != words.size || slur.firstOrNull() != 0)) ||
            (slur == null && words.size != keys.size)
        ) {
            val text = words.filterNot { it in setOf("AP", "SP", "sil", "pau") }.joinToString(" ")
            if (text.isNotBlank()) untimed += LyricLine(-1, text)
            continue
        }
        val notes = ArrayList<SynthANote>()
        var nextWord = 0
        var stamp = base * 1000.0
        for (i in keys.indices) {
            val word = if (slur?.get(i) == 1) "-" else words[nextWord++]
            val end = stamp + durations[i] * 1000.0
            if (++used > SynthANotes) return null
            notes += SynthANote(stamp.roundToLong(), end.roundToLong(), word)
            stamp = end
        }
        segments += notes
    }
    return if (segments.any(List<SynthANote>::isNotEmpty)) synthATimedSource(segments)
        else karaokeImportSource(untimed)
}

private fun dspxLyricSource(bytes: ByteArray): String? {
    val data = if (bytes.size >= 4 && bytes[0] == 0x28.toByte() && bytes[1] == 0xb5.toByte() &&
        bytes[2] == 0x2f.toByte() && bytes[3] == 0xfd.toByte()) {
        ZstdInputStreamNoFinalizer(ByteArrayInputStream(bytes)).use {
            it.setLongMax(23)
            synthABounded(it)
        } ?: return null
    } else bytes
    val root = synthAJson(data) ?: return null
    if (root.opt("version") != "1.0.0") return null
    val content = root.optJSONObject("content") ?: return null
    val timeline = content.optJSONObject("timeline") ?: return null
    val tempos = synthATempoRows(timeline.optJSONArray("tempos"), "pos", "value")
    val clock = SynthAClock(tempos, 480.0)
    val segments = ArrayList<List<SynthANote>>()
    val tracks = content.optJSONArray("tracks") ?: return null
    for (track in tracks.synthAObjects(128)) {
        for (clip in track.optJSONArray("clips").synthAObjects(256)) {
            if (clip.opt("type") != "singing") continue
            val time = clip.optJSONObject("time") ?: continue
            val pos = time.synthANumber("pos") ?: continue
            val clipStart = time.synthANumber("clipStart") ?: continue
            val clipLength = time.synthANumber("clipLen") ?: continue
            if (pos < 0 || clipStart < 0 || clipLength <= 0) continue
            val notes = ArrayList<SynthANote>()
            for (note in clip.optJSONArray("notes").synthAObjects(SynthANotes)) {
                val begin = note.synthANumber("pos") ?: continue
                val dur = note.synthANumber("length") ?: continue
                val lyric = note.opt("lyric") as? String ?: continue
                if (begin < clipStart || dur <= 0 || begin + dur > clipStart + clipLength) continue
                clock.note(begin + pos - clipStart, begin + pos - clipStart + dur, lyric)?.let(notes::add)
            }
            if (notes.isNotEmpty()) {
                if (segments.size >= 256) return null
                segments += notes
            }
        }
    }
    return synthATimedSource(segments)
}

private fun synthvLyricSource(bytes: ByteArray, studio: Boolean): String? {
    val root = synthAJson(bytes, trimNul = true) ?: return null
    val version = root.synthANumber("version") ?: return null
    if (studio && version !in 50.0..1000.0 || !studio && version !in 1.0..20.0) return null
    val tempoRows = if (studio) root.optJSONObject("time")?.optJSONArray("tempo") else root.optJSONArray("tempo")
    if (tempoRows == null) return null
    val tempos = synthATempoRows(tempoRows, "position", if (studio) "bpm" else "beatPerMinute")
    val clock = SynthAClock(tempos, BlicksPerQuarter)
    val library = LinkedHashMap<String, JSONObject>()
    if (studio) for (item in root.optJSONArray("library").synthAObjects(512)) {
        val key = (item.opt("uuid") as? String)?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: continue
        if (library.putIfAbsent(key, item) != null) return null
    }
    val result = ArrayList<List<SynthANote>>()
    var count = 0
    fun notes(group: JSONObject, offset: Double, visibleStart: Double?, visibleEnd: Double?): Boolean {
        if (result.size >= 256) return false
        val out = ArrayList<SynthANote>()
        for (n in group.optJSONArray("notes").synthAObjects(SynthANotes)) {
            if (++count > SynthANotes) return false
            val at = n.synthANumber("onset")?.plus(offset) ?: continue
            val duration = n.synthANumber("duration")?.takeIf { it > 0 } ?: continue
            val text = (n.opt(if (studio) "lyrics" else "lyric") as? String)?.removePrefix(".") ?: continue
            if (visibleStart != null && at < visibleStart || visibleEnd != null && at + duration > visibleEnd) continue
            clock.note(at, at + duration, text)?.let(out::add)
        }
        if (out.isNotEmpty()) result += out
        return true
    }
    val tracks = root.optJSONArray("tracks") ?: return null
    for (track in tracks.synthAObjects(128)) {
        if (!studio) {
            if (!notes(track, 0.0, null, null)) return null
        } else {
            val mainRef = track.optJSONObject("mainRef")
            if (mainRef?.optBoolean("isInstrumental") == true || mainRef?.optBoolean("mute") == true) continue
            val primary = track.optJSONObject("mainGroup")
            if (primary != null && !notes(primary, 0.0, null, null)) return null
            for (ref in track.optJSONArray("groups").synthAObjects(256)) {
                if (ref.optBoolean("isInstrumental") || ref.optBoolean("mute")) continue
                val id = ref.opt("groupID") as? String ?: continue
                val group = library[id] ?: continue
                if (!notes(group, ref.synthANumber("blickOffset") ?: 0.0,
                        ref.synthANumber("blickAbsoluteBegin")?.takeIf { it > 0 },
                        ref.synthANumber("blickAbsoluteEnd")?.takeIf { it > 0 })) return null
            }
        }
    }
    return synthATimedSource(result)
}

private fun nnLyricSource(bytes: ByteArray): String? {
    val text = synthAUtf8(bytes) ?: synthAStrictText(bytes, Charset.forName("GB18030")) ?: return null
    val rows = text.removePrefix("\uFEFF").lineSequence().iterator()
    if (!rows.hasNext()) return null
    val header = rows.next().trim().split(Regex("\\s+"))
    if (header.size != 10 || header.drop(5).any { it != "0" }) return null
    val bpm = header[0].toDoubleOrNull()?.takeIf { it in 10.0..2_000.0 } ?: return null
    val numerator = header[1].toIntOrNull() ?: return null
    val denominator = header[2].toIntOrNull() ?: return null
    if (numerator !in 1..64 || denominator !in setOf(1, 2, 4, 8, 16, 32)) return null
    val version = header[4].toIntOrNull()?.takeIf { it in 1..30 } ?: return null
    val multiplier = if (version == 19) 60 else 30
    val clock = SynthAClock(listOf(SynthATempo(0.0, bpm)), 480.0)
    val count = if (rows.hasNext()) rows.next().trim().toIntOrNull()?.takeIf { it in 1..SynthANotes } ?: return null else return null
    val notes = ArrayList<SynthANote>()
    repeat(count) {
        if (!rows.hasNext()) return null
        val raw = rows.next()
        if (!raw.startsWith(' ') || raw.length > 32_768) return null
        val fields = raw.trim().split(Regex("\\s+"))
        if (fields.size != 14 || fields[1].any { it !in 'a'..'z' && it != '-' } ||
            (4..10).any { fields[it].toIntOrNull() == null } || fields[13].toIntOrNull() == null) return null
        for (i in 11..12) {
            val pts = fields[i].split(',')
            if (pts.first().toIntOrNull() != pts.size - 1 || pts.drop(1).any { it.toIntOrNull() == null }) return null
        }
        val at = fields[2].toLongOrNull()?.takeIf { it in 0..1_000_000_000L } ?: return null
        val dur = fields[3].toLongOrNull()?.takeIf { it in 1..1_000_000_000L } ?: return null
        clock.note(at.toDouble() * multiplier, (at + dur).toDouble() * multiplier, fields[0])?.let(notes::add)
    }
    return synthATimedSource(listOf(notes))
}

private fun piaproNtLyricSource(bytes: ByteArray): String? {
    val encoded = synthAZipMember(bytes, "ppsf.json") ?: return null
    val root = synthAJson(encoded)?.optJSONObject("ppsf") ?: return null
    val version = root.opt("ppsf_ver") as? String ?: return null
    if (!version.matches(Regex("^3\\.\\d{1,3}$"))) return null
    val project = root.optJSONObject("project") ?: return null
    val tempo = project.optJSONObject("tempo") ?: return null
    val bpm = tempo.synthANumber("const")?.div(10_000)?.takeIf { it in 10.0..2_000.0 } ?: return null
    val points = if (tempo.optBoolean("use_sequence")) synthATempoRows(tempo.optJSONArray("sequence"), "tick", "value", 10_000.0) else emptyList()
    val clock = SynthAClock(points, 480.0, bpm)
    val tracks = project.optJSONArray("dvl_track") ?: return null
    val result = ArrayList<List<SynthANote>>()
    for (track in tracks.synthAObjects(128)) if (track.optBoolean("enable", true)) {
        val notes = ArrayList<SynthANote>()
        for (event in track.optJSONArray("events").synthAObjects(SynthANotes)) {
            if (!event.optBoolean("enable", true)) continue
            val at = event.synthANumber("pos") ?: continue
            val len = event.synthANumber("length")?.takeIf { it > 0 } ?: continue
            val lyric = event.opt("lyric") as? String ?: continue
            clock.note(at, at + len, lyric)?.let(notes::add)
        }
        result += notes
    }
    return synthATimedSource(result)
}

private fun synthATempoRows(rows: JSONArray?, at: String, bpm: String, divide: Double = 1.0): List<SynthATempo> =
    rows.synthAObjects(4096).mapNotNull { row ->
        val pos = row.synthANumber(at) ?: return@mapNotNull null
        val rate = row.synthANumber(bpm) ?: return@mapNotNull null
        SynthATempo(pos, rate / divide)
    }

internal fun synthAJson(bytes: ByteArray, trimNul: Boolean = false): JSONObject? {
    val raw = synthAUtf8(bytes) ?: return null
    val s = if (trimNul) raw.trimEnd('\u0000') else raw
    if (!s.trimStart().startsWith('{') || !s.trimEnd().endsWith('}') || !synthAJsonDepth(s)) return null
    return JSONObject(s)
}

private fun JSONObject.synthAVector(key: String): List<String>? = (opt(key) as? String)
    ?.trim()?.split(Regex("\\s+"), limit = SynthANotes + 1)?.takeIf { it.size <= SynthANotes && it.all(String::isNotEmpty) }
internal fun JSONObject.synthANumber(key: String): Double? = (opt(key) as? Number)?.toDouble()?.takeIf(Double::isFinite)
internal fun JSONArray?.synthAObjects(cap: Int): List<JSONObject> =
    if (this == null) emptyList() else {
        if (length() > cap) throw IllegalArgumentException("Singing score item budget")
        (0 until length()).mapNotNull(::optJSONObject)
    }

private fun synthAJsonDepth(input: String): Boolean {
    var depth = 0
    var quoted = false
    var escape = false
    for (ch in input) if (quoted) {
        if (escape) escape = false
        else if (ch == '\\') escape = true
        else if (ch == '"') quoted = false
    } else when (ch) {
        '"' -> quoted = true
        '{', '[' -> if (++depth > 48) return false
        '}', ']' -> if (--depth < 0) return false
        '\'', '#', '/' -> return false
    }
    return depth == 0 && !quoted
}

internal fun synthAUtf8(bytes: ByteArray): String? = synthAStrictText(bytes, Charsets.UTF_8)?.removePrefix("\uFEFF")
internal fun synthAStrictText(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) { null }

internal fun synthABounded(stream: InputStream, cap: Int = SynthABytes): ByteArray? {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (true) {
        val n = stream.read(buffer, 0, minOf(buffer.size, cap + 1 - output.size()))
        if (n < 0) return output.toByteArray()
        if (n == 0 || n > cap - output.size()) return null
        output.write(buffer, 0, n)
    }
}

internal fun synthAZipMember(bytes: ByteArray, path: String): ByteArray? {
    if (bytes.size < 4 || !bytes.copyOf(4).contentEquals(byteArrayOf(0x50, 0x4b, 3, 4))) return null
    var allowance = SynthABytes
    var found: ByteArray? = null
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        repeat(256) {
            val entry = zip.nextEntry ?: return found
            if (!entry.isDirectory && entry.name == path) {
                if (found != null) return null
                val contents = synthABounded(zip, allowance) ?: return null
                allowance -= contents.size
                found = contents
            } else {
                val scratch = ByteArray(8192)
                while (true) {
                    val n = zip.read(scratch, 0, minOf(scratch.size, allowance + 1))
                    if (n < 0) break
                    if (n == 0 || n > allowance) return null
                    allowance -= n
                }
            }
        }
    }
    return null
}
