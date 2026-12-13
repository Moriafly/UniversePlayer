package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

const val AUDIO_LYRIC_SAMPLE_RATE_HZ = 16_000
const val MAX_AUDIO_LYRIC_DURATION_MILLIS = 12 * 60 * 1_000L
private const val AUDIO_LYRIC_BLOCK_SAMPLES = 4_096

enum class AudioLyricPcmStop { END_OF_INPUT, DURATION_LIMIT, CONSUMER_STOPPED }

data class AudioLyricPcmResult(val samplesDecoded: Long, val stop: AudioLyricPcmStop) {
    val durationMillis: Long get() = samplesDecoded * 1_000 / AUDIO_LYRIC_SAMPLE_RATE_HZ
}

/**
 * Decodes local audio to 16 kHz mono normalized PCM using the player decoder.
 * [onPcm] runs synchronously on the I/O worker. Values beyond the supplied count are stale,
 * and the array is reused; copy the useful prefix if the consumer needs to retain it.
 * The last argument is the zero-based sample offset in the decoded playback stream.
 * Returning false stops after the current block, including that block in the result count.
 */
suspend fun decodeFloatAudioForLyrics(
    resolver: ContentResolver,
    uri: Uri,
    maxDurationMillis: Long = MAX_AUDIO_LYRIC_DURATION_MILLIS,
    onPcm: (samples: FloatArray, validSamples: Int, startSample: Long) -> Boolean,
): AudioLyricPcmResult = withContext(Dispatchers.IO) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT || uri.scheme == ContentResolver.SCHEME_FILE) {
        "Only locally selected audio sources are accepted"
    }
    require(maxDurationMillis in 1..MAX_AUDIO_LYRIC_DURATION_MILLIS)
    val sampleLimit = maxDurationMillis * AUDIO_LYRIC_SAMPLE_RATE_HZ / 1_000
    suspendCancellableCoroutine { continuation ->
        val cancellation = DecoderCancellation()
        continuation.invokeOnCancellation { cancellation.cancel() }
        val result = try {
            cancellation.use {
                continuation.context.ensureActive()
                FfmpegDecoder.open(
                    resolver = resolver,
                    uri = uri,
                    passthroughDsd = false,
                    cancellation = cancellation,
                    pcmOutput = DecodedFormat.Pcm(AUDIO_LYRIC_SAMPLE_RATE_HZ, 1, fromDsd = false),
                ).use { decoder ->
                    val format = decoder.format as? DecodedFormat.Pcm
                    if (format?.sampleRateHz != AUDIO_LYRIC_SAMPLE_RATE_HZ || format.channels != 1) {
                        throw IOException("The audio decoder did not produce 16 kHz mono PCM")
                    }
                    readLyricPcm(sampleLimit, decoder::read, onPcm) {
                        continuation.context.ensureActive()
                    }
                }
            }
        } catch (error: Exception) {
            continuation.resumeWithException(error)
            return@suspendCancellableCoroutine
        }
        continuation.resume(result)
    }
}

/** PCM16 variant for recognizers that accept shorts; its callback has the same lifetime rules. */
suspend fun decodeAudioForLyrics(
    resolver: ContentResolver,
    uri: Uri,
    maxDurationMillis: Long = MAX_AUDIO_LYRIC_DURATION_MILLIS,
    onPcm: (samples: ShortArray, validSamples: Int, startSample: Long) -> Boolean,
): AudioLyricPcmResult {
    val shorts = ShortArray(AUDIO_LYRIC_BLOCK_SAMPLES)
    return decodeFloatAudioForLyrics(resolver, uri, maxDurationMillis) { floats, count, start ->
        for (index in 0 until count) {
            shorts[index] = (floats[index] * 32_768f).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        onPcm(shorts, count, start)
    }
}

internal fun readLyricPcm(
    sampleLimit: Long,
    read: (ByteBuffer) -> Int,
    onPcm: (FloatArray, Int, Long) -> Boolean,
    checkCancellation: () -> Unit,
): AudioLyricPcmResult {
    val buffer = ByteBuffer.allocateDirect(AUDIO_LYRIC_BLOCK_SAMPLES * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    val floats = buffer.asFloatBuffer()
    val samples = FloatArray(AUDIO_LYRIC_BLOCK_SAMPLES)
    var offset = 0L
    while (offset < sampleLimit) {
        checkCancellation()
        buffer.clear()
        val bytes = read(buffer)
        if (bytes == 0) return AudioLyricPcmResult(offset, AudioLyricPcmStop.END_OF_INPUT)
        if (bytes !in 1..buffer.capacity() || bytes % Float.SIZE_BYTES != 0) {
            throw IOException("Invalid PCM block length")
        }
        val count = minOf(sampleLimit - offset, (bytes / Float.SIZE_BYTES).toLong()).toInt()
        floats.clear()
        floats.get(samples, 0, count)
        for (index in 0 until count) {
            val value = samples[index]
            samples[index] = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        }
        checkCancellation()
        val keepGoing = onPcm(samples, count, offset)
        offset += count
        if (!keepGoing) return AudioLyricPcmResult(offset, AudioLyricPcmStop.CONSUMER_STOPPED)
    }
    // Avoid probing past the cap: never deliver extra audio just to discover its exact EOF.
    return AudioLyricPcmResult(offset, AudioLyricPcmStop.DURATION_LIMIT)
}
