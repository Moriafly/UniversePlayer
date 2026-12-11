package com.moriafly.universeplayer.lyrics

class LyricTimeline(private val lines: List<LyricLine>) {
    private val timed = lines.indices.filter { lines[it].timeMillis >= 0 }

    fun nextTime(index: Int): Long? {
        val active = timed.binarySearch(index)
        return if (active < 0) null else timed.getOrNull(active + 1)?.let { lines[it].timeMillis }
    }

    fun activeIndex(position: Long, delayMillis: Long = 0): Int {
        val elapsed = position - delayMillis
        val index = indexAt(elapsed) ?: return -1
        return index.takeIf { lines[it].endMillis?.let { end -> elapsed < end } != false } ?: -1
    }

    fun anchorIndex(position: Long, delayMillis: Long = 0): Int =
        indexAt(position - delayMillis) ?: timed.firstOrNull() ?: -1

    private fun indexAt(elapsed: Long): Int? {
        if (elapsed < 0) return null
        val result = timed.binarySearchBy(elapsed) { lines[it].timeMillis }
        return timed.getOrNull(if (result >= 0) result else -result - 2)
    }
}
