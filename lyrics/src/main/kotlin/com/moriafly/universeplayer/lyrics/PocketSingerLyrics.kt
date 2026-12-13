package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.math.roundToLong
import net.lingala.zip4j.io.inputstream.ZipInputStream
import org.json.JSONException

// Published application-wide archive convention, not an account credential:
// https://github.com/SoulMelody/LibreSVIP/blob/4da1a412b99ed37b63f25388d107e929338321d2/libresvip/plugins/ps_project/pocket_singer_converter.py
private const val PocketSingerArchiveKey = "a022ab39cb3b7b1de92ee441978c9e08"
private val PocketScoreName = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$")

/** Import lyrics from the two named project members of a selected Pocket Singer package. */
internal fun decodePocketSingerLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 22..SynthABytes || bytes[0] != 0x50.toByte() || bytes[1] != 0x4b.toByte() ||
        bytes[2] != 3.toByte() || bytes[3] != 4.toByte()
    ) return null
    return try {
        val config = pocketSingerMember(bytes, "config.json", 128 * 1024)?.let { synthAJson(it) } ?: return null
        val score = (config.opt("aceFileName") as? String)?.takeIf {
            PocketScoreName.matches(it) && it != "config.json" && !it.contains("..")
        } ?: return null
        val project = pocketSingerMember(bytes, score, 3 * 1024 * 1024)?.let { synthAJson(it) } ?: return null
        val song = project.optJSONObject("song_info") ?: return null
        if (song.synthANumber("bpm")?.takeIf { it in 10.0..2_000.0 } == null) return null
        val version = project.synthANumber("version") ?: 1.0
        if (version !in 1.0..3.0) return null
        if (!project.has("notes") && !project.has("tracks")) return null
        val voices = ArrayList<List<SynthANote>>()
        var seen = 0
        fun take(rows: org.json.JSONArray?) {
            val notes = ArrayList<SynthANote>()
            for (event in rows.synthAObjects(SynthANotes)) {
                if (++seen > SynthANotes) throw IllegalArgumentException("Pocket Singer note budget")
                if (event.opt("type") != "phone" || !event.optBoolean("valid", true)) continue
                val start = event.synthANumber("start_time")?.takeIf { it in 0.0..86_400.0 } ?: continue
                val end = event.synthANumber("end_time")?.takeIf { it > start && it <= 86_400.0 } ?: continue
                val index = event.synthANumber("grapheme_index") ?: 0.0
                if (index < 0 || index % 1.0 != 0.0) continue
                val word = if (index == 0.0) event.opt("word") as? String ?: continue else "-"
                notes += SynthANote((start * 1000).roundToLong(), (end * 1000).roundToLong(), word)
            }
            if (notes.isNotEmpty()) voices += notes
        }
        for (track in project.optJSONArray("tracks").synthAObjects(128)) {
            if (!track.optBoolean("mute")) take(track.optJSONArray("notes"))
        }
        take(project.optJSONArray("notes")) // legacy pre-track projects
        synthATimedSource(voices)
    } catch (_: IOException) {
        null // damaged archives or models with a nonstandard password are not retried
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun pocketSingerMember(bytes: ByteArray, name: String, cap: Int): ByteArray? {
    val key = PocketSingerArchiveKey.toCharArray()
    try {
        ZipInputStream(ByteArrayInputStream(bytes), key).use { zip ->
            var budget = SynthABytes
            var result: ByteArray? = null
            val buffer = ByteArray(8192)
            repeat(128) {
                val member = zip.nextEntry ?: return result
                if (member.fileName.length > 2048) return null
                if (!member.isDirectory && member.fileName == name) {
                    if (result != null) return null
                    val payload = synthABounded(zip, minOf(cap, budget)) ?: return null
                    result = payload
                    budget -= payload.size
                } else {
                    while (true) {
                        val count = zip.read(buffer, 0, minOf(buffer.size, budget + 1))
                        if (count < 0) break
                        if (count <= 0 || count > budget) return null
                        budget -= count
                    }
                }
            }
            return null
        }
    } finally {
        key.fill('\u0000')
    }
}
