package com.moriafly.universeplayer.playback

import kotlin.math.pow

class AudioSpectrogram(
    val columns: Int,
    val bands: Int,
    val channelViews: Int,
    val minimumHz: Double,
    val maximumHz: Double,
    val framesPerColumn: Long,
    private val pixels: ByteArray,
) {
    init {
        require(columns in 1..1_024 && bands in 1..192 && channelViews in 1..8)
        require(minimumHz > 0.0 && maximumHz.isFinite() && maximumHz > minimumHz && framesPerColumn > 0L)
        require(pixels.size == columns * bands * channelViews)
    }

    fun bandCenterHz(band: Int): Double = minimumHz * (maximumHz / minimumHz).pow((band + 0.5) / bands)

    fun level(column: Int, band: Int, channel: Int? = null): Int {
        val offset = column * bands * channelViews + band
        return if (channel == null) {
            (0 until channelViews).maxOf { pixels[offset + it * bands].toInt() and 0xff }
        } else {
            pixels[offset + channel * bands].toInt() and 0xff
        }
    }

    fun encodedLevels(): ByteArray = pixels.copyOf()

    override fun equals(other: Any?): Boolean = other is AudioSpectrogram &&
        columns == other.columns && bands == other.bands && channelViews == other.channelViews &&
        minimumHz == other.minimumHz && maximumHz == other.maximumHz && framesPerColumn == other.framesPerColumn &&
        pixels.contentEquals(other.pixels)

    override fun hashCode(): Int {
        var result = columns
        result = 31 * result + bands
        result = 31 * result + channelViews
        result = 31 * result + minimumHz.hashCode()
        result = 31 * result + maximumHz.hashCode()
        result = 31 * result + framesPerColumn.hashCode()
        return 31 * result + pixels.contentHashCode()
    }

    companion object {
        fun decibels(level: Int): Float = -120f + level / 2f
    }
}
