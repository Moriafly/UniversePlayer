package com.moriafly.universeplayer.lyrics

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Read literal model metadata only; buffers, textures, material links and extension URIs are inert. */
internal fun decodeModelMetadataLyrics(source: String, extension: String): String? = when (extension) {
    "obj" -> objLyrics(source)
    "gltf" -> gltfLyrics(source)
    else -> null
}

private val objLyricMarker = Regex("""(?i)^(?:lyrics?|lrc|verse|chorus|歌词)\s*[:：]\s*(.*)$""")
private val objExporter = Regex("""(?i)^(?:blender(?:\s|$)|www\.blender\.org|wavefront\s+obj|exported\s+(?:by|from)|(?:vertices|faces|normals|polygons|texture coords)\b|\d+\s+(?:vertices|faces|normals|polygons)\b).*""")
private val timedObjComment = Regex("""^\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?]""")

private fun objLyrics(source: String): String? {
    val plain = ArrayList<String>()
    val bare = ArrayList<String>()
    var lyricBlock = false
    var sawModel = false
    for (raw in source.lineSequence()) {
        val row = raw.trim()
        if (row.isEmpty()) continue
        if (!row.startsWith('#')) {
            val command = row.takeWhile { !it.isWhitespace() }
            if (command in objRecords && command.length < row.length) {
                lyricBlock = false
                if (command in objCoreRecords) sawModel = true
            }
            continue
        }
        var text = row.drop(1).trim()
        if (text.isEmpty() || text.startsWith('#') || objExporter.matches(text)) continue
        val beginning = objLyricMarker.matchEntire(text)
        val direct = beginning != null || timedObjComment.containsMatchIn(text)
        if (beginning != null) {
            lyricBlock = true
            text = beginning.groupValues[1].trim()
        }
        if (text.isBlank()) continue
        if (lyricBlock || direct) plain += text
        if (text.any(Char::isLetterOrDigit)) bare += text
    }
    return when {
        plain.isNotEmpty() -> plain.joinToString("\n")
        sawModel && bare.isNotEmpty() -> bare.joinToString("\n")
        else -> null
    }
}

private val objCoreRecords = setOf("v", "f", "l", "p", "curv", "curv2", "surf")
private val objRecords = objCoreRecords + setOf("vt", "vn", "vp", "g", "o", "s", "mtllib", "usemtl", "cstype", "deg", "bmat", "step", "parm", "trim", "hole", "scrv", "sp", "end")
private val gltfLyricKeys = listOf("lyrics", "lyric", "lyricLines", "lyricText", "synchronizedLyrics", "lrc", "歌词")

private fun gltfLyrics(source: String): String? {
    // The platform JSON parser is recursive. Limit compound nesting before passing it untrusted input.
    var depth = 0
    var inString = false
    var escape = false
    for (ch in source) {
        if (inString) {
            if (escape) escape = false else if (ch == '\\') escape = true else if (ch == '"') inString = false
        } else when (ch) {
            '"' -> inString = true
            '{', '[' -> if (++depth > 40) return null
            '}', ']' -> if (--depth < 0) return null
        }
    }
    if (depth != 0 || inString) return null
    val gltf = try {
        val tokenizer = JSONTokener(source)
        (tokenizer.nextValue() as? JSONObject)?.takeIf { tokenizer.nextClean() == '\u0000' }
    } catch (_: org.json.JSONException) {
        null
    } ?: return null
    val asset = gltf.optJSONObject("asset") ?: return null
    if (asset.opt("version") !in listOf("2.0", "1.0")) return null
    val result = ModelLyricsCollector()
    for (table in listOf(gltf, asset)) result.metadata(table)
    for (group in listOf("scenes", "nodes", "meshes", "materials", "animations")) {
        gltf.optJSONArray(group)?.let { entries ->
            for (i in 0 until minOf(entries.length(), 10_000)) {
                if (result.full) break
                entries.optJSONObject(i)?.let(result::metadata)
            }
        }
    }
    return result.finish()
}

private class ModelLyricsCollector {
    private val value = StringBuilder()
    private var records = 0
    val full get() = records >= 4096 || value.length >= 1_048_576

    fun metadata(holder: JSONObject) {
        val extras = holder.optJSONObject("extras")
        for (key in gltfLyricKeys) {
            if (full) return
            holder.opt(key)?.let { read(it, 0) }
            extras?.opt(key)?.let { read(it, 0) }
        }
    }

    private fun read(item: Any, depth: Int) {
        if (full || depth >= 8) return
        when (item) {
            is String -> add(item)
            is JSONArray -> {
                for (i in 0 until minOf(item.length(), 4096)) {
                    if (full) return
                    item.opt(i)?.let { read(it, depth + 1) }
                }
            }
            is JSONObject -> {
                val text = (item.opt("text") ?: item.opt("line")) as? String
                if (text != null) {
                    val time = listOf("timeMs", "timestampMs", "startMs", "startTimeMs")
                        .firstNotNullOfOrNull { key -> (item.opt(key) as? Number)?.toDouble() }
                        ?.takeIf { it.isFinite() && it in 0.0..86_400_000.0 && it == it.toLong().toDouble() }
                        ?.toLong()
                    add(text, time)
                } else {
                    for (key in listOf("lines", "lyrics", "lyricLines", "lrc", "plainLyrics")) {
                        item.opt(key)?.let { read(it, depth + 1) }
                    }
                }
            }
        }
    }

    private fun add(text: String, millis: Long? = null) {
        val timestamp = millis?.let {
            val minutes = (it / 60_000).toString().padStart(2, '0')
            val seconds = (it / 1000 % 60).toString().padStart(2, '0')
            val fraction = (it % 1000).toString().padStart(3, '0')
            "[$minutes:$seconds.$fraction]"
        }.orEmpty()
        for (raw in text.lineSequence()) {
            if (full) return
            val line = raw.trim()
            if (line.isEmpty() || line.any { it < ' ' && it != '\t' } ||
                value.length + timestamp.length + line.length + 1 > 1_048_576) continue
            if (value.isNotEmpty()) value.append('\n')
            if (!line.startsWith('[')) value.append(timestamp)
            value.append(line)
            records++
        }
    }

    fun finish(): String? = value.toString().takeIf(String::isNotEmpty)
}
