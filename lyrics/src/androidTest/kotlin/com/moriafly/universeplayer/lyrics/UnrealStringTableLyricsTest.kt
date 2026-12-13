package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnrealStringTableLyricsTest {
    private fun le(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4)
        .order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach(::putInt) }.array()

    private fun fs(value: String): ByteArray {
        val text = value.encodeToByteArray()
        return le(text.size + 1) + text + byteArrayOf(0)
    }

    @Test fun importsExplicitKeysViaTheNativeCookedStringTableExport() {
        val values = byteArrayOf(0, 1, 0, 0, 0, 0) + fs("Test namespace") + le(2) +
            fs("PlayerName") + fs("Not lyrics") + fs("lyrics_line01") + fs("Only this line")
        val names = listOf("/Script/CoreUObject", "Class", "StringTable", "Package", "/Script/Engine", "MyTable")
        val nameMap = names.fold(byteArrayOf()) { bytes, name -> bytes + fs(name) + le(0) }
        val namesAt = 160
        val importsAt = namesAt + nameMap.size
        val imports = le(0, 0, 1, 0, -2, 2, 0, 0, 0, 0, 3, 0, 0, 4, 0, 0)
        val exportsAt = importsAt + imports.size
        val totalHeader = exportsAt + 96
        val summary = le(0x9e2a83c1.toInt(), -9, 0, 0, 0, 0) + ByteArray(20) + le(totalHeader, 0) +
            fs("/Game/MyTable") + le(0x80042200.toInt(), names.size, namesAt, 0, importsAt, 0, 0,
                1, exportsAt, 2, importsAt)
        val export = le(-1, 0, 0, 0, 5, 0, 0, values.size, 0, totalHeader, 0) + ByteArray(52)
        val uasset = summary + ByteArray(namesAt - summary.size) + nameMap + imports + export
        assertEquals("Only this line", decodeUnrealStringTableLyrics(uasset, values))
        assertEquals("Only this line", decodeUnrealStringTableLyrics(uasset + values))
        assertNull(decodeUnrealStringTableLyrics(uasset))
        assertNull(decodeUnrealStringTableLyrics(uasset, values.copyOf(values.size - 1)))
        assertNull(decodeUnrealStringTableLyrics(uasset, values.copyOf().apply { this[0] = 1 }))
    }
}
