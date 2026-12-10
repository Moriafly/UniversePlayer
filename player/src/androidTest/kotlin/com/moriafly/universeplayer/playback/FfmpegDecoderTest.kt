package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FfmpegDecoderTest {
    @Test
    fun pcmWavRemainsPcmWithDsdOutputSelected() {
        val samples = shortArrayOf(16_384, -16_384, 4_096, -4_096)
        val pcm = littleEndian(samples.size * Short.SIZE_BYTES) {
            samples.forEach { putShort(it) }
        }
        val wav = littleEndian(44 + pcm.size) {
            putTag("RIFF")
            putInt(36 + pcm.size)
            putTag("WAVE")
            putTag("fmt ")
            putInt(16)
            putShort(1)
            putShort(2)
            putInt(48_000)
            putInt(192_000)
            putShort(4)
            putShort(16)
            putTag("data")
            putInt(pcm.size)
            put(pcm)
        }

        checkDecode(".wav", wav, DsdOutput.NATIVE) { format, output ->
            assertEquals(PlaybackFormat(PlaybackEncoding.PCM, 0, 48_000, 2), format)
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
        checkDecode(".dsf", file, DsdOutput.NATIVE) { format, output ->
            assertEquals(PlaybackFormat(PlaybackEncoding.NATIVE_DSD, DSD64, DSD64, 2), format)
            assertArrayEquals(audio, output)
        }
        checkDecode(".dsf", file, DsdOutput.DOP) { format, output ->
            assertEquals(PlaybackFormat(PlaybackEncoding.DOP, DSD64, 176_400, 2), format)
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
        checkDecode(".dff", file, DsdOutput.NATIVE) { format, output ->
            assertEquals(PlaybackFormat(PlaybackEncoding.NATIVE_DSD, DSD64, DSD64, 2), format)
            assertArrayEquals(audio, output)
        }
    }

    @Test
    fun dsdToPcmDrainsResamplerAndKeepsChannelsSeparate() {
        val samplesPerChannel = 32_768
        val audio = ByteArray(2 * samplesPerChannel) { index ->
            if (index % 2 == 0) 0x69 else 0x6f
        }
        checkDecode(".dsf", dsf(audio), DsdOutput.D2P) { format, output ->
            assertEquals(PlaybackFormat(PlaybackEncoding.D2P, DSD64, 176_400, 2), format)
            val floats = ByteBuffer.wrap(output).order(ByteOrder.nativeOrder()).asFloatBuffer()
            assertEquals(samplesPerChannel, floats.remaining())
            val middle = samplesPerChannel / 2
            assertEquals(0f, floats.get(middle), 0.001f)
            assertTrue(floats.get(middle + 1) > 0.1f)
        }
    }

    private fun checkDecode(
        suffix: String,
        input: ByteArray,
        dsdOutput: DsdOutput,
        verify: (PlaybackFormat, ByteArray) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("decoder-", suffix, context.cacheDir)
        try {
            file.writeBytes(input)
            FfmpegDecoder.open(context.contentResolver, Uri.fromFile(file), dsdOutput).use { decoder ->
                val buffer = ByteBuffer.allocateDirect(514)
                val output = ByteArrayOutputStream()
                val chunk = ByteArray(buffer.capacity())
                while (true) {
                    val count = decoder.read(buffer)
                    if (count == 0) break
                    buffer.get(chunk, 0, count)
                    output.write(chunk, 0, count)
                }
                verify(decoder.format, output.toByteArray())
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
