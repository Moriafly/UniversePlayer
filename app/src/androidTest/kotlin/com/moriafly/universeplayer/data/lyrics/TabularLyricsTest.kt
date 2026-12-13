package com.moriafly.universeplayer.data.lyrics

import com.moriafly.universeplayer.lyrics.LyricCompanion
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.decodeTabularLyrics
import com.moriafly.universeplayer.lyrics.parseLyrics
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TabularLyricsTest {
    @Test fun workbookMatchesTranslationByTimeNotRowOrder() {
        val entries = mapOf(
            "xl/workbook.xml" to """
                <workbook xmlns="$sheetNs" xmlns:r="$officeRelationships">
                  <sheets><sheet name="Original" sheetId="1" r:id="rId1"/><sheet name="翻译" sheetId="2" r:id="rId2"/></sheets>
                </workbook>
            """.trimIndent(),
            "xl/_rels/workbook.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="$officeRelationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="$officeRelationships/worksheet" Target="worksheets/sheet2.xml"/>
                </Relationships>
            """.trimIndent(),
            "xl/worksheets/sheet1.xml" to worksheet(listOf(
                listOf("start_ms", "lyrics", "end_ms"), listOf("5500", "One & two", "7920"), listOf("8200", "Three", ""),
            )),
            "xl/worksheets/sheet2.xml" to worksheet(listOf(
                listOf("start_seconds", "翻译"), listOf("8.2", "三"), listOf("5.5", "一与二"),
            )),
            "xl/vbaProject.bin" to "not a lyric or executable code",
        )
        for (extension in listOf("xlsx", "xlsm")) {
            val lines = parseLyrics(checkNotNull(readZip(extension, entries)))
            assertEquals(listOf("One & two", "Three"), lines.map { it.text })
            assertEquals(5500L, lines[0].timeMillis)
            assertEquals(7920L, lines[0].endMillis)
            assertEquals(listOf(LyricCompanion(LyricCompanionKind.TRANSLATION, "一与二")), lines[0].companions)
            assertEquals(listOf(LyricCompanion(LyricCompanionKind.TRANSLATION, "三")), lines[1].companions)
        }
    }

    @Test fun unlabelledRowsKeepTheOrderAndOnlyUseExplicitClockValues() {
        val rows = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
              <office:body><office:spreadsheet><table:table table:name="Lyrics">
                <table:table-row><table:table-cell office:value-type="string"><text:p>00:04.120</text:p></table:table-cell>
                  <table:table-cell office:value-type="string"><text:p>First line</text:p></table:table-cell></table:table-row>
                <table:table-row><table:table-cell office:value-type="string"><text:p>Second line</text:p></table:table-cell></table:table-row>
              </table:table></office:spreadsheet></office:body>
            </office:document-content>
        """.trimIndent()
        val lyrics = checkNotNull(readZip("ods", mapOf("content.xml" to rows)))
        val lines = parseLyrics(lyrics)
        assertTrue(lines.any { it.text == "First line" && it.timeMillis == 4120L })
        assertTrue(lines.any { it.text == "Second line" && it.timeMillis == -1L })
    }

    @Test fun largeSheetKeepsAWholeLinePrefixWithinPlaybackStorage() {
        val workbook = """
            <workbook xmlns="$sheetNs" xmlns:r="$officeRelationships">
              <sheets><sheet name="Lyrics" sheetId="1" r:id="rId1"/></sheets>
            </workbook>
        """.trimIndent()
        val relationships = """
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="$officeRelationships/worksheet" Target="worksheets/sheet1.xml"/>
            </Relationships>
        """.trimIndent()
        val rows = listOf(listOf("lyrics")) + List(300) { listOf("夜".repeat(2000) + "-end") }
        val source = checkNotNull(readZip("xlsx", mapOf(
            "xl/workbook.xml" to workbook,
            "xl/_rels/workbook.xml.rels" to relationships,
            "xl/worksheets/sheet1.xml" to worksheet(rows),
        )))
        assertTrue(source.encodeToByteArray().size <= 1_048_576)
        val imported = parseLyrics(source)
        assertTrue(imported.size in 1..299)
        assertTrue(imported.all { it.text.endsWith("-end") && it.text.length == 2004 })
    }

    private fun readZip(extension: String, entries: Map<String, String>): String? {
        val file = File.createTempFile("tabular-test-", ".$extension")
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, text) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
            return decodeTabularLyrics(file, "song.$extension")
        } finally {
            file.delete()
        }
    }

    private fun worksheet(rows: List<List<String>>) = buildString {
        append("<worksheet xmlns=\"").append(sheetNs).append("\"><sheetData>")
        rows.forEachIndexed { number, cells ->
            append("<row r=\"").append(number + 1).append("\">")
            cells.forEachIndexed { column, value ->
                append("<c r=\"").append('A' + column).append(number + 1).append("\" t=\"inlineStr\"><is><t>")
                append(value.replace("&", "&amp;").replace("<", "&lt;"))
                append("</t></is></c>")
            }
            append("</row>")
        }
        append("</sheetData></worksheet>")
    }

    private companion object {
        const val sheetNs = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        const val officeRelationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    }
}
