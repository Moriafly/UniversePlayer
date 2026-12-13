package com.moriafly.universeplayer.lyrics

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class BlendLyricImportTest {
    @Test
    fun compressedBlenderFileReadsOnlyStoredFontObjects() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("text-objects-", ".blend", instrumentation.targetContext.cacheDir)
        try {
            instrumentation.context.assets.open("lyric-font-objects.blend").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            // Blender 4.3.2 compressed save; includes decoy Python Text and an orphan Curve.
            val actual = decodeBlendLyrics(file)
            assertEquals(EXPECTED_BLEND_TEXT, actual)
        } finally {
            file.delete()
        }
    }
}

private const val EXPECTED_BLEND_TEXT = "[00:01.20]你好，世上\n[00:02.30]Blender sings 😀\nAnother verse"
