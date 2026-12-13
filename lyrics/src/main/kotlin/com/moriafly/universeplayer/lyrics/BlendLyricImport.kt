package com.moriafly.universeplayer.lyrics

import com.github.luben.zstd.ZstdInputStreamNoFinalizer
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.zip.GZIPInputStream

private const val MAX_BLEND_BYTES = 512L * 1024 * 1024
private const val MAX_INFLATED_BLEND_BYTES = 128L * 1024 * 1024
private const val MAX_BLEND_ZSTD_WINDOW_LOG = 25
private const val MAX_BLEND_DNA_BYTES = 8 * 1024 * 1024
private const val MAX_BLEND_BODY_BYTES = 1_048_576
private const val MAX_BLEND_OUTPUT_BYTES = 1_048_576
private const val MAX_BLEND_BLOCKS = 250_000
private const val MAX_BLEND_ID_BLOCKS = 24_000
private const val MAX_BLEND_CURVE_DATA_BLOCKS = 32_000
private const val MAX_BLEND_RETURNED_BODIES = 4_096
private const val BLEND_OBJECT_FONT = 4

/**
 * Reads stored text from Blender FONT objects and their embedded Curve data. This does not
 * open linked .blend files, execute Text/Python datablocks, or evaluate the dependency graph.
 * Reads native Blender files and bounded gzip/Zstandard wrappers.
 */
fun decodeBlendLyrics(file: File): String? {
    try {
        if (!file.isFile || file.length() !in 1..MAX_BLEND_BYTES) return null
        val marker = file.inputStream().use { raw ->
            val header = ByteArray(4)
            var count = 0
            while (count < header.size) {
                val read = raw.read(header, count, header.size - count)
                if (read <= 0) return null
                count += read
            }
            header
        }
        return when {
            marker.contentEquals(byteArrayOf(66, 76, 69, 78)) -> readBlendFontObjects(file)
            marker[0] == 0x1f.toByte() && marker[1] == 0x8b.toByte() ->
                readCompressedBlend(file) { GZIPInputStream(it, 64 * 1024) }
            marker.contentEquals(byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte())) ->
                readCompressedBlend(file, ::boundedBlendZstd)
            else -> null
        }
    } catch (_: Exception) {
        return null
    } catch (_: LinkageError) {
        // Avoid losing the app process if a platform cannot load the optional native reader.
        return null
    }
}

private fun boundedBlendZstd(source: InputStream): InputStream {
    val reader = ZstdInputStreamNoFinalizer(source)
    return try {
        reader.setLongMax(MAX_BLEND_ZSTD_WINDOW_LOG)
    } catch (error: Exception) {
        runCatching { reader.close() }
        throw error
    }
}

private fun readCompressedBlend(file: File, unwrap: (InputStream) -> InputStream): String? {
    val temp = Files.createTempFile("universe-lyrics-", ".blend").toFile()
    try {
        file.inputStream().buffered().use { source ->
            unwrap(source).use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        blendCheck(n > 0 && n <= MAX_INFLATED_BLEND_BYTES - size)
                        output.write(buffer, 0, n)
                        size += n
                    }
                }
            }
        }
        return readBlendFontObjects(temp)
    } finally {
        temp.delete()
    }
}

private enum class BlendBlockMode(val bytes: Int, val pointerBytes: Int) {
    LEGACY32(20, 4), LEGACY64(24, 8), LARGE64(32, 8);
}

private data class BlendHeader(val mode: BlendBlockMode, val littleEndian: Boolean)

private data class BlendBlock(
    val code: String,
    val payload: Long,
    val size: Long,
    val old: Long,
    val dna: Int,
    val count: Long,
)

private class BlendCurveBlock(val id: BlendBlock) {
    val rawBlocks = mutableMapOf<Long, BlendBlock>()
    val duplicateAddresses = mutableSetOf<Long>()
}

private data class BlendField(val offset: Int, val bytes: Int, val pointer: Boolean)
private data class BlendStruct(val index: Int, val bytes: Int, val fields: Map<String, BlendField>)

