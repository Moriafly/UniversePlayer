package com.moriafly.universeplayer.data.lyrics

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SqliteLyricsImportTest {
    @Test fun threeSqliteSuffixesUseReadOnlySingleSongExtraction() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (extension in listOf("db", "sqlite", "sqlite3", "backup")) {
            val file = File.createTempFile("timed-lyrics-", ".$extension", context.cacheDir)
            try {
                SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                    db.disableWriteAheadLogging()
                    db.execSQL("CREATE TABLE lyrics (track_id TEXT, start_ms INTEGER, text TEXT, translation TEXT)")
                    db.execSQL("CREATE VIEW unrelated AS SELECT 'not lyrics'")
                    db.execSQL("INSERT INTO lyrics VALUES ('a', 2100, '第二行', NULL), ('a', 1300, 'First', '首句')")
                }
                val before = file.readBytes()
                val imported = readImportedLyrics(context, listOf(Uri.fromFile(file)))
                assertEquals(extension, "[00:01.300]First\n[00:01.300]首句\n[00:02.100]第二行", imported?.source)
                assertArrayEquals(before, file.readBytes())
            } finally { file.delete() }
        }
    }

    @Test fun ambiguousDatabaseDoesNotConcatenateUnrelatedTracks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("mixed-lyrics-", ".sqlite", context.cacheDir)
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.disableWriteAheadLogging()
                db.execSQL("CREATE TABLE lyrics (track_id TEXT, start_ms INTEGER, text TEXT)")
                db.execSQL("INSERT INTO lyrics VALUES ('a', 100, 'Song A'), ('b', 200, 'Song B')")
            }
            assertNull(readSqliteLyrics(file))
        } finally { file.delete() }
    }
}
