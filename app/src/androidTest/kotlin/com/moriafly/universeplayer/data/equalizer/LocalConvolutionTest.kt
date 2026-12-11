package com.moriafly.universeplayer.data.equalizer

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerStorage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalConvolutionTest {
    @Test
    fun retainsTheValidatedImpulseAfterTheOriginalIsGoneAndLeavesItInPlaceOnFailedImport() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = PlayerStorage.open(context, UUID.randomUUID().toString())
        val source = File.createTempFile("room-impulse-", ".wav", context.cacheDir)
        try {
            val store = LocalConvolutionStore(context = context, storage = storage)
            source.writeBytes(ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(40).put("WAVEfmt ".toByteArray())
                putInt(16).putShort(1).putShort(1).putInt(48_000).putInt(96_000)
                putShort(2).putShort(16).put("data".toByteArray()).putInt(4).putShort(8_192).putShort(0)
            }.array())
            val original = store.read()
            val file = store.importResponse(Uri.fromFile(source))
            val chosen = LocalConvolution(response = file, enabled = true, wetMix = 0.43f)
            store.replace(previous = original, value = chosen)
            assertTrue(source.delete())

            val reopened = LocalConvolutionStore(context = context, storage = storage)
            assertEquals(chosen, reopened.read())
            assertTrue(File(checkNotNull(file.response.uri.path)).isFile)
            source.writeText("Invalid audio")
            assertTrue(runCatching { reopened.importResponse(Uri.fromFile(source)) }.isFailure)
            assertEquals(chosen, reopened.read())
            assertEquals(1, storage.files("impulse_responses").listFiles()?.size)

            reopened.replace(previous = chosen, value = LocalConvolution())
            assertFalse(File(checkNotNull(file.response.uri.path)).exists())
            assertEquals(LocalConvolution(), reopened.read())
        } finally {
            storage.deletePreferences("convolution")
            storage.files("impulse_responses").deleteRecursively()
            source.delete()
        }
    }
}
