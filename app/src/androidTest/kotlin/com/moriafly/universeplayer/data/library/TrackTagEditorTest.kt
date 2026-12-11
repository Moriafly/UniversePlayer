package com.moriafly.universeplayer.data.library

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kyant.taglib.TagLib
import com.moriafly.universeplayer.data.PlayerDatabase
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackTagEditorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val editor = TrackTagEditor(context)

    @Test
    fun writesTagsAndCoverAndKeepsTheSameLibraryTrack() = runBlocking {
        val samples = byteArrayOf(0, 10, 20, 30, 40, 50, 60, 70)
        val audio = File.createTempFile("track-", ".wav", context.cacheDir)
        val picture = File.createTempFile("cover-", ".png", context.cacheDir)
        val database = Room.inMemoryDatabaseBuilder(context, PlayerDatabase::class.java).build()
        try {
            audio.writeBytes(wav(samples))
            val bitmap = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            picture.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()

            val audioUri = Uri.fromFile(audio)
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(context, library)
            assertEquals(ImportResult(imported = 1), importer.files(listOf(audioUri)))
            val song = library.observeSongs().first().single()
            library.toggleFavorite(song.id)

            editor.write(
                audioUri,
                extension = "wav",
                changes = TagChanges(
                    fields = mapOf(EditableTag.TITLE to "New title", EditableTag.ARTIST to "Artist credit"),
                    cover = CoverEdit.Replace(Uri.fromFile(picture)),
                ),
            )
            importer.refreshEditedTrack(song.id)

            val saved = library.observeSongs().first().single()
            assertEquals(song.id, saved.id)
            assertTrue(saved.isFavorite)
            assertEquals("New title", saved.title)
            assertEquals("Artist credit", saved.artist)
            assertArrayEquals(picture.readBytes(), readCover(audioUri))
            assertArrayEquals(samples, samplesFromWav(audio.readBytes()))

            editor.write(audioUri, "wav", TagChanges(mapOf(EditableTag.ARTIST to ""), CoverEdit.Remove))
            assertEquals("New title", editor.readFields(audioUri)[EditableTag.TITLE])
            assertEquals("", editor.readFields(audioUri)[EditableTag.ARTIST])
            assertEquals(null, readCover(audioUri))
            assertArrayEquals(samples, samplesFromWav(audio.readBytes()))
        } finally {
            database.close()
            audio.delete()
            picture.delete()
        }
    }

    @Test
    fun rejectedArtworkLeavesTheOriginalFileIntact() = runBlocking {
        val original = wav(byteArrayOf(1, 2, 3, 4))
        val audio = File.createTempFile("track-", ".wav", context.cacheDir)
        val invalidPicture = File.createTempFile("bad-cover-", ".png", context.cacheDir)
        try {
            audio.writeBytes(original)
            invalidPicture.writeText("invalid picture")
            val result = runCatching {
                editor.write(
                    Uri.fromFile(audio),
                    "wav",
                    TagChanges(
                        mapOf(EditableTag.TITLE to "Must not be written"),
                        CoverEdit.Replace(Uri.fromFile(invalidPicture)),
                    ),
                )
            }
            assertTrue(result.isFailure)
            assertArrayEquals(original, audio.readBytes())
        } finally {
            audio.delete()
            invalidPicture.delete()
        }
    }

    private fun readCover(uri: Uri): ByteArray? = context.contentResolver.openFileDescriptor(uri, "r")?.use {
        TagLib.getFrontCover(it.detachFd())?.data
    }

    private fun wav(samples: ByteArray): ByteArray =
        ByteBuffer.allocate(44 + samples.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + samples.size)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1)
            putInt(8_000)
            putInt(16_000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(samples.size)
            put(samples)
        }.array()

    private fun samplesFromWav(wav: ByteArray): ByteArray {
        val input = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        input.position(12)
        while (input.remaining() >= 8) {
            val type = ByteArray(4).also(input::get).decodeToString()
            val size = input.int
            if (type == "data") return ByteArray(size).also(input::get)
            input.position(input.position() + size + size % 2)
        }
        error("WAV data chunk missing")
    }
}
