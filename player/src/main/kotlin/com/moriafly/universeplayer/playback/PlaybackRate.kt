package com.moriafly.universeplayer.playback

import kotlin.math.pow

data class PlaybackRate(
    val speedPercent: Int = 100,
    val pitchSemitones: Int = 0,
) {
    init {
        require(speedPercent in SPEED_RANGE)
        require(pitchSemitones in PITCH_RANGE)
    }

    val speed: Float get() = speedPercent / 100f
    val pitch: Float get() = 2.0.pow(pitchSemitones / 12.0).toFloat()

    companion object {
        val SPEED_RANGE = 50..200
        val PITCH_RANGE = -12..12
    }
}
