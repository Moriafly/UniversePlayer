package com.moriafly.universeplayer.playback

data class PlaybackRange(val startMillis: Long, val endMillis: Long) {
    init {
        require(startMillis >= 0 && endMillis > startMillis)
    }

    internal fun clamp(positionMillis: Long): Long = positionMillis.coerceIn(startMillis, endMillis - 1)
}
