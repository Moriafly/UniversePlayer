package com.moriafly.universeplayer.ui.screen.player.lyrics

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.lyrics.LyricTimeline
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.playback.PlaybackState
import kotlin.math.abs
import kotlin.math.roundToLong

private const val MAX_PREDICTION_NANOS = 200_000_000L
private const val FRAME_LEAD_MILLIS = 100

internal class LyricClock(
    private val lines: List<LyricLine>,
    private val offsetMillis: Long,
    initial: PlaybackState,
) {
    val timeline = LyricTimeline(lines)
    var activeIndex by mutableIntStateOf(-1)
        private set
    var anchorIndex by mutableIntStateOf(-1)
        private set
    var wordTime by mutableIntStateOf(0)
        private set
    var animating by mutableStateOf(false)

    private var lastFrameNanos = 0L
    private var positionMillis = 0.0
    private var nextBoundary = Long.MIN_VALUE
    private var nextLine = -1
    private var wordEnd = Long.MIN_VALUE

    init {
        seek(initial.positionMillis)
    }

    fun seek(position: Long) {
        lastFrameNanos = 0L
        positionMillis = position.toDouble()
        publish(position - offsetMillis)
    }

    /** Return false when further prediction would run ahead of a stalled or stopped output. */
    fun advance(sample: PlaybackState, frameNanos: Long): Boolean {
        if (sample.phase != PlaybackPhase.PLAYING || sample.positionSampleNanos == 0L) {
            seek(sample.positionMillis)
            return false
        }
        val age = (frameNanos - sample.positionSampleNanos).coerceAtLeast(0L)
        val speed = sample.playbackSpeed.toDouble()
        val target = sample.positionMillis + age.coerceAtMost(MAX_PREDICTION_NANOS) * speed / 1_000_000
        val step = (frameNanos - lastFrameNanos).coerceAtLeast(0L) * speed / 1_000_000
        val predicted = positionMillis + step
        val error = target - predicted
        // Spread small playback-head timing errors across frames without reversing the sweep.
        positionMillis = if (lastFrameNanos == 0L || abs(error) >= 80 || age >= MAX_PREDICTION_NANOS) {
            target
        } else {
            predicted + error.coerceIn(-step * 0.1, step * 0.1)
        }
        if (sample.durationMillis > 0) positionMillis = positionMillis.coerceAtMost(sample.durationMillis.toDouble())
        lastFrameNanos = frameNanos
        publish(positionMillis.roundToLong() - offsetMillis)
        return age < MAX_PREDICTION_NANOS && (sample.durationMillis <= 0 || positionMillis < sample.durationMillis)
    }

    // Wake one player update early so the first syllable following a gap starts on its own frame.
    fun animationLine(speed: Float): Int {
        val time = wordTime
        if (time < wordEnd) return activeIndex
        val upcoming = lines.getOrNull(nextLine) ?: return -1
        return if (upcoming.words.isNotEmpty() && upcoming.timeMillis - time <= FRAME_LEAD_MILLIS * speed) nextLine else -1
    }

    private fun publish(time: Long) {
        // Only the active renderer observes wordTime. Revisit the list at line boundaries or seeks.
        if (time >= nextBoundary || time < wordTime) {
            activeIndex = timeline.activeIndex(time)
            anchorIndex = timeline.anchorIndex(time)
            val start = lines.getOrNull(anchorIndex)?.timeMillis
            val next = if (start != null && time < start) start else timeline.nextTime(anchorIndex)
            nextLine = if (next == null) -1 else timeline.activeIndex(next)
            val line = lines.getOrNull(activeIndex)
            nextBoundary = minOf(next ?: Long.MAX_VALUE, line?.endMillis ?: Long.MAX_VALUE)
            val last = line?.words?.lastOrNull()
            wordEnd = if (last == null) Long.MIN_VALUE else {
                val sweepEnd = last.endMillis ?: line.endMillis ?: next ?: last.timeMillis
                maxOf(sweepEnd, last.timeMillis + KARAOKE_LIFT_MILLIS)
            }
        }
        wordTime = time.toAccompanistTime()
    }
}
