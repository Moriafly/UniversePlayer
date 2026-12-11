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
    fun exclusiveIntegerDecoderRetainsEverySampleBitAndTheSourceRate() {
        for (bits in listOf(16, 24, 32)) {
            val bytesPerSample = bits / Byte.SIZE_BITS
            val bytesPerFrame = bytesPerSample * 2
            val rate = 384_000
            val samples = intArrayOf(0x01000001, 0x80000001.toInt(), 0x12345679, 0x7ffffffe, -1, 0)
            val original = littleEndian(samples.size * bytesPerSample) {
                for (sample in samples) {
                    repeat(bytesPerSample) { index -> put((sample ushr (index * 8)).toByte()) }
                }
            }
            withDecoder(".wav", pcmWav(original, sampleRateHz = rate, bits = bits), true, tryIntegerPcm = true) { decoder ->
                assertEquals(DecodedFormat.IntegerPcm(rate, 2, bits, bits), decoder.format)
                val buffer = ByteBuffer.allocateDirect(bytesPerFrame + 1)
                val decoded = ByteArrayOutputStream()
                repeat(3) {
                    assertEquals(bytesPerFrame, decoder.read(buffer))
                    decoded.write(ByteArray(buffer.remaining()).also { buffer.get(it) })
                }
                assertEquals(0, decoder.read(buffer))
                assertArrayEquals(original, decoded.toByteArray())
            }
        }
    }

    @Test
    fun exclusiveDecoderPreservesFrameOffsetsAndUsesSystemFormatForFloat() {
        val rate = 48_000
        val original = littleEndian(120 * Int.SIZE_BYTES) {
            repeat(120) { frame -> putInt(0x33000000 + frame) }
        }
        withDecoder(
            ".wav", pcmWav(original, sampleRateHz = rate, channels = 1, bits = 32), true,
            startPositionMillis = 1, tryIntegerPcm = true,
        ) { decoder ->
            val buffer = ByteBuffer.allocateDirect(128).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(128, decoder.read(buffer))
            assertEquals(0x33000000 + 48, buffer.int)
        }

        val floats = littleEndian(2 * Float.SIZE_BYTES) { putFloat(0.3f).putFloat(-0.3f) }
        withDecoder(".wav", pcmWav(floats, channels = 1, bits = 32, floating = true), true, tryIntegerPcm = true) { decoder ->
            assertEquals(DecodedFormat.Pcm(rate, 1, fromDsd = false), decoder.format)
            val buffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
            assertEquals(floats.size, decoder.read(buffer))
            assertEquals(0.3f, buffer.float, 0f)
        }
    }

    @Test
    fun exclusiveDecoderInterleavesAlacWithoutReducingItsTwentyFourBitSamples() {
        val original = littleEndian(64 * 6) {
            repeat(64) { frame ->
                for (sample in intArrayOf(0x126780 + frame, -0x432120 + frame)) {
                    repeat(3) { index -> put((sample ushr (index * 8)).toByte()) }
                }
            }
        }
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val input = assets.open("integer-24-alac.m4a").use { it.readBytes() }
        withDecoder(".m4a", input, true, tryIntegerPcm = true) { decoder ->
            assertEquals(DecodedFormat.IntegerPcm(48_000, 2, 24, 24), decoder.format)
            val decoded = ByteBuffer.allocateDirect(original.size)
            assertEquals(original.size, decoder.read(decoded))
            assertArrayEquals(original, ByteArray(decoded.remaining()).also { decoded.get(it) })
        }
    }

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
    fun replayGainReadsLocalTagsAndAppliesPeakLimitedPcmGain() {
        val tags = mapOf(
            "REPLAYGAIN_TRACK_GAIN" to "+6.02 dB",
            "REPLAYGAIN_TRACK_PEAK" to "0.8",
            "REPLAYGAIN_ALBUM_GAIN" to "-6.02059991 dB",
        ).entries.map { (key, value) ->
            val text = "\u0000$key\u0000$value".toByteArray(Charsets.ISO_8859_1)
            bigEndian(10 + text.size) {
                putTag("TXXX")
                putInt(text.size)
                putShort(0)
                put(text)
            }
        }.fold(ByteArray(0), ByteArray::plus)
        val id3 = bigEndian(10 + tags.size) {
            putTag("ID3")
            put(3).put(0).put(0)
            for (shift in 21 downTo 0 step 7) put(((tags.size shr shift) and 0x7f).toByte())
            put(tags)
        }
        val audio = pcmWav(littleEndian(4) { putShort(16_384).putShort(-16_384) })
        val tagged = littleEndian(audio.size + 8 + id3.size + id3.size % 2) {
            put(audio)
            putTag("id3 ")
            putInt(id3.size)
            put(id3)
            putInt(4, capacity() - 8)
        }

        withDecoder(".wav", tagged, passthroughDsd = false) { decoder ->
            val levels = decoder.replayGain()
            assertEquals(1.0, levels.amplitude(ReplayGainMode.OFF), 0.0)
            assertEquals(1.25, levels.amplitude(ReplayGainMode.TRACK), 0.0001)
            assertEquals(0.5, levels.amplitude(ReplayGainMode.ALBUM), 0.0001)

            val buffer = ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder())
            assertEquals(8, decoder.read(buffer))
            PcmEqualizer(PlaybackFormat.Pcm(48_000, 2, false)).apply(
                buffer,
                EqualizerProfile(),
                levels.amplitude(ReplayGainMode.TRACK),
            )
            assertEquals(0.625f, buffer.getFloat(), 0.0001f)
            assertEquals(-0.625f, buffer.getFloat(), 0.0001f)
        }
    }

    @Test
    fun replayGainHandlesMissingAndR128Tags() {
        val noNativeGain = DoubleArray(4) { Double.NaN }
        assertEquals(1.0, ReplayGainLevels.read({ null }, noNativeGain).amplitude(ReplayGainMode.ALBUM), 0.0)
        val tags = mapOf("r128_track_gain" to "-1536", "replaygain_track_gain" to "NaN")
        val levels = ReplayGainLevels.read(tags::get, doubleArrayOf(Double.NaN, 0.0, -6.02059991, 0.0))
        assertEquals(0.891251, levels.amplitude(ReplayGainMode.TRACK), 0.00001)
        assertEquals(0.5, levels.amplitude(ReplayGainMode.ALBUM), 0.00001)
        val trackOnly = ReplayGainLevels.read(tags::get, noNativeGain)
        assertEquals(trackOnly.amplitude(ReplayGainMode.TRACK), trackOnly.amplitude(ReplayGainMode.ALBUM), 0.0)
        val measured = MeasuredReplayGain(
            track = ReplayGainAdjustment(-20.0),
            album = ReplayGainAdjustment(8.0, 0.8),
        )
        assertEquals(
            trackOnly.amplitude(ReplayGainMode.TRACK),
            trackOnly.amplitude(ReplayGainSettings(ReplayGainMode.TRACK), measured),
            0.0,
        )
        val protection = ReplayGainSettings(mode = ReplayGainMode.ALBUM, preampDb = 2)
        assertEquals(1.25, trackOnly.amplitude(protection, measured), 0.00001)
        assertEquals(3.162278, trackOnly.amplitude(protection.copy(preventClipping = false), measured), 0.00001)
        assertEquals(1.0, trackOnly.amplitude(protection.copy(mode = ReplayGainMode.OFF), measured), 0.0)
    }

    @Test
    fun seekDiscardsSamplesBeforeTheRequestedTime() {
        val frames = 48_000
        val markerFrame = 36_000
        val pcm = littleEndian(frames * 2 * Short.SIZE_BYTES) {
            repeat(frames) { frame ->
                val sample = if (frame < markerFrame) 0 else 8_192
                putShort(sample.toShort())
                putShort((-sample).toShort())
            }
        }
        checkDecode(".wav", pcmWav(pcm), passthroughDsd = false, startPositionMillis = 750) { _, output ->
            val floats = ByteBuffer.wrap(output).order(ByteOrder.nativeOrder()).asFloatBuffer()
            assertEquals((frames - markerFrame) * 2, floats.remaining())
            while (floats.hasRemaining()) {
                assertEquals(0.25f, floats.get(), 0f)
                assertEquals(-0.25f, floats.get(), 0f)
            }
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
                            startPositionMillis = 0,
                            format = LongArray(NativePlayer.DecoderFormatSize),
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
        startPositionMillis: Long = 0,
        verify: (DecodedFormat, ByteArray) -> Unit,
    ) {
        withDecoder(suffix, input, passthroughDsd, startPositionMillis) { decoder ->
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
    }

    private fun withDecoder(
        suffix: String,
        input: ByteArray,
        passthroughDsd: Boolean,
        startPositionMillis: Long = 0,
        tryIntegerPcm: Boolean = false,
        verify: (FfmpegDecoder) -> Unit,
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
                    startPositionMillis = startPositionMillis,
                    tryIntegerPcm = tryIntegerPcm,
                ).use(verify)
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
    sampleRateHz: Int = 48_000,
    channels: Int = 2,
    bits: Int = 16,
    floating: Boolean = false,
): ByteArray = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray(Charsets.US_ASCII))
    putInt(36 + declaredDataSize)
    put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
    putInt(16)
    putShort(if (floating) 3 else 1)
    putShort(channels.toShort())
    putInt(sampleRateHz)
    val frameBytes = channels * (bits / Byte.SIZE_BITS)
    putInt(sampleRateHz * frameBytes)
    putShort(frameBytes.toShort())
    putShort(bits.toShort())
    put("data".toByteArray(Charsets.US_ASCII))
    putInt(declaredDataSize)
    put(data)
}.array()
