package com.moriafly.universeplayer.data.playback.queue

import androidx.annotation.StringRes
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.library.Song

internal enum class RepeatMode(@StringRes val label: Int) {
    OFF(R.string.repeat_off),
    ALL(R.string.repeat_all),
    ONE(R.string.repeat_one),
}

internal data class QueueEntry(val key: Long, val song: Song, val fromAutoplay: Boolean = false)

internal data class PlaybackQueue(
    val entries: List<QueueEntry> = emptyList(),
    val index: Int = -1,
    val repeat: RepeatMode = RepeatMode.OFF,
    val shuffled: Boolean = false,
    val sleepUntil: Long? = null,
    val loopAll: Boolean = repeat == RepeatMode.ALL,
) {
    val current: QueueEntry? get() = entries.getOrNull(index)

    fun nextIndex(automatic: Boolean): Int? = when {
        current == null -> null
        automatic && repeat == RepeatMode.ONE -> index
        index + 1 < entries.size -> index + 1
        repeat == RepeatMode.ALL -> 0
        else -> null
    }
}
