package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AfterEffectsLyricImportTest {
    @Test fun extractsOnlyTextDocumentDataInNativeRifx() {
        fun chunk(tag: String, data: ByteArray) = tag.encodeToByteArray() +
            ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array() +
            data + ByteArray(data.size and 1)
        val cos = """ /1 << /1 [ << /0 << /0 (Rain falls\rLights up) /1 (Not visible) >> >> ] >> """
        val contents = "Egg!".encodeToByteArray() + chunk("Utf8", "Ignored title".encodeToByteArray()) +
            chunk("LIST", "btdk".encodeToByteArray() + cos.encodeToByteArray())
        val aep = chunk("RIFX", contents)
        assertEquals("Rain falls\nLights up", decodeAfterEffectsProjectLyrics(aep))
        assertNull(decodeAfterEffectsProjectLyrics(aep.copyOf(aep.size / 2)))
        assertNull(decodeAfterEffectsProjectLyrics(chunk("RIFX", "AVI ".encodeToByteArray() + contents)))
    }
}
