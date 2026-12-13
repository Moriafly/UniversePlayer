package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SingingSynthBTest {
    private fun hasCue(ext: String, bytes: ByteArray, begin: Int = 500, end: Int = 1000) {
        val output = decodeSingingSynthBLyrics(bytes, ext)
        assertTrue("$ext: $output", output?.contains("<p begin=\"${begin}ms\" end=\"${end}ms\">歌&amp;詞</p>") == true)
    }

    private fun zip(path: String, contents: String): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use {
            it.putNextEntry(ZipEntry(path))
            it.write(contents.encodeToByteArray())
            it.closeEntry()
        }
    }.toByteArray()

    @Test fun ufdataAndOpenUtauSidecars() {
        val uf = """{"formatVersion":1,"project":{"tempos":[{"tick":0,"bpm":120}],"tracks":[{"notes":[{"tickOn":480,"tickOff":960,"lyric":"歌&詞"}]}]}}"""
        hasCue("ufdata", uf.encodeToByteArray())
        val ust = """[#VERSION]
UST Version1.2
[#SETTING]
Tempo=120
Tracks=1
[#0000]
Length=480
Lyric=R
NoteNum=60
[#0001]
Length=480
Lyric=歌&詞
NoteNum=60
[#TRACKEND]
"""
        hasCue("ust", ust.encodeToByteArray())
        val ustx = """ustx_version: '0.6'
resolution: 480
tempos: [{position: 0, bpm: 120}]
voice_parts:
- position: 480
  notes: [{position: 0, duration: 480, lyric: '歌&詞'}]
"""
        hasCue("ustx", ustx.encodeToByteArray())
        assertNull(decodeSingingSynthBLyrics("""ustx_version: '0.6'
voice_parts: !!java.net.URL [https://example.invalid]
""".encodeToByteArray(), "ustx"))
    }

    @Test fun tuneLabAndVogenProjectSchemas() {
        val tlp = """{"version":0,"timeSignatures":[],"tempos":[{"pos":0,"bpm":120}],"tracks":[{"parts":[{"type":"midi","pos":480,"notes":[{"pos":0,"dur":480,"lyric":"歌&詞"}]}]}]}"""
        hasCue("tlp", tlp.encodeToByteArray())
        val cbor = "a46776657273696f6e006e74696d655369676e617475726573806674656d706f7381a263706f73006362706d187866747261636b7381a165706172747381a36474797065646d69646963706f731901e0656e6f74657381a363706f7300636475721901e0656c7972696367e6ad8c26e8a99e"
        hasCue("tlpx", cbor.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        val vog = """{"timeSig0":"4/4","bpm0":120,"utts":[{"notes":[{"on":480,"dur":480,"lyric":"歌&詞"}]}]}"""
        hasCue("vog", zip("chart.json", vog))
        assertNull(decodeSingingSynthBLyrics(zip("../chart.json", vog), "vog"))
    }

    @Test fun vocaloidDeclaredTempoChangesAndVoxNoteBanks() {
        val vocaloid = """{"version":{"major":6},"masterTrack":{"tempo":{"global":{"isEnabled":true,"value":12000},"events":[{"pos":0,"value":12000},{"pos":480,"value":6000}]}},"tracks":[{"type":0,"parts":[{"pos":480,"notes":[{"pos":0,"duration":480,"lyric":"歌&詞"}]}]}]}"""
        hasCue("vpr", zip("Project/sequence.json", vocaloid), end = 1500)
        hasCue("vprx", zip("Project/sequence.json", vocaloid.replace("\"major\":6", "\"major\":7")), end = 1500)
        val vox = """{"version":"1.0.0","timeSignature":[4,4],"tempo":120,"trackOrder":["t"],"trackBank":{"t":{"type":"vocal","clipOrder":["c"],"clipBank":{"c":{"startQuarter":2,"offsetQuarter":1,"noteOrder":["n"],"noteBank":{"n":{"ticks":0,"durationTicks":480,"name":"歌&詞"}}}}}}}"""
        hasCue("vfp", zip("project.json", vox))
    }

    @Test fun vocaloidLegacyProjectsKeepArrangementOffsetAndDeclaredTempo() {
        val vsqx = """<vsq4 xmlns="http://www.yamaha.co.jp/vocaloid/schema/vsq4/"><masterTrack>
            <resolution>480</resolution><preMeasure>1</preMeasure>
            <timeSig><m>0</m><nu>4</nu><de>4</de></timeSig><tempo><t>0</t><v>12000</v></tempo>
            </masterTrack><vsTrack><vsPart><t>2400</t><note><t>0</t><dur>480</dur>
            <y><![CDATA[歌&詞]]></y></note></vsPart></vsTrack></vsq4>"""
        hasCue("vsqx", vsqx.encodeToByteArray())
        assertNull(decodeSingingSynthBLyrics(("<!DOCTYPE vsq4 SYSTEM 'https://example.invalid/a'>" + vsqx).encodeToByteArray(), "vsqx"))
        val ini = """[Master]
PreMeasure=1
[EventList]
2400=ID#0000
[ID#0000]
Type=Anote
Length=480
LyricHandle=h#0000
[h#0000]
L0="歌&詞","a",0,0
"""
        val song = ("DM:0000:" + ini).encodeToByteArray()
        fun vlq(n: Int): ByteArray = if (n < 128) byteArrayOf(n.toByte())
            else byteArrayOf(((n shr 7) or 0x80).toByte(), (n and 127).toByte())
        fun chunk(bytes: ByteArray) = byteArrayOf(0x4d, 0x54, 0x72, 0x6b, 0, 0, (bytes.size shr 8).toByte(), bytes.size.toByte()) + bytes
        val header = byteArrayOf(0x4d, 0x54, 0x68, 0x64, 0, 0, 0, 6, 0, 1, 0, 2, 1, 0xe0.toByte())
        val end = byteArrayOf(0, 0xff.toByte(), 0x2f, 0)
        val master = chunk(byteArrayOf(0, 0xff.toByte(), 0x51, 3, 7, 0xa1.toByte(), 0x20) + end)
        val lyric = chunk(byteArrayOf(0, 0xff.toByte(), 1) + vlq(song.size) + song + end)
        hasCue("vsq", header + master + lyric)
        assertNull(decodeSingingSynthBLyrics(header + master + lyric.copyOf(lyric.size - 1), "vsq"))
    }

    @Test fun juceValueTreesWithVoiSonaSongData() {
        fun output(vararg chunks: ByteArray): ByteArray = chunks.fold(byteArrayOf()) { a, b -> a + b }
        fun compressed(x: Int) = when (x) {
            0 -> byteArrayOf(0)
            in 1..255 -> byteArrayOf(1, x.toByte())
            else -> byteArrayOf(2, x.toByte(), (x shr 8).toByte())
        }
        fun name(x: String) = x.encodeToByteArray() + 0.toByte()
        fun int(x: Int) = byteArrayOf(1, x.toByte(), (x shr 8).toByte(), (x shr 16).toByte(), (x shr 24).toByte())
        fun node(n: String, props: Map<String, ByteArray> = emptyMap(), vararg children: ByteArray): ByteArray = output(
            name(n), compressed(props.size),
            *props.map { (k, v) -> name(k) + compressed(v.size) + v }.toTypedArray(),
            compressed(children.size), *children
        )
        val sound = node("Sound", mapOf("Clock" to int(0), "Tempo" to int(120)))
        val note = node("Note", mapOf("Clock" to int(960), "Duration" to int(960), "Lyric" to (byteArrayOf(5) + name("歌&詞"))))
        val state = byteArrayOf(8) + node("StateInformation", emptyMap(), node("Song", emptyMap(),
            node("Tempo", emptyMap(), sound), node("Score", emptyMap(), note)))
        val desktop = node("TSSolution", emptyMap(), node("Tracks", emptyMap(),
            node("Track", mapOf("Type" to int(0), "PluginData" to state))))
        val mobile = node("MobileSongEditor", emptyMap(), node("MobileSinger", mapOf("ModileSingerData" to state)))
        hasCue("tssln", desktop)
        hasCue("tsmsln", mobile)
        val standalone = state.copyOfRange(1, state.size)
        hasCue("tssprj", standalone)
        assertNull(decodeSingingSynthBLyrics(desktop, "tssprj"))
        assertNull(decodeSingingSynthBLyrics(standalone, "tssln"))
        assertNull(decodeSingingSynthBLyrics(standalone.copyOf(standalone.size - 1), "tssprj"))
        assertNull(decodeSingingSynthBLyrics(desktop.copyOf(desktop.size - 1), "tssln"))
    }
}
