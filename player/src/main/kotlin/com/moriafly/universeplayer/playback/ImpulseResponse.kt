package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class ImpulseResponse(
    val uri: Uri,
    val sampleRateHz: Int,
) {
    init {
        require(sampleRateHz in 1_000..192_000)
    }

    companion object {
        const val MaxDurationSeconds = 6

        suspend fun inspect(resolver: ContentResolver, uri: Uri): ImpulseResponse {
            val decoded = decodeImpulseResponse(resolver, uri)
            return ImpulseResponse(uri, decoded.format.sampleRateHz)
        }
    }
}

data class ConvolutionSettings(
    val impulse: ImpulseResponse? = null,
    val enabled: Boolean = false,
    val wetMix: Float = 1f,
) {
    init {
        require(wetMix in 0f..1f)
    }
}

internal data class DecodedImpulseResponse(val format: DecodedFormat.Pcm, val samples: FloatArray)

internal suspend fun decodeImpulseResponse(
    resolver: ContentResolver,
    uri: Uri,
    sampleRateHz: Int = 0,
): DecodedImpulseResponse = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        val cancellation = DecoderCancellation()
        continuation.invokeOnCancellation { cancellation.cancel() }
        try {
            val impulse = cancellation.use {
                FfmpegDecoder.open(
                    resolver = resolver,
                    uri = uri,
                    passthroughDsd = true,
                    cancellation = cancellation,
                    outputSampleRateHz = sampleRateHz,
                ).use { decoder ->
                    readImpulseResponse(decoder) { continuation.context.ensureActive() }
                }
            }
            continuation.resume(impulse)
        } catch (error: Exception) {
            continuation.resumeWithException(error)
        }
    }
}

private fun readImpulseResponse(decoder: FfmpegDecoder, checkCancellation: () -> Unit): DecodedImpulseResponse {
    val format = decoder.format as? DecodedFormat.Pcm ?: throw IOException("The impulse response must be PCM")
    val maxSamples = format.sampleRateHz * ImpulseResponse.MaxDurationSeconds * format.channels
    if (format.sampleRateHz !in 1_000..192_000 || format.channels !in 1..2 ||
        decoder.durationMillis > ImpulseResponse.MaxDurationSeconds * 1_000L
    ) throw IOException("The impulse response exceeds the supported format or duration")

    val estimatedSamples = (decoder.durationMillis * format.sampleRateHz / 1_000L * format.channels)
        .coerceIn(256L, maxSamples.toLong()).toInt()
    var impulse = FloatArray(estimatedSamples)
    var used = 0
    var peak = 0f
    val buffer = ByteBuffer.allocateDirect(32 * 1024).order(ByteOrder.nativeOrder())
    while (true) {
        checkCancellation()
        if (decoder.read(buffer) == 0) break
        val samples = buffer.asFloatBuffer()
        val next = used + samples.remaining()
        if (next > maxSamples) throw IOException("The impulse response is too long")
        if (next > impulse.size) impulse = impulse.copyOf(maxOf(next, impulse.size * 2).coerceAtMost(maxSamples))
        while (used < next) {
            val sample = samples.get()
            if (sample !in -16f..16f) throw IOException("The impulse response contains invalid samples")
            impulse[used++] = sample
            peak = maxOf(peak, abs(sample))
        }
    }
    if (peak == 0f || used % format.channels != 0) throw IOException("The impulse response has no usable samples")
    return DecodedImpulseResponse(format, impulse.copyOf(used))
}