private fun readBlendFontObjects(file: File): String? = RandomAccessFile(file, "r").use { input ->
    val disk = input.length()
    val header = readBlendHeader(input) ?: return@use null
    val objects = mutableListOf<BlendBlock>()
    val curves = hashMapOf<Long, BlendCurveBlock>()
    var owner: BlendCurveBlock? = null
    var dna: BlendBlock? = null
    var count = 0
    var rawCurveBlocks = 0
    val blockBytes = ByteArray(header.mode.bytes)
    while (input.filePointer <= disk - blockBytes.size) {
        blendCheck(++count <= MAX_BLEND_BLOCKS)
        input.readFully(blockBytes)
        val block = parseBlendBlock(blockBytes, input.filePointer, header)
        blendCheck(block.size >= 0 && block.size <= disk - block.payload)
        if (block.code == "ENDB") {
            blendCheck(block.size == 0L)
            break
        }
        if (block.code != "DATA") owner = null
        when (block.code) {
            "OB\u0000\u0000", "\u0000\u0000OB" -> {
                blendCheck(objects.size < MAX_BLEND_ID_BLOCKS)
                objects.add(block)
            }
            "CU\u0000\u0000", "\u0000\u0000CU" -> {
                blendCheck(curves.size < MAX_BLEND_ID_BLOCKS && block.old != 0L)
                val group = BlendCurveBlock(block)
                blendCheck(curves.put(block.old, group) == null)
                owner = group
            }
            "DNA1" -> {
                blendCheck(dna == null && block.size in 1L..MAX_BLEND_DNA_BYTES.toLong())
                dna = block
            }
            "DATA" -> {
                val curve = owner
                if (curve != null && block.old != 0L && block.dna == 0 && block.count == 1L &&
                    block.size in 1L..MAX_BLEND_BODY_BYTES.toLong()
                ) {
                    blendCheck(++rawCurveBlocks <= MAX_BLEND_CURVE_DATA_BLOCKS)
                    if (curve.rawBlocks.put(block.old, block) != null) curve.duplicateAddresses.add(block.old)
                }
            }
        }
        input.seek(block.payload + block.size)
    }

    // Don't accept data from a truncated document even when its DNA block was already read.
    if (blockBytes.decodeToString(0, 4) != "ENDB") return@use null
    val dnaBlock = dna ?: return@use null
    if (objects.isEmpty() || curves.isEmpty()) return@use null
    val bytes = ByteArray(dnaBlock.size.toInt())
    input.seek(dnaBlock.payload)
    input.readFully(bytes)
    val structs = readBlendDna(bytes, header)
    val obj = structs["Object"] ?: return@use null
    val curve = structs["Curve"] ?: return@use null
    val objectType = obj.fields["type"] ?: return@use null
    val objectData = obj.fields["data"] ?: return@use null
    val bodyPointer = curve.fields["str"] ?: return@use null
    blendCheck(!objectType.pointer && objectType.bytes in setOf(2, 4) &&
        objectData.pointer && objectData.bytes == header.mode.pointerBytes &&
        bodyPointer.pointer && bodyPointer.bytes == header.mode.pointerBytes)

    val seen = mutableSetOf<Long>()
    val output = mutableListOf<String>()
    var outputBytes = 0
    for (block in objects) {
        if (!matchesBlendId(block, obj)) continue
        val type = readBlendNumber(input, block.payload + objectType.offset, objectType.bytes, header.littleEndian)
        if (type != BLEND_OBJECT_FONT.toLong()) continue
        val curveAddress = readBlendNumber(input, block.payload + objectData.offset, objectData.bytes, header.littleEndian)
        if (!seen.add(curveAddress)) continue
        val group = curves[curveAddress] ?: continue
        if (!matchesBlendId(group.id, curve)) continue
        val str = readBlendNumber(input, group.id.payload + bodyPointer.offset, bodyPointer.bytes, header.littleEndian)
        if (str in group.duplicateAddresses) continue
        val data = group.rawBlocks[str] ?: continue
        val raw = ByteArray(data.size.toInt())
        input.seek(data.payload)
        input.readFully(raw)
        val end = raw.indexOf(0)
        if (end <= 0) continue
        // Each body is UTF-8. Non-text bytes are not substituted as made-up lyrics.
        val text = try {
            raw.decodeToString(0, end, throwOnInvalidSequence = true)
        } catch (_: java.nio.charset.CharacterCodingException) {
            continue
        }
        if (text.isBlank() || text.any { it.code < 32 && it !in "\n\r\t" }) continue
        if (output.size >= MAX_BLEND_RETURNED_BODIES || end + 1 > MAX_BLEND_OUTPUT_BYTES - outputBytes) break
        output.add(text.replace("\r\n", "\n").replace('\r', '\n'))
        outputBytes += end + 1
    }
    output.joinToString("\n").takeIf(String::isNotBlank)
}

private fun matchesBlendId(block: BlendBlock, definition: BlendStruct): Boolean =
    block.dna == definition.index && block.count == 1L && block.size >= definition.bytes

private fun readBlendHeader(input: RandomAccessFile): BlendHeader? {
    val header = ByteArray(12)
    input.readFully(header)
    if (header.decodeToString(0, 7) != "BLENDER") return null
    if (header[7].toInt().toChar() in "_-") {
        val endian = header[8].toInt().toChar()
        if (endian !in "vV" || !header.decodeToString(9, 12).all { it in '0'..'9' }) return null
        val mode = if (header[7] == '_'.code.toByte()) BlendBlockMode.LEGACY32 else BlendBlockMode.LEGACY64
        return BlendHeader(mode, endian == 'v')
    }
    if (header.decodeToString(7, 12) != "17-01") return null
    val suffix = ByteArray(5)
    input.readFully(suffix)
    if (suffix[0] != 'v'.code.toByte() || !suffix.decodeToString(1, 5).all { it in '0'..'9' }) return null
    return BlendHeader(BlendBlockMode.LARGE64, true)
}

