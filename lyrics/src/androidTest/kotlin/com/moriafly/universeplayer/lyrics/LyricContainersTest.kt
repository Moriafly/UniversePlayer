package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricContainersTest {
    @Test fun zipAndArchiveAliasesFindLyricMembersWithoutMaterializingPaths() {
        val zip = zipOf(
            "../lyrics.txt" to "ignore escaped path".encodeToByteArray(),
            "README.txt" to "ignore unrelated prose".encodeToByteArray(),
            "album/lyrics.refrain.lrc" to "[00:02.00]下一句".encodeToByteArray(),
        )
        for (ext in listOf("zip", "archive", "backup", "project", "bin")) {
            fileWith(zip) { f -> assertEquals(ext, "[00:02.00]下一句", decodeLyricContainer(f, "album.$ext")) }
        }
        fileWith(zipOf("metadata.txt" to "not lyric data".encodeToByteArray())) {
            assertNull(decodeLyricContainer(it, "album.zip"))
        }
        fileWith(zipOf("nested.zip" to zip)) { assertNull(decodeLyricContainer(it, "album.zip")) }
    }

    @Test fun gzipSupportsJsonCompoundSuffixAndValidatesDecompression() {
        val compressed = gzip("""{"plainLyrics":"第一行\n第二行"}""")
        assertEquals("第一行\n第二行", decodeLyricFile(compressed, "track.json.gz"))
        assertEquals("[00:03.20]Third", decodeLyricFile(gzip("[00:03.20]Third"), "track.lrc.gz"))
        assertEquals("Untimed lyrics", decodeLyricFile(gzip("Untimed lyrics"), "track.gz"))
        assertNull(decodeLyricFile(gzip("""{"password":"ignore"}"""), "track.json.gz"))
        assertNull(decodeLyricFile(compressed.copyOf(compressed.size - 4), "track.json.gz"))
        assertNull(decodeLyricFile(byteArrayOf(1, 2, 3, 4), "track.bin"))
        assertEquals("Project line", decodeLyricFile("""{"lyrics":"Project line"}""".encodeToByteArray(), "track.project"))
    }

    @Test fun ustarScansRegularMembersAndRejectsBadChecksum() {
        val tar = tarWithLyric()
        fileWith(tar) { f -> assertEquals("[00:00.00]A tar verse", decodeLyricContainer(f, "track.archive")) }
        val compressed = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(tar) } }
        assertEquals("[00:00.00]A tar verse", decodeLyricFile(compressed.toByteArray(), "track.tar.gz"))
        tar[0] = 'x'.code.toByte()
        fileWith(tar) { f -> assertNull(decodeLyricContainer(f, "track.archive")) }
    }

    private fun tarWithLyric(): ByteArray {
        val out = ByteArray(4 * 512)
        val contents = "[00:00.00]A tar verse".encodeToByteArray()
        "lyrics.lrc".encodeToByteArray().copyInto(out)
        "0000644".encodeToByteArray().copyInto(out, 100)
        contents.size.toString(8).padStart(11, '0').encodeToByteArray().copyInto(out, 124)
        out.fill(32, 148, 156)
        out[156] = '0'.code.toByte()
        "ustar".encodeToByteArray().copyInto(out, 257)
        "00".encodeToByteArray().copyInto(out, 263)
        val checksum = out.take(512).sumOf { it.toInt() and 255 }
        checksum.toString(8).padStart(6, '0').encodeToByteArray().copyInto(out, 148)
        out[154] = 0
        contents.copyInto(out, 512)
        return out
    }

    private fun gzip(content: String) = ByteArrayOutputStream().apply {
        GZIPOutputStream(this).use { it.write(content.encodeToByteArray()) }
    }.toByteArray()

    private fun zipOf(vararg entries: Pair<String, ByteArray>) = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private inline fun fileWith(bytes: ByteArray, block: (File) -> Unit) {
        val file = File.createTempFile("lyric-import-", ".archive")
        try { file.writeBytes(bytes); block(file) } finally { file.delete() }
    }
}
