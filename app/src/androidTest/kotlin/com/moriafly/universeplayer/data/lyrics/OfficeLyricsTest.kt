package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.decodeOfficeLyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class OfficeLyricsTest {
    @Test
    fun readsWordParagraphsAndIgnoresDeletedTextAndUnrelatedParts() {
        val doc = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>
                    <w:p><w:r><w:t xml:space="preserve">Hello </w:t></w:r><w:r><w:t>world &amp; moon</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Next</w:t><w:br/><w:t>line</w:t></w:r><w:del><w:r><w:t>deleted</w:t></w:r></w:del></w:p>
                </w:body>
            </w:document>
        """.trimIndent()
        val members = mapOf("word/document.xml" to doc.encodeToByteArray(), "word/header1.xml" to "Ignore".encodeToByteArray())
        assertEquals("Hello world & moon\nNext\nline", archive("docx", members))
        assertEquals("Hello world & moon\nNext\nline", archive("docm", members))
        val withDtd = "<!DOCTYPE w:document SYSTEM 'https://invalid.example/no-fetch.dtd'>" + doc
        assertNull(archive("docx", mapOf("word/document.xml" to withDtd.encodeToByteArray())))
    }

    @Test
    fun readsOdfParagraphsKeepsSpacingAndIgnoresAnnotations() {
        val doc = """
            <o:document-content xmlns:o="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:t="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                <o:body><o:text><t:h>First</t:h><t:p>A<t:s t:c="2"/><t:span>B</t:span><o:annotation><t:p>hidden</t:p></o:annotation><t:line-break/>C</t:p></o:text></o:body>
            </o:document-content>
        """.trimIndent()
        assertEquals("First\nA  B\nC", archive("odt", mapOf("content.xml" to doc.encodeToByteArray())))
    }

    @Test
    fun selectsTheReferencedPagesBodyAndRejectsTruncatedFrames() {
        val stream = bodyArchive()
        assertEquals("One\nTwo", archive("pages", mapOf("Index/Document.iwa" to stream)))
        assertNull(archive("pages", mapOf("Index/Document.iwa" to stream.copyOf(stream.size - 1))))
        assertEquals("One\nTwo", archive("pages", mapOf("Index.zip" to zip(mapOf("Document.iwa" to stream)))))
        assertEquals("One\nTwo", archive("pages", mapOf("Song.pages/Index.zip" to zip(mapOf("Index/Document.iwa" to stream)))))
    }

    @Test
    fun readsLegacyPagesBodyWithoutAddingAnExtraLineAfterTerminalBreak() {
        val legacy = """
            <sl:document xmlns:sl="http://developer.apple.com/namespaces/sl" xmlns:sf="http://developer.apple.com/namespaces/sf">
                <sl:prototype><sf:text-storage sf:kind="body"><sf:text-body><sf:p>Template text</sf:p></sf:text-body></sf:text-storage></sl:prototype>
                <sf:text-storage sf:kind="header"><sf:text-body><sf:p>Not the body</sf:p></sf:text-body></sf:text-storage>
                <sf:text-storage sf:kind="body"><sf:text-body><sf:section><sf:layout>
                    <sf:p>One<sf:br/></sf:p><sf:p>Two<sf:br/></sf:p>
                </sf:layout></sf:section></sf:text-body></sf:text-storage>
            </sl:document>
        """.trimIndent()
        assertEquals("One\nTwo", archive("pages", mapOf("index.xml" to legacy.encodeToByteArray())))
    }

    private fun archive(ext: String, entries: Map<String, ByteArray>): String? {
        val file = File.createTempFile("office-lyrics-", ".$ext")
        return try {
            file.writeBytes(zip(entries))
            decodeOfficeLyrics(file, "song.$ext")
        } finally { file.delete() }
    }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val sink = ByteArrayOutputStream()
        ZipOutputStream(sink).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return sink.toByteArray()
    }

    // Authored fixture: known protobuf message IDs/fields, using one Snappy literal chunk.
    // Two storages of the same type ensure we follow the actual body reference rather than searching strings.
    private fun bodyArchive(): ByteArray {
        fun varint(value: Int): ByteArray {
            val bytes = ByteArrayOutputStream()
            var n = value
            while (n > 127) { bytes.write(n and 127 or 128); n = n ushr 7 }
            bytes.write(n)
            return bytes.toByteArray()
        }
        fun int(tag: Int, value: Int) = varint(tag shl 3) + varint(value)
        fun bytes(tag: Int, value: ByteArray) = varint(tag shl 3 or 2) + varint(value.size) + value
        fun archive(id: Int, type: Int, payload: ByteArray): ByteArray {
            val header = int(1, id) + bytes(2, int(1, type) + int(3, payload.size))
            return varint(header.size) + header + payload
        }
        val payload = archive(1, 10000, bytes(4, int(1, 3))) +
            archive(2, 2001, bytes(3, "ignore same type".encodeToByteArray())) +
            archive(3, 2001, bytes(3, "One\u2028Two".encodeToByteArray()))
        val literalHeader = if (payload.size <= 60) byteArrayOf(((payload.size - 1) shl 2).toByte())
            else byteArrayOf((60 shl 2).toByte(), (payload.size - 1).toByte())
        val raw = varint(payload.size) + literalHeader + payload
        return byteArrayOf(0, raw.size.toByte(), 0, 0) + raw
    }
}
