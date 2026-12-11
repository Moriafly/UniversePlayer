package com.moriafly.universeplayer.data.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.AlbumRipLog
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RipLogTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun extractionAndChecksumResultsAreRecordedIndependently() {
        val log = checkNotNull(RipLog.parse(eacLog))
        assertEquals(RipLogTool.EAC, log.tool)
        assertEquals("Río Sessions", log.album)
        assertEquals("Studio Group", log.artist)
        assertEquals("Secure", log.readMode)
        assertEquals("+6", log.readOffset)
        assertEquals(RipLogResult.NO_ERROR_REPORTED, log.result)
        assertEquals(RipLogAccuracy.MISMATCH, log.reportedAccuracy)
        assertEquals("01 River.wav", log.tracks.first().fileName)
        assertEquals("100.0 %", log.tracks.first().quality)
        assertEquals(true, log.tracks.first().crcMatches)
        assertEquals(14, log.tracks.first().confidence)
        assertEquals(false, log.tracks.last().crcMatches)
        assertTrue(log.tracks.none(RipLogTrack::hasError))
        assertNull(RipLog.parse("Application log\nUsed drive: unknown\nTrack 01\nNo errors occurred"))
        assertEquals(RipLogResult.ERROR, RipLog.parse(eacLog.replace("Track quality", "Suspicious position"))?.result)
    }

    @Test
    fun readsXldTrackChecksumsAndRangeBasedEacLogs() {
        val log = checkNotNull(RipLog.parse("""
            X Lossless Decoder version 20250302

            XLD extraction logfile from 2026-02-12 13:00:00

            Example Artist / Example Album

            Drive : Example Optical Drive
            Ripper mode : XLD Secure Ripper
            Track 01
                Filename : Track A.flac
                Read error : 0
                CRC32 hash (test run) : 38307AF4
                CRC32 hash : 38307AF4
                ->Accurately ripped! (AR2, confidence 10)
            No errors occurred
        """.trimIndent()))
        assertEquals(RipLogTool.XLD, log.tool)
        assertEquals(RipLogResult.NO_ERROR_REPORTED, log.result)
        assertEquals(RipLogAccuracy.MATCH, log.reportedAccuracy)
        assertEquals(true, log.tracks.single().crcMatches)
        assertEquals("Track A.flac", log.tracks.single().fileName)
        assertEquals(10, log.tracks.single().confidence)
        assertFalse(log.tracks.single().hasError)

        val image = checkNotNull(RipLog.parse("""
            EAC extraction logfile from 9. November 2026
            Example Artist / Separate Disc
            Range status and errors
            Filename C:\\Rips\\Disc.wav
            Copy CRC DEADBEEF
            No errors occurred
        """.trimIndent()))
        val range = image.tracks.single()
        assertNull(range.number)
        assertEquals("Disc.wav", range.fileName)
        assertNull(range.crcMatches)
        assertEquals(RipLogAccuracy.UNKNOWN, image.reportedAccuracy)
    }

    @Test
    fun conflictingLogEvidenceDoesNotAttachToEitherAlbum() {
        val log = checkNotNull(RipLog.parse(eacLog))
        val named = UUID.randomUUID()
        val referenced = UUID.randomUUID()
        val conflicts = listOf(
            RipLogCandidate(named, "Río Sessions", "Studio Group", "Alternate take.flac"),
            RipLogCandidate(referenced, "Different release", "Another Artist", "01 River.flac"),
            RipLogCandidate(referenced, "Different release", "Another Artist", "02 Stage.flac"),
        )
        assertNull(log.matchAlbum(conflicts))
        assertEquals(named, log.matchAlbum(conflicts.take(1)))
        assertEquals(referenced, log.matchAlbum(conflicts.drop(1)))
        assertEquals(referenced, log.matchAlbum(conflicts.map { it.copy(title = "Río Sessions", artist = "Studio Group") }))
    }

    @Test
    fun importsUtf16SidecarAndKeepsOneAttachmentAcrossRescans() = runBlocking {
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "rip-log").toFile()
        val database = Room.inMemoryDatabaseBuilder(context, PlayerDatabase::class.java).build()
        try {
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(context, library)
            val editor = TrackTagEditor(context)
            val audio = listOf("01 River.wav", "02 Stage.wav").map { name ->
                val file = directory.resolve(name).apply { writeAudio() }
                val uri = Uri.fromFile(file)
                editor.write(uri, "wav", TagChanges(mapOf(EditableTag.ARTIST to "Studio Group", EditableTag.ALBUM to "Río Sessions")))
                uri
            }
            val source = directory.resolve("Recorded.log").apply { writeText(eacLog, Charsets.UTF_16) }
            val unrelated = directory.resolve("system.log").apply { writeText("system log") }
            val inputs = audio + listOf(Uri.fromFile(source), Uri.fromFile(unrelated))
            assertEquals(ImportResult(2), importer.files(inputs))
            val id = checkNotNull(library.observeSongs().first().map(Song::albumId).distinct().single())
            val documents = library.observeRipLogs(id).first()
            assertEquals("Recorded.log", documents.single().fileName)
            assertEquals(eacLog, documents.single().text)
            val renamed = directory.resolve("Duplicate.log").apply { writeText(eacLog, Charsets.UTF_8) }
            assertEquals(ImportResult(2), importer.files(inputs + Uri.fromFile(renamed)))
            assertEquals(1, library.observeRipLogs(id).first().size)
        } finally {
            database.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun migratesVersionSevenAndAttachesLogToAnExistingAlbum() = runBlocking {
        val name = "rip-log-migration-${UUID.randomUUID()}.db"
        val albumId = UUID.randomUUID()
        val schema = JSONObject(InstrumentationRegistry.getInstrumentation().context.assets
            .open("com.moriafly.universeplayer.data.PlayerDatabase/7.json").bufferedReader().use { it.readText() })
            .getJSONObject("database")
        try {
            val file = context.getDatabasePath(name)
            check(file.parentFile?.isDirectory == true || file.parentFile?.mkdirs() == true)
            SQLiteDatabase.openOrCreateDatabase(file, null).use { sqlite ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val table = entities.getJSONObject(i)
                    val tableName = table.getString("tableName")
                    sqlite.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", tableName))
                    table.optJSONArray("indices")?.let { indices ->
                        for (j in 0 until indices.length()) {
                            sqlite.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName))
                        }
                    }
                    if (tableName == "albums") {
                        val columns = table.getJSONArray("fields")
                        val fields = (0 until columns.length()).map(columns::getJSONObject)
                        val names = fields.joinToString { it.getString("columnName") }
                        val params = fields.map { column ->
                            when (column.getString("columnName")) {
                                "id" -> ByteBuffer.allocate(16).putLong(albumId.mostSignificantBits)
                                    .putLong(albumId.leastSignificantBits).array()
                                "title" -> "Version seven album"
                                else -> when (column.getString("affinity")) {
                                    "INTEGER", "REAL" -> 0
                                    else -> ""
                                }
                            }
                        }
                        sqlite.execSQL("INSERT INTO albums ($names) VALUES (${fields.joinToString { "?" }})", params.toTypedArray())
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) sqlite.execSQL(setup.getString(i))
                sqlite.version = 7
            }
            val database = Room.databaseBuilder(context, PlayerDatabase::class.java, name).build()
            try {
                val library = MusicLibraryRepository(database)
                assertTrue(library.observeRipLogs(albumId).first().isEmpty())
                library.attachRipLog(AlbumRipLog(albumId, "content://test/session.log", "session.log", eacLog))
                assertEquals(eacLog, library.observeRipLogs(albumId).first().single().text)
                assertEquals(8, database.openHelper.readableDatabase.version)
            } finally {
                database.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private fun File.writeAudio() {
        val bytes = ByteArray(16_000)
        writeBytes(ByteBuffer.allocate(44 + bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + bytes.size).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
            put("data".toByteArray()).putInt(bytes.size).put(bytes)
        }.array())
    }

    private companion object {
        val eacLog = """
            Exact Audio Copy V1.8 from 3. July 2024

            EAC extraction logfile from 3. March 2026, 20:00

            Studio Group / Río Sessions
            Used drive  : Example Optical Drive
            Read mode   : Secure
            Read offset correction : +6
            Utilize accurate stream : Yes
            Defeat audio cache : Yes
            Make use of C2 pointers : No

            Track 01
                Filename C:\Rips\01 River.wav
                Track quality 100.0 %
                Test CRC A202BC96
                Copy CRC A202BC96
                Accurately ripped (confidence 14)
                Copy OK

            Track 02
                Filename C:\Rips\02 Stage.wav
                Test CRC A202BC97
                Copy CRC A202BC98
                Cannot be verified as accurate (confidence 6)
                Copy OK

            Some tracks were not ripped accurately
            No errors occurred
        """.trimIndent()
    }
}
