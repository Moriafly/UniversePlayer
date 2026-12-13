package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Reads older X Studio projects as MS-NRBF data, without BinaryFormatter or loading .NET classes.
 * The format mapping follows LibreSVIP's open X Studio reader: AppModel -> singing tracks -> notes.
 */
internal fun decodeXStudioNrbfLyrics(data: ByteArray): String? =
    if (data.size !in 32..(16 * 1024 * 1024)) null else runCatching { SvipProjection(data).lyrics() }.getOrNull()

private class SvipProjection(private val data: ByteArray) {
    private data class Type(val name: String, val fields: List<String>, val primitives: IntArray)
    private data class Row(val type: Type, val values: Array<Any?>) {
        operator fun get(key: String): Any? = type.fields.indexOf(key).takeIf { it >= 0 }?.let(values::get)
    }
    private data class Ref(val id: Int)
    private data class EmptyRun(val length: Int)
    private object SkippedPrimitiveArray
    private val types = hashMapOf<Int, Type>()
    private val objects = hashMapOf<Int, Any>()
    private var position = 0
    private var tokens = 0
    private var slots = 0

    fun lyrics(): String? {
        require(string(u8()) == "SVIP")
        require(string(u8()).matches(Regex("""[0-9]{1,2}(?:\.[0-9]{1,3}){1,3}""")))
        require(u8() == 0)
        val rootId = integer()
        integer() // Header identifier, usually -1.
        require(integer() == 1 && integer() == 0)
        while (position < data.size && data[position] != 11.toByte()) record(0)
        require(u8() == 11 && position == data.size)
        val model = objects[rootId] as? Row ?: return null
        if (model.type.name != "SingingTool.Model.AppModel") return null
        val tracks = list(resolve(model["_trackList"]) as? Row ?: return null)
        val output = linkedSetOf<String>()
        var total = 0
        for (track in tracks.mapNotNull { resolve(it) as? Row }) {
            if (track.type.name != "SingingTool.Model.SingingTrack") continue
            val notes = resolve(track["_noteList"]) as? Row ?: continue
            val buffer = resolve(notes["_buf"] ?: notes["SerialItemList`1+_buf"]) as? Row ?: continue
            val line = StringBuilder()
            for (entry in list(buffer)) {
                val note = resolve(entry) as? Row ?: continue
                if (note.type.name != "SingingTool.Model.Note") continue
                val text = (resolve(note["_lyric"]) as? String)?.trim()?.takeIf {
                    it.isNotEmpty() && it !in setOf("-", "+", "－", "＋") && it.none { c -> c.code < 32 || c.code == 127 }
                } ?: continue
                if (line.isNotEmpty() && text.first().isLetterOrDigit() && line.last().isLetterOrDigit() &&
                    text.first().code < 128 && line.last().code < 128) line.append(' ')
                line.append(text)
                if (line.length + total > 1_048_576) return null
            }
            if (line.isNotEmpty() && output.add(line.toString())) total += line.length + 1
        }
        return output.takeIf { it.isNotEmpty() }?.joinToString("\n")
    }

    private fun resolve(value: Any?): Any? = if (value is Ref) objects[value.id] else value

    private fun list(row: Row): List<*> {
        if (!row.type.name.startsWith("System.Collections.Generic.List")) return emptyList<Any?>()
        val list = resolve(row["_items"]) as? List<*> ?: return emptyList<Any?>()
        val size = row["_size"] as? Int ?: return emptyList<Any?>()
        return if (size in 0..list.size) list.subList(0, size) else emptyList<Any?>()
    }

    private fun u8(): Int {
        require(position < data.size)
        return data[position++].toInt() and 255
    }

