package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordSpreadsheetTest {
    @Test fun avroUncompressedAndDeflatePreserveHeaderAndNullableFields() {
        for ((codec, python) in listOf("null" to false, "deflate" to false, "deflate" to true)) {
            withFile(avro(codec, python)) { path ->
                assertEquals(listOf(listOf("start_ms", "lyrics"), listOf("1500", "你好"), listOf("2200", "")),
                    readRecordSpreadsheet(path, "avro").single().rows)
            }
        }
    }

    @Test fun avroTruncatedSyncAndUnknownCodecAreRejected() {
        withFile(avro("null").dropLast(1).toByteArray()) { assertTrue(readRecordSpreadsheet(it, "avro").isEmpty()) }
        withFile(avro("not-a-codec")) { assertTrue(readRecordSpreadsheet(it, "avro").isEmpty()) }
    }

    @Test fun dbfDecodesNativeTableAndSkipsDeletedRows() {
        withFile(dbf()) { path ->
            assertEquals(listOf(listOf("START_MS", "LYRICS"), listOf("1250", "café"), listOf("2200", "last")),
                readRecordSpreadsheet(path, ".dbf").single().rows)
        }
    }

    @Test fun dbfInvalidHeaderAndBrokenRecordsAreRejected() {
        withFile(dbf().also { it[8] = 0 }) { assertTrue(readRecordSpreadsheet(it, "dbf").isEmpty()) }
        withFile(dbf().dropLast(5).toByteArray()) { assertTrue(readRecordSpreadsheet(it, "dbf").isEmpty()) }
    }

    private fun withFile(bytes: ByteArray, call: (java.io.File) -> Unit) {
        val path = Files.createTempFile("lyric-record", ".fixture")
        try {
            Files.write(path, bytes)
            call(path.toFile())
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun ByteArrayOutputStream.avroInt(value: Long) {
        var zigzag = (value shl 1) xor (value shr 63)
        while (zigzag and -128 != 0L) {
            write((zigzag.toInt() and 127) or 128)
            zigzag = zigzag ushr 7
        }
        write(zigzag.toInt())
    }

    private fun ByteArrayOutputStream.avroString(value: String) {
        val data = value.encodeToByteArray()
        avroInt(data.size.toLong())
        write(data)
    }

    private fun avro(codec: String, legacyPython: Boolean = false): ByteArray {
        val schema = """{"type":"record","name":"Song","fields":[{"name":"start_ms","type":"long"},{"name":"lyrics","type":["null","string"]}]}"""
        val sync = ByteArray(16) { (it * 11).toByte() }
        val body = ByteArrayOutputStream().apply {
            avroInt(1500)
            avroInt(1)
            avroString("你好")
            avroInt(2200)
            avroInt(0)
        }.toByteArray()
        val block = if (codec == "deflate") {
            val encoder = Deflater(6, !legacyPython)
            try {
                encoder.setInput(body)
                encoder.finish()
                val dest = ByteArray(200)
                val count = encoder.deflate(dest)
                if (legacyPython) dest.copyOfRange(2, count - 1) else dest.copyOf(count)
            } finally {
                encoder.end()
            }
        } else body
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(79, 98, 106, 1))
            avroInt(2)
            avroString("avro.schema")
            avroString(schema)
            avroString("avro.codec")
            avroString(codec)
            avroInt(0)
            write(sync)
            avroInt(2)
            avroInt(block.size.toLong())
            write(block)
            write(sync)
        }.toByteArray()
    }

    private fun dbf(): ByteArray {
        val head = 32 + 2 * 32 + 1
        val width = 5 + 8 + 1
        val buf = ByteBuffer.allocate(head + width * 3 + 1).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0, 3)
        buf.putInt(4, 3)
        buf.putShort(8, head.toShort())
        buf.putShort(10, width.toShort())
        buf.put(29, 0x57)
        for ((index, column) in listOf("START_MS" to 'N', "LYRICS" to 'C').withIndex()) {
            val offset = 32 + index * 32
            buf.position(offset)
            buf.put(column.first.encodeToByteArray())
            buf.put(offset + 11, column.second.code.toByte())
            buf.put(offset + 16, if (index == 0) 5 else 8)
        }
        buf.put(head - 1, 13)
        buf.position(head)
        for (line in listOf("  1250café    ", "* 9999deleted ", "  2200last    ")) {
            buf.put(line.toByteArray(Charsets.ISO_8859_1))
        }
        buf.put(26)
        return buf.array()
    }
}
