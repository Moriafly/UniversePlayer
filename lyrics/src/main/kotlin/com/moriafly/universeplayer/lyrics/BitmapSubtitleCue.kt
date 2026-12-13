package com.moriafly.universeplayer.lyrics

/** A cropped subtitle image, with ARGB pixels in row-major order. */
data class BitmapSubtitleCue(
    val startMillis: Long,
    val endMillis: Long?,
    val width: Int,
    val height: Int,
    val pixels: IntArray,
)

fun bitmapSubtitleCues(bytes: ByteArray): List<BitmapSubtitleCue> = decodePgsSubtitles(bytes)

fun vobSubCues(index: String, data: ByteArray): List<BitmapSubtitleCue> = decodeVobSubSubtitles(index, data)

fun cdgSubtitleCues(bytes: ByteArray): List<BitmapSubtitleCue> = decodeCdgSubtitles(bytes)
