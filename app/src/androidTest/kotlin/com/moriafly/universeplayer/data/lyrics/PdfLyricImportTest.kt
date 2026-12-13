package com.moriafly.universeplayer.data.lyrics

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfLyricImportTest {
    @Test fun textLayerDoesNotInvokeOcr() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 35)
        fixture { document ->
            val page = document.startPage(PdfDocument.PageInfo.Builder(200, 100, 1).create())
            page.canvas.drawText("VISIBLE LYRICS", 20f, 48f, Paint().apply { textSize = 18f })
            document.finishPage(page)
        }.useTemp { file ->
            val text = readPdfLyrics(file) { error("OCR not needed") }
            assertTrue(text.orEmpty().contains("VISIBLE LYRICS"))
        }
    }

    @Test fun illustratorTextOnlyModeDoesNotRasterize() = runBlocking {
        scanFixture().useTemp { file ->
            assertNull(readPdfLyrics(file, allowOcr = false) { error("AI import must not OCR artwork") })
        }
    }

    @Test fun blankPagesSkipOcrAndScanPagesRecycleBorrowedBitmaps() = runBlocking {
        var borrowed: Bitmap? = null
        scanFixture(includeBlank = true).useTemp { file ->
            val text = readPdfLyrics(file) { page ->
                assertNull(borrowed)
                assertTrue(page.width > 200)
                assertTrue(page.height > 100)
                assertTrue(!page.isRecycled)
                borrowed = page
                "VISIBLE LYRICS"
            }
            assertEquals("VISIBLE LYRICS", text)
            assertTrue(borrowed?.isRecycled == true)
        }
    }

    @Test fun recognizerExceptionPassesThroughAndRecyclesBitmap() = runBlocking {
        val failure = IllegalArgumentException("recognizer failure")
        var borrowed: Bitmap? = null
        scanFixture().useTemp { file ->
            try {
                readPdfLyrics(file) { page -> borrowed = page; throw failure }
                error("Recognizer failure was swallowed")
            } catch (found: IllegalArgumentException) {
                assertSame(failure, found)
            }
        }
        assertTrue(borrowed?.isRecycled == true)
    }

    @Test fun bitmapDimensionsRespectBothBounds() {
        assertEquals(700 to 350, pdfPageBitmapSize(200, 100))
        assertNull(pdfPageBitmapSize(0, 100))
        for ((w, h) in listOf(100000 to 100000, 1 to Int.MAX_VALUE, 600 to 850)) {
            val (width, height) = checkNotNull(pdfPageBitmapSize(w, h))
            assertTrue(width in 1..2400 && height in 1..2400)
            assertTrue(width.toLong() * height <= 3_200_000L)
        }
    }

    private fun scanFixture(includeBlank: Boolean = false): File = fixture { document ->
        if (includeBlank) document.finishPage(
            document.startPage(PdfDocument.PageInfo.Builder(200, 100, 1).create()),
        )
        val page = document.startPage(PdfDocument.PageInfo.Builder(200, 100, 2).create())
        val bitmap = Bitmap.createBitmap(120, 40, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawText("LYRICS", 8f, 28f, Paint().apply { textSize = 24f })
            page.canvas.drawBitmap(bitmap, 20f, 20f, null)
            document.finishPage(page)
        } finally {
            bitmap.recycle()
        }
    }

    private fun fixture(generate: (PdfDocument) -> Unit): File {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        return File.createTempFile("lyrics-test-", ".pdf", cache).also { file ->
            val document = PdfDocument()
            try {
                generate(document)
                file.outputStream().use(document::writeTo)
            } finally {
                document.close()
            }
        }
    }

    private suspend fun File.useTemp(block: suspend (File) -> Unit) {
        try { block(this) } finally { delete() }
    }
}
