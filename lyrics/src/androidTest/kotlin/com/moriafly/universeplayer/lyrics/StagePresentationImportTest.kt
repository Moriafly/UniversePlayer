package com.moriafly.universeplayer.lyrics
import org.junit.Test
import java.util.Base64

class StagePresentationImportTest {
    @Test fun readsOrderedSlidesAndTypedText() {
        val show = """
          {"name":"Stage","settings":{"activeLayout":"id"},"slides":{
           "a":{"children":["c"],"items":[{"type":"text","lines":[{"text":[{"value":"先"},{"value":"走"}]}]}]},
           "b":{"items":[{"type":"text","lines":[{"text":[{"value":"再来"}]}]}]},
           "c":{"items":[{"type":"text","lines":[{"text":[{"value":"另一页"}]}]}]}
          },"layouts":{"id":{"slides":[{"id":"b"},{"id":"a"},{"id":"b"}]}}}
        """.trimIndent()
        check(decodeStagePresentationLyrics(show.toByteArray(), "show") == "再来\n先走\n另一页\n再来")
        val lyrics = Base64.getEncoder().encodeToString("{\\rtf1\\ansi First\\par Second}".toByteArray())
        val pro = """<RVPresentationDocument><slides><RVDisplaySlide><displayElements><RVTextElement RTFData="$lyrics"/></displayElements></RVDisplaySlide></slides></RVPresentationDocument>"""
        check(decodeStagePresentationLyrics(pro.toByteArray(),"pro4") == "First\nSecond")
        check(decodeStagePresentationLyrics(pro.toByteArray(),"pro6") == "First\nSecond")
        val song = "#Title=Song\n#Author=Ignore\n---\nVerse 1\n歌词\n--\nChorus\nSecond"
        check(decodeStagePresentationLyrics(song.toByteArray(),"sng") == "歌词\nSecond")
        check(decodeStagePresentationLyrics("plain text".encodeToByteArray(), "pro6")==null)
    }
}
