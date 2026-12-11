package com.moriafly.universeplayer.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TempoMatchingTest {
    @Test
    fun stretchKeepsBothPitchesAndAttachesTheExactOriginalSuffix() {
        val rate = 16_000
        val format = DecodedFormat.Pcm(sampleRateHz = rate, channels = 2, fromDsd = false)
        val input = ByteBuffer.allocateDirect(6 * rate * 2 * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        repeat(6 * rate) { frame ->
            input.putFloat((0.31 * sin(2.0 * PI * 440 * frame / rate)).toFloat())
            input.putFloat((0.21 * sin(2.0 * PI * 660 * frame / rate)).toFloat())
        }
        input.flip()

        for (speed in listOf(0.94, 1.06)) {
            val intro = TempoMatching.prepare(
                raw = input,
                format = format,
                cue = CrossfadeCue(overlapMillis = 2_000, skipIntroMillis = 200, incomingSpeed = speed),
            )
            val tempo = checkNotNull(intro.tempo)
            val samples = intro.samples.order(ByteOrder.nativeOrder()).asFloatBuffer()
            val source = input.asFloatBuffer()
            val steadyFirst = rate / 4
            val steadyLength = rate
            for ((channel, pitch) in listOf(440, 660).withIndex()) {
                var zeroCrossings = 0
                for (frame in steadyFirst + 1 until steadyFirst + steadyLength) {
                    if (samples.get((frame - 1) * 2 + channel) <= 0 && samples.get(frame * 2 + channel) > 0) {
                        zeroCrossings++
                    }
                }
                assertTrue("Speed $speed channel $channel pitch $zeroCrossings", abs(zeroCrossings - pitch) <= 2)
            }

            val originalSuffix = intro.firstMediaFrame + tempo.mediaFramesAfter(tempo.outputFrames.toLong()).toInt()
            assertEquals(3_200, intro.firstMediaFrame)
            assertTrue(abs(tempo.mediaFramesAfter(rate.toLong()) - rate * speed) < rate * 0.02)
            assertEquals(1f, tempo.mediaSpeedAfter(tempo.outputFrames.toLong()), 0f)
            assertEquals((originalSuffix + 160).toLong() - intro.firstMediaFrame, tempo.mediaFramesAfter(tempo.outputFrames + 160L))
            repeat(640) { sample ->
                assertEquals(source.get(originalSuffix * 2 + sample), samples.get(tempo.outputFrames * 2 + sample), 0f)
            }
            assertTrue(abs(samples.get((tempo.outputFrames - 1) * 2) - samples.get(tempo.outputFrames * 2)) < 0.06f)
            assertEquals(source.limit() / 2 - originalSuffix, samples.limit() / 2 - tempo.outputFrames)
        }
    }

    @Test
    fun fasterStretchBringsA530MillisecondBeatNear500Milliseconds() {
        val rate = 16_000
        val format = DecodedFormat.Pcm(sampleRateHz = rate, channels = 1, fromDsd = false)
        val track = ByteBuffer.allocateDirect(6 * rate * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        repeat(6 * rate) { frame ->
            val millis = frame * 1_000 / rate
            val peak = if (millis >= 200 && (millis - 200) % 530 < 35) 0.7 else 0.03
            track.putFloat((peak * sin(2.0 * PI * 440 * frame / rate)).toFloat())
        }
        track.flip()
        val prepared = TempoMatching.prepare(track, format, CrossfadeCue(overlapMillis = 3_500, incomingSpeed = 1.06))
        checkNotNull(prepared.tempo)
        val samples = prepared.samples.order(ByteOrder.nativeOrder()).asFloatBuffer()
        val starts = mutableListOf<Int>()
        for (frame in 0 until 3 * rate) {
            val last = starts.lastOrNull() ?: -rate
            if (abs(samples[frame]) > 0.35 && frame - last > rate / 4) {
                starts.add(frame)
            }
        }
        assertTrue(starts.size >= 5)
        val averageIntervalMillis = (starts[4] - starts[0]) * 1_000.0 / rate / 4
        assertEquals(500.0, averageIntervalMillis, 12.0)
    }
}
