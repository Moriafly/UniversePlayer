package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

internal class FfmpegDecoder private constructor(
    private val handle: Long,
    private val file: ParcelFileDescriptor,
    val format: PlaybackFormat,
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
        fun open(resolver: ContentResolver, uri: Uri, dsdOutput: DsdOutput): FfmpegDecoder {
            val format = IntArray(4)
            val file = resolver.openFileDescriptor(uri, "r") ?: throw IOException("Unable to open audio source")
            val handle = try {
                NativePlayer.openDecoder(
                    fd = file.fd,
                    rawDsd = dsdOutput != DsdOutput.D2P,
                    format = format,
                )
            } catch (error: Exception) {
                try {
                    file.close()
                } catch (closeError: IOException) {
                    error.addSuppressed(closeError)
                }
                throw error
            }

            val bitRate = format[0]
            val sampleRate = format[1]
            val channels = format[2]
            val encoding = when {
                bitRate == 0 -> PlaybackEncoding.PCM
                format[3] == 0 -> PlaybackEncoding.D2P
                dsdOutput == DsdOutput.DOP -> PlaybackEncoding.DOP
                else -> PlaybackEncoding.NATIVE_DSD
            }
            val outputRate = when (encoding) {
                PlaybackEncoding.DOP -> bitRate / 16
                PlaybackEncoding.NATIVE_DSD -> bitRate
                else -> sampleRate
            }
            return FfmpegDecoder(
                handle = handle,
                file = file,
                format = PlaybackFormat(
                    encoding = encoding,
                    sourceDsdBitRate = bitRate,
                    outputRate = outputRate,
                    channels = channels,
                ),
            )
        }
    }
}
