package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XStudioNrbfLyricsTest {
    @Test fun followsOnlySingingTrackNotes() {
        val bytes = document()
        assertEquals("月亮", decodeXStudioNrbfLyrics(bytes))
        assertNull(decodeXStudioNrbfLyrics(bytes.copyOf(bytes.size - 1)))
        assertNull(decodeXStudioNrbfLyrics(bytes.copyOf().also { it[11] = 21 })) // MethodCall prohibited.
    }

    private fun document(): ByteArray {
        val out = ByteArrayOutputStream()
        fun u(value: Int) = out.write(value)
        fun i(value: Int) = repeat(4) { u(value ushr (it * 8) and 255) }
        fun str(value: String) {
            val bytes = value.encodeToByteArray()
            require(bytes.size <= 127)
            u(bytes.size)
            out.write(bytes)
        }
        fun row(id: Int, name: String, vararg fields: Pair<String, Int>, data: () -> Unit) {
            u(4); i(id); str(name); i(fields.size)
            fields.forEach { str(it.first) }
            fields.forEach { u(it.second) }
            fields.filter { it.second == 0 }.forEach { u(8) }
            data()
        }
        fun ref(id: Int) { u(9); i(id) }
        fun string(id: Int, value: String) { u(6); i(id); str(value) }
        fun refs(id: Int, vararg values: Int) { u(16); i(id); i(values.size); values.forEach { ref(it) } }
        str("SVIP"); str("6.0.0")
        u(0); i(1); i(-1); i(1); i(0)
        row(1, "SingingTool.Model.AppModel", "_trackList" to 2, "Comment" to 1) { ref(2); string(9, "Not lyrics") }
        row(2, "System.Collections.Generic.List", "_items" to 2, "_size" to 0) { ref(3); i(1) }
        refs(3, 4)
        row(4, "SingingTool.Model.SingingTrack", "_noteList" to 2) { ref(5) }
        row(5, "SingingTool.Library.SerialOverlapableItemList", "_buf" to 2) { ref(6) }
        u(1); i(6); i(2); ref(7); i(2)
        refs(7, 8, 12)
        row(8, "SingingTool.Model.Note", "_lyric" to 1) { string(10, "月") }
        u(1); i(12); i(8); string(11, "亮")
        u(11)
        return out.toByteArray()
    }
}
