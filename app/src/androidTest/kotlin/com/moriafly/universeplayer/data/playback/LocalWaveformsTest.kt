package com.moriafly.universeplayer.data.playback

import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.playback.PlaybackRange
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalWaveformsTest {
    @Test
    fun diskCacheSurvivesMemoryEvictionAndSeparatesSourceRevisionsAndRanges() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "waveforms-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
        }
        val file = directory.resolve("audio.wav")
        try {
            val data = ByteArray(16_000)
            file.writeBytes(ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(data.size).put(data)
            }.array())
            val source = WaveformSource(Uri.fromFile(file).toString(), revision = 0, range = null)
            val expected = checkNotNull(LocalWaveforms.load(context, source))
            for (revision in 1L..40L) {
                checkNotNull(LocalWaveforms.load(context, source.copy(revision = revision)))
            }
            assertEquals(41, directory.resolve("waveforms").listFiles()?.size)
            check(file.delete())
            assertArrayEquals(expected, checkNotNull(LocalWaveforms.load(context, source)), 0f)
            assertNull(LocalWaveforms.load(context, source.copy(revision = 100)))
            assertNull(LocalWaveforms.load(context, source.copy(range = PlaybackRange(200, 800))))
        } finally {
            directory.deleteRecursively()
        }
    }
}
