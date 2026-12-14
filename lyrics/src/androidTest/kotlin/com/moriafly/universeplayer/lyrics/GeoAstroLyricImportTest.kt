package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

import org.junit.Test

class GeoAstroLyricImportTest {
    @Test fun readsNativeTextFieldsWithNoExternalReferences() {
        fun read(s: String, x: String) = decodeGeoAstroLyrics(s.encodeToByteArray(),x)
        val kml = """<?xml version="1.0"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>
            <name>Not lyrics</name><Placemark><description><![CDATA[Sing<br/>with &amp; me<script>hide()</script>]]></description>
            <ExtendedData><Data name="lyrics"><value>今晚</value></Data></ExtendedData>
            <Point><coordinates>1,2</coordinates></Point></Placemark></Document></kml>"""
        check(read(kml,"kml") == "Sing\nwith & me\n今晚")
        val zipBytes = ByteArrayOutputStream()
        ZipOutputStream(zipBytes).use { zip ->
            listOf("../unsafe.kml" to kml.replace("Sing", "Unsafe"),"doc.kml" to kml).forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(text.encodeToByteArray()); zip.closeEntry()
            }
        }
        check(decodeGeoAstroLyrics(zipBytes.toByteArray(),"kmz") == "Sing\nwith & me\n今晚")
        val gpx = """<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1">
            <metadata><desc>First line</desc></metadata><wpt lat="1" lon="2"><name>No</name>
            <cmt>Second line</cmt><link href="https://example.invalid/"></link></wpt></gpx>"""
        check(read(gpx,"gpx") == "First line\nSecond line")
        check(read("""<!DOCTYPE gpx SYSTEM "file:///not-read"><gpx><metadata><desc>X</desc></metadata></gpx>""","gpx")==null)
        check(read("""{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"description":"One","name":"Skip"},"geometry":null},{"type":"Feature","properties":{"lyrics":["Two","三"],"description":"Skip"},"geometry":null}]}""","geojson") == "One\nTwo\n三")
        check(read("""{"type":"Feature","properties":{"name":"Skip"},"geometry":null}""","geojson")==null)
        val pdb = """
            |HEADER    OXYGEN TRANSPORT
            |REMARK 999 LYRICS: Stay beside me
            |REMARK 999 until tonight
            |REMARK   2 RESOLUTION.    3.00 ANGSTROMS.
            |END
        """.trimMargin()
        check(read(pdb,"pdb") == "Stay beside me\nuntil tonight")
        check(read("HEADER    OXYGEN TRANSPORT\nREMARK   2 RESOLUTION.    3.00 ANGSTROMS.\nEND","pdb")==null)
        val cif = """
            |data_lyrics
            |_cell.length_a 4.9
            |_song.lyrics
            |;
            |Sing with me
            |tonight
            |;
            |loop_
            |_lyrics.text
            |_lyrics.other
            |'A second line' no
            |第三句 no
        """.trimMargin()
        check(read(cif,"cif") == "Sing with me\ntonight\nA second line\n第三句")
        check(read("data_crystal\n_struct.title 'No lyrics'\n","cif")==null)
        val mol = """
            |Hydrogen
            |  UniversePlayer
            |A line in the molfile comment
            |  1  0  0  0  0  0            999 V2000
            |    0.0000    0.0000    0.0000 H   0  0  0  0  0  0  0  0  0  0  0  0
            |M  END
        """.trimMargin()
        check(read(mol,"mol") == "A line in the molfile comment")
        val sdf = mol + "\n>  <LYRICS>\nEmbedded lyric field\nNext line\n\n>  <MOLECULAR_WEIGHT>\n1.00\n\n" + "$$$$\n"
        check(read(sdf,"sdf") == "A line in the molfile comment\nEmbedded lyric field\nNext line")
        fun block(vararg cards: String) = cards.joinToString("") { it.padEnd(80) }.padEnd(2880)
        val header=block("SIMPLE  =                    T","BITPIX  =                    8","NAXIS   =                    0",
            "EXTEND  =                    T","COMMENT Ordinary scientific metadata","COMMENT LYRICS: Sing, little star","END")
        check(read(header,"fit") == "Sing, little star")
        val table=block("XTENSION= 'TABLE   '","BITPIX  =                    8","NAXIS   =                    2",
            "NAXIS1  =                   26","NAXIS2  =                    2","PCOUNT  =                    0","GCOUNT  =                    1",
            "TFIELDS =                    2","TBCOL1  =                    1","TFORM1  = 'A20'","TTYPE1  = 'LYRICS'",
            "TBCOL2  =                   21","TFORM2  = 'I6'","TTYPE2  = 'START_MS'","END")
        val body = ("One".padEnd(20)+"1250".padStart(6)+"Two".padEnd(20)+"2000".padStart(6)).padEnd(2880)
        check(read(header+table+body,"fits") == "Sing, little star\n[00:01.250]One\n[00:02.000]Two")
        check(read(header.replaceFirst("SIMPLE","BROKEN"),"fts") == null)
        check(read(header, "fts") == "Sing, little star")
    }
}
