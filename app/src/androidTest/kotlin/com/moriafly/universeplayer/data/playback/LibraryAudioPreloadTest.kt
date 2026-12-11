package com.moriafly.universeplayer.data.playback

import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryAudioPreloadTest {
    @Test
    fun continuesAfterCancellationAndReusesStableFileVersionsForReportsAndPlayback(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "preload-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
        }
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        try {
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(context, library)
            val first = directory.resolve("A.wav").apply { writeTestAudio(16_384) }
            val second = directory.resolve("B.wav").apply { writeTestAudio(8_192) }
            val uris = listOf(Uri.fromFile(first), Uri.fromFile(second))
            assertEquals(2, importer.files(uris).imported)
            val songs = library.observeSongs().first()
            assertEquals(2, songs.size)
            assertTrue(songs.all { it.fileModifiedAtMillis > 0L && it.fileSizeBytes > 0L })
            val partial = preloadLibraryAudio(context, songs).first { it.processed == 1 }
            assertEquals(1, partial.analyzed)
            assertEquals(1, directory.resolve("audio-preload").listFiles()?.size)
            assertTrue(!directory.resolve("track-analysis").exists())

            assertEquals(2, importer.files(uris).imported)
            val rescanned = library.observeSongs().first()
            assertEquals(songs.map { it.id }, rescanned.map { it.id })
            val absent = rescanned.last().copy(id = UUID.randomUUID(), uri = Uri.fromFile(directory.resolve("missing.wav")).toString())
            check(first.delete())
            val restored = preloadLibraryAudio(context, rescanned + absent).last()
            assertEquals(3, restored.processed)
            assertEquals(1, restored.reused)
            assertEquals(1, restored.analyzed)
            assertEquals(1, restored.failed)

            val cached = LocalTrackAnalysis.load(context, rescanned.first(), refresh = false) {}
            assertEquals(0.5f, cached.waveformPeaks.maxOrNull() ?: 0f, 0.0001f)
            assertNull(cached.spectrogram)
            assertArrayEquals(cached.waveformPeaks.toFloatArray(), LocalWaveforms.load(context, rescanned.first().waveformSource()), 0f)
            assertTrue(!directory.resolve("waveforms").exists())

            val report = LocalTrackAnalysis.load(context, rescanned.last(), refresh = false, requireSpectrogram = true) {}
            assertNotNull(report.spectrogram)
            assertEquals(0.25f, report.waveformPeaks.maxOrNull() ?: 0f, 0.0001f)

            val oldTimestamp = second.lastModified()
            second.writeTestAudio(24_576)
            assertTrue(second.setLastModified(oldTimestamp + 10_000L))
            assertEquals(1, importer.files(listOf(uris.last())).imported)
            val changed = library.observeSongs().first().single { it.id == rescanned.last().id }
            assertEquals(PreloadOutcome.ANALYZED, LocalTrackAnalysis.preload(context, changed))
            val updated = LocalTrackAnalysis.load(context, changed, refresh = false) {}
            assertEquals(0.75f, updated.waveformPeaks.maxOrNull() ?: 0f, 0.0001f)
            assertNull(updated.spectrogram)

            val controller = LibraryAudioPreloader(context, library, CoroutineScope(coroutineContext + Dispatchers.Main.immediate))
            withContext(Dispatchers.Main) {
                controller.start()
                controller.cancel()
            }
            withTimeout(5_000) { controller.state.first { it is AudioPreloadState.Cancelled } }
            withContext(Dispatchers.Main) { controller.start() }
            val final = withTimeout(5_000) { controller.state.first { it is AudioPreloadState.Complete } } as AudioPreloadState.Complete
            assertEquals(2, final.progress.reused)
            assertEquals(0, final.progress.failed)
        } finally {
            database.close()
            directory.deleteRecursively()
        }
    }
}

private fun File.writeTestAudio(peak: Short) {
    val sampleRate = 8_000
    val bytes = sampleRate * Short.SIZE_BYTES
    writeBytes(ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
        putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * Short.SIZE_BYTES)
        putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
        putShort(peak)
    }.array())
}
