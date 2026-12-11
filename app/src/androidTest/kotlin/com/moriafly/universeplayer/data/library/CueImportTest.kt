package com.moriafly.universeplayer.data.library

import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.entity.Playlist
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CueImportTest {
    @Test
    fun importsSidecarAsTracksAndKeepsTheirIdsAcrossScansAndTimingEdits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "cue-import").toFile()
        val database = Room.inMemoryDatabaseBuilder(context, PlayerDatabase::class.java).build()
        try {
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(context, library)
            val audio = directory.resolve("Side A.wav").apply { writeWav(5) }
            val secondAudio = directory.resolve("Side B.wav").apply { writeWav(2) }
            val cue = directory.resolve("Sample.cue")
            val sources = listOf(audio, secondAudio, cue).map(Uri::fromFile)
            fun sheet(first: String, second: String) = """
                REM DATE 1992
                REM GENRE Jazz
                TITLE "Split album"
                PERFORMER "Album Artist"
                FILE "Side A.wav" WAVE
                  TRACK 01 AUDIO
                    TITLE "First"
                    INDEX 01 $first
                  TRACK 02 AUDIO
                    TITLE "Second"
                    PERFORMER "Guest"
                    INDEX 00 00:00:10
                    INDEX 01 $second
                FILE "Side B.wav" WAVE
                  TRACK 03 AUDIO
                    TITLE "Third"
                    INDEX 01 00:00:00
            """.trimIndent()

            val unsplit = Uri.fromFile(audio)
            assertEquals(ImportResult(1), importer.files(listOf(unsplit)))
            val firstId = library.observeSongs().first().single().id
            library.toggleFavorite(firstId)
            cue.writeText(sheet("00:00:01", "00:02:37"), Charsets.UTF_16)
            assertEquals(ImportResult(3), importer.files(sources))

            val initial = library.observeSongs().first().sortedBy(Song::trackNumber)
            assertEquals(listOf("First", "Second", "Third"), initial.map(Song::title))
            assertEquals(listOf("Album Artist", "Guest", "Album Artist"), initial.map(Song::artist))
            assertEquals(listOf(13L, 2_493L, 0L), initial.map(Song::startPositionMillis))
            assertEquals(listOf(2_480L, 2_507L, 2_000L), initial.map(Song::durationMillis))
            assertNotNull(initial.map(Song::albumId).distinct().single())
            assertTrue(initial.all { it.isCueTrack && it.album == "Split album" })
            assertEquals(firstId, initial.first().id)
            assertTrue(initial.first().isFavorite)

            val secondId = initial[1].id
            val playlist = Playlist(UUID.randomUUID(), "Cue tracks")
            library.createPlaylist(playlist, listOf(secondId, firstId))
            library.setRating(secondId, 80)

            assertEquals(ImportResult(1), importer.files(listOf(unsplit)))
            assertEquals("First", library.getTrack(firstId)?.title)
            cue.writeText(sheet("00:02:37", "00:03:00"))
            assertEquals(ImportResult(3), importer.files(sources))
            val moved = library.observeSongs().first().sortedBy(Song::trackNumber)
            assertEquals(initial.map(Song::id), moved.map(Song::id))
            assertEquals(listOf(2_493L, 3_000L, 0L), moved.map(Song::startPositionMillis))
            assertEquals(listOf(507L, 2_000L, 2_000L), moved.map(Song::durationMillis))
            assertEquals(80, moved[1].rating)
            assertEquals(listOf(secondId, firstId), library.getPlaylistEntries(playlist.id).map { it.trackId })

            val playlistFiles = LocalPlaylistFiles(context, library, importer)
            val exported = Uri.fromFile(directory.resolve("Tracks.m3u8"))
            assertEquals(2, playlistFiles.exportPlaylist(playlist, exported))
            assertEquals(ResolvedPlaylist(playlist.name, listOf(secondId, firstId), 0), playlistFiles.resolvePlaylist(exported))

            importer.refreshEditedTrack(secondId)
            assertEquals("Second", library.getTrack(secondId)?.title)
            assertEquals(2_000L, library.getTrack(secondId)?.durationMillis)
        } finally {
            database.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsBrokenIndicesAndRetainsAPositiveFrameOffset() {
        val template = """
            FILE record side.wav	WAVE
            TRACK 01 AUDIO
              INDEX 01 00:00:00
            TRACK 02 AUDIO
              INDEX 00 00:01:00
              INDEX 01 00:01:74
        """.trimIndent()
        val cue = CueSheet.parse(template)
        assertEquals("record side.wav", cue?.files?.single()?.path)
        assertEquals(listOf(0L, 1_986L), cue?.files?.single()?.tracks?.map { it.startMillis })
        assertNull(CueSheet.parse(template.replace("00:01:74", "00:01:75")))
        assertNull(CueSheet.parse(template.replace("00:01:74", "00:00:00")))
        assertNull(CueSheet.parse(template.replace("INDEX 01 00:01:74", "")))
    }

    @Test
    fun flacCueBlockUsesIndexOneAndStopsBeforeTheLeadOutTrack() {
        val streamInfo = ByteBuffer.allocate(34).apply {
            position(10)
            putInt(44_100 shl 12)
        }
        val block = ByteBuffer.allocate(396 + 3 * 36 + 3 * 12).apply {
            position(136)
            put(0x80.toByte())
            position(395)
            put(3)
            fun track(offset: Long, number: Byte, indexes: Byte) {
                putLong(offset)
                put(number)
                position(position() + 26)
                put(indexes)
            }
            fun index(offset: Long, number: Byte) {
                putLong(offset)
                put(number)
                position(position() + 3)
            }
            track(0, 1, 1)
            index(0, 1)
            track(44_100, 2, 2)
            index(0, 0)
            index(588, 1)
            track(88_200, 170.toByte(), 0)
        }
        val file = ByteBuffer.allocate(12 + streamInfo.capacity() + block.capacity()).apply {
            put("fLaC".toByteArray())
            putInt(streamInfo.capacity())
            put(streamInfo.array())
            putInt(0x8500_0000.toInt() or block.capacity())
            put(block.array())
        }
        val cue = FlacCueSheet.read(file.array().inputStream())?.files?.single()
        assertEquals(listOf(0L, 1_013L), cue?.tracks?.map { it.startMillis })
        assertEquals(2_000L, cue?.endMillis)
    }

    private fun File.writeWav(seconds: Int) {
        val sampleRate = 8_000
        val samples = seconds * sampleRate * Short.SIZE_BYTES
        val header = ByteBuffer.allocate(44 + samples).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(36 + samples).put("WAVEfmt ".toByteArray())
        header.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * Short.SIZE_BYTES)
        header.putShort(Short.SIZE_BYTES.toShort()).putShort(16).put("data".toByteArray()).putInt(samples)
        writeBytes(header.array())
    }
}