private fun parseBlendBlock(bytes: ByteArray, payload: Long, header: BlendHeader): BlendBlock {
    val code = bytes.decodeToString(0, 4)
    val le = header.littleEndian
    return if (header.mode == BlendBlockMode.LARGE64) {
        BlendBlock(code, payload, blendNumber(bytes, 16, 8, le), blendNumber(bytes, 8, 8, le),
            blendNumber(bytes, 4, 4, le).toInt(), blendNumber(bytes, 24, 8, le))
    } else {
        val pointer = header.mode.pointerBytes
        BlendBlock(code, payload, blendNumber(bytes, 4, 4, le), blendNumber(bytes, 8, pointer, le),
            blendNumber(bytes, 8 + pointer, 4, le).toInt(), blendNumber(bytes, 12 + pointer, 4, le))
    }
}

private fun readBlendDna(bytes: ByteArray, header: BlendHeader): Map<String, BlendStruct> {
    val dna = BlendDnaBytes(bytes, header.littleEndian)
    dna.tag("SDNA")
    dna.tag("NAME")
    val names = List(dna.count(100_000)) { dna.cString() }
    dna.align()
    dna.tag("TYPE")
    val types = List(dna.count(65_535)) { dna.cString() }
    dna.align()
    dna.tag("TLEN")
    val typeSizes = IntArray(types.size) { dna.u16() }
    dna.align()
    dna.tag("STRC")
    val result = mutableMapOf<String, BlendStruct>()
    var fields = 0
    repeat(dna.count(65_535)) { index ->
        val typeIndex = dna.u16()
        val fieldCount = dna.u16()
        blendCheck(fieldCount <= 1_000_000 - fields)
        fields += fieldCount
        val name = types.getOrNull(typeIndex)?.substringAfterLast("::") ?: error("Bad Blend DNA type")
        if (name != "Object" && name != "Curve") {
            dna.skip(fieldCount * 4)
        } else {
            val def = linkedMapOf<String, BlendField>()
            var position = 0L
            repeat(fieldCount) {
                val size = typeSizes.getOrNull(dna.u16()) ?: error("Bad Blend DNA field type")
                val declaration = names.getOrNull(dna.u16()) ?: error("Bad Blend DNA field")
                val pointer = '*' in declaration.substringBefore('[')
                val elementBytes = if (pointer) header.mode.pointerBytes else size
                val total = elementBytes.toLong() * blendArraySize(declaration)
                blendCheck(position + total <= typeSizes[typeIndex])
                val field = declaration.removePrefix("*")
                if (field in setOf("str", "data", "type")) {
                    blendCheck(def.put(field, BlendField(position.toInt(), total.toInt(), pointer)) == null)
                }
                position += total
            }
            blendCheck(position == typeSizes[typeIndex].toLong())
            blendCheck(result.put(name, BlendStruct(index, typeSizes[typeIndex], def)) == null)
        }
    }
    return result
}

private fun blendArraySize(name: String): Int {
    var factor = 1
    var index = name.indexOf('[')
    while (index >= 0) {
        val end = name.indexOf(']', index + 1)
        blendCheck(end > index + 1)
        val count = name.substring(index + 1, end).toIntOrNull() ?: error("Bad Blend DNA array size")
        blendCheck(count >= 0 && count <= 65_535 && factor <= 65_535 / maxOf(count, 1))
        factor *= count
        index = name.indexOf('[', end + 1)
    }
    return factor
}

private class BlendDnaBytes(private val bytes: ByteArray, val littleEndian: Boolean) {
    private var pos: Int = 0

    fun skip(n: Int) { blendCheck(n in 0..(bytes.size - pos)); pos += n }

    fun align() = skip((4 - (pos and 3)) and 3)

    fun tag(expected: String) {
        val start = pos
        skip(expected.length)
        blendCheck(bytes.decodeToString(start, pos) == expected)
    }

    fun u16(): Int {
        val start = pos
        skip(2)
        return blendNumber(bytes, start, 2, littleEndian).toInt()
    }

    fun count(max: Int): Int {
        val start = pos
        skip(4)
        return blendNumber(bytes, start, 4, littleEndian).also { blendCheck(it in 0L..max.toLong()) }.toInt()
    }

    fun cString(): String {
        val start = pos
        while (pos < bytes.size && bytes[pos] != 0.toByte()) {
            blendCheck(pos - start < 1024)
            pos++
        }
        blendCheck(pos < bytes.size)
        return bytes.decodeToString(start, pos).also { pos++ }
    }
}

private fun readBlendNumber(input: RandomAccessFile, pos: Long, size: Int, le: Boolean): Long {
    val bytes = ByteArray(size)
    input.seek(pos)
    input.readFully(bytes)
    return blendNumber(bytes, 0, size, le)
}

private fun blendNumber(data: ByteArray, start: Int, length: Int, littleEndian: Boolean): Long {
    var result = 0L
    repeat(length) { pos ->
        val index = if (littleEndian) start + length - 1 - pos else start + pos
        result = (result shl 8) or (data[index].toLong() and 0xff)
    }
    return result
}

private fun blendCheck(ok: Boolean) {
    require(ok) { "Invalid Blender file" }
}
