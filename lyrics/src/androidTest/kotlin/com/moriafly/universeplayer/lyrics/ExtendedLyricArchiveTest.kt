package com.moriafly.universeplayer.lyrics

import com.github.luben.zstd.ZstdOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class ExtendedLyricArchiveTest {
    private val native = "[00:01.20]Moon lyric fixture"
    private val cue = "$native\n".toByteArray()

    @Test fun regularTarAndCompressedStreamsKeepOnlyActualLyrics() {
        val tar = ByteArrayOutputStream().also { buffer ->
            TarArchiveOutputStream(buffer).use { archive ->
                archive.tarEntry("readme.txt", "Not lyrics".toByteArray())
                archive.tarEntry("music/lyrics.lrc", cue)
            }
        }.toByteArray()
        assertArchive("lyrics.tar", tar)
        assertArchive("lyrics.tar.bz2", byteArchive { BZip2CompressorOutputStream(it).use { output -> output.write(tar) } })
        assertArchive("lyrics.lrc.xz", byteArchive { XZOutputStream(it, LZMA2Options()).use { output -> output.write(cue) } })
        assertArchive("lyrics.tar.zst", byteArchive { ZstdOutputStream(it).use { output -> output.write(tar) } })
    }

    @Test fun apkAndSevenZipUseInventoryAndSkipNonLyricPayloads() {
        val apk = byteArchive { buffer ->
            ZipOutputStream(buffer).use {
                // Native APK manifests are Android binary XML; entry is never read by the importer.
                it.putNextEntry(ZipEntry("AndroidManifest.xml"))
                it.write(byteArrayOf(3, 0, 8, 0, 8, 0, 0, 0))
                it.closeEntry()
                it.putNextEntry(ZipEntry("assets/lyrics.lrc"))
                it.write(cue)
                it.closeEntry()
            }
        }
        assertArchive("lyrics.apk", apk)
        assertArchive("not-an-apk.apk", byteArchive { buffer ->
            ZipOutputStream(buffer).use {
                it.putNextEntry(ZipEntry("assets/lyrics.lrc")); it.write(cue); it.closeEntry()
            }
        }, expected = null)
        val file = File.createTempFile("lyrics", ".7z")
        try {
            SevenZOutputFile(file).use { archive ->
                val item = SevenZArchiveEntry().apply { name = "music/lyrics.lrc"; size = cue.size.toLong() }
                archive.putArchiveEntry(item)
                archive.write(cue)
                archive.closeArchiveEntry()
            }
            assertEquals(native, decodeExtendedLyricArchive(file, "lyrics.7z")?.trimEnd())
        } finally {
            file.delete()
        }
    }

    @Test fun nativeContainerFramingAndChecksums() {
        for ((name, fixture) in compactNativeSamples) {
            val bytes = Base64.getDecoder().decode(fixture)
            assertArchive(name, bytes)
            assertArchive(name, bytes.copyOf(8), expected = null)
        }
        val rar = Base64.getDecoder().decode(compactNativeSamples.getValue("lyrics.rar"))
        val officePath = "lyrics.lrc".toByteArray()
        val offset = rar.indices.first { it + officePath.size <= rar.size && rar.copyOfRange(it,it + officePath.size).contentEquals(officePath) }
        rar[offset + officePath.size + 5] = 0
        assertArchive("lyrics.rar", rar, expected = null)
    }

    private fun assertArchive(name: String, bytes: ByteArray, expected: String? = native) {
        val file = File.createTempFile("lyric", ".fixture")
        try {
            file.writeBytes(bytes)
            val source = decodeExtendedLyricArchive(file, name)
            if (expected == null) assertNull(name, source) else assertEquals(name, expected, source?.trimEnd())
        } finally {
            file.delete()
        }
    }
    private fun byteArchive(write: (ByteArrayOutputStream) -> Unit): ByteArray =
        ByteArrayOutputStream().also(write).toByteArray()
    private fun TarArchiveOutputStream.tarEntry(name: String, bytes: ByteArray) {
        val entry = TarArchiveEntry(name).apply { size = bytes.size.toLong() }
        putArchiveEntry(entry); write(bytes); closeArchiveEntry()
    }

    // Authored compact fixtures: dpkg-deb-generated .deb, standards-framed .rpm,
    // and CAB/RAR members also decoded independently with libarchive.
    private val compactNativeSamples = mapOf(
        "lyrics.deb" to "ITxhcmNoPgpkZWJpYW4tYmluYXJ5ICAgMTc5NzE3NjM4NiAgMCAgICAgMCAgICAgMTAwNjQ0ICA0ICAgICAgICAgYAoyLjAKY29udHJvbC50YXIueHogIDE3OTcxNzYzODYgIDAgICAgIDAgICAgIDEwMDY0NCAgMzA0ICAgICAgIGAK/Td6WFoAAATm1rRGBMDuAYBQIQEWAAAAAAAAAB+WHLDgJ/8A5l0AFwu8HH0BlcAdSj55FcLMJqNjHDjZb7lW1PkJgrw8on0WBQBcVkFXbQuyQu+sHJ56NIg6hszYrhOWXk0bni3ye5Vd00K0m7cfynVh2hdp1Av7mJ4CyJoNpQwaPBnA/yQPWkYcjUMrf7yYF73puvLxqec2RNUaXSHaB41w2X6bPhGIHz/xLIJqt5k+pYt7c4nhjGKJH3jeULIikQrL8Qw0ra/aQfj0RmhktHx5TttCLEaZ2sYUj/AXRqBWqt1P8thByxElZnoIPQPOSZG+2bCkFcopiU9nIvL9AvMI3kMyf60lSIpToAAAAAAJ+iE0m2nOMgABigKAUAAAiChbh7HEZ/sCAAAAAARZWmRhdGEudGFyLnh6ICAgICAxNzk3MTc2Mzg2ICAwICAgICAwICAgICAxMDA2NDQgIDI2OCAgICAgICBgCv03elhaAAAE5ta0RgTAzAGAUCEBFgAAAAAAAABqKhac4Cf/AMRdABcLvBx9AZXAHUpGnBzE/y67neFgHoha3l4q9nhDSfGfMUEYrRk+/BZFKQ3rziCri6YcHGkd/ocGxwe7l3XDBiWzOKaobFMV7apEyQ35jl5ItqOOdbayzZe1S86F1aHa4mIXurgUlkvH9rbUDnC+lAKDEd2QfB5DCT1RuPjmYFdyJ/iesxlxmiVj8ByiYo/HmmGsooC6VyfDo66Pat/bzY0ZW1mI4Ji7Uuzn5pMu4xVzratlEmq7n97lm0NgFdOTazwBZoAAxWxlmJy8PksAAegBgFAAAAn8x4WxxGf7AgAAAAAEWVo=",
        "lyrics.rpm" to "7avu2wMAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAjq3oAQAAAAAAAAAAAAAAAI6t6AEAAAAAAAAAAAAAAAAfiwgAQ7weawL/MzA3MDcwNEACFoaJJgbYgSEaN8WAKIBQp6dfWlykX5yRWJSqn1tanJmsn1NZlJlcrJdTlMzAEG1gYGVgqGdkEOubn5+nAJZSSMusKCktSuViYGAwwHArPksNyANJMEZIkKOnj2uQoqIi0GoGAPtKyXsoAQAA",
        "lyrics.rar" to "UmFyIRoHAM+QcwAADQAAAAAAAADaKHQAgCoAHQAAAB0AAAAD/GEYcgAAAAAUMAoApIEAAGx5cmljcy5scmNbMDA6MDEuMjBdTW9vbiBseXJpYyBmaXh0dXJlCgSwewAABwA=",
        "lyrics5.rar" to "UmFyIRoHAQDFGjMyAwEAAC2iPWIZAgIdBB2kgwL8YRhyAAEKbHlyaWNzLmxyY1swMDowMS4yMF1Nb29uIGx5cmljIGZpeHR1cmUKGbI6NQMFAAA=",
        "lyrics.cab" to "TVNDRgAAAABsAAAAAAAAACwAAAAAAAAAAwEBAAEAAAAAAAAARwAAAAEAAAAdAAAAAAAAAAAAAAAAAAAAbHlyaWNzLmxyYwAOUxx1HQAdAFswMDowMS4yMF1Nb29uIGx5cmljIGZpeHR1cmUK",
        "lyrics-mszip.cab" to "TVNDRgAAAAAeAQAAAAAAACwAAAAAAAAAAwEBAAIAAAAAAAAAYgAAAAIAAQCYngAAAAAAAAAAAAAAAAAAZmlsbGVyLmJpbgAdAAAAmJ4AAAAAAAAAAAAAbHlyaWNzLmxyYwDHTURBhwAAgENL7cmxCYAwEADA3ikygbyW7uAEwUoUAmIgKOj2DuJdezliiqEfY5lrPdPxtrKmvTzX3bYuSymllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllP/ID6JXmTklALUeQ0vtySEBAAAAgKD/r51hgYqUUkoppZRSSimllFJKKaWUUkq5ZQ==",
    )
}
