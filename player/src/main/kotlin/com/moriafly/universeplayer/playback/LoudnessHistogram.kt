package com.moriafly.universeplayer.playback

import kotlin.math.log10
import kotlin.math.pow

/** K-weighted 400 ms blocks on a 100 ms grid, binned in 0.1 LU from the -70 LUFS absolute gate. */
data class LoudnessHistogram(val binCounts: List<Int>) {
    init {
        require(binCounts.size % 2 == 0)
        for (offset in binCounts.indices step 2) {
            require(binCounts[offset] in 0 until BinCount && binCounts[offset + 1] > 0)
        }
    }

    companion object {
        private const val BinCount = 1_701
        private val binEnergy = DoubleArray(BinCount) { index -> 10.0.pow((-70.0 + (index + 0.5) / 10.0) / 10.0) }

        fun integratedLufs(histograms: Iterable<LoudnessHistogram>): Double? {
            val counts = LongArray(BinCount)
            for (histogram in histograms) {
                val pairs = histogram.binCounts
                for (offset in pairs.indices step 2) {
                    counts[pairs[offset]] += pairs[offset + 1].toLong()
                }
            }
            val absoluteMean = counts.meanEnergy(0.0) ?: return null
            return counts.meanEnergy(absoluteMean / 10.0)?.let { 10.0 * log10(it) }
        }

        private fun LongArray.meanEnergy(gate: Double): Double? {
            var total = 0.0
            var blocks = 0L
            for (bin in indices) {
                if (binEnergy[bin] >= gate) {
                    total += this[bin] * binEnergy[bin]
                    blocks += this[bin]
                }
            }
            return if (blocks > 0L) total / blocks else null
        }
    }
}
