package com.moriafly.universeplayer.lyrics

import com.github.luben.zstd.ZstdInputStreamNoFinalizer
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

private const val FIG_SCHEMA_BYTES = 4 * 1024 * 1024
private const val FIG_MESSAGE_BYTES = 48 * 1024 * 1024
private const val FIG_MAX_DEPTH = 64

// Figma's on-disk schema per OpenFig parser and the Kiwi reference wire format:
// https://github.com/OpenFig-org/openfig-core/blob/main/src/parser.ts
// https://github.com/evanw/kiwi/blob/master/js/binary.ts
// Messages are decoded locally from a validated schema, not compiled/evaluated as code.
internal fun readFigCanvasLyrics(bytes: ByteArray): String? = try {
    val packageData = KiwiBytes(bytes)
    if (bytes.size < 20 || packageData.fixedString(8) != "fig-kiwi") null else {
        packageData.skip(4) // container version; the first chunk is the authoritative schema.
        val rawSchema = packageData.chunk().inflateFigRaw(FIG_SCHEMA_BYTES) ?: invalidDesign()
        val message = packageData.chunk()
        val content = if (message.size >= 4 &&
            message[0] == 0x28.toByte() && message[1] == 0xb5.toByte() &&
            message[2] == 0x2f.toByte() && message[3] == 0xfd.toByte()
        ) {
            // Set hard upper bound on the zstd window before decoding untrusted data.
            ZstdInputStreamNoFinalizer(ByteArrayInputStream(message)).use {
                it.setLongMax(25)
                it.designReadBounded(FIG_MESSAGE_BYTES)
            }
        } else message.inflateFigRaw(FIG_MESSAGE_BYTES)
        if (content == null) null else {
            var unused = 0
            while (packageData.left > 0) {
                if (++unused > 32) invalidDesign()
                packageData.skip(packageData.chunkSize())
            }
            FigKiwiParser(parseFigSchema(rawSchema), KiwiBytes(content)).text()
        }
    }
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
} catch (_: LinkageError) {
    // An ABI with no bundled zstd implementation cannot decode zstd containers.
    null
}

private fun ByteArray.inflateFigRaw(maximum: Int): ByteArray? {
    val inflater = Inflater(true)
    return try {
        InflaterInputStream(ByteArrayInputStream(this), inflater).use { stream ->
            val result = stream.designReadBounded(maximum)
            result?.takeIf { inflater.finished() }
        }
    } finally {
        inflater.end()
    }
}

private class KiwiBytes(private val bytes: ByteArray) {
    private var at = 0
    val left: Int get() = bytes.size - at
    fun skip(n: Int) {
        if (n < 0 || n > left) invalidDesign()
        at += n
    }
    fun byte(): Int {
        if (left <= 0) invalidDesign()
        return bytes[at++].toInt() and 255
    }
    fun fixedString(n: Int): String {
        val start = at
        skip(n)
        return decode(start, at)
    }
    fun chunkSize(): Int {
        var size = 0L
        repeat(4) { size = size or (byte().toLong() shl (it * 8)) }
        if (size > left) invalidDesign()
        return size.toInt()
    }
    fun chunk(): ByteArray {
        val n = chunkSize()
        val start = at
        skip(n)
        return bytes.copyOfRange(start, at)
    }
    fun uint(): Long {
        var result = 0L
        for (shift in 0..28 step 7) {
            val b = byte()
            if (shift == 28 && b > 15) invalidDesign()
            result = result or ((b and 127).toLong() shl shift)
            if (b < 128) return result
        }
        invalidDesign()
    }
    fun count(max: Int): Int = uint().takeIf { it <= max }?.toInt() ?: invalidDesign()
    fun type(): Int {
        val u = uint()
        return ((u ushr 1) xor -(u and 1)).toInt()
    }
    fun skip64() {
        // Kiwi's ninth byte contributes all eight bits instead of a continuation bit.
        repeat(8) { if (byte() < 128) return }
        byte()
    }
    fun string(decodeString: Boolean, max: Int): String {
        val start = at
        while (at - start <= max) {
            if (byte() == 0) return if (decodeString) decode(start, at - 1) else ""
        }
        invalidDesign()
    }
    private fun decode(start: Int, stop: Int) =
        bytes.decodeToString(start, stop, throwOnInvalidSequence = true)
}

private data class FigField(val name: String, val type: Int, val array: Boolean, val tag: Long)
private class FigDefinition(val name: String, val kind: Int, val fields: List<FigField>) {
    val byTag: Map<Long, FigField> = if (kind == 1) emptyMap() else fields.associateBy(FigField::tag)
}

