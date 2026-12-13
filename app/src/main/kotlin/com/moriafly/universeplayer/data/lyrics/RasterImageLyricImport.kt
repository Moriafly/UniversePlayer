package com.moriafly.universeplayer.data.lyrics

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_RASTER_LYRIC_BYTES = 128 * 1024 * 1024
internal val rasterLyricExtensions = setOf("png", "jpg", "jpeg", "bmp", "gif", "tiff", "tif", "webp", "heic", "avif", "dng")
private const val MAX_RASTER_OCR_PIXELS = 16_000_000L
private const val MAX_RASTER_OCR_TEXT = 1_048_576

/**
 * Local, offline image OCR. [recognize] borrows each software bitmap only until it returns.
 * Animated platform formats use the first frame; TIFF may supply several bounded pages.
 * Recognition errors, including the optional-model prompt, are left to the caller.
 */
internal suspend fun readRasterImageLyrics(
    file: File,
    extension: String,
    recognize: (Bitmap) -> String,
): String? = withContext(Dispatchers.IO) {
    val ext = extension.lowercase(Locale.ROOT)
    if (ext !in rasterLyricExtensions || !file.isFile ||
        file.length() !in 1L..MAX_RASTER_LYRIC_BYTES.toLong()
    ) return@withContext null
    val context = currentCoroutineContext()
    val result = StringBuilder()
    var textBytes = 0
    var pixels = 0L
    fun emit(original: Bitmap): Boolean {
        try {
            context.ensureActive()
            val count = original.width.toLong() * original.height
            if (count > MAX_RASTER_OCR_PIXELS - pixels) return false
            pixels += count
            val opaque = whiteRasterBackground(original)
            try {
                val text = recognize(opaque).replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "").trim()
                if (text.isNotEmpty()) {
                    if (text.length > MAX_RASTER_OCR_TEXT - textBytes) return false
                    val size = text.toByteArray(Charsets.UTF_8).size
                    val split = if (result.isNotEmpty()) 2 else 0
                    if (size > MAX_RASTER_OCR_TEXT - textBytes - split) return false
                    if (split != 0) result.append("\n\n")
                    result.append(text)
                    textBytes += size + split
                }
            } finally {
                if (opaque !== original) opaque.recycle()
            }
        } finally {
            original.recycle()
        }
        return true
    }

    // DNG is routed through its local processed IFDs rather than handing raw CFA to a vendor decoder.
    val platform = if (ext == "dng") null else
        decodeRasterPlatform(ImageDecoder.createSource(file)) ?: decodeRasterWithBitmapFactory(file)
    if (platform != null) {
        emit(platform)
    } else if (ext in setOf("tif", "tiff", "dng")) {
        visitTiffLyricFrames(file, dngPreview = ext == "dng", checkActive = { context.ensureActive() }) { frame ->
            val bitmap = when (frame) {
                is TiffLyricFrame.Argb -> Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                is TiffLyricFrame.Jpeg -> decodeRasterJpegPreview(frame)
            }
            if (bitmap == null) true
            else emit(bitmap) && (ext != "dng" || result.isEmpty())
        }
    }
    result.toString().takeIf(String::isNotBlank)
}

private fun decodeRasterPlatform(source: ImageDecoder.Source): Bitmap? = try {
    ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        val (targetWidth, targetHeight) = rasterOutputSize(width, height)
            ?: throw IOException("Image dimensions exceed OCR limits")
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        if (targetWidth != width || targetHeight != height) decoder.setTargetSize(targetWidth, targetHeight)
    }.let(::validateRasterResult)
} catch (_: IOException) {
    null
} catch (_: IllegalArgumentException) {
    null
}

private fun decodeRasterWithBitmapFactory(file: File): Bitmap? {
    val path = file.absolutePath
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val (width, height) = rasterOutputSize(bounds.outWidth, bounds.outHeight) ?: return null
    var step = 1
    while ((bounds.outWidth.toLong() + step - 1) / step > width ||
        (bounds.outHeight.toLong() + step - 1) / step > height
    ) step *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
        inSampleSize = step
        inPreferredConfig = Bitmap.Config.ARGB_8888
    })?.let(::validateRasterResult)
}

private fun validateRasterResult(bitmap: Bitmap): Bitmap? {
    if (bitmap.width > RASTER_OUTPUT_SIDE || bitmap.height > RASTER_OUTPUT_SIDE ||
        bitmap.width.toLong() * bitmap.height > RASTER_OUTPUT_PIXELS
    ) {
        bitmap.recycle()
        return null
    }
    return bitmap
}

private fun decodeRasterJpegPreview(frame: TiffLyricFrame.Jpeg): Bitmap? {
    val bitmap = decodeRasterPlatform(ImageDecoder.createSource(ByteBuffer.wrap(frame.bytes))) ?: return null
    if (frame.orientation == 1) return bitmap
    val embedded = try {
        ExifInterface(ByteArrayInputStream(frame.bytes)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED,
        )
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_UNDEFINED
    }
    if (embedded in 2..8) return bitmap // ImageDecoder already applies embedded orientation.
    val transform = when (frame.orientation) {
        2 -> floatArrayOf(-1f, 0f, 0f, 1f)
        3 -> floatArrayOf(-1f, 0f, 0f, -1f)
        4 -> floatArrayOf(1f, 0f, 0f, -1f)
        5 -> floatArrayOf(0f, 1f, 1f, 0f)
        6 -> floatArrayOf(0f, -1f, 1f, 0f)
        7 -> floatArrayOf(0f, -1f, -1f, 0f)
        8 -> floatArrayOf(0f, 1f, -1f, 0f)
        else -> return bitmap
    }
    val matrix = Matrix().apply { setValues(floatArrayOf(transform[0], transform[1], 0f,
        transform[2], transform[3], 0f, 0f, 0f, 1f)) }
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false).also {
            if (it !== bitmap) bitmap.recycle()
        }
    } catch (failure: Exception) {
        bitmap.recycle()
        throw failure
    }
}

private fun whiteRasterBackground(original: Bitmap): Bitmap {
    if (!original.hasAlpha()) return original
    val flattened = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
    return try {
        val canvas = Canvas(flattened)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(original, 0f, 0f, null)
        flattened
    } catch (failure: Exception) {
        flattened.recycle()
        throw failure
    }
}
