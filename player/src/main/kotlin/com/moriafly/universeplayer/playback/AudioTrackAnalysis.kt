package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class AudioChannelLevels(val samplePeakDbfs: Double?, val rmsDbfs: Double?, val truePeakDbtp: Double?)

data class AudioTrackAnalysis(
    val sampleRateHz: Int,
    val frameCount: Long,
    val sourceSizeBytes: Long?,
    val integerBitDepth: Int?,
    val fromDsd: Boolean,
    val integratedLufs: Double?,
    val maxMomentaryLufs: Double?,
    val maxShortTermLufs: Double?,
    val loudnessRangeLu: Double?,
    val leadingSilenceSeconds: Double,
    val trailingSilenceSeconds: Double,
    val leftRightBalanceDb: Double?,
    val sideToMidDb: Double?,
    val clippedSamples: Long,
    val estimatedDynamicRangeDb: Double?,
    val channels: List<AudioChannelLevels>,
    val waveformPeaks: List<Float>,
    val spectrogram: AudioSpectrogram?,
    val loudnessHistogram: LoudnessHistogram? = null,
) {
    val durationSeconds: Double get() = frameCount.toDouble() / sampleRateHz
    val truePeakDbtp: Double? get() = channels.mapNotNull(AudioChannelLevels::truePeakDbtp).maxOrNull()
    val peakToLoudnessDb: Double? get() = integratedLufs?.let { loudness -> truePeakDbtp?.minus(loudness) }
}

suspend fun analyzeAudioTrack(
    resolver: ContentResolver,
    uri: Uri,
    range: PlaybackRange? = null,
    includeSpectrogram: Boolean = true,
    onProgress: (Int?) -> Unit = {},
): AudioTrackAnalysis = withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        val cancellation = DecoderCancellation()
        continuation.invokeOnCancellation { cancellation.cancel() }
        try {
            val report = cancellation.use {
                continuation.context.ensureActive()
                val start = range?.startMillis ?: 0L
                FfmpegDecoder.open(
                    resolver = resolver,
                    uri = uri,
                    passthroughDsd = false,
                    cancellation = cancellation,
                    startPositionMillis = start,
                    preserveSourcePcm = true,
                ).use { decoder ->
                    measureTrack(decoder, start, range?.endMillis, includeSpectrogram, onProgress) {
                        continuation.context.ensureActive()
                    }
                }
            }
            continuation.resume(report)
        } catch (error: Exception) {
            continuation.resumeWithException(error)
        }
    }
}

private fun measureTrack(
    decoder: FfmpegDecoder,
    start: Long,
    end: Long?,
    includeSpectrogram: Boolean,
    onProgress: (Int?) -> Unit,
    ensureActive: () -> Unit,
): AudioTrackAnalysis {
    val format = decoder.format as? DecodedFormat.Pcm ?: throw IOException("The file could not be decoded as PCM")
    val rate = format.sampleRateHz
    val stride = format.channels * Float.SIZE_BYTES
    val durationMillis = end?.minus(start) ?: decoder.durationMillis
    val expectedFrames = durationMillis.takeIf { it > 0L && it <= Long.MAX_VALUE / rate }?.let { it * rate / 1_000L }
    val limit = if (end == null) Long.MAX_VALUE else checkNotNull(expectedFrames)
    val analysis = decoder.openAudioAnalyzer(format, expectedFrames ?: 0L, includeSpectrogram)
    try {
        var frames = 0L
        var percent = if (expectedFrames != null) 0 else null
        onProgress(percent)
        val buffer = ByteBuffer.allocateDirect(64 * 1024)
        while (frames < limit) {
            ensureActive()
            val size = decoder.read(buffer)
            if (size == 0) break
            val readFrames = minOf(size.toLong() / stride, limit - frames)
            NativePlayer.measureAudioBlock(analysis, buffer, (readFrames * stride).toInt())
            frames += readFrames
            if (expectedFrames != null && expectedFrames > 0L) {
                val next = (frames.toDouble() / expectedFrames * 100).toInt().coerceAtMost(99)
                if (next != percent) {
                    percent = next
                    onProgress(next)
                }
            }
        }
        ensureActive()
        if (frames == 0L) throw IOException("The file contained no audio frames in the selected range")
        val levels = DoubleArray(SummaryValues + format.channels * 3)
        val clipped = NativePlayer.finishAudioAnalysis(analysis, levels)
        return AudioTrackAnalysis(
            sampleRateHz = rate,
            frameCount = frames,
            sourceSizeBytes = decoder.sourceSizeBytes,
            integerBitDepth = levels[8].toInt().takeIf { it > 0 },
            fromDsd = format.fromDsd,
            integratedLufs = levels[0].finiteOrNull(),
            maxMomentaryLufs = levels[1].finiteOrNull(),
            maxShortTermLufs = levels[2].finiteOrNull(),
            loudnessRangeLu = levels[3].finiteOrNull(),
            leadingSilenceSeconds = levels[4],
            trailingSilenceSeconds = levels[5],
            leftRightBalanceDb = levels[6].finiteOrNull(),
            sideToMidDb = levels[7].finiteOrNull(),
            clippedSamples = clipped,
            estimatedDynamicRangeDb = levels[9].finiteOrNull(),
            channels = List(format.channels) { index ->
                val offset = SummaryValues + index * 3
                AudioChannelLevels(
                    samplePeakDbfs = levels[offset].finiteOrNull(),
                    rmsDbfs = levels[offset + 1].finiteOrNull(),
                    truePeakDbtp = levels[offset + 2].finiteOrNull(),
                )
            },
            waveformPeaks = NativePlayer.audioWaveformPeaks(analysis).toList(),
            spectrogram = if (includeSpectrogram) readSpectrogram(analysis) else null,
            loudnessHistogram = NativePlayer.audioLoudnessBlocks(analysis)?.let { LoudnessHistogram(it.toList()) },
        )
    } finally {
        NativePlayer.closeAudioAnalyzer(analysis)
    }
}

private fun readSpectrogram(analysis: Long): AudioSpectrogram {
    val geometry = DoubleArray(6)
    val pixels = NativePlayer.finishAudioSpectrogram(analysis, geometry)
    return AudioSpectrogram(
        columns = geometry[0].toInt(),
        bands = geometry[1].toInt(),
        channelViews = geometry[2].toInt(),
        minimumHz = geometry[3],
        maximumHz = geometry[4],
        framesPerColumn = geometry[5].toLong(),
        pixels = pixels,
    )
}

private const val SummaryValues = 10

private fun Double.finiteOrNull(): Double? = takeIf(Double::isFinite)
