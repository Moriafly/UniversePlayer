// The Kotlin decoder is independently written; its encoded code tables are adapted from zlib contrib/blast. Original notice follows.
// /* blast.h -- interface for blast.c
//   Copyright (C) 2003, 2012, 2013 Mark Adler
//   version 1.3, 24 Aug 2013
//
//   This software is provided 'as-is', without any express or implied
//   warranty.  In no event will the author be held liable for any damages
//   arising from the use of this software.
//
//   Permission is granted to anyone to use this software for any purpose,
//   including commercial applications, and to alter it and redistribute it
//   freely, subject to the following restrictions:
//
//   1. The origin of this software must not be misrepresented; you must not
//      claim that you wrote the original software. If you use this software
//      in a product, an acknowledgment in the product documentation would be
//      appreciated but is not required.
//   2. Altered source versions must be plainly marked as such, and must not be
//      misrepresented as being the original software.
//   3. This notice may not be removed or altered from any source distribution.
//
//   Mark Adler    madler@alumni.caltech.edu
//  */

package com.moriafly.universeplayer.lyrics

// PKWARE DCL format tables documented by Mark Adler in zlib contrib/blast/blast.c.
// Kotlin decoder below is an independent bounded implementation; the encoded
// length tables and numeric format constants are supplied by that reference.
private val finaleDclLengthBase = intArrayOf(3,2,4,5,6,7,8,9,10,12,16,24,40,72,136,264)
private val finaleDclLengthExtra = intArrayOf(0,0,0,0,0,0,0,0,1,2,3,4,5,6,7,8)
private val finaleDclLiteralCode = FinaleDclCode(intArrayOf(11,124,8,7,28,7,188,13,76,4,10,8,12,10,12,10,8,23,8,9,7,6,7,8,7,6,55,8,23,24,12,11,7,9,11,12,6,7,22,5,7,24,6,11,9,6,7,22,7,11,38,7,9,8,25,11,8,11,9,12,8,12,5,38,5,38,5,11,7,5,6,21,6,10,53,8,7,24,10,27,44,253,253,253,252,252,252,13,12,45,12,45,12,61,12,45,44,173))
private val finaleDclLengthCode = FinaleDclCode(intArrayOf(2,35,36,53,38,23))
private val finaleDclDistanceCode = FinaleDclCode(intArrayOf(2,20,53,230,247,151,248))

private class FinaleDclCode(run: IntArray) {
    val counts = IntArray(14)
    private val widths = run.flatMap { List((it ushr 4) + 1) { _ -> it and 15 } }
    val symbols: IntArray

    init {
        widths.forEach { counts[it]++ }
        symbols = widths.indices.sortedBy { widths[it] }.toIntArray()
    }
}

private class FinaleDclBits(private val source: ByteArray, private var start: Int, private val end: Int) {
    private var valid = 0
    private var accum = 0

    fun next(n: Int): Int {
        while (valid < n) {
            require(start < end)
            accum = accum or ((source[start++].toInt() and 255) shl valid)
            valid += 8
        }
        val result = accum and ((1 shl n) - 1)
        accum = accum ushr n
        valid -= n
        return result
    }

    fun symbol(table: FinaleDclCode): Int {
        var prefix = 0
        var first = 0
        var group = 0
        for (width in 1 until table.counts.size) {
            prefix = (prefix shl 1) or (1 xor next(1))
            val count = table.counts[width]
            if (prefix - first in 0 until count) return table.symbols[group + prefix - first]
            group += count
            first = (first + count) shl 1
        }
        error("invalid Finale DCL code")
    }
}

internal fun decodeFinaleDclText(data: ByteArray, start: Int, end: Int, limit: Int): ByteArray {
    require(start in 0..end - 2 && end <= data.size && limit in 1..2 * 1024 * 1024)
    val coded = data[start].toInt() and 255
    val dictionaryBits = data[start + 1].toInt() and 255
    require(coded in 0..1 && dictionaryBits in 4..6)
    val input = FinaleDclBits(data, start + 2, end)
    var out = ByteArray(minOf(limit, 4096))
    var used = 0
    fun reserve(bytes: Int) {
        require(bytes <= limit - used)
        if (used + bytes > out.size) out = out.copyOf(minOf(limit, maxOf(out.size * 2, used + bytes)))
    }
    while (true) {
        if (input.next(1) == 0) {
            reserve(1)
            out[used++] = (if (coded == 1) input.symbol(finaleDclLiteralCode) else input.next(8)).toByte()
        } else {
            val symbol = input.symbol(finaleDclLengthCode)
            val length = finaleDclLengthBase[symbol] + input.next(finaleDclLengthExtra[symbol])
            if (length == 519) return out.copyOf(used)
            val bits = if (length == 2) 2 else dictionaryBits
            val distance = (input.symbol(finaleDclDistanceCode) shl bits) + input.next(bits) + 1
            require(distance in 1..used)
            reserve(length)
            repeat(length) { out[used] = out[used - distance]; used++ }
        }
    }
}
