package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

internal sealed interface DecodedFormat {
    val fromDsd: Boolean

    data class Pcm(
        val sampleRateHz: Int,
        val channels: Int,
        override val fromDsd: Boolean,
    ) : DecodedFormat

    data class Dsd(
        val dsdBitRate: Int,
        val channels: Int,
    ) : DecodedFormat {
        override val fromDsd: Boolean get() = true
    }

    data class IntegerPcm(
        val sampleRateHz: Int,
        val channels: Int,
        val packedBits: Int,
        val sourceBits: Int,
    ) : DecodedFormat {
        override val fromDsd: Boolean get() = false
        val frameBytes: Int get() = channels * (packedBits / Byte.SIZE_BITS)
    }
}

internal class DecoderCancellation : Closeable {
    private val pipe = ParcelFileDescriptor.createPipe()
    private val writerClosed = AtomicBoolean()
    val fd: Int get() = pipe[0].fd
    val providerSignal = CancellationSignal()

    fun cancel() {
        if (writerClosed.compareAndSet(false, true)) {
            // Closing the writer wakes the native poll without closing the decoder's input FD.
            runCatching { pipe[1].close() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { providerSignal.cancel() }
        }
    }

    override fun close() {
        try {
            if (writerClosed.compareAndSet(false, true)) {
                pipe[1].close()
            }
        } finally {
            pipe[0].close()
        }
    }
}

internal class FfmpegDecoder private constructor(
    private val handle: Long,
    private val file: ParcelFileDescriptor,
    val format: DecodedFormat,
    val durationMillis: Long,
) : Closeable {
    val sourceSizeBytes: Long? get() = file.statSize.takeIf { it >= 0L }

    fun tag(key: String): String? = NativePlayer.getDecoderTag(handle, key)

    fun openAudioAnalyzer(format: DecodedFormat.Pcm, expectedFrames: Long, includeSpectrogram: Boolean): Long =
        NativePlayer.openAudioAnalyzer(handle, format.sampleRateHz, format.channels, format.fromDsd, expectedFrames, includeSpectrogram)

    fun replayGain(): ReplayGainLevels = ReplayGainLevels.read(
        ::tag,
        DoubleArray(4).also { NativePlayer.getDecoderReplayGain(handle, it) },
    )

    fun read(buffer: ByteBuffer): Int {
        buffer.clear()
        val bytes = NativePlayer.readDecoder(handle, buffer)
        buffer.limit(bytes)
        return bytes
    }

    override fun close() {
        try {
            NativePlayer.closeDecoder(handle)
        } finally {
            file.close()
        }
    }

    companion object {
        fun open(
            resolver: ContentResolver,
            uri: Uri,
            passthroughDsd: Boolean,
            cancellation: DecoderCancellation,
            startPositionMillis: Long = 0,
            pcmOutput: DecodedFormat.Pcm? = null,
            outputSampleRateHz: Int = pcmOutput?.sampleRateHz ?: 0,
            preserveSourcePcm: Boolean = false,
            tryIntegerPcm: Boolean = false,
        ): FfmpegDecoder {
            val nativeFormat = LongArray(NativePlayer.DecoderFormatSize)
            val file = resolver.openFileDescriptor(uri, "r", cancellation.providerSignal)
                ?: throw IOException("Unable to open audio source")
            val handle = try {
                NativePlayer.openDecoder(
                    fd = file.fd,
                    cancelFd = cancellation.fd,
                    passthroughDsd = passthroughDsd,
                    startPositionMillis = startPositionMillis,
                    format = nativeFormat,
                    outputSampleRateHz = outputSampleRateHz,
                    outputChannels = if (preserveSourcePcm) -1 else pcmOutput?.channels ?: 0,
                    tryIntegerPcm = tryIntegerPcm,
                )
            } catch (error: Exception) {
                try {
                    file.close()
                } catch (closeError: IOException) {
                    error.addSuppressed(closeError)
                }
                throw error
            }

            val (sampleRateHz, dsdBitRate, channels, durationMillis) = nativeFormat
            val format = when {
                nativeFormat[4] > 0 -> DecodedFormat.IntegerPcm(
                    sampleRateHz.toInt(), channels.toInt(), nativeFormat[4].toInt(), nativeFormat[5].toInt(),
                )
                sampleRateHz != 0L -> DecodedFormat.Pcm(
                    sampleRateHz = sampleRateHz.toInt(),
                    channels = channels.toInt(),
                    fromDsd = dsdBitRate != 0L,
                )
                else -> DecodedFormat.Dsd(
                    dsdBitRate = dsdBitRate.toInt(),
                    channels = channels.toInt(),
                )
            }
            return FfmpegDecoder(
                handle = handle,
                file = file,
                format = format,
                durationMillis = durationMillis,
            )
        }
    }
}

data class AudioFileInfo(
    val durationMillis: Long,
    val sampleRateHz: Int,
    val channels: Int,
    val tags: Map<String, String>,
)

suspend fun inspectAudioFile(resolver: ContentResolver, uri: Uri, tagNames: Set<String>): AudioFileInfo =
    withContext(Dispatchers.IO) {
        DecoderCancellation().use { cancellation ->
            FfmpegDecoder.open(resolver, uri, passthroughDsd = true, cancellation).use { decoder ->
                val format = decoder.format
                AudioFileInfo(
                    durationMillis = decoder.durationMillis,
                    sampleRateHz = when (format) {
                        is DecodedFormat.Pcm -> format.sampleRateHz
                        is DecodedFormat.IntegerPcm -> format.sampleRateHz
                        is DecodedFormat.Dsd -> format.dsdBitRate
                    },
                    channels = when (format) {
                        is DecodedFormat.Pcm -> format.channels
                        is DecodedFormat.IntegerPcm -> format.channels
                        is DecodedFormat.Dsd -> format.channels
                    },
                    tags = buildMap {
                        for (name in tagNames) decoder.tag(name)?.let { put(name, it) }
                    },
                )
            }
        }
    }

suspend fun readEmbeddedReplayGain(resolver: ContentResolver, uri: Uri): EmbeddedReplayGain =
    withContext(Dispatchers.IO) {
        DecoderCancellation().use { cancellation ->
            FfmpegDecoder.open(resolver, uri, passthroughDsd = true, cancellation).use { decoder ->
                val levels = decoder.replayGain()
                EmbeddedReplayGain(track = levels.track, album = levels.album)
            }
        }
    }
