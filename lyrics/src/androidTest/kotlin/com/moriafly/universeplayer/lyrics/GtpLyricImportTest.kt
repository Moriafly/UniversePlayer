package com.moriafly.universeplayer.lyrics

import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GtpLyricImportTest {
    @Test
    fun acceptsOriginalGuitarPro1And2BeatTextButNotInstrumentalAnnotations() {
        assertEquals("Moonlit road", decodeLyricFile(fixture("v1.00"), "one.gtp"))
        assertEquals("Moonlit road\nTake me home", decodeLyricFile(fixture("v1.04"), "one04.gtp"))
        val two = fixture("v2.21")
        assertEquals("Take me home", decodeLyricFile(two, "two.gtp"))
        assertNull(decodeLyricFile(two, "not-gp3.gp3"))
        assertNull(decodeLyricFile(two.copyOf(two.size - 5), "short.gtp"))
        assertNull(decodeLyricFile(fixture("instrument"), "instrumental.gtp"))
    }

    // Original native byte fixtures independently re-opened by TuxGuitar 1.5.6's GP1/2 readers.
    private fun fixture(name: String): ByteArray {
        val encoded = when (name) {
            "v1.00" -> "H4sIAAAAAAACAxNz83T28HQNUnAP9QxxDHJVCAjyVygzZIACbi63xOxUhZLMkpxUbi6//BKFnMqizORiRoYKqAoHILYGYnMgNgJiXSDWAGJGIJYEYhYWmFlMDOiAkTsgJ7FSoTg/rSSnUgGqgFHEB2yFlYJvfn5eTmaJQlF+YgpQFgAt5/ZVqwAAAA=="
            "v1.04" -> "H4sIAAAAAAACA5N083T28HQNUnAP9QxxDHJVCAjyVygz1DMwYQABbi63xOxUhZLMkpxUbi6//BKFnMqizORiRoYKBgRgA2IHILYGYnMgNgJiXSDWGCZyjEAsCcQSQMzOFpafnJhTzIANIBS5l2aWJBaNQEUIwMICYzEx0AMw8vjm5+flZJYoFOUnpihAbWXkCQGl4NxUhYx8IMHABADg8epW8gIAAA=="
            "v2.21" -> "H4sIAAAAAAACA5Nw83T28HQNUnAP9QxxDFIICPJXKDPSMzJkAANuLrfE7FSFksySnFRuLr/8EoWcyqLM5GJGhgoGBGADYgcgtgZicyA2AmJdINYYJnKMQCwJxBJAzM7mXppZkljEgA2MKkICLCwwFhMDPQAjA6dTal6KQkZqUaoC0FJ2qKiIDzjJWimEgJJybqpCRn4uRAEAK72l5v0CAAA="
            "instrument" -> "H4sIAAAAAAACA5Nw83T28HQNUnAP9QxxDFIICPJXKDPSMzJkAANuLrfE7FSFksySnFRuLr/8EoWcyqLM5GJGhgoGBGADYgcgtgZicyA2AmJdINYYJnKMQCwJxBJAzM7mXppZkljEgA2MKkICLCwwFhMDPQAjA6dTal6KQkZqUaoC0FJ2qChLcH5OPlgAAPLAWT7tAgAA"
            else -> error("unknown fixture")
        }
        return GZIPInputStream(Base64.getDecoder().decode(encoded).inputStream()).use { it.readBytes() }
    }
}
