package com.moriafly.universeplayer.lyrics

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel

/**
 * Extracts only notes.chart and notes.mid, without opening audio or unpacking a directory.
 * The caller owns the channel. Invalid, unsupported and empty packages return an empty map.
 */
fun readYargSongLyricMembers(channel: SeekableByteChannel): Map<String, ByteArray> = try {
    YargLyricPackage(channel).readMembers()
} catch (_: IOException) {
    emptyMap()
} catch (_: IllegalArgumentException) {
    emptyMap()
}

private const val YARG_HEADER = 24
private const val MAX_DIRECTORY = 256 * 1024
private const val MAX_MEMBER = 2 * 1024 * 1024
private val memberNames = setOf("notes.chart", "notes.mid")

private class YargLyricPackage(private val channel: SeekableByteChannel) {
    private val size = channel.size() - YARG_HEADER
    private var salt = 0
    private var bias = 0
    private var step = 0

    private fun read(offset: Long, length: Int): ByteBuffer {
        val output = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        channel.position(offset)
        while (output.hasRemaining()) {
            if (channel.read(output) <= 0) throw IOException("Incomplete YARG song")
        }
        output.flip()
        return output
    }

    private fun decoded(offset: Long, length: Int): ByteBuffer {
        require(offset >= 0 && offset <= size && length <= size - offset)
        val buffer = read(offset + YARG_HEADER, length)
        val raw = buffer.array()
        for (i in raw.indices) {
            raw[i] = ((raw[i].toInt() - (offset + i).toInt() * step - bias) xor salt).toByte()
        }
        return buffer
    }

    fun readMembers(): Map<String, ByteArray> {
        if (size < 34) return emptyMap()
        val header = read(0, YARG_HEADER).array()
        if (!header.copyOfRange(0, 8).contentEquals("YARGSONG".encodeToByteArray())) return emptyMap()
        // The upstream wrapper's key-step arithmetic reduces to the ninth byte modulo 255.
        val advance = (header[8].toInt() and 255) % 255
        repeat(24) { i ->
            val j = i * advance
            val value = header[9 + j % 15].toInt() and 255
            salt += (value + i * 3298 + 88903) and 255
            bias -= header[9 + (j + 7001) % 15].toInt() and 255
            step += value
        }
        // Inner SNG v1; each listed member is XOR-masked from byte zero.
        val preamble = decoded(0, 34)
        val signature = ByteArray(6).also(preamble::get)
        if (!signature.contentEquals("SNGPKG".encodeToByteArray()) || preamble.int != 1) return emptyMap()
        val key = ByteArray(16).also(preamble::get)
        val metadataLength = preamble.long
        if (metadataLength < 8 || metadataLength > size - 42) return emptyMap()
        val indexOffset = 34 + metadataLength
        val indexLength = decoded(indexOffset, 8).long
        if (indexLength !in 8L..MAX_DIRECTORY.toLong() || indexLength > size - indexOffset - 8) return emptyMap()
        val directory = decoded(indexOffset + 8, indexLength.toInt())
        val count = directory.long
        if (count < 0 || count > directory.remaining() / 17) return emptyMap()
        val selected = mutableMapOf<String, Pair<Long, Int>>()
        val dataOffset = indexOffset + 8 + indexLength + 8 // v1 adds an eight-byte file-data length
        repeat(count.toInt()) {
            if (directory.remaining() < 17) return emptyMap()
            val nameLength = directory.get().toInt() and 255
            if (nameLength > directory.remaining() - 16) return emptyMap()
            val name = ByteArray(nameLength).also(directory::get).decodeToString().lowercase()
            val length = directory.long
            val position = directory.long
            if (name in memberNames && length in 1L..MAX_MEMBER.toLong()) {
                if (position < dataOffset || position > size || length > size - position || name in selected) {
                    return emptyMap()
                }
                selected[name] = position to length.toInt()
            }
        }
        if (directory.hasRemaining()) return emptyMap()
        return selected.mapValues { (_, item) ->
            val data = decoded(item.first, item.second).array()
            for (i in data.indices) data[i] = (data[i].toInt() xor key[i % 16].toInt() xor (i and 255)).toByte()
            data
        }
    }
}
