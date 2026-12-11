package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer

internal interface AudioOutput {
    val format: PlaybackFormat

    fun setPlaying(playing: Boolean)
    fun write(buffer: ByteBuffer): Int
    fun drain(): Boolean
    val positionMillis: Long
    suspend fun close()
}
