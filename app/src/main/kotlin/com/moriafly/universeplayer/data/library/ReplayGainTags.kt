package com.moriafly.universeplayer.data.library

import com.moriafly.universeplayer.playback.MeasuredReplayGain
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal fun MeasuredReplayGain.fileTags(file: File): Map<String, String> {
    val opus = file.isOggOpus()
    return buildMap {
        track?.let { putAdjustment("TRACK", it, opus) }
        album?.let { putAdjustment("ALBUM", it, opus) }
    }
}

private fun MutableMap<String, String>.putAdjustment(scope: String, adjustment: ReplayGainAdjustment, opus: Boolean) {
    val gainKey = "REPLAYGAIN_${scope}_GAIN"
    val peakKey = "REPLAYGAIN_${scope}_PEAK"
    if (opus) {
        val r128 = ((adjustment.gainDb - 5.0) * 256.0).roundToInt()
        require(r128 in Short.MIN_VALUE..Short.MAX_VALUE)
        put("R128_${scope}_GAIN", r128.toString())
        put(gainKey, "")
        put(peakKey, "")
    } else {
        put(gainKey, String.format(Locale.ROOT, "%+.2f dB", adjustment.gainDb))
        put(peakKey, adjustment.peak?.let { String.format(Locale.ROOT, "%.8f", it) }.orEmpty())
    }
}

private fun File.isOggOpus(): Boolean = inputStream().buffered().use { stream ->
    val header = stream.readNBytes(27)
    if (header.size != 27 || !header.copyOfRange(0, 4).contentEquals("OggS".encodeToByteArray())) {
        return@use false
    }
    val segments = header[26].toInt() and 0xff
    stream.skipNBytes(segments.toLong())
    stream.readNBytes(8).contentEquals("OpusHead".encodeToByteArray())
}
