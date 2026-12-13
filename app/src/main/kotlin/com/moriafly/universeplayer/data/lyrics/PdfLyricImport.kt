package com.moriafly.universeplayer.data.lyrics

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_PDF_LYRIC_BYTES = 64 * 1024 * 1024
private const val MAX_PDF_HEADER_BYTES = 1024
private const val MAX_PDF_PAGES = 48
private const val MAX_PDF_TEXT = 1_048_576
private const val MAX_PDF_BITMAP_SIDE = 2400
private const val MAX_PDF_BITMAP_PIXELS = 3_200_000
private const val MAX_PDF_TOTAL_PIXELS = 36_000_000L

/**
 * Returns untimed plain text. [recognize] borrows an opaque page bitmap for this call only;
 * do not retain or recycle it. It is not invoked for pages with a usable text layer or blank pages.
 * The supplied file remains caller-owned. Open/render/limit errors propagate to the importer UI.
 */
internal suspend fun readPdfLyrics(
    file: File,
    allowOcr: Boolean = true,
    recognize: (Bitmap) -> String,
): String? =
    withContext(Dispatchers.IO) {
        if (!allowOcr && Build.VERSION.SDK_INT < 35) return@withContext null
        if (!file.isFile || file.length() !in 5L..MAX_PDF_LYRIC_BYTES.toLong()) return@withContext null
        val header = file.inputStream().use { input ->
            val bytes = ByteArray(MAX_PDF_HEADER_BYTES)
            var count = 0
            while (count < bytes.size) {
                val read = input.read(bytes, count, bytes.size - count)
                if (read <= 0) break
                count += read
            }
            bytes.decodeToString(0, count)
        }
        if ("%PDF-" !in header) return@withContext null

        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        // Ownership transfers only when construction succeeds.
        val pdf = try {
            PdfRenderer(descriptor)
        } catch (failure: Exception) {
            descriptor.close()
            throw failure
        }
        pdf.use { renderer ->
            require(renderer.pageCount in 1..MAX_PDF_PAGES) { "Too many PDF pages" }
            var renderedPixels = 0L
            val out = StringBuilder()
            for (index in 0 until renderer.pageCount) {
                currentCoroutineContext().ensureActive()
                renderer.openPage(index).use { page ->
                    val embedded = if (Build.VERSION.SDK_INT >= 35) pdfText(page) else null
                    val text = if (embedded != null) {
                        embedded
                    } else if (!allowOcr) {
                        ""
                    } else {
                        val (width, height) = pdfPageBitmapSize(page.width, page.height)
                            ?: throw IllegalArgumentException("Invalid PDF page size")
                        renderedPixels += width.toLong() * height
                        require(renderedPixels <= MAX_PDF_TOTAL_PIXELS) { "Too many PDF pages to recognize" }
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            val transform = Matrix().apply {
                                setScale(width.toFloat() / page.width, height.toFloat() / page.height)
                            }
                            page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            currentCoroutineContext().ensureActive()
                            if (hasPrintedContent(bitmap)) recognize(bitmap) else ""
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    val normalized = normalizePdfText(text)
                    if (normalized.isNotEmpty()) {
                        require(normalized.length <= MAX_PDF_TEXT - out.length - 2) { "Too much PDF text" }
                        if (out.isNotEmpty()) out.append("\n\n")
                        out.append(normalized)
                    }
                }
            }
            out.toString().takeIf(String::isNotBlank)
        }
    }

@TargetApi(35)
private fun pdfText(page: PdfRenderer.Page): String? {
    val contents = page.textContents
    val result = StringBuilder()
    for (fragment in contents) {
        val text = fragment.text
        require(text.length <= MAX_PDF_TEXT - result.length - 1) { "Too much PDF text" }
        if (result.isNotEmpty()) result.append('\n')
        result.append(text)
    }
    // A lone page number over a scanned image should not suppress recognition.
    return result.toString().takeIf { it.any(Char::isLetter) }
}

internal fun pdfPageBitmapSize(pointsWidth: Int, pointsHeight: Int): Pair<Int, Int>? {
    if (pointsWidth <= 0 || pointsHeight <= 0) return null
    val scale = minOf(
        3.5,
        MAX_PDF_BITMAP_SIDE.toDouble() / maxOf(pointsWidth, pointsHeight),
        sqrt(MAX_PDF_BITMAP_PIXELS.toDouble() / pointsWidth / pointsHeight),
    )
    return (pointsWidth * scale).toInt().coerceAtLeast(1) to (pointsHeight * scale).toInt().coerceAtLeast(1)
}

private fun hasPrintedContent(bitmap: Bitmap): Boolean {
    // Check all pixels without another full bitmap allocation.
    val rows = 16
    val buffer = IntArray(bitmap.width * rows)
    for (start in 0 until bitmap.height step rows) {
        val height = minOf(rows, bitmap.height - start)
        bitmap.getPixels(buffer, 0, bitmap.width, 0, start, bitmap.width, height)
        for (i in 0 until height * bitmap.width) {
            val color = buffer[i]
            if (Color.red(color) < 248 || Color.green(color) < 248 || Color.blue(color) < 248) return true
        }
    }
    return false
}

private fun normalizePdfText(text: String): String {
    require(text.length <= MAX_PDF_TEXT) { "Too much PDF text" }
    return text.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "").trim()
}
