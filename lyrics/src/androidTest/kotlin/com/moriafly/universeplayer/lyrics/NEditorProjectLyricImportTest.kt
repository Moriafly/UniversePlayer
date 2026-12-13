package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NEditorProjectLyricImportTest {
    @Test fun importsNativeScoreWithoutReapplyingClipStartOrTempo() {
        val bytes = Base64.getDecoder().decode(fixture)
        val source = requireNotNull(decodeLyricFile(bytes, "score.nep"))
        val file = File.createTempFile("native-score", ".nep")
        try {
            file.writeBytes(bytes)
            assertEquals(source, decodeAdditionalLyricDocument(file, "score.nep"))
        } finally {
            file.delete()
        }
        val line = parseLyrics(source).single()
        assertEquals("Shine Moon", line.text)
        assertEquals(525L, line.timeMillis)
        assertEquals(725L, line.words.first().endMillis)
        assertEquals(825L, line.words.last().timeMillis)
        assertEquals(1055L, line.endMillis)
    }

    @Test fun arbitraryZipWithProjectJsonIsNotANativeScore() {
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use {
                it.putNextEntry(ZipEntry("project.json"))
                it.write("{\"version\":\"1.1\",\"tracks\":[]}".toByteArray())
                it.closeEntry()
            }
        }.toByteArray()
        assertNull(decodeLyricFile(bytes, "wrong.nep"))
    }

    // Produced by the N-Editor v0.62.21 release writer with a self-authored two-note score.
    private val fixture =
        "UEsDBBQAAAAIABgUjl1k+UNfIAAAAB8AAAALAAAAZm9ybWF0Lmpzb26rVkrLL8pNLFGyUlDKSy1Q0lFQKkstKs7MzwOKGNYC" +
        "AFBLAwQUAAAACAAYFI5dtyzXosoCAAC1DgAADAAAAHByb2plY3QuanNvbu1Xy27jIBTd9ysi1lVlN23nsavU7cxi2t2oQhRw" +
        "jGqDBdjTqMq/z8U4Nti4nU3npUqRlZzDffjeA5c8n2w2qOPaCCXR5w3Kz3J06rDWWNwQWwIo26rqsVoxXi1Qy+tGAZBn2Vk2" +
        "IZh3XFoDxHfANpvn/gnsAycW0GGxh5r66KCHDqdJk3xpcjWawPPeRxc1x0bsVhOoOTGt5i6H0Z1sa66JVRrQixFlXKpayCM+" +
        "D6QJfUz4F8xVslOCcjQFILWLiO6c0QQ/CjmspqSa4ET1feqpDnj/yvIplzCfICczRujBaq8FdfhtKSSPuaZUktfe5X2KwcYS" +
        "bQ2uE0tcMlBRIK6yiOhtvMlFFijAV7uFDoAOPX++4KmSRkkiLe54paiw+1gTQ4R9xXEtnoALK+AS16Imer8ggu7c3l1/vbn+" +
        "dhPVwhdQwisZH3MbkYd4LTIcEmUvBwpblwyRxSGCX1E41IkHJ9uES8T2EExQk+J6cR6rFHuklWiwl4tLlsWy2BFaEmw4Z1GS" +
        "gYuE7OoV2X1RcOi8ieou11T34TXVbd9VN4b461U3fBtlgBphaYmhElYrOCeVGAbAtAKmg5A7rGDmacFmShuzx1y6bjc8ppUW" +
        "OxgHFS4yTCGneVERaZlQ2GiaJlRRGD4oMT+/DMZZ3VrnrCCV4SNoVKUWYKeqtu9mOA0bImcjtXiap0DBm56DJRe70s3Wi4+B" +
        "cSkYjL5FaNekV2dMon3B/ssX+49LNlJzbkW3yVfxb00Yx2LYy3NvPala+wLbbwUl12hDW90t+hR3PmryIsE1gfguDurVmlPr" +
        "03BrlnpPXpKG8ithfv3a0afz5tcOsnL+g/HGwG6Ez2++fGxfGQOf3i8fU4g/MgYWVv/jDMj+2QkwHEEnx/9CBA6sDs5Pd8zE" +
        "DURF+4NoMeox+LeZe7+IKRrIFTFNCns8H0jTVAJ6PsY7nBx+AlBLAwQUAAAACAAYFI5dNHZNuBEAAAAPAAAAFAAAAGluZmVy" +
        "ZW5jZS9pbmRleC5qc29uq1ZKzSspykwtVrJSiI6tBQBQSwECFAMUAAAACAAYFI5dZPlDXyAAAAAfAAAACwAAAAAAAAAAAAAA" +
        "gAEAAAAAZm9ybWF0Lmpzb25QSwECFAMUAAAACAAYFI5dtyzXosoCAAC1DgAADAAAAAAAAAAAAAAAgAFJAAAAcHJvamVjdC5q" +
        "c29uUEsBAhQDFAAAAAgAGBSOXTR2TbgRAAAADwAAABQAAAAAAAAAAAAAAIABPQMAAGluZmVyZW5jZS9pbmRleC5qc29uUEsF" +
        "BgAAAAADAAMAtQAAAIADAAAAAA=="
}
