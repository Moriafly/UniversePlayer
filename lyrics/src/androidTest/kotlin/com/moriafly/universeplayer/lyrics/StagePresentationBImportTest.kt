package com.moriafly.universeplayer.lyrics
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test

class StagePresentationBImportTest {
    @Test fun readsRecognizedSongAndSetPayloads() {
        fun read(source:String, ext:String) = decodeStagePresentationBLyrics(source.encodeToByteArray(), ext)
        fun zip(vararg entries:Pair<String,String>): ByteArray {
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { out ->
                for ((name, text) in entries) {
                    out.putNextEntry(ZipEntry(name)); out.write(text.encodeToByteArray()); out.closeEntry()
                }
            }
            return bytes.toByteArray()
        }
        val onSong = "A song title\nArtist: Not lyrics\nKey: A\n\nVerse 1:\nA E\n[A]Sing with [E]me\n(skip)\n\nChorus:\nTonight"
        check(read(onSong,"onsong") == "Sing with me\nTonight")
        check(decodeStagePresentationBLyrics(zip("Songs/song.onsong" to onSong, "../unsafe.onsong" to onSong.replace("Tonight","Bad")),"onsongarchive") == "Sing with me\nTonight")
        check(read("NO OPEN ARCHIVE","onsongarchive")==null)
        val pro = "#T\nTitle\n#A\nAuthor\n#O\n1 C 1\n#1\nA first verse\n#C\nChorus words\n#E"
        check(read(pro,"songpro") == "A first verse\n\nChorus words\n\nA first verse")
        check(read("#T\nTitle\n#1\n{\\rtf1 Hello\\par Tonight}\n#E","songpro") == "Hello\nTonight")
        val song="""<song><title>A song</title><presentation>V1</presentation><lyrics>[V1]
    .  A
     One bundled line
    </lyrics></song>"""
        check(read(song,"ossong") == "One bundled line")
        val set = """<set><slide_groups><slide_group name="My Song" type="song"/>
        <slide_group name="https://example.invalid/offline" type="song"/>
        <slide_group name="Second" type="song"><slides><slide><body>Embedded words</body></slide></slides></slide_group>
        <slide_group name="Announcements" type="custom"><slides><slide><body>Skip</body></slide></slides></slide_group>
        </slide_groups></set>"""
        check(read(set,"ospres")=="Embedded words")
        check(decodeStagePresentationBLyrics(zip("Sets/service.ospres" to set, "Songs/My Song" to song),"osservice")==
            "One bundled line\n\nEmbedded words")
        check(decodeStagePresentationBLyrics(zip("Sets/service.ospres" to set, "Songs/My Song" to song, "Other/Songs/My Song" to song),"ospres")=="Embedded words")
        val osj = """[{"openlp_core":{"lite-service":true}},{"serviceitem":{"header":{"plugin":"songs"},"data":[{"raw_slide":"{b}[Am]Hello{/b}"}]}}]"""
        check(read(osj,"osj") == "Hello")
        val sbp = """{"songs":[{"Id":1,"type":1,"content":"[A]First verse"},{"Id":2,"type":1,"content":"[E]Second verse"},{"Id":3,"type":1,"Deleted":true,"content":"Bad lyric"}],"sets":[{"contents":[{"SongId":1,"Order":1},{"SongId":2,"Order":0}]}]}"""
        check(decodeStagePresentationBLyrics(zip("dataFile.txt" to "1.0\r\n$sbp"),"sbp")=="Second verse\n\nFirst verse")
        check(decodeStagePresentationBLyrics(zip("dataFile.txt" to "1.0\r\n$sbp"),"sbpbackup")=="First verse\n\nSecond verse")
        check(read("obviously not SongShow Plus","sbs")==null)
    }
}
