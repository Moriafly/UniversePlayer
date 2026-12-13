package com.moriafly.universeplayer.data.lyrics

import android.database.sqlite.SQLiteDatabase
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import java.io.File
import java.util.zip.ZipFile

private const val MaxScheduleFile = 128L * 1024 * 1024
private const val MaxScheduleDatabase = 16L * 1024 * 1024
private const val MaxScheduleText = 512 * 1024
private val ewMagic = "SQLite format 3\u0000".encodeToByteArray()
private val ewSchema = mapOf(
    "presentation" to setOf("rowid", "presentation_type", "order_index"),
    "slide" to setOf("rowid", "presentation_id", "order_index"),
    "element" to setOf("rowid", "slide_id", "element_type", "element_style_type", "foreground_resource_id", "order_index"),
    "resource_text" to setOf("resource_id", "rtf"),
)

/** EasyWorship 6/7 schedules: read fixed song slides from main.db in a private read-only snapshot. */
internal fun readEasyWorshipScheduleLyrics(file: File, scratch: File): String? =
    readEasyWorshipPackage(file, scratch, presentationOnly = false)

/** EasyWorship 6/7 presentations: text elements only, not schedule songs, templates, or media. */
internal fun readEasyWorshipPresentationLyrics(file: File, scratch: File): String? =
    readEasyWorshipPackage(file, scratch, presentationOnly = true)

private fun readEasyWorshipPackage(file: File, scratch: File, presentationOnly: Boolean): String? {
    if (!file.isFile || file.length() !in 22..MaxScheduleFile || !scratch.isDirectory) return null
    var snapshot: File? = null
    return try {
        ZipFile(file).use { zip ->
            if (zip.size() !in 1..4096) return null
            val acceptedNames = if (presentationOnly) setOf("main.db", "presentation.db") else setOf("main.db")
            val candidates = zip.entries().asSequence().filter { !it.isDirectory && it.name in acceptedNames }.toList()
            val dbEntry = candidates.singleOrNull() ?: return null
            if (dbEntry.size !in 100..MaxScheduleDatabase) return null
            val data = File.createTempFile("easyworship-", ".db", scratch).also { snapshot = it }
            var count = 0L
            // ZipFile's entry stream handles EasyWorship's nonstandard CRC field; no named extraction.
            zip.getInputStream(dbEntry).use { from ->
                data.outputStream().use { to ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = from.read(buffer)
                        if (read < 0) break
                        count += read
                        if (count > dbEntry.size) return null
                        to.write(buffer, 0, read)
                    }
                }
            }
            if (count != dbEntry.size) return null
            val header = ByteArray(100)
            java.io.DataInputStream(data.inputStream()).use { it.readFully(header) }
            if (!header.copyOfRange(0, 16).contentEquals(ewMagic) || header[18] != 1.toByte() || header[19] != 1.toByte()) return null

            SQLiteDatabase.openDatabase(
                data.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                { _ -> /* Do not attempt corruption recovery. */ },
            ).use { db ->
                db.execSQL("PRAGMA trusted_schema=OFF")
                db.execSQL("PRAGMA query_only=ON")
                if (db.rawQuery("PRAGMA trusted_schema", null).use { !it.moveToFirst() || it.getInt(0) != 0 }) return null
                for ((table, required) in ewSchema) {
                    val real = db.rawQuery(
                        "SELECT substr(sql,1,30) FROM main.sqlite_master WHERE type='table' AND name=? LIMIT 2",
                        arrayOf(table),
                    ).use { it.moveToFirst() && it.getString(0)?.startsWith("CREATE TABLE ", ignoreCase = true) == true && !it.moveToNext() }
                    if (!real) return null
                    val columns = hashSetOf<String>()
                    db.rawQuery("PRAGMA main.table_xinfo(\"$table\")", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            if (columns.size >= 128 || cursor.getInt(6) != 0) return null
                            columns += cursor.getString(1)
                        }
                    }
                    if (!columns.containsAll(required)) return null
                }
                val result = StringBuilder()
                val kind = if (presentationOnly) "p.presentation_type NOT IN (6,12)"
                    else "p.presentation_type=6 AND e.element_style_type=4"
                db.rawQuery("""
                    SELECT substr(rt.rtf, 1, 65537)
                    FROM main.presentation AS p NOT INDEXED
                    JOIN main.slide AS s NOT INDEXED ON s.presentation_id=p.rowid
                    JOIN main.element AS e NOT INDEXED ON e.slide_id=s.rowid
                    JOIN main.resource_text AS rt NOT INDEXED ON rt.resource_id=e.foreground_resource_id
                    WHERE $kind AND e.element_type=6 AND typeof(rt.rtf)='text'
                    ORDER BY p.order_index, p.rowid, s.order_index, s.rowid, e.order_index, e.rowid
                    LIMIT 4097
                """.trimIndent(), null).use { cursor ->
                    var total = 0
                    while (cursor.moveToNext()) {
                        if (++total > 4096) return null
                        val rtf = cursor.getString(0) ?: continue
                        if (rtf.length > 65_536) return null
                        val lyric = decodeLyricFile(rtf.toByteArray(Charsets.UTF_8), "lyrics.rtf") ?: continue
                        if (result.length + lyric.length + 1 > MaxScheduleText) return null
                        if (result.isNotEmpty()) result.append('\n')
                        result.append(lyric)
                    }
                }
                result.toString().takeIf(String::isNotBlank)
            }
        }
    } catch (_: Exception) {
        null
    } finally {
        snapshot?.delete()
    }
}
