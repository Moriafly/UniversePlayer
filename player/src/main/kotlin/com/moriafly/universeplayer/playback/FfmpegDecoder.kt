package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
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
) : Closeable {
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
        ): FfmpegDecoder {
            val nativeFormat = IntArray(3)
            val file = resolver.openFileDescriptor(uri, "r", cancellation.providerSignal)
                ?: throw IOException("Unable to open audio source")
            val handle = try {
                NativePlayer.openDecoder(
                    fd = file.fd,
                    cancelFd = cancellation.fd,
                    passthroughDsd = passthroughDsd,
                    format = nativeFormat,
                )
            } catch (error: Exception) {
                try {
                    file.close()
                } catch (closeError: IOException) {
                    error.addSuppressed(closeError)
                }
                throw error
            }

            val (sampleRateHz, dsdBitRate, channels) = nativeFormat
            val format = if (sampleRateHz != 0) {
                DecodedFormat.Pcm(
                    sampleRateHz = sampleRateHz,
                    channels = channels,
                    fromDsd = dsdBitRate != 0,
                )
            } else {
                DecodedFormat.Dsd(
                    dsdBitRate = dsdBitRate,
                    channels = channels,
                )
            }
            return FfmpegDecoder(
                handle = handle,
                file = file,
                format = format,
            )
        }
    }
}
