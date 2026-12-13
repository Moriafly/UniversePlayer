package com.moriafly.universeplayer.lyrics

import org.json.JSONException

/**
 * 歌叽歌叽 GJ v1/v2 UTF-8 JSON. BeatItem.StartTick includes the project's first-bar lead-in.
 * https://github.com/yqzhishen/opensvip/tree/90fcf63096f7e5ee12894bcbd829ccd6146537bb/csharp/Plugins/Gjgj
 */
internal fun decodeGjgjLyrics(bytes: ByteArray): String? {
    if (bytes.size !in 16..SynthABytes) return null
    return try {
        val root = synthAJson(bytes) ?: return null
        val version = root.synthANumber("gjgjVersion")?.takeIf { it == 1.0 || it == 2.0 } ?: return null
        if (version <= 0) return null
        val tempoMap = root.optJSONObject("TempoMap") ?: return null
        val quarter = tempoMap.synthANumber("TicksPerQuarterNote")?.takeIf { it in 24.0..9600.0 } ?: return null
        val tempos = tempoMap.optJSONArray("Tempos").synthAObjects(4096).mapNotNull {
            val at = it.synthANumber("Time") ?: return@mapNotNull null
            val us = it.synthANumber("MicrosecondsPerQuarterNote")?.takeIf { micros -> micros in 30_000.0..6_000_000.0 }
                ?: return@mapNotNull null
            SynthATempo(at, 60_000_000 / us)
        }
        if (tempos.isEmpty()) return null
        val meter = tempoMap.optJSONArray("TimeSignature").synthAObjects(4096).firstOrNull {
            it.synthANumber("Time") == 0.0
        }
        val numerator = meter?.synthANumber("Numerator")?.takeIf { it in 1.0..64.0 } ?: 4.0
        val denominator = meter?.synthANumber("Denominator")?.takeIf { it in 1.0..64.0 } ?: 4.0
        val lead = quarter * 4 * numerator / denominator
        val clock = SynthAClock(tempos, quarter, tempos.first().bpm)
        val tracks = root.optJSONArray("Tracks") ?: return null
        var seen = 0
        val voices = tracks.synthAObjects(128).map { track ->
            track.optJSONArray("BeatItems").synthAObjects(SynthANotes).mapNotNull { note ->
                if (++seen > SynthANotes) return null
                val at = note.synthANumber("StartTick")?.minus(lead) ?: return@mapNotNull null
                val length = note.synthANumber("Duration")?.takeIf { it > 0 } ?: return@mapNotNull null
                val lyric = note.opt("Lyric") as? String ?: return@mapNotNull null
                clock.note(at, at + length, lyric)
            }
        }
        synthATimedSource(voices)
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
