package com.moriafly.universeplayer.playback

import android.net.Uri
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

data class TrackTransition(
    val key: Long,
    val uri: Uri,
    val overlapMillis: Long,
    val adaptive: Boolean = false,
    val range: PlaybackRange? = null,
    val measuredReplayGain: MeasuredReplayGain? = null,
) {
    init {
        require(overlapMillis == 0L || overlapMillis in 1_000..12_000)
        require(!adaptive || overlapMillis > 0)
        require(range == null || overlapMillis == 0L)
    }
}

internal class PcmCrossfade(
    private val channels: Int,
    private val lengthFrames: Int,
    private val incoming: ByteBuffer,
    private val skipIntroFrames: Int = 0,
) {
    private val incomingSamples = incoming.order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        position(skipIntroFrames * channels)
    }
    private val bytesPerFrame = channels * Float.SIZE_BYTES
    private var mixedFrames = 0

    val finished: Boolean get() = mixedFrames == lengthFrames

    fun mix(
        outgoing: ByteBuffer,
        startFrame: Int,
        outgoingGain: Double,
        incomingGain: Double,
    ) {
        val usableFrames = minOf(outgoing.remaining() / bytesPerFrame - startFrame, lengthFrames - mixedFrames)
        outgoing.limit((startFrame + usableFrames) * bytesPerFrame)
        val samples = outgoing.order(ByteOrder.nativeOrder()).asFloatBuffer()
        if (outgoingGain != 1.0) {
            repeat(startFrame * channels) { index ->
                val scaled = samples[index] * outgoingGain
                samples.put(index, scaled.toFloat())
            }
        }
        repeat(usableFrames) { frame ->
            val angle = (mixedFrames + frame).toDouble() / (lengthFrames - 1).coerceAtLeast(1) * (PI / 2.0)
            val fadeOut = cos(angle) * outgoingGain
            val fadeIn = sin(angle) * incomingGain
            repeat(channels) { channel ->
                val index = (startFrame + frame) * channels + channel
                val sum = samples[index] * fadeOut + incomingSamples.get() * fadeIn
                samples.put(index, sum.toFloat())
            }
        }
        mixedFrames += usableFrames
    }

    fun remainingIntro(): ByteBuffer {
        val head = incoming.duplicate()
        head.position((skipIntroFrames + mixedFrames) * bytesPerFrame)
        return head.slice()
    }
}

