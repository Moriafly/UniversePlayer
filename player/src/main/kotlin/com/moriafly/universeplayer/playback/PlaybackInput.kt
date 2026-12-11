package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class PreparedAudio(
    val format: DecodedFormat,
    val durationMillis: Long,
    val gain: ReplayGainLevels,
)

internal data class TransitionTail(val uri: Uri, val durationMillis: Long, val maxOverlapMillis: Long)

internal class PlaybackInput(
    scope: CoroutineScope,
    resolver: ContentResolver,
    val uri: Uri,
    startPositionMillis: Long,
    endPositionMillis: Long?,
    passthroughDsd: Boolean,
    private val cancellation: DecoderCancellation,
    outputFormat: DecodedFormat.Pcm?,
    tryIntegerPcm: Boolean,
    introMillis: Long,
    transitionTail: TransitionTail?,
    @Volatile var measuredReplayGain: MeasuredReplayGain?,
    onClosed: () -> Unit,
) {
    val isBounded = endPositionMillis != null
    private val freeBuffers = Channel<ByteBuffer>(3)
    val samples = Channel<ByteBuffer>(2)
    private val prepared = CompletableDeferred<PreparedAudio>()

    @Volatile
    var header: PreparedAudio? = null
        private set

    fun gainAmplitude(settings: ReplayGainSettings): Double {
        val audio = header
        // A measured CUE segment has its own track gain, while the embedded tag describes the whole file.
        return if (audio?.format is DecodedFormat.Pcm) {
            audio.gain.amplitude(settings, measuredReplayGain, preferMeasuredTrack = isBounded)
        } else {
            1.0
        }
    }

    @Volatile
    var intro: PreparedIntro? = null
        private set

    private val job = scope.launch(Dispatchers.IO) {
        try {
            FfmpegDecoder.open(
                resolver = resolver,
                uri = uri,
                passthroughDsd = passthroughDsd,
                cancellation = cancellation,
                startPositionMillis = startPositionMillis,
                pcmOutput = outputFormat,
                tryIntegerPcm = tryIntegerPcm,
            ).use { decoder ->
                val format = decoder.format
                val end = endPositionMillis?.let { requested ->
                    if (decoder.durationMillis > 0) minOf(decoder.durationMillis, requested) else requested
                } ?: decoder.durationMillis
                val head = if (introMillis > 0 && format is DecodedFormat.Pcm && !format.fromDsd) {
                    val available = (end - startPositionMillis).takeIf { it > 0 }
                    val length = if (available == null) introMillis else minOf(introMillis, available / 2)
                    readPcm(decoder, format, length)
                } else {
                    null
                }
                val cue = if (transitionTail != null && format is DecodedFormat.Pcm && head != null) {
                    try {
                        val length = minOf(transitionTail.durationMillis, AdaptiveTransition.ANALYSIS_WINDOW_MILLIS)
                        FfmpegDecoder.open(
                            resolver = resolver,
                            uri = transitionTail.uri,
                            passthroughDsd = passthroughDsd,
                            cancellation = cancellation,
                            startPositionMillis = transitionTail.durationMillis - length,
                            pcmOutput = format,
                        ).use { outgoing ->
                            if (outgoing.format != format) {
                                throw IOException("Outgoing audio format changed")
                            }
                            AdaptiveTransition.plan(
                                tail = readPcm(outgoing, format, length),
                                intro = head,
                                format = format,
                                maxOverlapMillis = transitionTail.maxOverlapMillis,
                            )
                        }
                    } catch (_: IOException) {
                        ensureActive()
                        CrossfadeCue(minOf(2_500, transitionTail.maxOverlapMillis))
                    }
                } else {
                    null
                }
                intro = if (head != null && format is DecodedFormat.Pcm) TempoMatching.prepare(head, format, cue) else null
                val gain = if (format is DecodedFormat.Pcm) decoder.replayGain() else ReplayGainLevels()
                val audio = PreparedAudio(format, end, gain)
                header = audio
                prepared.complete(audio)
                repeat(3) {
                    freeBuffers.trySend(ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder()))
                }
                val frameRate = when (format) {
                    is DecodedFormat.Pcm -> format.sampleRateHz
                    is DecodedFormat.IntegerPcm -> format.sampleRateHz
                    is DecodedFormat.Dsd -> format.dsdBitRate / Byte.SIZE_BITS
                }
                val frameBytes = when (format) {
                    is DecodedFormat.Pcm -> format.channels * Float.SIZE_BYTES
                    is DecodedFormat.IntegerPcm -> format.frameBytes
                    is DecodedFormat.Dsd -> format.channels
                }
                var remainingFrames = endPositionMillis?.let {
                    val introFrames = (head?.remaining() ?: 0) / frameBytes
                    (end * frameRate / 1_000 - startPositionMillis * frameRate / 1_000 - introFrames).coerceAtLeast(0)
                }
                while (remainingFrames != 0L) {
                    val buffer = freeBuffers.receive()
                    if (decoder.read(buffer) == 0) break
                    if (remainingFrames != null) {
                        val frames = minOf(remainingFrames, (buffer.remaining() / frameBytes).toLong()).toInt()
                        buffer.limit(frames * frameBytes)
                        remainingFrames -= frames
                    }
                    samples.send(buffer)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            prepared.completeExceptionally(error)
            samples.close(error)
        } finally {
            prepared.cancel()
            samples.close()
        }
    }.also { it.invokeOnCompletion { onClosed() } }

    suspend fun awaitHeader(): PreparedAudio = prepared.await()

    fun releaseIntro() {
        intro = null
    }

    suspend fun awaitClosed() = job.join()

    fun recycle(buffer: ByteBuffer) {
        check(freeBuffers.trySend(buffer).isSuccess)
    }

    fun cancel() {
        job.cancel()
        cancellation.cancel()
    }

    private fun CoroutineScope.readPcm(decoder: FfmpegDecoder, format: DecodedFormat.Pcm, millis: Long): ByteBuffer {
        val frameCount = millis * format.sampleRateHz / 1_000
        val data = ByteBuffer.allocateDirect((frameCount * format.channels * Float.SIZE_BYTES).toInt())
            .order(ByteOrder.nativeOrder())
        while (data.hasRemaining()) {
            ensureActive()
            val count = decoder.read(data.slice())
            if (count == 0) {
                break
            }
            data.position(data.position() + count)
        }
        data.flip()
        return data
    }
}
