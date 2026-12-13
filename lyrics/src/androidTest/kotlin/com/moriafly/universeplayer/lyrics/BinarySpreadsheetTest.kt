package com.moriafly.universeplayer.lyrics

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class BinarySpreadsheetTest {
    @Test fun xlsbKeepsWorksheetOrderCoordinatesAndCachedFormulaText() {
        val book = record(131) + bundle("rId2", "First") + bundle("rId1", "Second", beta = true) +
            bundle("rId3", "Do not follow") + record(132)
        val row1 = record(0, ints(0)) + record(7, ints(1, 0, 0)) +
            record(8, ints(3, 0) + wstr("已缓存"))
        val row2 = record(0, ints(2)) + record(5, ints(0, 0) + bytes(8).putDouble(1.25).array())
        val worksheet1 = record(145) + row1 + row2 + record(146)
        val worksheet2 = record(145) + record(0, ints(0)) + record(6, ints(0, 0) + wstr("Other")) + record(146)
        val rel = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="${relation}" Target="worksheets/sheet2.bin"/>
              <Relationship Id="rId2" Type="${relation}" Target="worksheets/sheet1.bin"/>
              <Relationship Id="rId3" Type="${relation}" Target="https://invalid.example/" TargetMode="External"/>
            </Relationships>
        """.trimIndent()
        val file = File.createTempFile("lyrics-fixture", ".xlsb")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                val parts = mapOf(
                    "xl/workbook.bin" to book,
                    "xl/_rels/workbook.bin.rels" to rel.encodeToByteArray(),
                    "xl/sharedStrings.bin" to (record(19, byteArrayOf(0) + wstr("歌词")) + record(160)),
                    "xl/worksheets/sheet1.bin" to worksheet1,
                    "xl/worksheets/sheet2.bin" to worksheet2,
                )
                for ((name, content) in parts) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content)
                    zip.closeEntry()
                }
            }
            val result = readBinarySpreadsheet(file, "xlsb")
            assertEquals(listOf("First", "Second"), result.map { it.name })
            assertEquals(listOf(listOf("", "歌词", "", "已缓存"), emptyList(), listOf("1.25")), result[0].rows)
            assertEquals(listOf(listOf("Other")), result[1].rows)
        } finally { file.delete() }
    }

    @Test fun biff8HandlesSstContinuationAndSparseCells() {
        val workbookBof = oldRecord(0x0809, shorts(0x600, 5))
        val worksheetBof = oldRecord(0x0809, shorts(0x600, 0x10))
        val worksheet = worksheetBof +
            oldRecord(0x00fd, shorts(0, 2, 0) + ints(0)) +
            oldRecord(0x027e, shorts(2, 0, 0) + ints((456 shl 2) or 3)) + oldRecord(0xa)
        val sst = oldRecord(0xfc, ints(1, 1) + shorts(4) + byteArrayOf(0) + "Ly".encodeToByteArray())
        val continued = oldRecord(0x3c, byteArrayOf(1) + "词中".toByteArray(Charsets.UTF_16LE))
        fun sheet(at: Int) = oldRecord(0x85, ints(at) + byteArrayOf(0, 0, 5, 0) + "Sheet".encodeToByteArray())
        val globalSize = workbookBof.size + sst.size + continued.size + sheet(0).size + 4
        val workbook = workbookBof + sst + continued + sheet(globalSize) + oldRecord(0xa) + worksheet
        val file = File.createTempFile("lyrics-fixture", ".xls")
        try {
            file.writeBytes(ole(workbook))
            val result = readBinarySpreadsheet(file, "xls")
            assertEquals(listOf("Sheet"), result.map { it.name })
            assertEquals(listOf(listOf("", "", "Ly词中"), emptyList(), listOf("4.56")), result.single().rows)
            file.writeBytes(file.readBytes().copyOf(600))
            assertEquals(emptyList<LyricSheet>(), readBinarySpreadsheet(file, "xls"))
        } finally { file.delete() }
    }

    private val relation = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
    private fun bundle(id: String, title: String, beta: Boolean = false) =
        record(156, (if (beta) ints(0, 0, 2) else ints(0, 1)) + wstr(id) + wstr(title))
    private fun bytes(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun ints(vararg values: Int) = bytes(values.size * 4).apply { values.forEach { putInt(it) } }.array()
    private fun shorts(vararg values: Int) = bytes(values.size * 2).apply { values.forEach { putShort(it.toShort()) } }.array()
    private fun wstr(text: String) = ints(text.length) + text.toByteArray(Charsets.UTF_16LE)
    private fun varInt(value: Int): ByteArray = if (value < 128) byteArrayOf(value.toByte())
        else byteArrayOf(((value and 127) or 128).toByte()) + varInt(value ushr 7)
    private fun record(type: Int, data: ByteArray = byteArrayOf()) = varInt(type) + varInt(data.size) + data
    private fun oldRecord(type: Int, data: ByteArray = byteArrayOf()) = shorts(type, data.size) + data

    private fun ole(workbook: ByteArray): ByteArray {
        val file = bytes(11 * 512)
        file.putInt(0, 0xe011cfd0.toInt()).putInt(4, 0xe11ab1a1.toInt())
        file.putShort(26, 3).putShort(28, 0xfffe.toShort()).putShort(30, 9).putShort(32, 6)
        file.putInt(44, 1).putInt(48, 1).putInt(56, 4096).putInt(60, -2).putInt(68, -2)
        repeat(109) { file.putInt(76 + it * 4, if (it == 0) 0 else -1) }
        repeat(128) { file.putInt(512 + it * 4, -1) }
        file.putInt(512, -3).putInt(516, -2)
        repeat(8) { file.putInt(520 + it * 4, if (it == 7) -2 else 3 + it) }
        fun entry(id: Int, name: String, type: Byte, start: Int, length: Int, child: Int) {
            val pos = 1024 + id * 128
            val text = (name + "\u0000").toByteArray(Charsets.UTF_16LE)
            file.position(pos)
            file.put(text)
            file.putShort(pos + 64, text.size.toShort()).put(pos + 66, type)
            file.putInt(pos + 68, -1).putInt(pos + 72, -1).putInt(pos + 76, child)
            file.putInt(pos + 116, start).putInt(pos + 120, length)
        }
        entry(0, "Root Entry", 5, -2, 0, 1)
        entry(1, "Workbook", 2, 2, 4096, -1)
        file.position(1536)
        file.put(workbook)
        return file.array()
    }
}
