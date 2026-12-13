package com.moriafly.universeplayer.data.lyrics

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RasterImageLyricImportTest {
    @Test fun readsPlatformStillAndFirstAnimatedFrame() = runBlocking {
        for (ext in listOf("png", "jpg", "jpeg", "bmp", "gif", "webp")) {
            withFixture("lyrics.$ext") { file ->
                var borrowed: Bitmap? = null
                val text = readRasterImageLyrics(file, ext) { bitmap ->
                    assertNull(borrowed)
                    assertEquals(650, bitmap.width)
                    assertEquals(140, bitmap.height)
                    assertTrue(!bitmap.isRecycled)
                    borrowed = bitmap
                    "VISIBLE LYRICS"
                }
                assertEquals(ext, "VISIBLE LYRICS", text)
                assertTrue(borrowed?.isRecycled == true)
            }
        }
    }

    @Test fun recognizesDngPreviewWithoutReadingRawBayerPixels() = runBlocking {
        withFixture("lyrics.dng") { file ->
            val text = readRasterImageLyrics(file, "dng") { bitmap ->
                assertEquals(650, bitmap.width)
                assertEquals(140, bitmap.height)
                "VISIBLE LYRICS"
            }
            assertEquals("VISIBLE LYRICS", text)
        }
    }

    @Test fun decodesBothPagesOfARealTiffAsset() = runBlocking {
        withFixture("lyrics.tiff") { file ->
            var count = 0
            visitTiffLyricFrames(file, dngPreview = false, checkActive = {}) { page ->
                val image = page as TiffLyricFrame.Argb
                assertEquals(650, image.width)
                assertEquals(140, image.height)
                assertTrue(image.pixels.any { it == 0xff000000.toInt() })
                count++
                true
            }
            assertEquals(2, count)
        }
    }

    @Test fun usesHeicSystemSupportWhenPresent() = checkOptionalPlatform("heic")
    @Test fun usesAvifSystemSupportWhenPresent() = checkOptionalPlatform("avif")

    @Test fun recognitionFailurePassesThroughWithoutLeakingBitmap() = runBlocking {
        withFixture("lyrics.png") { file ->
            var borrowed: Bitmap? = null
            val error = IllegalArgumentException("Optional OCR model needed")
            try {
                readRasterImageLyrics(file, "png") { bitmap ->
                    borrowed = bitmap
                    throw error
                }
                throw AssertionError("Recognition failure was swallowed")
            } catch (actual: IllegalArgumentException) {
                assertEquals(error.message, actual.message)
            }
            assertTrue(borrowed?.isRecycled == true)
        }
    }

    private fun checkOptionalPlatform(ext: String) = runBlocking {
        withFixture("lyrics.$ext") { file ->
            val text = readRasterImageLyrics(file, ext) { bitmap ->
                assertEquals(650, bitmap.width)
                assertEquals(140, bitmap.height)
                "VISIBLE LYRICS"
            }
            assumeTrue("System image decoder does not support $ext on this device", text != null)
            assertEquals("VISIBLE LYRICS", text)
        }
    }

    private suspend fun withFixture(name: String, use: suspend (File) -> Unit) {
        val instruments = InstrumentationRegistry.getInstrumentation()
        val file = File.createTempFile("test-image-", "image", instruments.targetContext.cacheDir)
        try {
            val entryName = if (name == "lyrics.jpeg") "lyrics.jpg" else name
            instruments.context.assets.open("raster-lyric-fixtures.zip").use { source ->
                ZipInputStream(source).use { zip ->
                    var found = false
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (!entry.isDirectory && entry.name == entryName) {
                            file.outputStream().use { output -> zip.copyTo(output) }
                            found = true
                            break
                        }
                    }
                    check(found) { "Missing fixture $entryName" }
                }
            }
            use(file)
        } finally {
            file.delete()
        }
    }
}
