package com.moriafly.universeplayer.data.library

import java.util.Locale

internal const val CueTagNamespace = "CUE"
internal const val CueTrackNumberTag = "TRACK"

internal data class CueTrackImport(val number: Int, val metadata: TrackMetadata)

internal data class CueSheet(
    val title: String,
    val performer: String,
    val year: Int?,
    val genre: String,
    val files: List<AudioFile>,
) {
    data class AudioFile(val path: String, val tracks: List<Track>, val endMillis: Long? = null)

    data class Track(val number: Int, val title: String, val performer: String, val startMillis: Long, val audio: Boolean)

    companion object {
        fun parse(source: String): CueSheet? {
            var albumTitle = ""
            var albumPerformer = ""
            var year: Int? = null
            var genre = ""
            var file = FileEntry("")
            val files = mutableListOf(file)
            var track: TrackEntry? = null
            val numbers = mutableSetOf<Int>()
            for (line in source.lineSequence()) {
                val (command, value) = tokens(line.trim().removePrefix("\uFEFF"))
                when (command) {
                    "FILE" -> {
                        val path = if (value.startsWith('"')) {
                            value.substring(1).substringBefore('"', "")
                        } else {
                            val separator = value.indexOfLast(Char::isWhitespace)
                            if (separator < 0) "" else value.substring(0, separator).trimEnd()
                        }
                        if (path.isBlank()) return null
                        file = FileEntry(path)
                        files.add(file)
                        track = null
                    }
                    "TRACK" -> {
                        val (numberText, type) = tokens(value)
                        val number = numberText.toIntOrNull()?.takeIf { it in 1..99 } ?: return null
                        if (type.isBlank() || !numbers.add(number)) return null
                        track = TrackEntry(number, type.equals("AUDIO", ignoreCase = true))
                        file.tracks.add(track)
                    }
                    "TITLE" -> if (track == null) albumTitle = text(value) else track.title = text(value)
                    "PERFORMER" -> if (track == null) albumPerformer = text(value) else track.performer = text(value)
                    "INDEX" -> {
                        val (index, time) = tokens(value)
                        if (index.toIntOrNull() == 1 && track != null) {
                            if (track.startMillis != null) return null
                            track.startMillis = millis(time) ?: return null
                        }
                    }
                    "REM" -> if (track == null) {
                        val (field, content) = tokens(value)
                        when (field) {
                            "DATE" -> year = text(content).take(4).toIntOrNull()?.takeIf { it > 0 }
                            "GENRE" -> genre = text(content)
                        }
                    }
                }
            }

            val audioFiles = mutableListOf<AudioFile>()
            for (entry in files.filter { item -> item.tracks.any(TrackEntry::audio) }) {
                val tracks = entry.tracks.map { item ->
                    Track(item.number, item.title, item.performer, item.startMillis ?: return null, item.audio)
                }
                if (tracks.zipWithNext().any { (first, next) -> first.startMillis >= next.startMillis }) return null
                audioFiles.add(AudioFile(entry.path, tracks))
            }
            return if (audioFiles.isNotEmpty()) CueSheet(albumTitle, albumPerformer, year, genre, audioFiles) else null
        }

        private fun tokens(line: String): Pair<String, String> {
            val separator = line.indexOfFirst(Char::isWhitespace)
            if (separator < 0) return line.uppercase(Locale.ROOT) to ""
            return line.substring(0, separator).uppercase(Locale.ROOT) to line.substring(separator).trim()
        }

        private fun text(value: String): String = value.removeSurrounding("\"").trim()

        private fun millis(value: String): Long? {
            val parts = value.split(':', limit = 4)
            if (parts.size != 3) return null
            val minutes = parts[0].toIntOrNull()?.takeIf { it in 0..999 } ?: return null
            val seconds = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
            val frames = parts[2].toIntOrNull()?.takeIf { it in 0..74 } ?: return null
            return minutes * 60_000L + seconds * 1_000L + frames * 1_000L / 75L
        }
    }

    private class FileEntry(val path: String, val tracks: MutableList<TrackEntry> = mutableListOf())

    private class TrackEntry(val number: Int, val audio: Boolean) {
        var title = ""
        var performer = ""
        var startMillis: Long? = null
    }
}
