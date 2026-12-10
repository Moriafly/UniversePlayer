package com.moriafly.universeplayer.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AudioPlayerTest {
    @Test
    fun stalledSourceOpenDoesNotHoldTheNextTracksOutput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File.createTempFile("next-track", ".wav", context.cacheDir)
        wav.writeBytes(pcmWav(ByteArray(192_000)))
        val gate = StalledAudioProvider.OpenGate(wav)
        StalledAudioProvider.gate = gate

        val player = withContext(Dispatchers.Main) { AudioPlayer(context) }
        try {
            withContext(Dispatchers.Main) {
                player.load(Uri.parse("content://com.moriafly.universeplayer.playback.test.stalled-audio/track"))
                player.play()
            }
            assertTrue(gate.started.await(3, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) {
                player.load(Uri.fromFile(wav))
                player.play()
            }
            val playing = withTimeout(4_000) {
                player.state.first { it.phase == PlaybackPhase.PLAYING || it.phase == PlaybackPhase.FAILED }
            }
            assertEquals(PlaybackPhase.PLAYING, playing.phase)
            assertEquals(
                PlaybackFormat.Pcm(
                    sampleRateHz = 48_000,
                    channels = 2,
                    fromDsd = false,
                ),
                playing.format,
            )
            assertEquals(1L, gate.resume.count)
        } finally {
            gate.resume.countDown()
            withContext(Dispatchers.Main) { player.close() }
            wav.delete()
        }
    }
}

class StalledAudioProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val request = gate
        request.started.countDown()
        if (!request.resume.await(10, TimeUnit.SECONDS)) {
            throw FileNotFoundException("Timed out waiting for the test to finish")
        }
        return ParcelFileDescriptor.open(request.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "audio/wav"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    internal class OpenGate(val file: File) {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
    }

    companion object {
        @Volatile
        internal lateinit var gate: OpenGate
    }
}