internal class PcmTransitions(
    private val format: DecodedFormat.Pcm,
    initial: PlaybackInput,
    startPositionMillis: Long,
    private val prefetch: (TrackTransition, TransitionTail?) -> PlaybackInput,
    private val onStart: suspend (TrackTransition, PlaybackInput, Long, Long, PlaybackMix?) -> Boolean,
) {
    var input = initial
        private set
    var mixedBuffer: Boolean = false
        private set
    private val bytesPerFrame = format.channels * Float.SIZE_BYTES
    private var totalFrames = 0L
    private var trackOrigin = 0L
    private var trackStartFrame = framesAt(startPositionMillis)
    private var tempo: IntroTempo? = null
    private var candidate: Candidate? = null
    private var failedTarget: TrackTransition? = null
    private var activeFade: ActiveFade? = null
    private var pendingIntro: ByteBuffer? = null
    private var mix: PlaybackMix? = null
    private var mixEndFrame = 0L

    fun positionMillis(playedFrames: Long): Long = mediaFrame(playedFrames) * 1_000 / format.sampleRateHz

    fun mixAt(playedFrames: Long): PlaybackMix? = mix.takeIf { playedFrames < mixEndFrame }

    fun speedAt(playedFrames: Long): Float = tempo?.mediaSpeedAfter(playedFrames - trackOrigin) ?: 1f

    fun takeIntro(): ByteBuffer? {
        val intro = pendingIntro ?: return null
        val count = minOf(intro.remaining(), 64 * 1024 / bytesPerFrame * bytesPerFrame)
        val block = intro.slice().apply { limit(count) }
        intro.position(intro.position() + count)
        if (!intro.hasRemaining()) {
            pendingIntro = null
        }
        return block
    }

    suspend fun process(
        buffer: ByteBuffer,
        target: TrackTransition?,
        settings: ReplayGainSettings,
    ): Double {
        mixedBuffer = false
        val source = checkNotNull(input.header)
        val currentGain = input.gainAmplitude(settings)
        val framesInBlock = buffer.remaining() / bytesPerFrame
        var fadeOffset = 0
        var fade = activeFade
        if (fade == null) {
            if (candidate?.target != target) {
                candidate?.audio?.cancel()
                candidate = null
            }
            if (failedTarget != target) {
                failedTarget = null
            }
            if (target != null && failedTarget == null && (!input.isBounded || target.overlapMillis == 0L)) {
                val endFrame = framesAt(source.durationMillis)
                val remaining = outputFramesUntil(endFrame)
                val maxLength = minOf(framesAt(target.overlapMillis), endFrame / 2)
                val preparationLead = 4L * format.sampleRateHz
                val gapless = target.overlapMillis == 0L
                val nearEnd = remaining in 1..(maxLength + preparationLead)
                if ((gapless || maxLength > 0) && (nearEnd || (gapless && source.durationMillis == 0L))) {
                    if (candidate == null) {
                        val tail = if (target.adaptive) {
                            TransitionTail(input.uri, source.durationMillis, minOf(target.overlapMillis, source.durationMillis / 2))
                        } else {
                            null
                        }
                        candidate = try {
                            Candidate(target, prefetch(target, tail))
                        } catch (_: IOException) {
                            failedTarget = target
                            null
                        }
                    }
                    val next = candidate
                    val upcoming = next?.audio?.header
                    val intro = next?.audio?.intro
                    if (!gapless && upcoming != null && intro != null) {
                        val plan = intro.cue ?: CrossfadeCue(target.overlapMillis)
                        val introFrames = intro.samples.remaining() / bytesPerFrame
                        val mediaPosition = intro.firstMediaFrame * 1_000L / format.sampleRateHz
                        val outgoingFrames = remaining - framesAt(plan.trimTailMillis)
                        val length = minOf(maxLength, introFrames.toLong(), framesAt(plan.overlapMillis))
                        val previousTempoFrames = tempo?.let { (trackOrigin + it.outputFrames - totalFrames).coerceAtLeast(0) } ?: 0
                        val cue = maxOf(outgoingFrames - length, previousTempoFrames)
                        val overlap = minOf(length, outgoingFrames - cue).toInt()
                        val nextMix = when {
                            intro.tempo != null -> PlaybackMix.TEMPO_MATCH
                            target.adaptive -> PlaybackMix.SMART
                            else -> PlaybackMix.CROSSFADE
                        }
                        if (cue < framesInBlock && overlap >= format.sampleRateHz / 5 &&
                            onStart(next.target, next.audio, upcoming.durationMillis, mediaPosition, nextMix)
                        ) {
                            fadeOffset = cue.toInt()
                            fade = ActiveFade(next.audio, PcmCrossfade(format.channels, overlap, intro.samples))
                            next.audio.releaseIntro()
                            activeFade = fade
                            candidate = null
                            trackOrigin = totalFrames + fadeOffset
                            trackStartFrame = intro.firstMediaFrame.toLong()
                            tempo = intro.tempo
                            mix = nextMix
                            mixEndFrame = trackOrigin + maxOf(overlap, intro.tempo?.outputFrames ?: 0)
                        }
                    }
                }
            }
        }

        if (fade == null) {
            totalFrames += framesInBlock
            return currentGain
        }
        mix(buffer, fadeOffset, fade, currentGain, settings)
        mixedBuffer = true
        return 1.0
    }

    fun continueAfterEof(settings: ReplayGainSettings): ByteBuffer? {
        val fade = activeFade ?: return null
        val silence = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
        mix(silence, 0, fade, 1.0, settings)
        return silence
    }

    suspend fun appendGaplessAtEof(target: TrackTransition?): Boolean {
        val next = candidate ?: return false
        if (target == null || target != next.target || target.overlapMillis != 0L) {
            return false
        }
        val upcoming = next.audio.header ?: return false
        val intro = next.audio.intro ?: return false
        val start = target.range?.startMillis ?: 0L
        if (upcoming.format != format || !intro.samples.hasRemaining() ||
            !onStart(next.target, next.audio, upcoming.durationMillis, start, null)
        ) {
            return false
        }
        candidate = null
        input.cancel()
        input = next.audio
        next.audio.releaseIntro()
        pendingIntro = intro.samples
        trackOrigin = totalFrames
        trackStartFrame = framesAt(start)
        tempo = null
        mix = null
        return true
    }

    private fun framesAt(millis: Long): Long = millis * format.sampleRateHz / 1_000

    private fun mediaFrame(outputFrame: Long): Long {
        val elapsed = (outputFrame - trackOrigin).coerceAtLeast(0)
        return trackStartFrame + (tempo?.mediaFramesAfter(elapsed) ?: elapsed)
    }

    private fun outputFramesUntil(endMediaFrame: Long): Long {
        val steadyOrigin = trackOrigin + (tempo?.outputFrames ?: 0)
        val projectedFrom = maxOf(totalFrames, steadyOrigin)
        return projectedFrom - totalFrames + endMediaFrame - mediaFrame(projectedFrom)
    }

    private fun mix(
        buffer: ByteBuffer,
        fadeOffset: Int,
        fade: ActiveFade,
        currentGain: Double,
        settings: ReplayGainSettings,
    ) {
        val incomingGain = fade.audio.gainAmplitude(settings)
        fade.crossfade.mix(buffer, fadeOffset, currentGain, incomingGain)
        totalFrames += buffer.remaining() / bytesPerFrame
        if (fade.crossfade.finished) {
            input.cancel()
            input = fade.audio
            pendingIntro = fade.crossfade.remainingIntro().takeIf(ByteBuffer::hasRemaining)
            activeFade = null
        }
    }

    private data class Candidate(val target: TrackTransition, val audio: PlaybackInput)

    private data class ActiveFade(val audio: PlaybackInput, val crossfade: PcmCrossfade)
}
