package com.moriafly.universeplayer.lyrics

import kotlin.math.roundToLong

private val clockTime = Regex("""^(\d{1,8}):([0-5]\d):([0-5]\d)(?:\.(\d{1,9})|:(\d{1,5})(?:\.(\d{1,5}))?)?$""")
private val minuteClock = Regex("""^(\d{1,6}):(\d{1,2})(?:\.(\d{1,9}))?$""")
private val offsetTime = Regex("""^(\d{1,12}(?:\.\d{1,9})?)(ms|h|m|s|f|t)?$""")

/** Media-clock subset shared by TTML, DFXP, TTML2 and iTunes Timed Text. */
internal class TtmlTiming(
    frameRate: String? = null,
    multiplier: String? = null,
    subFrameRate: String? = null,
    tickRate: String? = null,
    timeBase: String? = null,
    dropMode: String? = null,
) {
    private val nominal = frameRate.positiveRate() ?: 30L
    private val subFrames = subFrameRate.positiveRate() ?: 1L
    private val factor = multiplier?.trim()?.split(Regex("""\s+"""))?.let {
        if (it.size != 2) return@let null
        val numerator = it[0].positiveRate() ?: return@let null
        val denominator = it[1].positiveRate() ?: return@let null
        numerator.toDouble() / denominator
    } ?: 1.0
    private val frames = nominal * factor
    private val ticks = tickRate.positiveRate()?.toDouble() ?: if (frameRate.positiveRate() != null) frames * subFrames else 1.0
    private val supportsFrameClock = (dropMode == null || dropMode == "nonDrop") && timeBase != "clock"

    fun parse(source: String): Long? {
        val value = source.trim()
        clockTime.matchEntire(value)?.let { m ->
            val (h, min, s, decimal, frame, sub) = m.destructured
            var total = h.toLong() * 3600 + min.toLong() * 60 + s.toLong().toDouble()
            if (decimal.isNotEmpty()) total += ("0." + decimal).toDouble()
            if (frame.isNotEmpty()) {
                if (!supportsFrameClock) return null
                val f = frame.toLong().takeIf { it < nominal } ?: return null
                val subFrame = sub.toLongOrNull() ?: 0L
                if (subFrame >= subFrames) return null
                total = if (timeBaseForSmpte) (total * nominal + f + subFrame.toDouble() / subFrames) / frames
                else total + (f + subFrame.toDouble() / subFrames) / frames
            }
            return total.milliseconds()
        }
        // Keep the prior parser's permissive mm:ss form for existing lyric files.
        minuteClock.matchEntire(value)?.let { m ->
            val seconds = m.groupValues[2].toLong().takeIf { it < 60 } ?: return null
            val decimal = m.groupValues[3].takeIf { it.isNotEmpty() }?.let { ("0." + it).toDouble() } ?: 0.0
            return (m.groupValues[1].toLong() * 60 + seconds + decimal).milliseconds()
        }
        val (number, unit) = offsetTime.matchEntire(value)?.destructured ?: return null
        val n = number.toDouble()
        return when (unit) {
            "h" -> n * 3600
            "m" -> n * 60
            "ms" -> n / 1000
            "f" -> n / frames
            "t" -> n / ticks
            else -> n
        }.milliseconds()
    }
    private val timeBaseForSmpte = timeBase == "smpte"
}

private fun String?.positiveRate(): Long? = this?.trim()?.toLongOrNull()?.takeIf { it in 1..1_000_000 }

private fun Double.milliseconds(): Long? =
    (this * 1000).takeIf { it.isFinite() && it >= 0 && it < Long.MAX_VALUE.toDouble() }?.roundToLong()
