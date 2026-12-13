/*
Ported from https://github.com/jixunmoe-go/qrc/tree/866e996416b0cec7bef648400633f6483c4200d5

MIT License

Copyright (c) 2023 Jixun Wu

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

*/
package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream

private val localQrcMagic = byteArrayOf(
    0x98.toByte(), 0x25, 0xb0.toByte(), 0xac.toByte(), 0xe3.toByte(), 0x02,
    0x83.toByte(), 0x68, 0xe8.toByte(), 0xfc.toByte(), 0x6c,
)
private const val maxLocalQrcBytes = 1_048_576

fun hasBinaryQrcHeader(bytes: ByteArray): Boolean =
    bytes.size >= localQrcMagic.size && localQrcMagic.indices.all { bytes[it] == localQrcMagic[it] }

/** Decode only a local QQ Music QRC file, not a headerless network payload. */
fun decodeBinaryQrc(bytes: ByteArray): String? {
    if (!hasBinaryQrcHeader(bytes) || bytes.size > maxLocalQrcBytes) return null
    val bodySize = bytes.size - localQrcMagic.size
    if (bodySize == 0 || bodySize % Long.SIZE_BYTES != 0) return null
    val decoded = ByteArray(bodySize) { index ->
        val fileOffset = index + localQrcMagic.size
        val maskIndex = (if (fileOffset > 0x7fff) fileOffset % 0x7fff else fileOffset) and 0x7f
        (bytes[fileOffset].toInt() xor qmcMask[maskIndex]).toByte()
    }
    val buffer = ByteBuffer.wrap(decoded).order(ByteOrder.LITTLE_ENDIAN)
    for (i in decoded.indices step Long.SIZE_BYTES) {
        var block = buffer.getLong(i)
        for (key in qrcSchedules) block = qrcTransform(block, key)
        buffer.putLong(i, block)
    }
    return try {
        val output = ByteArrayOutputStream()
        val block = ByteArray(8192)
        InflaterInputStream(ByteArrayInputStream(decoded)).use { input ->
            while (true) {
                val count = input.read(block)
                if (count == -1) break
                if (output.size() + count > maxLocalQrcBytes) return null
                output.write(block, 0, count)
            }
        }
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray()))
            .toString().removePrefix("\uFEFF")
    } catch (_: IOException) {
        null
    }
}

private val qrcSchedules by lazy {
    listOf(
        qrcSubkeys("!@#)(NHL", encrypt = false),
        qrcSubkeys("123ZXC!@", encrypt = true),
        qrcSubkeys("!@#)(*$%", encrypt = false),
    )
}

private fun qrcSubkeys(ascii: String, encrypt: Boolean): LongArray {
    val key = ByteBuffer.wrap(ascii.encodeToByteArray()).order(ByteOrder.LITTLE_ENDIAN).long
    val initial = qrcKeyPermutation.apply(key)
    var low = initial.toInt()
    var high = (initial ushr 32).toInt()
    val result = LongArray(16)
    for ((round, shift) in roundShifts.withIndex()) {
        low = (low shl shift) or ((low ushr (28 - shift)) and -16)
        high = (high shl shift) or ((high ushr (28 - shift)) and -16)
        result[if (encrypt) round else 15 - round] = qrcKeyCompression.apply(join(high, low))
    }
    return result
}

private fun join(high: Int, low: Int): Long =
    (high.toLong() shl 32) or (low.toLong() and 0xffffffffL)

private fun qrcTransform(block: Long, subkeys: LongArray): Long {
    var state = qrcInitialPermutation.apply(block)
    for (key in subkeys) {
        val right = (state ushr 32).toInt()
        val expanded = qrcExpansion.apply(join(right, right)) xor key
        var value = 0
        for (i in sBoxShifts.indices) {
            val index = ((expanded ushr sBoxShifts[i]) and 63).toInt()
            value = (value shl 4) or qrcSboxes[i][index]
        }
        val next = qrcRoundPermutation.apply(value.toLong() and 0xffffffffL).toInt() xor state.toInt()
        state = join(next, right)
    }
    return qrcFinalPermutation.apply(java.lang.Long.rotateLeft(state, 32))
}

/**
 * QQ's legacy DES variant lays bits out in separately numbered 32-bit halves.
 * Compile its fixed permutations into byte lookup tables once for bounded import cost.
 */
private class QrcPermutation(indices: IntArray, splitHalves: Boolean = true) {
    private val lookup = Array(8) { LongArray(256) }

