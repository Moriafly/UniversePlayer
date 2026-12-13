package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesignAndSyncMapImportTest {
    @Test fun recoveryUsesPayloadNotSuffixAndNeverInterpretsExecutables() {
        for (extension in recoveryLyricExtensions) {
            assertEquals("One line", parseLyrics(requireNotNull(
                decodeLyricFile("[00:01.00]One line".encodeToByteArray(), "song.$extension"),
            )).single().text)
            assertNull(decodeLyricFile("Just some arbitrary text".encodeToByteArray(), "song.$extension"))
            assertNull(decodeLyricFile("MZ[00:01.00]Not an executable parser".encodeToByteArray(), "song.$extension"))
        }
        val file = Files.createTempFile("recovery", ".backup").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("parts/lyrics.lrc"))
                zip.write("[00:02.00]Inside a ZIP".encodeToByteArray())
                zip.closeEntry()
            }
            assertEquals("Inside a ZIP", parseLyrics(requireNotNull(decodeLyricContainer(file, "song.c9c"))).single().text)
        } finally {
            file.delete()
        }
    }

    @Test fun chordProAndSmlProjectContent() {
        val chordPro = "{title: My song}\n[C]Sing [G/B]again\n{sot}\ne---4\n{eot}\n[Am]夜歌"
        assertEquals("Sing again\n夜歌", decodeLyricFile(chordPro.encodeToByteArray(), "song.cpm"))
        assertNull(decodeLyricFile("not ChordPro".encodeToByteArray(), "song.cpm"))
        val smil = """<smil xmlns="http://www.w3.org/ns/SMIL"><body><smilText begin="1s" end="2s">One line</smilText></body></smil>"""
        val cue = parseLyrics(requireNotNull(decodeLyricFile(smil.encodeToByteArray(), "song.sml"))).single()
        assertEquals("One line", cue.text)
        assertEquals(1000L, cue.timeMillis)
    }

    @Test fun aeneasExportsRetainOwnTimeUnitsAndRawInnerQuotes() {
        val payload = "f000001,00:01:02.500,00:01:04.025,\"Wind, \"come back\"\""
        for ((suffix, data) in listOf("csvh" to payload, "csvm" to payload
            .replace("00:01:02.500", "62.500").replace("00:01:04.025", "64.025"))) {
            val line = parseLyrics(requireNotNull(decodeLyricFile(data.encodeToByteArray(), "song.$suffix"))).single()
            assertEquals("Wind, \"come back\"", line.text)
            assertEquals(62500L, line.timeMillis)
            assertEquals(64025L, line.endMillis)
        }
        assertNull(decodeLyricFile(payload.encodeToByteArray(), "song.csvm"))
    }

    @Test fun bilingualTxmlAndLiteralPlantUmlAreImportedWithoutFetchingFiles() {
        val txml = """<txml><translatable><segment><source>[00:02.00]Rain &amp; sun</source>
            <target>雨与阳光</target></segment></translatable></txml>"""
        assertEquals("[00:02.00]Rain & sun\n[00:02.00]雨与阳光", decodeLyricFile(txml.encodeToByteArray(), "song.txml"))
        assertNull(decodeLyricFile(("<!DOCTYPE txml SYSTEM 'file:///ignored'>" + txml).encodeToByteArray(), "song.txml"))
        val pu = "@startuml\n!include https://example.invalid/ignored\ntitle One\nnote right of A: Two\n@enduml"
        assertEquals("One\nTwo", decodeLyricFile(pu.encodeToByteArray(), "song.pu"))
        val machine = "f001 0.500 1.234 \"落雨\""
        val human = "f001 00:00:00.500 00:00:01.234 \"落雨\""
        assertEquals(decodeLyricFile(machine.encodeToByteArray(), "song.txtm"), decodeLyricFile(human.encodeToByteArray(), "song.txth"))
        assertNull(decodeLyricFile(machine.encodeToByteArray(), "song.txth"))
    }

    @Test fun kritaImportsReferencedVectorTextOnly() {
        val file = Files.createTempFile("lyrics", ".kra").toFile()
        try {
            fun write(document: String) {
                ZipOutputStream(file.outputStream()).use { zip ->
                    val svg = """<svg xmlns="http://www.w3.org/2000/svg"><text>First &amp; last</text></svg>"""
                    for ((path, body) in linkedMapOf(
                        "mimetype" to "application/x-krita",
                        "maindoc.xml" to document,
                        "Song/layers/layer2.shapelayer/content.svg" to svg,
                        "Song/layers/layer3.shapelayer/content.svg" to svg.replace("First", "Decoy"),
                    )) {
                        zip.putNextEntry(ZipEntry(path)); zip.write(body.encodeToByteArray()); zip.closeEntry()
                    }
                }
            }
            val doc = """<DOC><IMAGE mime="application/x-kra" name="Song"><layers>
              <layer nodetype="grouplayer"><layers><layer nodetype="shapelayer" filename="layer2"/></layers></layer>
              <layer nodetype="paintlayer" filename="layer3"/>
            </layers></IMAGE></DOC>"""
            write("""<!DOCTYPE DOC PUBLIC '-//KDE//DTD krita 1.0//EN' 'http://www.koffice.org/DTD/krita-1.0.dtd'>""" + doc)
            assertEquals("First & last", decodeDesignPackageLyrics(file, "kra"))
            write("""<!DOCTYPE DOC [<!ENTITY probe SYSTEM "file:///never">]>""" + doc)
            assertNull(decodeDesignPackageLyrics(file, "kra"))
        } finally {
            file.delete()
        }
    }

    @Test fun psbVersionAndWideLayerSizesAreChecked() {
        fun int(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
        fun short(value: Int) = ByteBuffer.allocate(2).putShort(value.toShort()).array()
        fun wide(value: ByteArray) = ByteBuffer.allocate(8).putLong(value.size.toLong()).array() + value
        val text = "Wide layers"
        val descriptor = ByteArray(8) + "TxLr".encodeToByteArray() + int(1) + int(0) +
            "Txt TEXT".encodeToByteArray() + int(text.length) + text.toByteArray(Charsets.UTF_16BE)
        val tysh = short(1) + ByteArray(48) + short(50) + int(16) + descriptor
        val extra = ByteArray(12) + "8BIMTySh".encodeToByteArray() + int(tysh.size) + tysh
        val layer = ByteArray(16) + short(1) + ByteArray(10) + "8BIMnorm".encodeToByteArray() + ByteArray(4) +
            int(extra.size) + extra
        val sections = ByteArray(12) + "8BIMLr16".encodeToByteArray() + wide(short(1) + layer)
        val psb = "8BPS".encodeToByteArray() + short(2) + ByteArray(28) + wide(sections)
        assertEquals(text, decodeLyricFile(psb, "lyrics.psb"))
        assertNull(decodeLyricFile(psb, "lyrics.psd"))
        assertNull(decodeLyricFile(psb.copyOf(psb.size - 1), "lyrics.psb"))
    }
}
