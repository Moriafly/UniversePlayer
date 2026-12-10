package com.moriafly.universeplayer.playback

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FfmpegDecoderTest {
    @Test
    fun pcmWavDecodesToPcmInPassthroughMode() {
        val samples = shortArrayOf(16_384, -16_384, 4_096, -4_096)
        val pcm = littleEndian(samples.size * Short.SIZE_BYTES) {
            samples.forEach { putShort(it) }
        }
        checkDecode(".wav", pcmWav(pcm), passthroughDsd = true) { format, output ->
            assertEquals(
                DecodedFormat.Pcm(
                    sampleRateHz = 48_000,
                    channels = 2,
                    fromDsd = false,
                ),
                format,
            )
            val floats = ByteBuffer.wrap(output).order(ByteOrder.nativeOrder()).asFloatBuffer()
            assertEquals(samples.size, floats.remaining())
            for (sample in samples) assertEquals(sample / 32_768f, floats.get(), 0f)
        }
    }

    @Test
    fun dsfNormalizesChannelAndBitOrderAndDiscardsBlockPadding() {
        val bytesPerChannel = 4_099
        val audio = ByteArray(2 * bytesPerChannel) { index ->
            ((index * 17 + index % 13) and 0xff).toByte()
        }
        val file = dsf(audio)
        checkDecode(".dsf", file, passthroughDsd = true) { format, output ->
            assertEquals(DecodedFormat.Dsd(dsdBitRate = DSD64, channels = 2), format)
            assertArrayEquals(audio, output)
        }
    }

    @Test
    fun dffKeepsMsbFirstInterleavedDsd() {
        val audio = ByteArray(8_194) { index -> (index * 11).toByte() }
        val properties = "SND ".toByteArray(Charsets.US_ASCII) +
            iffChunk("FS  ", bigEndian(4) { putInt(DSD64) }) +
            iffChunk("CHNL", bigEndian(10) {
                putShort(2)
                putTag("SLFT")
                putTag("SRGT")
            }) +
            iffChunk("CMPR", "DSD ".toByteArray(Charsets.US_ASCII))
        val file = iffChunk(
            "FRM8",
            "DSD ".toByteArray(Charsets.US_ASCII) +
                iffChunk("FVER", bigEndian(4) { putInt(0x01050000) }) +
                iffChunk("PROP", properties) +
                iffChunk("DSD ", audio),
        )
        checkDecode(".dff", file, passthroughDsd = true) { format, output ->
            assertEquals(DecodedFormat.Dsd(dsdBitRate = DSD64, channels = 2), format)
            assertArrayEquals(audio, output)
        }
    }

    @Test
    fun dsdToPcmDrainsResamplerAndKeepsChannelsSeparate() {
        val samplesPerChannel = 32_768
        val audio = ByteArray(2 * samplesPerChannel) { index ->
            if (index % 2 == 0) 0x69 else 0x6f
        }
        checkDecode(".dsf", dsf(audio), passthroughDsd = false) { format, output ->
            assertEquals(
                DecodedFormat.Pcm(
                    sampleRateHz = 176_400,
                    channels = 2,
                    fromDsd = true,
                ),
                format,
            )
            val floats = ByteBuffer.wrap(output).order(ByteOrder.nativeOrder()).asFloatBuffer()
            assertEquals(samplesPerChannel, floats.remaining())
            val middle = samplesPerChannel / 2
            assertEquals(0f, floats.get(middle), 0.001f)
            assertTrue(floats.get(middle + 1) > 0.1f)
        }
    }

    @Test
    fun cancellationWakesFormatProbeOnEmptyPipe() {
        checkStalledPipe(input = null)
    }

    @Test
    fun cancellationWakesReadOnPipeWithMoreAudioPending() {
        checkStalledPipe(
            input = pcmWav(
                data = ByteArray(2 * 1024 * 1024),
                declaredDataSize = 4 * 1024 * 1024,
            )
        )
    }

    private fun checkStalledPipe(input: ByteArray?) {
        val (source, writer) = ParcelFileDescriptor.createPipe()
        val output = ParcelFileDescriptor.AutoCloseOutputStream(writer)
        val executor = Executors.newFixedThreadPool(2)
        try {
            source.use {
                DecoderCancellation().use { cancellation ->
                    val entered = CountDownLatch(1)
                    val opened = CountDownLatch(1)
                    val worker = executor.submit {
                        entered.countDown()
                        val handle = NativePlayer.openDecoder(
                            fd = source.fd,
                            cancelFd = cancellation.fd,
                            passthroughDsd = false,
                            format = IntArray(3),
                        )
                        try {
                            opened.countDown()
                            val buffer = ByteBuffer.allocateDirect(64 * 1024)
                            while (NativePlayer.readDecoder(handle, buffer) > 0) {
                                // Keep consuming until FFmpeg waits for more bytes.
                            }
                        } finally {
                            NativePlayer.closeDecoder(handle)
                        }
                    }
                    try {
                        assertTrue(entered.await(3, TimeUnit.SECONDS))
                        if (input != null) {
                            executor.submit { output.write(input) }.get(3, TimeUnit.SECONDS)
                            assertTrue("FFmpeg has not finished stream probing", opened.await(3, TimeUnit.SECONDS))
                        }
                        assertThrows(TimeoutException::class.java) {
                            worker.get(200, TimeUnit.MILLISECONDS)
                        }
                        cancellation.cancel()
                        val failure = assertThrows(ExecutionException::class.java) {
                            worker.get(3, TimeUnit.SECONDS)
                        }
                        assertTrue(failure.cause is IOException)
                    } finally {
                        cancellation.cancel()
                        output.close()
                        try {
                            worker.get(3, TimeUnit.SECONDS)
                        } catch (_: ExecutionException) {
                            // The interrupted decoder reports a read error.
                        }
                    }
                }
            }
        } finally {
            output.close()
            executor.shutdownNow()
        }
    }

    private fun checkDecode(
        suffix: String,
        input: ByteArray,
        passthroughDsd: Boolean,
        verify: (DecodedFormat, ByteArray) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("decoder-", suffix, context.cacheDir)
        try {
            file.writeBytes(input)
            DecoderCancellation().use { cancellation ->
                FfmpegDecoder.open(
                    resolver = context.contentResolver,
                    uri = Uri.fromFile(file),
                    passthroughDsd = passthroughDsd,
                    cancellation = cancellation,
                ).use { decoder ->
                    val buffer = ByteBuffer.allocateDirect(514)
                    val output = ByteArrayOutputStream()
                    val chunk = ByteArray(buffer.capacity())
                    while (true) {
                        val count = decoder.read(buffer)
                        if (count == 0) {
                            break
                        }
                        buffer.get(chunk, 0, count)
                        output.write(chunk, 0, count)
                    }
                    verify(decoder.format, output.toByteArray())
                }
            }
        } finally {
            file.delete()
        }
    }

    private fun dsf(interleaved: ByteArray): ByteArray {
        val blockSize = 4_096
        val samplesPerChannel = interleaved.size / 2
        val blocks = (samplesPerChannel + blockSize - 1) / blockSize
        val dataSize = blocks * blockSize * 2
        return littleEndian(92 + dataSize) {
            putTag("DSD ")
            putLong(28L)
            putLong(92L + dataSize)
            putLong(0L)
            putTag("fmt ")
            putLong(52L)
            putInt(1)
            putInt(0)
            putInt(2)
            putInt(2)
            putInt(DSD64)
            putInt(1)
            putLong(samplesPerChannel * 8L)
            putInt(blockSize)
            putInt(0)
            putTag("data")
            putLong(12L + dataSize)
            for (block in 0 until blocks) {
                for (channel in 0..1) {
                    for (index in 0 until blockSize) {
                        val sample = block * blockSize + index
                        val value = if (sample < samplesPerChannel) {
                            Integer.reverse(interleaved[sample * 2 + channel].toInt() and 0xff) ushr 24
                        } else {
                            0
                        }
                        put(value.toByte())
                    }
                }
            }
        }
    }

    private fun iffChunk(tag: String, data: ByteArray): ByteArray =
        bigEndian(12 + data.size + data.size % 2) {
            putTag(tag)
            putLong(data.size.toLong())
            put(data)
        }

    private fun littleEndian(size: Int, write: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()

    private fun bigEndian(size: Int, write: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN).apply(write).array()

    private fun ByteBuffer.putTag(tag: String) {
        put(tag.toByteArray(Charsets.US_ASCII))
    }

    private companion object {
        const val DSD64 = 2_822_400
    }
}

internal fun pcmWav(
    data: ByteArray,
    declaredDataSize: Int = data.size,
): ByteArray = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray(Charsets.US_ASCII))
    putInt(36 + declaredDataSize)
    put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
    putInt(16)
    putShort(1)
    putShort(2)
    putInt(48_000)
    putInt(192_000)
    putShort(4)
    putShort(16)
    put("data".toByteArray(Charsets.US_ASCII))
    putInt(declaredDataSize)
    put(data)
}.array()
