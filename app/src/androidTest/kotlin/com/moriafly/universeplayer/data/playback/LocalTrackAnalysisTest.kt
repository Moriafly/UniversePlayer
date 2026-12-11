package com.moriafly.universeplayer.data.playback

import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.library.Song
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalTrackAnalysisTest {
    @Test
    fun restoresDiskReportsBySourceRevisionAndCueRange(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "audio-analysis-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
        }
        val file = directory.resolve("audio.wav")
        try {
            val bytes = 16_000
            file.writeBytes(ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(bytes).putShort(Short.MAX_VALUE)
            }.array())
            val song = Song(
                id = UUID.randomUUID(), title = "Test", uri = Uri.fromFile(file).toString(), folder = "",
                artist = "", album = "", albumId = null, trackNumber = 0, discNumber = 0, durationMillis = 1_000,
                startPositionMillis = 0, addedAtEpochMillis = 0, isFavorite = false, lastPlayedAtEpochMillis = 0,
                playCount = 0, artworkRevision = 1,
            )
            val whole = LocalTrackAnalysis.load(context, song, refresh = false) {}
            val section = song.copy(isCueTrack = true, startPositionMillis = 200, durationMillis = 400)
            val segment = LocalTrackAnalysis.load(context, section, refresh = false) {}
            assertEquals(1L, whole.clippedSamples)
            assertEquals(0L, segment.clippedSamples)
            assertNull(segment.truePeakDbtp)
            assertEquals(3_200L, segment.frameCount)
            val graph = checkNotNull(segment.spectrogram)
            assertTrue(graph.columns > 1)
            assertTrue(graph.encodedLevels().all { it == 0.toByte() })
            check(file.delete())
            assertEquals(whole, LocalTrackAnalysis.load(context, song, refresh = false) {})
            assertEquals(segment, LocalTrackAnalysis.load(context, section, refresh = false) {})
            assertTrue(runCatching { LocalTrackAnalysis.load(context, song.copy(artworkRevision = 2), refresh = false) {} }.isFailure)
            assertTrue(runCatching { LocalTrackAnalysis.load(context, song, refresh = true) {} }.isFailure)
        } finally {
            directory.deleteRecursively()
        }
    }
}