private fun parseFigSchema(data: ByteArray): List<FigDefinition> {
    val reader = KiwiBytes(data)
    var allFields = 0
    val definitions = List(reader.count(4096)) {
        val name = reader.string(true, 256)
        val kind = reader.byte().takeIf { it in 0..2 } ?: invalidDesign()
        val fields = List(reader.count(4096)) {
            if (++allFields > 40_000) invalidDesign()
            val field = reader.string(true, 256)
            val type = reader.type()
            // Kiwi wire schema uses array flag bit 0, reserved bits are ignored by its reference decoder.
            val array = reader.byte() and 1 != 0
            val tag = reader.uint()
            if (name.isEmpty() || field.isEmpty() || (kind == 2 && tag == 0L)) invalidDesign()
            FigField(field, type, array, tag)
        }
        FigDefinition(name, kind, fields).also {
            if (kind != 1 && it.byTag.size != fields.size) invalidDesign()
        }
    }
    if (reader.left != 0 || definitions.map { it.name }.toSet().size != definitions.size) invalidDesign()
    for (definition in definitions) if (definition.kind != 0) {
        for (field in definition.fields) if (field.type !in -8 until definitions.size) invalidDesign()
    }
    return definitions
}

private class FigKiwiParser(private val definitions: List<FigDefinition>, private val input: KiwiBytes) {
    private val phrases = mutableListOf<String>()
    private var phraseChars = 0
    private var steps = 0

    fun text(): String? {
        val root = definitions.singleOrNull { it.name == "Message" && it.kind == 2 } ?: return null
        fields(root, 0) { field ->
            if (field.name == "nodeChanges" && field.array && field.type >= 0) {
                val def = definitions[field.type]
                if (def.kind == 0) invalidDesign()
                repeat(input.count(120_000)) { node(def, 1) }
            } else skipField(field, 1)
        }
        if (input.left != 0) return null
        return phrases.joinToString("\n").takeIf(String::isNotBlank)
    }

    private fun node(def: FigDefinition, depth: Int) {
        var type: String? = null
        var phase: String? = null
        var text: String? = null
        fields(def, depth) { field ->
            when {
                field.name == "type" && isEnum(field) -> type = enumValue(field)
                field.name == "phase" && isEnum(field) -> phase = enumValue(field)
                field.name == "textData" && !field.array && field.type >= 0 && definitions[field.type].kind != 0 -> {
                    fields(definitions[field.type], depth + 1) { member ->
                        if (member.name == "characters" && member.type == -6 && !member.array) {
                            text = input.string(true, DESIGN_MAX_TEXT)
                        } else skipField(member, depth + 2)
                    }
                }
                else -> skipField(field, depth + 1)
            }
        }
        val words = text?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()
        if (type != "TEXT" || phase == "REMOVED" || words.isNullOrBlank()) return
        if (phrases.size >= 8_000 || words.length > DESIGN_MAX_TEXT - phraseChars - phrases.size) invalidDesign()
        phrases += words
        phraseChars += words.length
    }

    private fun isEnum(field: FigField) =
        !field.array && field.type >= 0 && definitions[field.type].kind == 0

    private fun enumValue(field: FigField): String? = definitions[field.type].byTag[input.uint()]?.name

    private fun fields(def: FigDefinition, depth: Int, visit: (FigField) -> Unit) {
        if (depth > FIG_MAX_DEPTH || ++steps > 5_000_000) invalidDesign()
        if (def.kind == 1) {
            for (field in def.fields) visit(field)
        } else {
            while (true) {
                val tag = input.uint()
                if (tag == 0L) break
                if (++steps > 5_000_000) invalidDesign()
                visit(def.byTag[tag] ?: invalidDesign())
            }
        }
    }

    private fun skipField(field: FigField, depth: Int) {
        val count = if (field.array) input.count(if (field.type == -2) FIG_MESSAGE_BYTES else 1_000_000) else 1
        if (field.type in -2..-1) {
            input.skip(count)
            return
        }
        if (count > 5_000_000 - steps) invalidDesign()
        steps += count
        repeat(count) {
            when (field.type) {
                -3, -4 -> input.uint()
                -5 -> if (input.byte() != 0) input.skip(3)
                -6 -> input.string(false, FIG_MESSAGE_BYTES)
                -7, -8 -> input.skip64()
                else -> {
                    val type = definitions[field.type]
                    if (type.kind == 0) input.uint() else fields(type, depth) { skipField(it, depth + 1) }
                }
            }
        }
    }
}
