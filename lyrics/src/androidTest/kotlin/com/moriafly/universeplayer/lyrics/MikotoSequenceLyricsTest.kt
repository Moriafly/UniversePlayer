package com.moriafly.universeplayer.lyrics

import java.util.Base64
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MikotoSequenceLyricsTest {
    @Test
    fun nativeMikotoSequenceV110() {
        // Project assembled through LibreSVIP's experimental/msq native Pydantic schema/serializer.
        val encoded =
            "H4sIAAAAAAACA7VWS27bMBDd+xSG1lZgRYocZ9uiu7aLFt0UhsBQI5uIRKokZdgIfI6eoMuityp6jA4lSyYl2U2RZGVwPo/zHkfj" +
            "eZxMpx5Lvbupl7GdriR4M2NSoKsSrY94wGNZfsNDdDu/ms8ay31ZoCW4Plk0KyBRbM1JDdPmoodXBUiihTQYs9aaAhcF4629Nh9O" +
            "6AlsgWuFrq/HjBbP1CMU00zwpqjZydGUFWNVR9uh/l2N1mhdsZocL/cKwngiKn0i38hTEKVBekcgTgpD0XuP0dOPGN3lk2pXA9YH" +
            "LQl9OHHoFGkgt4JR8DpBCrYDaemGpjXCG5mvbI4lMba5Y5NAhUwTIg39jOQKLKcSuRgxF5WGETNyL2v6LuVG3sqQ8RYppUFAYj8K" +
            "Y+JHt8uFfx8uAz+i9GZxQzNC0shOU8DTTmbrnS0hv7haUCzZaOEJSfjacjCeghG4I+9BlgGtX5FXed6ZT9KvXFui92V95SeGyNKG" +
            "Vlpiq3LtPsIxzrZZhfdQrOdNoRB3asRdSlYQuU9gV0pQquljLwyvY+Sy9LOYzv1oAaFP7oNrP42z8JaQkIRB6OLkgqSQWjAu3SYG" +
            "5avI2ir1LWSkyrULRShteF8KKjeCA06GYVgXdRg8MM1ZaX/FU1fGdvZI1bvM5CVnvc1Ljn1GzuO8G8E9dpZdBZo/G8A3va6zQg4O" +
            "iNJE6v7wMWoDX+sNOpax63jAvj3XLVxocBXqq2Qpde/k/lupS+W6JeMsHzhLpunmOFCHmXvJqLlV4fBBesNs0y8FOF/+iJpnuZLn" +
            "cH0VpmfufC7RjcjT53CN56/C1v8vptbJHUElkfg54j9JO6MnI+qMDAUOu/MzYeh84kj4MER9yYkQRNGZkdCfFS82EujF1hkI9dSv" +
            "JIwv9E10qW9+f//x59fPy83T8w3J2RkGFJc2IWH4mXR73Rib2rmFXFCm9+Z15uMhGIB7AcN1dN1uRIOwQ8/yAu0/sZHMadUu3xor" +
            "UacVNIc1ofuE8WYzawtsNs4tQjc7RBDMJ4e/K347Z9MLAAA="
        val fixture = GZIPInputStream(Base64.getDecoder().decode(encoded).inputStream()).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
        assertEquals("[00:00.50]first second\n[00:02.50]日语", decodeMikotoSequenceLyrics(fixture))
        assertNull(decodeMikotoSequenceLyrics(fixture.replace("\"version\": 110", "\"version\": 111")))
        assertNull(decodeMikotoSequenceLyrics("""{"format":"MikotoStudioClipboard","notes":[{"lyric":"not native"}]}"""))
    }
}
