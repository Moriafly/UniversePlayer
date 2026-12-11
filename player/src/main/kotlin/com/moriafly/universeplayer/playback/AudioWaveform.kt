package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val AnalysisRateHz = 12_000
private const val AnalysisChannels = 2

suspend fun inspectAudioWaveform(
    resolver: ContentResolver,
    uri: Uri,
    range: PlaybackRange? = null,
    bins: Int,
): FloatArray? = withContext(Dispatchers.IO) {
    require(bins in 1..2_048)
    suspendCancellableCoroutine { continuation ->
        val cancellation = DecoderCancellation()
        continuation.invokeOnCancellation { cancellation.cancel() }
        val result = try {
            cancellation.use {
                continuation.context.ensureActive()
                readWaveform(resolver, uri, range, bins, cancellation) { continuation.context.ensureActive() }
            }
        } catch (error: Exception) {
            continuation.resumeWithException(error)
            return@suspendCancellableCoroutine
        }
        continuation.resume(result)
    }
}

private fun readWaveform(
    resolver: ContentResolver,
    uri: Uri,
    range: PlaybackRange?,
    bins: Int,
    cancellation: DecoderCancellation,
    checkCancellation: () -> Unit,
): FloatArray? {
    val start = range?.startMillis ?: 0
    return FfmpegDecoder.open(
        resolver = resolver,
        uri = uri,
        passthroughDsd = false,
        cancellation = cancellation,
        startPositionMillis = start,
        pcmOutput = DecodedFormat.Pcm(AnalysisRateHz, AnalysisChannels, fromDsd = false),
    ).use { decoder ->
        val format = decoder.format as? DecodedFormat.Pcm ?: return@use null
        val duration = decoder.durationMillis
        val end = if (range == null) duration else if (duration > 0) minOf(duration, range.endMillis) else range.endMillis
        if (end <= start || end > Long.MAX_VALUE / format.sampleRateHz) return@use null
        val frameCount = end * format.sampleRateHz / 1_000 - start * format.sampleRateHz / 1_000
        if (frameCount < 1) return@use null
        val peaks = FloatArray(minOf(frameCount, bins.toLong()).toInt())
        val buffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
        val channels = format.channels
        val whole = frameCount / peaks.size
        val remainder = frameCount % peaks.size
        var bin = 0
        fun endOfBin(): Long {
            val next = bin + 1
            return whole * next + (remainder * next + peaks.lastIndex) / peaks.size
        }
        var boundary = endOfBin()
        var frame = 0L
        var peak = 0f
        while (frame < frameCount) {
            checkCancellation()
            if (decoder.read(buffer) == 0) break
            val samples = buffer.asFloatBuffer()
            val frames = minOf(frameCount - frame, (samples.remaining() / channels).toLong()).toInt()
            repeat(frames) {
                repeat(channels) {
                    val sample = abs(samples.get())
                    if (sample.isFinite() && sample > peak) peak = sample
                }
                frame++
                if (frame == boundary) {
                    peaks[bin++] = peak.coerceAtMost(1f)
                    if (bin < peaks.size) boundary = endOfBin()
                    peak = 0f
                }
            }
        }
        if (bin < peaks.size) peaks[bin] = peak.coerceAtMost(1f)
        peaks.takeIf { frame > 0L }
    }
}
