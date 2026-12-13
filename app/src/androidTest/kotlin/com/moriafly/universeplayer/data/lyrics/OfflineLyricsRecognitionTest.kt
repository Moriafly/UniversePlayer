package com.moriafly.universeplayer.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineLyricsRecognitionTest {
    @Test fun mappedDraftUsesOffsetsAndRetainsText() {
        val json = """{"text":"sing this line","result":[{"start":0.125,"end":0.4},{"start":0.45,"end":0.75},{"start":0.8,"end":1.25}]}"""
        val line = requireNotNull(parseVoskLyricSegment(json, OfflineLyricsLanguage.ENGLISH))
        assertEquals(125L, line.timeMillis)
        assertEquals(1250L, line.endMillis)
        assertEquals("sing this line", line.text)
    }

    @Test fun hanWhitespaceAndMalformedResultsAreHandled() {
        val json = """{"text":"月 光 hello","result":[{"start":1.0,"end":2.0}]}"""
        assertEquals("月光 hello", parseVoskLyricSegment(json, OfflineLyricsLanguage.CHINESE)?.text)
        assertNull(parseVoskLyricSegment("""{"text":"should not leak"}""", OfflineLyricsLanguage.ENGLISH))
        assertNull(parseVoskLyricSegment("""{"text":"bad times","result":[{"start":3,"end":2}]}""", OfflineLyricsLanguage.ENGLISH))
        assertNull(parseVoskLyricSegment("invalid JSON", OfflineLyricsLanguage.ENGLISH))
    }
}
