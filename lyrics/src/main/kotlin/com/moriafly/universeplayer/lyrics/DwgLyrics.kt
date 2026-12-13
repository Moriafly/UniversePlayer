package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

private val dwgRecordMagic = "UNIDWG1\u0000".encodeToByteArray()

/** Decode only value records delivered by the native DWG reader, not a renamed DXF file. */
fun decodeDwgLyricRecords(records: ByteArray): String? {
    if (records.size !in 16..1_048_576 || !dwgRecordMagic.indices.all { records[it] == dwgRecordMagic[it] }) return null
    val charset = try {
        val codePage = (records[8].toInt() and 255) or ((records[9].toInt() and 255) shl 8)
        val name = when (codePage) {
            0 -> "UTF-8"
            1 -> "US-ASCII"
            in 2..10 -> "ISO-8859-${codePage - 1}"
            in 11..21 -> listOf("IBM437", "IBM850", "IBM852", "IBM855", "IBM857", "IBM860",
                "IBM861", "IBM863", "IBM864", "IBM865", "IBM869")[codePage - 11]
            22, 38 -> "windows-31j"
            23 -> "x-MacRoman"
            24, 41 -> "Big5"
            25, 40 -> "x-windows-949"
            26, 42 -> "Johab"
            27 -> "IBM866"
            in 28..30 -> "windows-${codePage + 1222}"
            31, 39 -> "GBK"
            in 32..36 -> "windows-${codePage + 1221}"
            37 -> "windows-874"
            44 -> "windows-1258"
            else -> "US-ASCII"
        }
        Charset.forName(name)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val text = ArrayList<String>()
    var at = 10
    var actualSize = 0
    return try {
        while (at < records.size) {
            if (records.size - at < 5 || text.size >= 12000) return null
            val kind = records[at++].toInt()
            if (kind != 0 && kind != 1) return null
            var size = 0
            repeat(4) { size = size or ((records[at++].toInt() and 255) shl (it * 8)) }
            if (size !in 1..minOf(65_536, records.size - at)) return null
            val value = charset.newDecoder().decode(ByteBuffer.wrap(records, at, size)).toString()
            at += size
            val line = cleanCadLyricText(value, kind == 1).trim()
            if (line.isNotBlank()) {
                actualSize += line.encodeToByteArray().size + 1
                if (actualSize > 1_048_576) return null
                text.add(line)
            }
        }
        text.joinToString("\n").takeIf(String::isNotBlank)
    } catch (_: CharacterCodingException) {
        null
    }
}
