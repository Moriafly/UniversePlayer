package com.moriafly.universeplayer.lyrics

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PocketSingerImportTest {
    @Test fun decryptsTheNativeProjectMembersAndPreservesTheGraphemeSpan() {
        val bytes = Base64.getDecoder().decode(fixture)
        val out = requireNotNull(decodeLyricFile(bytes, "moon.ps_project"))
        val line = parseLyrics(out).single()
        assertEquals("Moon Pocket Singer", line.text)
        assertEquals(500L, line.timeMillis)
        assertEquals(820L, line.words.first().endMillis)
        assertEquals(1000L, line.words.last().timeMillis)
    }

    @Test fun corruptedAuthenticationDoesNotReturnLyrics() {
        val bytes = Base64.getDecoder().decode(fixture)
        // First file header (30), name (11), extra field (11), salt/check (18), ciphertext.
        bytes[80] = (bytes[80].toInt() xor 1).toByte()
        assertNull(decodeLyricFile(bytes, "broken.ps_project"))
    }

    // Self-authored native config + score members, independently written as WinZip AES AE-2.
    private val fixture =
        "UEsDBDMAAQBjAAAAAAAAAAAAPQAAACEAAAALAAsAY29uZmlnLmpzb24BmQcAAgBBRQMAAIe94kvQQ4p2zHdospojm5bji2QcfuaNmMYYzDXDbc" +
        "nXIJTnx63Bkz91wVVNXXnOl+QOljjzyY+5lqWAIfdQSwMEMwABAGMAAAAAAAAAAACQAQAAdAEAAA8ACwBwc19zdHJ1Y3R1cmUucHMBmQcAAgBB" +
        "RQMAAFzc5BYziJW0ERXC7eXjiQb6096LaHCohjyqnY55sYXBDN+p3aQFFsXrTRbvWuK5Qjtq9KxsFqsGaUXZVMBfpYvTfR5AdNZ/TRc6bNJ6Xg" +
        "AxithVg8lGHlIGkeqF9yV+ke4TRlm1x4aDMqgbClefFwbtbGzOuFBgHCeWOZs+UZmghRrMpG2bV3BoE0lUM3f+c8ww3nSOcUpeQrY6VtTci3Ks" +
        "DA4IUvM2YYbsRMrrAyiy5zx0CZpWFAxciJ1JcsDaS3ZKwtONoUIduO/sZnm/R2Wpyh4uHlz+1eBrTvIMsVKlgP5TIsLUmt6pH8nhvtcR5Vlyq/" +
        "iO5v4W8vYeM7vkQX4T+VmohMMXdhEhLBJu1GJnTwPOB+GBXptO7+tZbJ963S1K5t6aP4evREMGyKKiMk5qqsQD0YZkUOXF7mpFtyNMddoHzAmA" +
        "TJkGtpTq9t5vZJeHALKepTCZlvesYQNqWj5GuCdWGx20yPhFG7aajkuUK5y0fvD8y0hoVXVNK90LFwYKuHIqrVwOe6+8OJi1zfBQSwECMwAzAA" +
        "EAYwAAAAAAAAAAAD0AAAAhAAAACwALAAAAAAAAAAAAAAAAAAAAY29uZmlnLmpzb24BmQcAAgBBRQMAAFBLAQIzADMAAQBjAAAAAAAAAAAAkAEA" +
        "AHQBAAAPAAsAAAAAAAAAAAAAAHEAAABwc19zdHJ1Y3R1cmUucHMBmQcAAgBBRQMAAFBLBQYAAAAAAgACAIwAAAA5AgAAAAA="
}
