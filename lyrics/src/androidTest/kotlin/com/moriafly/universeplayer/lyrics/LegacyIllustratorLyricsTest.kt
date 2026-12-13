package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LegacyIllustratorLyricsTest {
    @Test fun visibleTextObjectsDecodeLiteralRunsEscapesAndParagraphs() {
        val file = eps("""
            0 To
            /_Helvetica 16 Tf
            0 Tr
            1 0 0 1 110 210 0 Tp
            (First \050verse\051\r) Tx
            (caf\351 ) Tj
            <45e4b896e7958c> Tx
            (Overflow) TX
            TP
            TO
            0 To
            3 Tr
            (Hidden text) Tx
            0 Tr
            (Second \
            line) Tx
            TO
        """.trimIndent())
        assertEquals("First (verse)\ncafé E世界\nSecond line", decodeLegacyIllustratorLyrics(file))
    }

    @Test fun dosPreviewWrapperReadsOnlyThePostScriptSegment() {
        val postScript = eps("0 To (Hello there) Tx TO")
        val offset = 64
        val header = ByteBuffer.allocate(offset + postScript.size + 32).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(0xc6d3d0c5.toInt())
        header.putInt(offset)
        header.putInt(postScript.size)
        header.position(offset)
        header.put(postScript)
        header.put("0 To (bad preview) Tx TO".encodeToByteArray())
        assertEquals("Hello there", decodeLegacyIllustratorLyrics(header.array()))
        header.putInt(8, -1)
        assertNull(decodeLegacyIllustratorLyrics(header.array()))
    }

    @Test fun noPostScriptExecutionOrExtractionFromNestedAndBinaryContent() {
        val binary = "0 To (Binary tokens are not lyrics) Tx TO"
        val text = """
            %%BeginProlog
            0 To (Not from the artwork) Tx TO
            %%EndProlog
            %%BeginDocument: embedded.eps
            0 To (Embedded tokens) Tx TO
            %%EndDocument
            %%BeginData: ${'$'}COUNT ASCII Bytes
            ${'$'}DATA
            %%EndData
            { 0 To (Never evaluate a procedure) Tx TO } bind pop
            (No generic PostScript text) show
            0 To (Only this line) Tx TO
        """.trimIndent().replace("\$COUNT", binary.length.toString()).replace("\$DATA", binary)
        assertEquals("Only this line", decodeLegacyIllustratorLyrics(eps(text)))
    }

    @Test fun rejectsUnrecognizedCreatorsAndDamagedDocuments() {
        assertNull(decodeLegacyIllustratorLyrics(eps("0 To (Generic PostScript) Tx TO", "Other")))
        assertNull(decodeLegacyIllustratorLyrics(eps("0 To (Trailing text) Tx")))
        assertNull(decodeLegacyIllustratorLyrics(eps("0 To (Missing end")))
        assertNull(decodeLegacyIllustratorLyrics(eps("%%BeginBinary: 999999\n0 To (Bad size) Tx TO")))
    }

    private fun eps(body: String, creator: String = "Adobe Illustrator(TM) 7.0"): ByteArray =
        ("%!PS-Adobe-3.0 EPSF-3.0\n%%Creator: " + creator +
            "\n%%BoundingBox: 0 0 612 792\n%%EndComments\n" + body + "\n%%EOF").encodeToByteArray()
}
