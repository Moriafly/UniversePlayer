package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.AtomicFile
import com.googlecode.tesseract.android.TessBaseAPI
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.BitmapSubtitleCue
import com.moriafly.universeplayer.lyrics.bitmapSubtitleCues
import com.moriafly.universeplayer.lyrics.cdgSubtitleCues
import com.moriafly.universeplayer.lyrics.vobSubCues
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_BITMAP_SUBTITLE_BYTES = 32 * 1024 * 1024

internal class SubtitleOcrModelRequired : IllegalArgumentException()

// Apache-2.0 tessdata_fast 4.1.0; accept only these published local model files.
private val subtitleModels = mapOf(
    "eng" to "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
    "chi_sim" to "a5fcb6f0db1e1d6d8522f39db4e848f05984669172e584e8d76b6b3141e1f730",
    "chi_tra" to "529c5b5797d64b126065cd55f2bb4c7fd7b15790798091b1ff259941a829330b",
    "jpn" to "1f5de9236d2e85f5fdf4b3c500f2d4926f8d9449f28f5394472d9e8d83b91b4d",
    "kor" to "6b85e11d9bbf07863b97b3523b1b112844c43e713df8b66418a081fd1060b3b2",
)

private fun loadSubtitleModels(context: Context, models: List<Uri>): Pair<File, String> {
    require(models.size <= 2)
    val root = File(context.filesDir, "subtitle-ocr")
    val data = File(root, "tessdata")
    val selected = models.map { uri ->
        val filename = lyricsFileName(context, uri).orEmpty()
        require(filename.endsWith(".traineddata"))
        val lang = filename.removeSuffix(".traineddata")
        val expected = requireNotNull(subtitleModels[lang])
        val bytes = requireNotNull(readLocalBytes(context, uri, 12 * 1024 * 1024))
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        require(hash == expected)
        check(data.isDirectory || data.mkdirs())
        val target = AtomicFile(File(data, "$lang.traineddata"))
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
        } catch (error: Exception) {
            target.failWrite(stream)
            throw error
        }
        lang
    }.distinct()
    val cached = if (selected.isNotEmpty()) selected else subtitleModels.keys
        .filter { File(data, "$it.traineddata").isFile }
        .sortedWith(compareByDescending<String> { File(data, "$it.traineddata").lastModified() }.thenBy { it })
        .take(2)
    if (cached.isEmpty()) throw SubtitleOcrModelRequired()
    return root to cached.joinToString("+")
}

/** Images never leave the device. Returned text is ordinary, editable SRT. */
internal suspend fun readBitmapSubtitleLyrics(
    context: Context,
    uri: Uri,
    partner: Uri?,
    extension: String,
    modelDocuments: List<Uri>,
): String? {
    val cues = when (extension) {
        "sup" -> bitmapSubtitleCues(readLocalBytes(context, uri, MAX_BITMAP_SUBTITLE_BYTES) ?: return null)
        "cdg" -> cdgSubtitleCues(readLocalBytes(context, uri, MAX_BITMAP_SUBTITLE_BYTES) ?: return null)
        "idx" -> {
            val paired = partner ?: return null
            val indexName = lyricsFileName(context, uri)?.substringBeforeLast('.') ?: return null
            val subName = lyricsFileName(context, paired) ?: return null
            if (!subName.endsWith(".sub", ignoreCase = true) ||
                !indexName.equals(subName.substringBeforeLast('.'), ignoreCase = true)
            ) return null
            val idx = readLocalBytes(context, uri)?.decodeToString(throwOnInvalidSequence = true)
                ?.removePrefix("\uFEFF") ?: return null
            val sub = readLocalBytes(context, paired, MAX_BITMAP_SUBTITLE_BYTES) ?: return null
            vobSubCues(idx, sub)
        }
        else -> return null
    }
    return recognizeTimedBitmapLyrics(context, cues, modelDocuments)
}

