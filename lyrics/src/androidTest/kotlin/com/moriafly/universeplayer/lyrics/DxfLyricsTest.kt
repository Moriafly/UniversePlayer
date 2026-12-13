package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DxfLyricsTest {
    @Test fun asciiEntitesAndChunkedMtextUsePayloadOnly() {
        val data = listOf(
            0 to "SECTION", 2 to "HEADER", 9 to "\$ACADVER", 1 to "AC1021",
            0 to "ENDSEC", 0 to "SECTION", 2 to "BLOCKS",
            0 to "TEXT", 1 to "Uninstantiated template", 0 to "ENDSEC",
            0 to "SECTION", 2 to "ENTITIES",
            0 to "TEXT", 1 to "[00:01.50]月光",
            0 to "MTEXT", 3 to "{\\C1;[00:03.00]一", 1 to "句}\\P下一句",
            0 to "ATTRIB", 1 to "可见%%d", 2 to "TAG_HIDDEN_FROM_LYRICS", 70 to "0",
            0 to "ATTRIB", 1 to "invisible content", 2 to "NOT_A_LINE", 70 to "1",
            0 to "ENDSEC", 0 to "EOF",
        ).joinToString("\r\n") { (code, value) -> "$code\r\n$value" }.encodeToByteArray()
        assertEquals("[00:01.50]月光\n[00:03.00]一句\n下一句\n可见°", decodeDxfLyrics(data))
        assertNull(decodeDxfLyrics(data.copyOf(data.size - 6)))
    }

    @Test fun legacyDrawingCodepageAndUnicodeEscapes() {
        val data = "0\nSECTION\n2\nHEADER\n9\n\$ACADVER\n1\nAC1015\n" +
            "9\n\$DWGCODEPAGE\n3\nANSI_936\n0\nENDSEC\n0\nSECTION\n2\nENTITIES\n" +
            "0\nTEXT\n1\n歌词\\U+6708\n0\nENDSEC\n0\nEOF\n"
        assertEquals("歌词月", decodeDxfLyrics(data.toByteArray(Charset.forName("GBK"))))
    }

    @Test fun binaryGroupRecordsAndUnrelatedInput() {
        val out = ByteArrayOutputStream()
        out.write("AutoCAD Binary DXF\r\n\u001a\u0000".encodeToByteArray())
        fun txt(code: Int, text: String) {
            out.write(code and 255)
            out.write(code ushr 8)
            out.write(text.encodeToByteArray())
            out.write(0)
        }
        txt(0, "SECTION")
        txt(2, "ENTITIES")
        txt(0, "TEXT")
        // Numeric insertion X coordinate (little-endian double).
        out.write(10)
        out.write(0)
        out.write(byteArrayOf(0, 0, 0, 0, 0, 0, 0xf0.toByte(), 0x3f))
        txt(1, "[00:02.75]唱词")
        txt(0, "ENDSEC")
        txt(0, "EOF")
        assertEquals("[00:02.75]唱词", decodeDxfLyrics(out.toByteArray()))
        assertNull(decodeDxfLyrics("a random file called sheet.dxf".encodeToByteArray()))
    }

    @Test fun dwgRecordTextDoesNotExecuteFields() {
        val source = "{\\H2x;中文}\\P下一句".encodeToByteArray()
        val records = "UNIDWG1\u0000".encodeToByteArray() + byteArrayOf(0, 0, 1, source.size.toByte(), 0, 0, 0) + source
        assertEquals("中文\n下一句", decodeDwgLyricRecords(records))
        assertNull(decodeDwgLyricRecords(records.copyOf(records.size - 1)))
    }
}