    init {
        val bitMasks = Array(8) { LongArray(8) }
        for ((output, inputNumber) in indices.withIndex()) {
            val input = inputNumber xor 31
            val outputNumber = if (splitHalves && output >= indices.size / 2) {
                32 + output - indices.size / 2
            } else output
            bitMasks[input / 8][input % 8] = bitMasks[input / 8][input % 8] or (1L shl (outputNumber xor 31))
        }
        for (byte in lookup.indices) for (value in 1..255) {
            val low = Integer.numberOfTrailingZeros(value)
            lookup[byte][value] = lookup[byte][value and (value - 1)] or bitMasks[byte][low]
        }
    }

    fun apply(input: Long): Long {
        var value = input
        var result = 0L
        for (table in lookup) {
            result = result or table[value.toInt() and 255]
            value = value ushr 8
        }
        return result
    }
}

private val qmcMask = intArrayOf(
    195, 74, 214, 202, 144, 103, 247, 82, 216, 161, 102, 98, 159, 91, 9, 0,
    195, 94, 149, 35, 159, 19, 17, 126, 216, 146, 63, 188, 144, 187, 116, 14,
    195, 71, 116, 61, 144, 170, 63, 81, 216, 244, 17, 132, 159, 222, 149, 29,
    195, 198, 9, 213, 159, 250, 102, 249, 216, 240, 247, 160, 144, 161, 214, 243,
    195, 243, 214, 161, 144, 160, 247, 240, 216, 249, 102, 250, 159, 213, 9, 198,
    195, 29, 149, 222, 159, 132, 17, 244, 216, 81, 63, 170, 144, 61, 116, 71,
    195, 14, 116, 187, 144, 188, 63, 146, 216, 126, 17, 19, 159, 35, 149, 94,
    195, 0, 9, 91, 159, 98, 102, 161, 216, 82, 247, 103, 144, 202, 214, 74,
)

private val roundShifts = intArrayOf(
    1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1,
)

private val sBoxShifts = intArrayOf(
    26, 20, 14, 8, 58, 52, 46, 40,
)

private val qrcSboxes = arrayOf(
    intArrayOf(
        14, 0, 4, 15, 13, 7, 1, 4, 2, 14, 15, 2, 11, 13, 8, 1,
        3, 10, 10, 6, 6, 12, 12, 11, 5, 9, 9, 5, 0, 3, 7, 8,
        4, 15, 1, 12, 14, 8, 8, 2, 13, 4, 6, 9, 2, 1, 11, 7,
        15, 5, 12, 11, 9, 3, 7, 14, 3, 10, 10, 0, 5, 6, 0, 13,
    ),
    intArrayOf(
        15, 3, 1, 13, 8, 4, 14, 7, 6, 15, 11, 2, 3, 8, 4, 15,
        9, 12, 7, 0, 2, 1, 13, 10, 12, 6, 0, 9, 5, 11, 10, 5,
        0, 13, 14, 8, 7, 10, 11, 1, 10, 3, 4, 15, 13, 4, 1, 2,
        5, 11, 8, 6, 12, 7, 6, 12, 9, 0, 3, 5, 2, 14, 15, 9,
    ),
    intArrayOf(
        10, 13, 0, 7, 9, 0, 14, 9, 6, 3, 3, 4, 15, 6, 5, 10,
        1, 2, 13, 8, 12, 5, 7, 14, 11, 12, 4, 11, 2, 15, 8, 1,
        13, 1, 6, 10, 4, 13, 9, 0, 8, 6, 15, 9, 3, 8, 0, 7,
        11, 4, 1, 15, 2, 14, 12, 3, 5, 11, 10, 5, 14, 2, 7, 12,
    ),
    intArrayOf(
        7, 13, 13, 8, 14, 11, 3, 5, 0, 6, 6, 15, 9, 0, 10, 3,
        1, 4, 2, 7, 8, 2, 5, 12, 11, 1, 12, 10, 4, 14, 15, 9,
        10, 3, 6, 15, 9, 0, 0, 6, 12, 10, 11, 10, 7, 13, 13, 8,
        15, 9, 1, 4, 3, 5, 14, 11, 5, 12, 2, 7, 8, 2, 4, 14,
    ),
    intArrayOf(
        2, 14, 12, 11, 4, 2, 1, 12, 7, 4, 10, 7, 11, 13, 6, 1,
        8, 5, 5, 0, 3, 15, 15, 10, 13, 3, 0, 9, 14, 8, 9, 6,
        4, 11, 2, 8, 1, 12, 11, 7, 10, 1, 13, 14, 7, 2, 8, 13,
        15, 6, 9, 15, 12, 0, 5, 9, 6, 10, 3, 4, 0, 5, 14, 3,
    ),
    intArrayOf(
        12, 10, 1, 15, 10, 4, 15, 2, 9, 7, 2, 12, 6, 9, 8, 5,
        0, 6, 13, 1, 3, 13, 4, 14, 14, 0, 7, 11, 5, 3, 11, 8,
        9, 4, 14, 3, 15, 2, 5, 12, 2, 9, 8, 5, 12, 15, 3, 10,
        7, 11, 0, 14, 4, 1, 10, 7, 1, 6, 13, 0, 11, 8, 6, 13,
    ),
    intArrayOf(
        4, 13, 11, 0, 2, 11, 14, 7, 15, 4, 0, 9, 8, 1, 13, 10,
        3, 14, 12, 3, 9, 5, 7, 12, 5, 2, 10, 15, 6, 8, 1, 6,
        1, 6, 4, 11, 11, 13, 13, 8, 12, 1, 3, 4, 7, 10, 14, 7,
        10, 9, 15, 5, 6, 0, 8, 15, 0, 14, 5, 2, 9, 3, 2, 12,
    ),
    intArrayOf(
        13, 1, 2, 15, 8, 13, 4, 8, 6, 10, 15, 3, 11, 7, 1, 4,
        10, 12, 9, 5, 3, 6, 14, 11, 5, 0, 0, 14, 12, 9, 7, 2,
        7, 2, 11, 1, 4, 14, 1, 7, 9, 4, 12, 10, 14, 8, 2, 13,
        0, 15, 6, 12, 10, 9, 13, 0, 15, 3, 3, 5, 5, 6, 8, 11,
    ),
)

