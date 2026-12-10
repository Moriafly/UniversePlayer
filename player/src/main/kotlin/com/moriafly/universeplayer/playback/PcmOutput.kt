package com.moriafly.universeplayer.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.IOException
import java.nio.ByteBuffer

internal class PcmOutput private constructor(
    private val track: AudioTrack,
    private val bytesPerFrame: Int,
    override val format: PlaybackFormat.Pcm,
) : AudioOutput {
    private var bytesWritten = 0L
    private var framesPlayed = 0L
    private var lastHead = 0
    private var lastAdvanceMs = 0L

    override fun setPlaying(playing: Boolean) {
        if (playing) {
            lastAdvanceMs = SystemClock.elapsedRealtime()
            track.play()
        } else {
            track.pause()
        }
    }

    override fun write(buffer: ByteBuffer): Int {
        val written = track.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        if (written < 0) throw IOException("AudioTrack write failed ($written)")
        bytesWritten += written
        updateHead()
        return written
    }

    override fun drain(): Boolean {
        updateHead()
        return framesPlayed >= bytesWritten / bytesPerFrame
    }

    private fun updateHead() {
        val head = track.playbackHeadPosition
        val now = SystemClock.elapsedRealtime()
        if (head != lastHead) {
            framesPlayed += (head - lastHead).toUInt().toLong()
            lastHead = head
            lastAdvanceMs = now
        } else if (now - lastAdvanceMs > 5_000) {
            throw IOException("AudioTrack playback head stopped advancing")
        }
    }

    override suspend fun close() {
        track.release()
    }

    companion object {
        fun open(
            format: DecodedFormat.Pcm,
            attributes: AudioAttributes,
        ): PcmOutput {
            val channelMask = if (format.channels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }
            val encoding = AudioFormat.ENCODING_PCM_FLOAT
            val minimum = AudioTrack.getMinBufferSize(format.sampleRateHz, channelMask, encoding)
            if (minimum <= 0) throw IOException("AudioTrack rejected the PCM format ($minimum)")
            val bytesPerFrame = format.channels * Float.SIZE_BYTES
            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(encoding)
                        .setSampleRate(format.sampleRateHz)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(minimum, format.sampleRateHz / 20 * bytesPerFrame))
                .build()
            try {
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    throw IOException("Unable to initialize AudioTrack")
                }
                // Files shorter than the default start threshold must still play.
                track.setStartThresholdInFrames(1)
            } catch (error: Exception) {
                track.release()
                throw error
            }
            return PcmOutput(
                track = track,
                bytesPerFrame = bytesPerFrame,
                format = PlaybackFormat.Pcm(
                    sampleRateHz = track.sampleRate,
                    channels = track.channelCount,
                    fromDsd = format.fromDsd,
                ),
            )
        }
    }
}
