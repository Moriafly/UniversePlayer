package com.moriafly.universeplayer.data.library

import java.io.DataInputStream
import java.io.InputStream

internal object FlacCueSheet {
    fun read(stream: InputStream): CueSheet? {
        val input = DataInputStream(stream.buffered())
        if (input.readInt() != 0x664c6143) return null // fLaC
        val streamInfoHeader = input.readInt()
        if (streamInfoHeader and 0x7fff_ffff != 34 || streamInfoHeader < 0) return null
        input.skipExactly(10)
        val sampleRate = input.readInt().ushr(12)
        if (sampleRate <= 0) return null
        input.skipExactly(20)
        while (true) {
            val header = input.readInt()
            val length = header and 0x00ff_ffff
            if (header.ushr(24) and 0x7f == 5) {
                if (length !in 396..MAX_LOCAL_TEXT_BYTES) return null
                val block = ByteArray(length)
                input.readFully(block)
                return parseBlock(DataInputStream(block.inputStream()), sampleRate)
            }
            if (header < 0) return null
            input.skipExactly(length)
        }
    }

    private fun parseBlock(input: DataInputStream, sampleRate: Int): CueSheet? {
        input.skipExactly(136) // Media catalog number and lead-in sample count
        val isCompactDisc = input.readUnsignedByte() and 0x80 != 0
        input.skipExactly(258)
        val trackCount = input.readUnsignedByte()
        if (trackCount < 2) return null
        val tracks = mutableListOf<CueSheet.Track>()
        val numbers = mutableSetOf<Int>()
        repeat(trackCount) { index ->
            val trackOffset = input.readLong().takeIf { it >= 0 } ?: return null
            val number = input.readUnsignedByte()
            input.skipExactly(12) // ISRC
            val audio = input.readUnsignedByte() and 0x80 == 0
            input.skipExactly(13)
            val indexes = input.readUnsignedByte()
            if (index == trackCount - 1) {
                val leadOut = if (isCompactDisc) 170 else 255
                val end = trackOffset.toMillis(sampleRate)
                if (number != leadOut || indexes != 0 || end == null ||
                    tracks.none(CueSheet.Track::audio) || end <= tracks.last().startMillis
                ) return null
                return CueSheet("", "", null, "", listOf(CueSheet.AudioFile("", tracks, end)))
            }
            if (number == 0 || indexes == 0 || !numbers.add(number)) return null
            var start = trackOffset
            repeat(indexes) {
                val offset = input.readLong()
                val indexNumber = input.readUnsignedByte()
                input.skipExactly(3)
                if (offset < 0 || offset > Long.MAX_VALUE - trackOffset) return null
                if (indexNumber == 1) start = trackOffset + offset
            }
            val millis = start.toMillis(sampleRate) ?: return null
            if (tracks.lastOrNull()?.startMillis?.let { it >= millis } == true) return null
            tracks.add(CueSheet.Track(number, "", "", millis, audio))
        }
        return null
    }

    private fun Long.toMillis(sampleRate: Int): Long? =
        takeIf { it <= Long.MAX_VALUE / 1_000 }?.let { it * 1_000 / sampleRate }

    private fun DataInputStream.skipExactly(count: Int) {
        var remaining = count
        while (remaining > 0) {
            remaining -= skipBytes(remaining)
            if (remaining > 0) {
                readUnsignedByte()
                remaining--
            }
        }
    }
}
