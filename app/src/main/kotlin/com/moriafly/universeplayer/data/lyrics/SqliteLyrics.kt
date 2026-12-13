package com.moriafly.universeplayer.data.lyrics

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.Locale

private const val MaxDbBytes = 16L * 1024 * 1024
private const val MaxRows = 10_000
private const val MaxLine = 8_192
private const val MaxOutput = 512 * 1024
private val sqliteMagic = "SQLite format 3\u0000".encodeToByteArray()
private val lyricTables = setOf("lyrics", "lyric", "lyric_lines", "lyrics_lines", "synced_lyrics", "timed_lyrics")
private val timingMs = listOf("start_ms", "start_time_ms", "time_ms", "timestamp_ms", "offset_ms")
private val timingSec = listOf("start_seconds", "time_seconds", "timestamp_seconds", "start_s")
private val payloadNames = listOf("lyrics", "lyric", "synced_lyrics", "lrc", "plain_lyrics")

/** A self-contained database snapshot, not an arbitrary database/browser history reader. */
internal fun readSqliteLyrics(file: File): String? {
    val path = file.absoluteFile
    if (!path.isFile || path.length() !in 100..MaxDbBytes ||
        File(path.path + "-wal").exists() || File(path.path + "-journal").exists() ||
        File(path.path + "-shm").exists()
    ) return null
    return try {
        val header = ByteArray(100)
        DataInputStream(path.inputStream()).use { it.readFully(header) }
        if (!header.copyOfRange(0, 16).contentEquals(sqliteMagic) ||
            header[18].toInt() != 1 || header[19].toInt() != 1
        ) return null
        SQLiteDatabase.openDatabase(
            path.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            { _ -> /* Never let Android delete a file it considers corrupt. */ }
        ).use { db ->
            db.execSQL("PRAGMA trusted_schema=OFF")
            db.execSQL("PRAGMA query_only=ON")
            if (db.rawQuery("PRAGMA trusted_schema", null).use { !it.moveToFirst() || it.getInt(0) != 0 }) {
                return null
            }
            val candidates = mutableListOf<String>()
            db.rawQuery(
                "SELECT name, substr(sql,1,80) FROM main.sqlite_master WHERE type='table' LIMIT 1025", null
            ).use { cursor ->
                var total = 0
                while (cursor.moveToNext()) {
                    if (++total > 1024) return null
                    val table = cursor.getString(0)
                    if (table.lowercase(Locale.ROOT) in lyricTables &&
                        cursor.getString(1)?.startsWith("CREATE TABLE ", ignoreCase = true) == true
                    ) candidates += table
                }
            }
            // Refuse to guess which export to use when more than one matches.
            val table = candidates.singleOrNull() ?: return null
            readLyricTable(db, table)
        }
    } catch (_: SQLiteException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private fun qi(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

private fun readLyricTable(db: SQLiteDatabase, table: String): String? {
    val byName = linkedMapOf<String, String>()
    db.rawQuery("PRAGMA main.table_xinfo(${qi(table)})", null).use { cursor ->
        while (cursor.moveToNext()) {
            if (byName.size >= 128 || cursor.getInt(6) != 0) return null
            val name = cursor.getString(1)
            if (name.length > 100) return null
            byName[name.lowercase(Locale.ROOT)] = name
        }
    }
    fun column(vararg names: String) = names.firstNotNullOfOrNull(byName::get)
    val timeMs = column(*timingMs.toTypedArray())
    val timeSec = column(*timingSec.toTypedArray())
    val time = timeMs ?: timeSec
    val lyrics = column(*payloadNames.toTypedArray())
    val line = lyrics ?: column("text", "line", "lyric_text", "line_text", "original") ?: return null
    val track = column("track_id", "song_id", "media_id")
    val translation = if (time == null) null else column("translation", "translated_text")
    // No file-provided SQL or collations. NOT INDEXED avoids evaluating expression/partial indexes.
    fun textCol(name: String, limit: Int): String =
        "CASE WHEN typeof(${qi(name)}) IN ('text','integer','real') THEN substr(CAST(${qi(name)} AS TEXT),1,${limit + 1}) END"
    val selected = listOf(
        textCol(line, if (time == null) MaxOutput else MaxLine),
        time?.let(::qi) ?: "NULL",
        track?.let { textCol(it, 512) } ?: "NULL",
        translation?.let { textCol(it, MaxLine) } ?: "NULL"
    ).joinToString()
    val order = time?.let { " ORDER BY CAST(${qi(it)} AS REAL)" } ?: ""
    val output = StringBuilder()
    db.rawQuery("SELECT $selected FROM main.${qi(table)} NOT INDEXED$order LIMIT ${MaxRows + 1}", null).use { cursor ->
        var n = 0
        var trackId: String? = null
        while (cursor.moveToNext()) {
            if (++n > MaxRows || (time == null && n > 1)) return null
            val id = cursor.getString(2)
            if (track != null && (id.isNullOrBlank() || id.length > 512 || (trackId != null && trackId != id))) {
                return null
            }
            trackId = id
            val text = cursor.getString(0)?.trim()?.takeUnless { it.isEmpty() } ?: continue
            if (text.length > (if (time == null) MaxOutput else MaxLine) || '\u0000' in text) return null
            if (time == null) return text.takeIf { cursor.isLast }
            val value = cursor.getString(1)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
            val millis = (if (timeMs != null) value else value * 1_000).takeIf { it <= 86_400_000 }?.toLong()
                ?: return null
            val stamp = "[%02d:%02d.%03d]".format(Locale.ROOT, millis / 60_000, millis / 1_000 % 60, millis % 1_000)
            output.append(stamp).append(text.replace(Regex("[\\r\\n]+"), " ")).append('\n')
            val translated = cursor.getString(3)?.trim()
            if (!translated.isNullOrEmpty()) {
                if (translated.length > MaxLine || '\u0000' in translated) return null
                output.append(stamp).append(translated.replace(Regex("[\\r\\n]+"), " ")).append('\n')
            }
            if (output.length > MaxOutput) return null
        }
    }
    return output.toString().trimEnd().takeIf { it.isNotBlank() }
}