internal suspend fun recognizeTimedBitmapLyrics(
    context: Context,
    cues: List<BitmapSubtitleCue>,
    modelDocuments: List<Uri>,
): String? {
    if (cues.isEmpty()) return null
    val (root, languages) = loadSubtitleModels(context, modelDocuments)
    val engine = TessBaseAPI()
    try {
        check(engine.init(root.absolutePath, languages))
        engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK)
        return buildString {
            var number = 1
            val sorted = cues.sortedBy(BitmapSubtitleCue::startMillis)
            for ((index, cue) in sorted.withIndex()) {
                currentCoroutineContext().ensureActive()
                val upper = sorted.getOrNull(index + 1)?.startMillis?.takeIf { it > cue.startMillis }
                val end = listOfNotNull(cue.endMillis, upper).minOrNull() ?: cue.startMillis + 4000
                if (end <= cue.startMillis) continue
                if (cue.width !in 1..4096 || cue.height !in 1..2160 ||
                    cue.width.toLong() * cue.height != cue.pixels.size.toLong()
                ) continue
                val text = recognizeCue(engine, cue).lineSequence().map(String::trim)
                    .filter(String::isNotBlank).joinToString("\n")
                if (text.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    appendLine(number++)
                    appendLine("${clock(cue.startMillis)} --> ${clock(end)}")
                    append(text)
                }
            }
        }.takeIf { it.isNotBlank() }
    } finally {
        engine.recycle()
    }
}

private fun recognizeCue(engine: TessBaseAPI, cue: BitmapSubtitleCue): String {
    val bitmap = prepareCueBitmap(cue)
    try {
        engine.setImage(bitmap)
        return engine.getUTF8Text().orEmpty()
    } finally {
        engine.clear()
        bitmap.recycle()
    }
}

private fun prepareCueBitmap(cue: BitmapSubtitleCue): Bitmap {
    // Put light and dark subtitle artwork on a contrasting opaque background.
    var sum = 0L
    var weight = 0L
    for (pixel in cue.pixels) {
        val alpha = Color.alpha(pixel)
        if (alpha < 160) continue
        sum += (54L * Color.red(pixel) + 183L * Color.green(pixel) + 19L * Color.blue(pixel)) * alpha
        weight += alpha
    }
    val light = weight == 0L || sum > 128L * 256 * weight
    val base = if (light) 0 else 255
    val pad = 8
    val width = cue.width + pad * 2
    val height = cue.height + pad * 2
    val colors = IntArray(width * height) { if (light) Color.BLACK else Color.WHITE }
    for (y in 0 until cue.height) {
        for (x in 0 until cue.width) {
            val color = cue.pixels[y * cue.width + x]
            val a = Color.alpha(color)
            val gray = (54 * Color.red(color) + 183 * Color.green(color) + 19 * Color.blue(color)) / 256
            val value = (gray * a + base * (255 - a) + 127) / 255
            colors[(y + pad) * width + x + pad] = Color.rgb(value, value, value)
        }
    }
    val raw = Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
    val scale = minOf(3.0, 72.0 / height, 2048.0 / width)
    if (scale <= 1.05) return raw
    val enlarged = Bitmap.createScaledBitmap(raw, (width * scale).roundToInt(), (height * scale).roundToInt(), true)
    if (enlarged !== raw) raw.recycle()
    return enlarged
}

private fun clock(milliseconds: Long): String {
    val h = milliseconds / 3_600_000
    val m = milliseconds / 60_000 % 60
    val s = milliseconds / 1000 % 60
    return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", h, m, s, milliseconds % 1000)
}

/** Document-like OCR loads its language models lazily, and never retains the caller's bitmap. */
internal suspend fun withLyricDocumentOcr(
    context: Context,
    modelDocuments: List<Uri>,
    read: suspend ((Bitmap) -> String) -> String?,
): String? {
    var engine: TessBaseAPI? = null
    try {
        return read { bitmap ->
            val reader = engine ?: run {
                val (root, languages) = loadSubtitleModels(context, modelDocuments)
                TessBaseAPI().also { created ->
                    engine = created
                    check(created.init(root.absolutePath, languages))
                    created.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                }
            }
            try {
                reader.setImage(bitmap)
                reader.getUTF8Text().orEmpty()
            } finally {
                reader.clear()
            }
        }
    } finally {
        engine?.recycle()
    }
}

/** Load OCR models only if the system PDF reader encounters a page without visible text. */
internal suspend fun readPdfDocumentLyrics(context: Context, file: File, modelDocuments: List<Uri>): String? =
    withLyricDocumentOcr(context, modelDocuments) { recognize -> readPdfLyrics(file, recognize = recognize) }
