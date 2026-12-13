package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream

private const val IWA_MAX_DECODED = 16 * 1024 * 1024
private const val IWA_MAX_BODY = 1_048_576

// Schema and framing: https://github.com/obriensp/iWorkFileFormat/blob/master/Docs/index.md
// DocumentArchive.body_storage reference and StorageArchive body text:
// https://den-frie-vilje.github.io/cupertino-files/FORMAT.html
// Snappy block encoding: https://github.com/google/snappy/blob/main/format_description.txt
internal fun readPagesIwaLyrics(bytes: ByteArray): String? = try {
    val archives = iwaUnframe(bytes)
    val cursor = IwaCursor(archives)
    var bodyReference: Long? = null
    val storages = mutableMapOf<Long, IwaCursor>()
    var count = 0
    while (cursor.left > 0) {
        if (++count > 100_000) invalidIwa()
        val header = cursor.segment(cursor.length())
        val signals = ArrayList<Pair<Int, Int>>()
        var id: Long? = null
        header.fields { field, wire ->
            when {
                field == 1 && wire == 0 -> id = header.varint()
                field == 2 && wire == 2 -> {
                    val signal = header.segment(header.length())
                    var type: Int? = null
                    var size: Int? = null
                    signal.fields { n, w ->
                        when {
                            n == 1 && w == 0 -> type = signal.length()
                            n == 3 && w == 0 -> size = signal.length()
                            else -> signal.skip(w)
                        }
                    }
                    if (signals.size >= 1024) invalidIwa()
                    signals += (type ?: invalidIwa()) to (size ?: invalidIwa())
                }
                else -> header.skip(wire)
            }
        }
        val objectId = id
        for ((type, size) in signals) {
            val message = cursor.segment(size)
            if (type == 10000 && objectId == 1L) {
                message.fields { field, wire ->
                    if (field == 4 && wire == 2) {
                        val reference = message.segment(message.length())
                        reference.fields { refField, refWire ->
                            if (refField == 1 && refWire == 0) bodyReference = reference.varint()
                            else reference.skip(refWire)
                        }
                    } else message.skip(wire)
                }
            } else if (type == 2001 && objectId != null) {
                // Keep only cheap views (not copies). Ignore style and unrelated storage payloads.
                if (storages.size >= 10_000) invalidIwa()
                storages.putIfAbsent(objectId, message)
            }
        }
    }
    bodyReference?.let { storages[it] }?.let { storage ->
        var kind = 0L // BODY is the protobuf default.
        val text = StringBuilder()
        storage.fields { field, wire ->
            when {
                field == 1 && wire == 0 -> kind = storage.varint()
                field == 3 && wire == 2 -> {
                    val size = storage.length()
                    if (size > IWA_MAX_BODY - text.length) invalidIwa()
                    text.append(storage.utf8(size))
                }
                else -> storage.skip(wire)
            }
        }
        if (kind != 0L) null else text.toString().replace('\u2028', '\n').replace('\u2029', '\n')
            .filter { it == '\r' || it == '\n' || it == '\t' || (it >= ' ' && it !in "\uFFFC\uFFFE\uFFFF") }
            .trim().takeIf(String::isNotBlank)
    }
} catch (_: IllegalArgumentException) {
    null
} catch (_: java.nio.charset.CharacterCodingException) {
    null
}

private fun invalidIwa(): Nothing = throw IllegalArgumentException("Unsupported or malformed Apple Pages body")

internal class IwaCursor(private val bytes: ByteArray, private var at: Int = 0, private val limit: Int = bytes.size) {
    val left get() = limit - at
    fun fork() = IwaCursor(bytes, at, limit)
    fun take(size: Int): Int {
        if (size < 0 || size > left) invalidIwa()
        val start = at
        at += size
        return start
    }
    fun byte(): Int = bytes[take(1)].toInt() and 255
    fun little(size: Int): Long {
        var result = 0L
        repeat(size) { result = result or (byte().toLong() shl (8 * it)) }
        return result
    }
    fun varint(): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            val part = byte()
            if (shift == 63 && part > 1) invalidIwa()
            result = result or ((part and 127).toLong() shl shift)
            if (part < 128) return result
        }
        invalidIwa()
    }
    fun length(): Int = varint().takeIf { it in 0L..Int.MAX_VALUE }?.toInt() ?: invalidIwa()
    fun segment(size: Int): IwaCursor {
        val start = take(size)
        return IwaCursor(bytes, start, start + size)
    }
    fun utf8(size: Int): String {
        val start = take(size)
        return bytes.decodeToString(start, start + size, throwOnInvalidSequence = true)
    }
    fun copyTo(out: ByteArray, offset: Int, size: Int) {
        val start = take(size)
        bytes.copyInto(out, offset, start, start + size)
    }
    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> take(8)
            2 -> take(length())
            5 -> take(4)
            else -> invalidIwa()
        }
    }
    fun fields(action: (Int, Int) -> Unit) {
        while (left > 0) {
            val key = varint()
            if (key !in 8..0xffffffffL) invalidIwa()
            action((key ushr 3).toInt(), (key and 7).toInt())
        }
    }
}

internal fun iwaUnframe(bytes: ByteArray, maxDecoded: Int = IWA_MAX_DECODED): ByteArray {
    val input = IwaCursor(bytes)
    val output = ByteArrayOutputStream()
    var chunks = 0
    while (input.left > 0) {
        if (++chunks > 4096 || input.byte() != 0) invalidIwa()
        val compressed = input.segment(input.little(3).toInt())
        val uncompressed = compressed.length()
        if (uncompressed > minOf(maxDecoded - output.size(), 65536)) invalidIwa()
        val block = ByteArray(uncompressed)
        var written = 0
        while (compressed.left > 0) {
            val tag = compressed.byte()
            val kind = tag and 3
            if (kind == 0) {
                val code = tag ushr 2
                val length = (if (code < 60) code.toLong() else compressed.little(code - 59)) + 1
                if (length > block.size - written) invalidIwa()
                compressed.copyTo(block, written, length.toInt())
                written += length.toInt()
            } else {
                val length = if (kind == 1) ((tag ushr 2) and 7) + 4 else (tag ushr 2) + 1
                val offset = when (kind) {
                    1 -> ((tag and 224) shl 3).toLong() or compressed.little(1)
                    2 -> compressed.little(2)
                    else -> compressed.little(4)
                }
                if (offset !in 1L..written.toLong() || length > block.size - written) invalidIwa()
                // Overlapping Snappy copies are intentional (e.g. repeated characters).
                repeat(length) {
                    block[written] = block[written - offset.toInt()]
                    written++
                }
            }
        }
        if (written != block.size) invalidIwa()
        output.write(block)
    }
    return output.toByteArray()
}
