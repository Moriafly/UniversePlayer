package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException

const val MAX_UNREAL_LYRIC_BYTES = 8 * 1024 * 1024
private const val UnrealMagic = 0x9e2a83c1.toInt()
private val explicitUnrealKey = Regex("""(?i)^(?:lyrics?|captions?|subtitles?|歌词|歌詞)(?:[_. /-].*|[0-9]+)?$""")

/**
 * Native cooked UE5 unversioned StringTable export (split or inline payload).
 * Parse the documented package/name/import/export structure, not printable substrings.
 * No property/object deserialization, asset registry lookup, or external reference traversal.
 * Wire references: https://github.com/atenfyr/UAssetAPI/blob/master/UAssetAPI/UAsset.cs
 * https://github.com/atenfyr/UAssetAPI/blob/master/UAssetAPI/ExportTypes/StringTableExport.cs
 */
fun decodeUnrealStringTableLyrics(asset: ByteArray, companion: ByteArray? = null): String? {
    return try {
        if (asset.size !in 100..MAX_UNREAL_LYRIC_BYTES || (companion?.size ?: 0) > MAX_UNREAL_LYRIC_BYTES) return null
        val reader = UnrealTextCursor(asset)
        if (reader.i32() != UnrealMagic || reader.i32() != -9) return null
        // This subset is the modern saved-hash package summary of cooked, unversioned files.
        if (reader.i32() != 0 || reader.i32() != 0 || reader.i32() != 0 || reader.i32() != 0) return null
        reader.skip(20)
        val headerEnd = reader.i32()
        validUnreal(headerEnd in 100..asset.size)
        val customVersions = reader.i32()
        validUnreal(customVersions in 0..256)
        reader.skip(customVersions * 20)
        reader.fstring()
        val flags = reader.i32()
        validUnreal(flags and 0x80000000.toInt() != 0 && flags and 0x2000 != 0)
        val nameCount = reader.i32()
        val nameOffset = reader.i32()
        val softCount = reader.i32()
        val softOffset = reader.i32()
        val gatheredCount = reader.i32()
        val gatheredOffset = reader.i32()
        val exportCount = reader.i32()
        val exportOffset = reader.i32()
        val importCount = reader.i32()
        val importOffset = reader.i32()
        validUnreal(softCount >= 0 && softOffset in 0..headerEnd &&
            gatheredCount >= 0 && gatheredOffset in 0..headerEnd)
        validUnreal(nameCount in 1..4096 && exportCount == 1 && importCount in 1..256 &&
            nameOffset in reader.at until importOffset && importOffset in nameOffset until exportOffset &&
            exportOffset <= headerEnd - 44)
        val importWidth = (exportOffset - importOffset) / importCount
        validUnreal(importWidth in setOf(28, 32) && importOffset + importWidth * importCount == exportOffset)

        val namesReader = UnrealTextCursor(asset, nameOffset, importOffset)
        val names = List(nameCount) { namesReader.fstring().also { namesReader.skip(4) } }.toTypedArray()
        fun UnrealTextCursor.fname(): String {
            val index = i32()
            val suffix = i32()
            validUnreal(index in names.indices && suffix == 0)
            return names[index]
        }

        val export = UnrealTextCursor(asset, exportOffset, headerEnd)
        val classIndex = export.i32()
        validUnreal(classIndex in -importCount..-1)
        export.skip(12) // super, construction template, outer
        export.fname()
        export.skip(4) // object flags
        val payloadSize = export.i64()
        val logicalOffset = export.i64()
        validUnreal(payloadSize in 1..1_048_576 && logicalOffset >= headerEnd.toLong())

        val classImport = UnrealTextCursor(asset, importOffset + (-classIndex - 1) * importWidth, exportOffset)
        if (classImport.fname() != "/Script/CoreUObject" || classImport.fname() != "Class") return null
        val classOuter = classImport.i32()
        if (classImport.fname() != "StringTable" || classOuter !in -importCount..-1) return null
        val engineImport = UnrealTextCursor(asset, importOffset + (-classOuter - 1) * importWidth, exportOffset)
        if (engineImport.fname() != "/Script/CoreUObject" || engineImport.fname() != "Package" ||
            engineImport.i32() != 0 || engineImport.fname() != "/Script/Engine") return null

        val data: ByteArray
        val offset: Long
        if (logicalOffset < asset.size.toLong()) {
            data = asset
            offset = logicalOffset
        } else {
            if (asset.size != headerEnd || companion == null) return null
            data = companion
            offset = logicalOffset - headerEnd
        }
        validUnreal(offset in 0..data.size.toLong() && payloadSize <= data.size - offset)
        val table = UnrealTextCursor(data, offset.toInt(), (offset + payloadSize).toInt())
        // Empty FUnversionedHeader (last fragment, no values) and no object GUID.
        // Deliberately reject any export with properties; arbitrary property schemas need mappings.
        validUnreal(table.u16() == 0x0100 && table.i32() == 0)
        table.fstring() // namespace: never used as lyrics
        val count = table.i32()
        validUnreal(count in 1..4096)
        val captured = linkedMapOf<String, String>()
        var textSize = 0
        repeat(count) {
            val key = table.fstring()
            val value = table.fstring()
            if (explicitUnrealKey.matches(key) && value.isNotBlank()) {
                validUnreal(captured.put(key, value) == null)
                textSize += value.length + 1
                validUnreal(textSize <= 1_048_576)
            }
        }
        captured.values.joinToString("\n").takeIf(String::isNotBlank)
    } catch (_: InvalidUnrealStringTable) {
        null
    } catch (_: CharacterCodingException) {
        null
    }
}

private class InvalidUnrealStringTable : RuntimeException()
private fun validUnreal(ok: Boolean) { if (!ok) throw InvalidUnrealStringTable() }
private class UnrealTextCursor(private val bytes: ByteArray, start: Int = 0, private val end: Int = bytes.size) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    var at = start
        private set

    init { validUnreal(start in 0..end && end <= bytes.size) }
    fun skip(size: Int) { validUnreal(size in 0..end - at); at += size }
    fun u16(): Int { val start = at; skip(2); return buffer.getShort(start).toInt() and 65535 }
    fun i32(): Int { val start = at; skip(4); return buffer.getInt(start) }
    fun i64(): Long { val start = at; skip(8); return buffer.getLong(start) }
    fun fstring(): String {
        val size = i32()
        validUnreal(size in -32768..32768)
        if (size == 0) return ""
        val unit = if (size < 0) 2 else 1
        val count = kotlin.math.abs(size) * unit
        val start = at
        skip(count)
        for (i in at - unit until at) validUnreal(bytes[i] == 0.toByte())
        val charset = if (unit == 2) Charsets.UTF_16LE else Charsets.UTF_8
        return charset.newDecoder().decode(ByteBuffer.wrap(bytes, start, count - unit)).toString()
            .also { validUnreal('\u0000' !in it) }
    }
}