    private fun integer() = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)

    private fun skip(length: Int) {
        require(length in 0..data.size - position)
        position += length
    }

    private fun string(length: Int): String {
        require(length in 0..minOf(262_144, data.size - position))
        val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data, position, length)).toString()
        position += length
        return text
    }

    private fun sizedString(): String {
        var length = 0
        for (shift in 0..21 step 7) {
            val next = u8()
            length = length or ((next and 127) shl shift)
            if (next and 128 == 0) return string(length)
        }
        error("String is too large")
    }

    private fun save(id: Int, v: Any): Any {
        require(id != 0 && objects.size < 100_000 && objects.put(id, v) == null)
        return Ref(id)
    }

    private fun binaryType(type: Int): Int = when (type) {
        0 -> u8()
        1, 2, 5, 6 -> -1
        3 -> { sizedString(); -1 }
        4 -> { sizedString(); integer(); -1 }
        7 -> { u8(); -1 }
        else -> error("Unknown member type")
    }

    private fun primitive(type: Int): Any? = when (type) {
        1, 2, 10 -> u8()
        3 -> {
            val charStart = u8()
            val rest = when {
                charStart < 128 -> 0
                charStart in 194..223 -> 1
                charStart in 224..239 -> 2
                charStart in 240..244 -> 3
                else -> error("Invalid UTF-8 character")
            }
            repeat(rest) { require(u8() in 128..191) }
            null
        }
        5, 18 -> sizedString()
        6, 9, 12, 13, 16 -> { skip(8); null }
        7, 14 -> u8() or (u8() shl 8)
        8, 11, 15 -> integer()
        17 -> null
        else -> error("Unknown primitive type")
    }

    private fun classValue(type: Type, id: Int, depth: Int): Any {
        slots += type.fields.size
        require(slots <= 750_000)
        val row = Row(type, arrayOfNulls(type.fields.size))
        val ref = save(id, row)
        for (i in row.values.indices) row.values[i] = if (type.primitives[i] < 0) record(depth + 1) else primitive(type.primitives[i])
        return ref
    }

    private fun array(id: Int, length: Int, scalar: Int, depth: Int): Any {
        require(length in 0..750_000 - slots)
        slots += length
        if (scalar >= 0) {
            val bytes = when (scalar) {
                1, 2, 10 -> 1
                7, 14 -> 2
                8, 11, 15 -> 4
                6, 9, 12, 13, 16 -> 8
                else -> 0
            }
            if (bytes > 0) skip(length * bytes) else repeat(length) { primitive(scalar) }
            return save(id, SkippedPrimitiveArray)
        }
        val list = ArrayList<Any?>(length)
        while (list.size < length) {
            val value = record(depth + 1)
            if (value is EmptyRun) {
                require(value.length in 1..length - list.size)
                repeat(value.length) { list.add(null) }
            } else list.add(value)
        }
        return save(id, list)
    }

    private fun record(depth: Int): Any? {
        require(depth <= 64 && ++tokens <= 900_000)
        var tag = u8()
        while (tag == 12) {
            require(++tokens <= 900_000)
            integer()
            sizedString()
            // BinaryLibrary can be at the end of top-level metadata, before any object record.
            if (depth == 0 && data.getOrNull(position) == 11.toByte()) return null
            tag = u8()
        }
        return when (tag) {
            1 -> {
                val objectId = integer()
                classValue(requireNotNull(types[integer()]), objectId, depth)
            }
            2, 3, 4, 5 -> {
                val objectId = integer()
                val name = sizedString()
                val count = integer()
                require(count in 0..256 && types.size < 4096)
                val fields = List(count) { sizedString() }
                require(fields.toSet().size == fields.size)
                val ids = if (tag >= 4) IntArray(count) { u8() } else IntArray(count) { 2 }
                val type = Type(name, fields, IntArray(count) { binaryType(ids[it]) })
                if (tag == 3 || tag == 5) integer()
                require(types.put(objectId, type) == null)
                classValue(type, objectId, depth)
            }
            6 -> { val objectId = integer(); save(objectId, sizedString()) }
            7 -> {
                val objectId = integer()
                val kind = u8()
                require(kind in setOf(0, 1, 3, 4) && integer() == 1)
                val length = integer()
                if (kind >= 3) require(integer() == 0)
                val scalar = binaryType(u8())
                array(objectId, length, scalar, depth)
            }
            8 -> primitive(u8())
            9 -> Ref(integer())
            10 -> null
            13 -> EmptyRun(u8())
            14 -> EmptyRun(integer())
            15, 16, 17 -> {
                val objectId = integer()
                val length = integer()
                array(objectId, length, if (tag == 15) u8() else -1, depth)
            }
            else -> error("Unsupported NRBF record")
        }
    }
}
