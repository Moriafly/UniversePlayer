package com.moriafly.universeplayer.lyrics

import org.json.JSONObject

private const val MSQ_MAX_TEXT = 2 * 1024 * 1024
private const val MSQ_MAX_NOTES = 20_000
private const val MSQ_MAX_TICK = 1_000_000_000L
private data class MsqLyricNote(val tick: Long, val text: String)
private data class MsqLyricTempo(val tick: Long, val bpm: Double, val elapsed: Double = 0.0)

/**
 * Version 110 native JSON as implemented by LibreSVIP's Mikoto Studio sequence converter.
 * Read original note lyrics only; audio, effect settings, paths, and generated phonemes remain inert.
 */
fun decodeMikotoSequenceLyrics(source: String): String? = runCatching {
    if (source.length !in 2..MSQ_MAX_TEXT || !boundedMsqJson(source)) return null
    val root = JSONObject(source.removePrefix("\uFEFF"))
    if (root.opt("version").msqTick() != 110L || root.opt("id") !is String ||
        root.optJSONObject("main_out")?.opt("id") !is String) return null
    val setup = root.optJSONObject("setup") ?: return null
    val ppq = (setup.opt("ppq") as? Number)?.toDouble()?.takeIf { it in 1.0..100_000.0 } ?: return null
    val baseBpm = (setup.opt("bpm") as? Number)?.toDouble()?.takeIf { it in 1.0..2000.0 } ?: return null
    val tempoEntries = setup.optJSONArray("bpm_events") ?: return null
    if (tempoEntries.length() > 4096) return null
    val points = sortedMapOf(0L to baseBpm)
    val seen = hashSetOf<Long>()
    for (index in 0 until tempoEntries.length()) {
        val item = tempoEntries.optJSONObject(index) ?: return null
        val at = item.opt("position").msqTick() ?: return null
        val bpm = (item.opt("bpm") as? Number)?.toDouble()?.takeIf { it in 1.0..2000.0 } ?: return null
        if (!seen.add(at)) return null
        points[at] = bpm
    }
    var elapsed = 0.0
    val timeline = mutableListOf<MsqLyricTempo>()
    for ((tick, bpm) in points) {
        timeline.lastOrNull()?.let { elapsed += (tick - it.tick) * 60_000.0 / (it.bpm * ppq) }
        timeline += MsqLyricTempo(tick, bpm, elapsed)
    }
    fun toCentiseconds(tick: Long): Long {
        val hit = timeline.binarySearchBy(tick) { it.tick }
        val tempo = timeline[if (hit >= 0) hit else -hit - 2]
        val ms = tempo.elapsed + (tick - tempo.tick) * 60_000.0 / (tempo.bpm * ppq)
        require(ms.isFinite() && ms in 0.0..86_400_000.0)
        return (ms / 10).toLong()
    }
    val tracks = root.optJSONArray("tracks") ?: return null
    if (tracks.length() > 512) return null
    val emitted = sortedMapOf<Long, LinkedHashSet<String>>()
    var noteCount = 0
    for (i in 0 until tracks.length()) {
        val track = tracks.optJSONObject(i) ?: return null
        if (track.opt("track_type") != "Singer") continue
        val trackId = track.opt("id") as? String ?: return null
        track.optJSONObject("instrument")?.optJSONObject("Singer") ?: return null
        val clips = track.optJSONArray("clips") ?: return null
        if (clips.length() > 4096) return null
        for (j in 0 until clips.length()) {
            val clip = clips.optJSONObject(j) ?: return null
            if (clip.opt("kind") != "Singer" || clip.opt("track_id") != trackId) continue
            val clipId = clip.opt("clip_id").let { if (it is String) it else clip.opt("id") as? String } ?: return null
            val offset = clip.opt("start").msqTick() ?: return null
            val notes = clip.optJSONArray("notes") ?: continue
            if (notes.length() > MSQ_MAX_NOTES - noteCount) return null
            noteCount += notes.length()
            val words = mutableListOf<MsqLyricNote>()
            for (k in 0 until notes.length()) {
                val note = notes.optJSONObject(k) ?: return null
                if (note.opt("clip_id") != clipId) return null
                val start = note.opt("start").msqTick() ?: return null
                val pitch = (note.opt("pitch") as? Number)?.toDouble() ?: return null
                if (note.opt("length").msqTick() == null || pitch !in 0.0..127.0) return null
                val lyric = (note.opt("lyric") as? String)?.trim() ?: return null
                if (lyric in setOf("", "+", "-", "R")) continue
                if (lyric.length > 2048 || lyric.any { it.code < 32 || it.code == 127 }) return null
                val tick = offset + start
                if (tick > MSQ_MAX_TICK) return null
                words += MsqLyricNote(tick, lyric)
            }
            // A vocal clip provides the natural lyric line; never expose phonemes as words.
            val sorted = words.sortedBy(MsqLyricNote::tick)
            if (sorted.isNotEmpty()) {
                val title = sorted.joinToString(" ") { it.text }
                emitted.getOrPut(toCentiseconds(sorted.first().tick)) { linkedSetOf() }.add(title)
            }
        }
    }
    val result = StringBuilder()
    for ((cs, words) in emitted) {
        val prefix = "[${(cs / 6000).toString().padStart(2, '0')}:${(cs / 100 % 60).toString().padStart(2, '0')}.${(cs % 100).toString().padStart(2, '0')}]"
        if (result.length + prefix.length + words.sumOf { it.length + 3 } > 1024 * 1024) return null
        if (result.isNotEmpty()) result.append('\n')
        result.append(prefix).append(words.joinToString(" / "))
    }
    result.toString().takeIf(String::isNotBlank)
}.getOrNull()

private fun Any?.msqTick(): Long? {
    val value = (this as? Number)?.toDouble() ?: return null
    return value.toLong().takeIf { value == it.toDouble() && it in 0..MSQ_MAX_TICK }
}

private fun boundedMsqJson(source: String): Boolean {
    val stack = ArrayDeque<Char>()
    var inString = false
    var escape = false
    var count = 0
    for (char in source) {
        if (inString) {
            when {
                escape -> escape = false
                char == '\\' -> escape = true
                char == '"' -> inString = false
                char.code < 32 -> return false
            }
            continue
        }
        when (char) {
            '"' -> inString = true
            '{', '[' -> {
                if (stack.size >= 48 || ++count > 160_000) return false
                stack.addLast(char)
            }
            '}', ']' -> if (stack.removeLastOrNull() != if (char == '}') '{' else '[') return false
            '\'' -> return false // JSONObject is permissive; do not accept single-quoted strings
        }
    }
    return !inString && !escape && stack.isEmpty() &&
        source.removePrefix("\uFEFF").trim().let { it.startsWith('{') && it.endsWith('}') }
}
