package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricCompanionKind
import com.moriafly.universeplayer.lyrics.decodeTabularLyrics
import com.moriafly.universeplayer.lyrics.parseLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ZipSpreadsheetLyricsTest {
    @Test
    fun followsExcelWorkbookRelationshipsPreservingSparseColumnsAndCachedValues() {
        val ss = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val pkg = "http://schemas.openxmlformats.org/package/2006/relationships"
        val parts = mapOf(
            "_rels/.rels" to """<Relationships xmlns="$pkg"><Relationship Id="main" Type="$rel/officeDocument" Target="/custom/workbook.xml"/></Relationships>""",
            "custom/workbook.xml" to """<workbook xmlns="$ss" xmlns:r="$rel"><sheets><sheet name="Lyrics" r:id="one"/><sheet name="Translations" r:id="two"/><sheet name="External" r:id="ext"/></sheets></workbook>""",
            "custom/_rels/workbook.xml.rels" to """
                <Relationships xmlns="$pkg">
                    <Relationship Id="one" Type="$rel/worksheet" Target="../parts/one.xml"/>
                    <Relationship Id="two" Type="$rel/worksheet" Target="/parts/two.xml"/>
                    <Relationship Id="ext" Type="$rel/worksheet" TargetMode="External" Target="file:///private/unread"/>
                    <Relationship Id="str" Type="$rel/sharedStrings" Target="strings.xml"/>
                    <Relationship Id="sty" Type="$rel/styles" Target="styles.xml"/>
                </Relationships>
            """.trimIndent(),
            "custom/strings.xml" to """<sst xmlns="$ss"><si><r><t>Hello </t></r><r><t>world &amp; sun</t></r><rPh><t>skip</t></rPh></si></sst>""",
            "custom/styles.xml" to """<styleSheet xmlns="$ss"><numFmts><numFmt numFmtId="164" formatCode="[m]:ss.000"/></numFmts><cellXfs><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>""",
            "parts/one.xml" to """<worksheet xmlns="$ss"><sheetData>
                <row r="1"><c r="A1" t="inlineStr"><is><t>timestamp</t></is></c><c r="C1" t="inlineStr"><is><t>lyrics</t></is></c></row>
                <row r="2"><c r="A2" s="1"><v>0.5</v></c><c r="C2" t="s"><v>0</v></c></row>
                <row r="4"><c r="A4"><v>43205</v></c><c r="C4" t="str"><f>NOT_RUN()</f><v>cached</v></c></row>
                <row r="5"><c r="A5"><v>43210</v></c><c r="C5" t="str"><f>NOT_RUN()</f></c></row>
            </sheetData></worksheet>""",
            "parts/two.xml" to """<worksheet xmlns="$ss"><sheetData>
                <row r="1"><c r="B1" t="inlineStr"><is><t>translation</t></is></c></row>
                <row r="2"><c r="B2" t="inlineStr"><is><t>第一行</t></is></c></row>
                <row r="4"><c r="B4" t="inlineStr"><is><t>第三行</t></is></c></row>
            </sheetData></worksheet>""",
            "xl/vbaProject.bin" to "never interpreted",
        )
        for (extension in listOf("xlsx", "xlsm")) {
            val lines = parseLyrics(importBook(extension, parts)!!)
            assertEquals(listOf(43200000L, 43205000L), lines.map { it.timeMillis })
            assertEquals(listOf("Hello world & sun", "cached"), lines.map { it.text })
            assertEquals(listOf("第一行", "第三行"), lines.map { it.companions.single().text })
            assertEquals(LyricCompanionKind.TRANSLATION, lines.first().companions.first().kind)
        }
    }

    @Test
    fun readsOdsTypedCellWithCoveredAndRepeatedColumnsWithoutReadingNotes() {
        val doc = """
            <o:document-content xmlns:o="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:t="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                xmlns:x="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                <o:body><o:spreadsheet><t:table t:name="Lyrics">
                    <t:table-row><t:table-cell><x:p>time</x:p></t:table-cell><t:covered-table-cell/><t:table-cell><x:p>lyrics</x:p></t:table-cell><t:table-cell><x:p>translation</x:p></t:table-cell></t:table-row>
                    <t:table-row><t:table-cell o:value-type="time" o:time-value="PT3M27.123S"><x:p>ignorable display</x:p></t:table-cell>
                    <t:covered-table-cell/><t:table-cell><x:p>Words<x:s/>here<o:annotation><x:p>not lyrics</x:p></o:annotation></x:p></t:table-cell>
                    <t:table-cell><x:p>翻译</x:p></t:table-cell><t:table-cell t:number-columns-repeated="1000000"/></t:table-row>
                    <t:table-row t:number-rows-repeated="1000000"><t:table-cell/></t:table-row>
                </t:table></o:spreadsheet></o:body>
            </o:document-content>
        """.trimIndent()
        val lyric = parseLyrics(importBook("ods", mapOf("content.xml" to doc))!!).single()
        assertEquals(207123L, lyric.timeMillis)
        assertEquals("Words here", lyric.text)
        assertEquals("翻译", lyric.companions.single().text)
        assertNull(importBook("ods", mapOf("content.xml" to "<!DOCTYPE d SYSTEM 'https://invalid.example/no.dtd'><d/>")))
    }

    private fun importBook(extension: String, members: Map<String, String>): String? {
        val book = File.createTempFile("test-lyrics-", ".$extension")
        return try {
            ZipOutputStream(book.outputStream()).use { zip ->
                for ((name, content) in members) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.encodeToByteArray())
                    zip.closeEntry()
                }
            }
            decodeTabularLyrics(book, "lyrics.$extension")
        } finally { book.delete() }
    }
}
