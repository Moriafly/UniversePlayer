package com.moriafly.universeplayer.data.lyrics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.lyrics.LyricsFormat
import com.moriafly.universeplayer.lyrics.decodeBinaryQrc
import com.moriafly.universeplayer.lyrics.hasBinaryQrcHeader
import com.moriafly.universeplayer.lyrics.lyricsFormat
import com.moriafly.universeplayer.lyrics.parseLyrics
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalQrcFileTest {
    @Test
    fun readsAnIndependentlyEncodedLocalQrc() {
        // Synthetic lyric encoded and wrapped with LDDC's Python implementation.
        val encoded = """
            mCWwrOMCg2jo/GyM5LS+RjpmpPey3uOcx59iK+1beIuH3QjQMtl/OU4Oa+/PrrInuCooMp1mDLKxI7J0BjzY0TRYLr8kXvB/
            Vg3kVyYNP6YQSmgz2gFUeJZAvdojD0VvGTYA
        """.trimIndent().replace("\n", "")
        val source = Base64.getDecoder().decode(encoded)
        val original = source.copyOf()
        assertTrue(hasBinaryQrcHeader(source))
        val decoded = requireNotNull(decodeBinaryQrc(source))
        assertArrayEquals(original, source)
        assertEquals(LyricsFormat.QRC, lyricsFormat(decoded))
        val line = parseLyrics(decoded).single()
        assertEquals("AB", line.text)
        assertEquals(listOf(1000L, 1500L), line.words.map { it.timeMillis })
        assertEquals(listOf(1200L, 1900L), line.words.map { it.endMillis })
        assertNull(decodeBinaryQrc(source.copyOf(source.size - 1)))
        assertNull(decodeBinaryQrc(ByteArray(0)))
    }

    @Test
    fun rejectsLocalQrcThatInflatesBeyondTheTextLimit() {
        // Independently encoded zlib stream with a 1,048,577-byte output.
        val oversized = """
            mCWwrOMCg2jo/GwBqvznYsMG+NwOE1fqowSeiiEsNZi1y1if66iVJkMGNybk3D9qWDQvd+T4zI5DAtEC66N8hFgB8AProl2H
            QwtAWOTXo7FY77N85Ia7g0OjGQjrP94wWPxSGeu+leVDjDex5CE/KVjyL/nkYMzWQ6DRxevIfD1YuPBo62VdJUNTQMDkWaN3
            WKyzgeQRuwlDYBke67neeVi1Up/rqJUmQwY3JuTcP2pYNC935PjMjkMC0QLro3yEWAHwA+uiXYdDC0BY5NejsVjvs3zkhruD
            Q6MZCOs/3jBY/FIZ676V5UOMN7HkIT8pWPIv+eRgzNZDoNHF68h8PVi48GjrZV0lQ1NAwORZo3dYrLOB5BG7CUNgGR7rud55
            WLVSn+uolSZDBjcm5Nw/alg0L3fk+MyOQwLRAuujfIRYAfAD66Jdh0MLQFjk16OxWO+zfOSGu4NDoxkI6z/eMFj8UhnrvpXl
            Q4w3seQhPylY8i/55GDM1kOg0cXryHw9WLjwaOtlXSVDU0DA5Fmjd1iss4HkEbsJQ2AZHuu53nlYtVKf66iVJkMGNybk3D9q
            WDQvd+T4zI5DAtEC66N8hFgB8AProl2HQwtAWOTXo7FY77N85Ia7g0OjGQjrP94wWPxSGeu+leVDjDex5CE/KVjyL/nkYMzW
            Q6DRxevIfD1YuPBo62VdJUNTQMDkWaN3WKyzgeQRuwlDYBke67neeVi1Up/rqJUmQwY3JuTcP2pYNC935PjMjkMC0QLro3yE
            WAHwA+uiXYdDC0BY5NejsVjvs3zkhruDQ6MZCOs/3jBY/FIZ676V5UOMN7HkIT8pWPIv+eRgzNZDoNHF68h8PVi48GjrZV0l
            Q1NAwORZo3dYrLOB5BG7CUNgGR7rud55WLVSn+uolSZDBjcm5Nw/alg0L3fk+MyOQwLRAuujfIRYAfAD66Jdh0MLQFjk16Ox
            WO+zfOSGu4NDoxkI6z/eMFj8UhnrvpXlQ4w3seQhPylY8i/55GDM1kOg0cXryHw9WLjwaOtlXSVDU0DA5Fmjd1iss4HkEbsJ
            Q2AZHuu53nlYtVKf66iVJkMGNybk3D9qWDQvd+T4zI5DAtEC66N8hFgB8AProl2HQwtAWOTXo7FY77N85Ia7g0OjGQjrP94w
            WPxSGeu+leVDjDex5CE/KVjyL/nkYMzWQ6DRxevIfD1YuPBo62VdJUNTQMDkWaN3WKyzgeQRuwlDYBke67neeVi1Up/rqJUm
            QwY3JuTcP2pYNC935PjMjkMC0QLro3yEWAHwA+uiXYdDC0BY5NejsVjvs3zkhruDQ6MZCOs/3jBY/FIZ676V5UOMN7HkIT8p
            WPIv+eRgzNZDoNHF68h8PVi48GjrZV0lQ1NAwORZo3dYrLNag/QOxAKYmA==
        """.trimIndent().replace("\n", "")
        assertNull(decodeBinaryQrc(Base64.getDecoder().decode(oversized)))
    }
}
