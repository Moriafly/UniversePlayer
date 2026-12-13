package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.decodeTabularLyrics
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NumbersLyricSheetsTest {
    @Test fun numbersReadsUnicodeDurationsAndSparseColumns() {
        val file = File.createTempFile("lyrics", ".numbers")
        try {
            writeWorkbook(file)
            val lines = parseLyrics(requireNotNull(decodeTabularLyrics(file, "untitled.numbers")))
            assertEquals(listOf("夜色", "下一句"), lines.map { it.text })
            assertEquals(listOf(1250L, 3000L), lines.map { it.timeMillis })
            assertEquals("Night", lines.first().companions.single().text)
        } finally {
            file.delete()
        }
    }

    @Test fun numbersDoesNotReadArbitraryArchiveStrings() {
        val file = File.createTempFile("lyrics", ".numbers")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("Index/Document.iwa"))
                zip.write("not an IWA workbook".toByteArray())
            }
            assertNull(decodeTabularLyrics(file, "untitled.numbers"))
        } finally {
            file.delete()
        }
    }
}

private fun writeWorkbook(file: File) {
    fun stringCell(id: Int) = byteArrayOf(5, 3, 0, 0, 0, 0, 0, 0, 8, 0, 0, 0) +
        little(id.toLong(), 4)
    fun durationCell(seconds: Double) = byteArrayOf(5, 7, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0) +
        little(seconds.toBits(), 8)
    fun tileRow(n: Int, cells: List<Pair<Int, ByteArray>>): ByteArray {
        val body = ByteArrayOutputStream()
        val at = IntArray(5) { 0xffff }
        for ((column, cell) in cells) {
            at[column] = body.size() / 4
            body.write(cell)
        }
        return number(1, n) + field(6, body.toByteArray()) +
            field(7, at.flatMap { little(it.toLong(), 2).asList() }.toByteArray()) + number(8, 1)
    }
    val dictionary = listOf("start", "歌词", "translation", "夜色", "Night", "下一句")
    val strings = dictionary.mapIndexed { key, value ->
        field(3, number(1, key) + field(3, value.toByteArray()))
    }.joinBytes()
    val tiles = field(1, number(1, 0) + ref(2, 5)) + number(2, 256)
    val rows = field(5, tileRow(0, listOf(0 to stringCell(0), 2 to stringCell(1), 4 to stringCell(2)))) +
        field(5, tileRow(1, listOf(0 to durationCell(1.25), 2 to stringCell(3), 4 to stringCell(4)))) +
        field(5, tileRow(3, listOf(0 to durationCell(3.0), 2 to stringCell(5))))
    val archive = objectRecord(1, 1, ref(1, 2)) +
        objectRecord(2, 2, field(1, "Lyrics".toByteArray()) + ref(2, 3)) +
        objectRecord(3, 6000, ref(2, 4)) +
        objectRecord(4, 6001, field(4, field(3, tiles) + ref(4, 6)) + number(6, 4) + number(7, 5)) +
        objectRecord(5, 6002, rows) +
        objectRecord(6, 6005, strings)
    val chunk = varint(archive.size) + byteArrayOf(0xf4.toByte()) + little((archive.size - 1).toLong(), 2) + archive
    ZipOutputStream(file.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("Index/Document.iwa"))
        zip.write(byteArrayOf(0) + little(chunk.size.toLong(), 3) + chunk)
    }
}

private fun objectRecord(id: Int, type: Int, content: ByteArray): ByteArray {
    val header = number(1, id) + field(2, number(1, type) + number(3, content.size))
    return varint(header.size) + header + content
}

private fun ref(n: Int, id: Int) = field(n, number(1, id))
private fun field(n: Int, value: ByteArray) = varint(n * 8 + 2) + varint(value.size) + value
private fun number(n: Int, value: Int) = varint(n * 8) + varint(value)
private fun little(value: Long, count: Int) = ByteArray(count) { i -> (value ushr (i * 8)).toByte() }
private fun varint(value: Int): ByteArray {
    var n = value
    return ByteArrayOutputStream().apply {
        while (n >= 128) {
            write(n and 127 or 128)
            n = n ushr 7
        }
        write(n)
    }.toByteArray()
}
private fun List<ByteArray>.joinBytes(): ByteArray = ByteArrayOutputStream().apply { forEach(::write) }.toByteArray()