private val qrcInitialPermutation = QrcPermutation(intArrayOf(
    57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3,
    61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7,
    56, 48, 40, 32, 24, 16, 8, 0, 58, 50, 42, 34, 26, 18, 10, 2,
    60, 52, 44, 36, 28, 20, 12, 4, 62, 54, 46, 38, 30, 22, 14, 6,
))

private val qrcFinalPermutation = QrcPermutation(intArrayOf(
    39, 7, 47, 15, 55, 23, 63, 31, 38, 6, 46, 14, 54, 22, 62, 30,
    37, 5, 45, 13, 53, 21, 61, 29, 36, 4, 44, 12, 52, 20, 60, 28,
    35, 3, 43, 11, 51, 19, 59, 27, 34, 2, 42, 10, 50, 18, 58, 26,
    33, 1, 41, 9, 49, 17, 57, 25, 32, 0, 40, 8, 48, 16, 56, 24,
))

private val qrcKeyPermutation = QrcPermutation(intArrayOf(
    56, 48, 40, 32, 24, 16, 8, 0, 57, 49, 41, 33, 25, 17, 9, 1,
    58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35, 62, 54, 46, 38,
    30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 60, 52, 44, 36,
    28, 20, 12, 4, 27, 19, 11, 3,
))

private val qrcKeyCompression = QrcPermutation(intArrayOf(
    13, 16, 10, 23, 0, 4, 2, 27, 14, 5, 20, 9, 22, 18, 11, 3,
    25, 7, 15, 6, 26, 19, 12, 1, 45, 56, 35, 41, 51, 59, 34, 44,
    55, 49, 37, 52, 48, 53, 43, 60, 38, 57, 50, 46, 54, 40, 33, 36,
))

private val qrcExpansion = QrcPermutation(intArrayOf(
    31, 0, 1, 2, 3, 4, 3, 4, 5, 6, 7, 8, 7, 8, 9, 10,
    11, 12, 11, 12, 13, 14, 15, 16, 15, 16, 17, 18, 19, 20, 19, 20,
    21, 22, 23, 24, 23, 24, 25, 26, 27, 28, 27, 28, 29, 30, 31, 0,
))

private val qrcRoundPermutation = QrcPermutation(intArrayOf(
    15, 6, 19, 20, 28, 11, 27, 16, 0, 14, 22, 25, 4, 17, 30, 9,
    1, 7, 23, 13, 31, 26, 2, 8, 18, 12, 29, 5, 21, 10, 3, 24,
), splitHalves = false)

