package com.moriafly.universeplayer.lyrics

import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

internal const val DESIGN_MAX_INPUT = 48 * 1024 * 1024
internal const val DESIGN_MAX_TEXT = 1_048_576
private const val SKETCH_MAX_XML = 8 * 1024 * 1024
private const val SKETCH_MAX_PAGES = 64
private const val SKETCH_MAX_LAYERS = 30_000

/**
 * Import authored text-layer contents from a local Figma or Sketch design saved to disk.
 * This does not render layers, expand symbols, OCR artwork, or follow remote links.
 */
fun decodeDesignPackageLyrics(file: File, extension: String): String? {
    if (file.length() !in 1L..256L * 1024 * 1024) return null
    return try {
        when (extension.trimStart('.').lowercase()) {
            "fig" -> {
                val magic = file.inputStream().use { stream ->
                    ByteArray(8) { stream.read().toByte() }
                }
                if (magic.decodeToString() == "fig-kiwi") {
                    file.inputStream().use { stream -> stream.designReadBounded(DESIGN_MAX_INPUT)?.let(::readFigCanvasLyrics) }
                } else ZipFile(file).use { zip ->
                    if (zip.size() > 8192) return null
                    val entry = zip.getEntry("canvas.fig") ?: return null
                    if (entry.isDirectory || entry.size > DESIGN_MAX_INPUT) return null
                    zip.getInputStream(entry).use { it.designReadBounded(DESIGN_MAX_INPUT) }?.let(::readFigCanvasLyrics)
                }
            }
            "kra" -> ZipFile(file).use(::readKritaLyrics)
            "sketch" -> ZipFile(file).use { zip ->
                if (zip.size() > 8192) return null
                readSketchLyrics(zip)
            }
            else -> null
        }?.takeIf { '\u0000' !in it && it.encodeToByteArray().size <= DESIGN_MAX_TEXT && it.isNotBlank() }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }
}

internal fun InputStream.designReadBounded(maximum: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        if (n > maximum - out.size()) return null
        out.write(buffer, 0, n)
    }
}

internal fun invalidDesign(): Nothing = throw IllegalArgumentException("Unsupported or malformed design package")

private val sketchPagePath = Regex("""pages/[a-zA-Z0-9_-]{1,128}(?:\.json)?""")

// https://developer.sketch.com/file-format/ — document.json points to the actual
// pages/*.json. Each page/layer is a tree and text layers store attributedString.string.
private fun readSketchLyrics(zip: ZipFile): String? {
    var readBytes = 0
    fun readJson(path: String, parse: (JsonReader) -> Unit): Boolean {
        val entry = zip.getEntry(path) ?: return false
        if (entry.isDirectory || entry.size > SKETCH_MAX_XML || readBytes > 32 * 1024 * 1024) invalidDesign()
        val bytes = zip.getInputStream(entry).use { it.designReadBounded(SKETCH_MAX_XML) } ?: invalidDesign()
        readBytes += bytes.size
        if (readBytes > 32 * 1024 * 1024) invalidDesign()
        JsonReader(bytes.inputStream().reader(Charsets.UTF_8)).use {
            parse(it)
            if (it.peek() != JsonToken.END_DOCUMENT) invalidDesign()
        }
        return true
    }

    val pages = mutableListOf<String>()
    if (!readJson("document.json") { root ->
        root.readObject { name ->
            if (name != "pages") return@readObject skipValue()
            beginArray()
            while (hasNext()) {
                var path: String? = null
                readObject { field ->
                    if (field == "_ref" && peek() == JsonToken.STRING) path = nextString() else skipValue()
                }
                path?.let {
                    if (pages.size >= SKETCH_MAX_PAGES || !sketchPagePath.matches(it)) invalidDesign()
                    pages += if (it.endsWith(".json")) it else "$it.json"
                }
            }
            endArray()
        }
    }) return null

    val lines = mutableListOf<String>()
    var chars = 0
    var layers = 0
    fun layer(body: JsonReader, depth: Int) {
        if (depth > 72 || ++layers > SKETCH_MAX_LAYERS) invalidDesign()
        var type: String? = null
        var text: String? = null
        val position = lines.size
        body.readObject { field ->
            when (field) {
                "_class" -> if (peek() == JsonToken.STRING) type = nextString() else skipValue()
                "attributedString" -> if (peek() == JsonToken.BEGIN_OBJECT) {
                    readObject { property ->
                        if (property == "string" && peek() == JsonToken.STRING) text = nextString() else skipValue()
                    }
                } else skipValue()
                "layers" -> if (peek() == JsonToken.BEGIN_ARRAY) {
                    beginArray()
                    while (hasNext()) layer(this, depth + 1)
                    endArray()
                } else skipValue()
                else -> skipValue()
            }
        }
        val words = text?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim()
        if (type == "text" && !words.isNullOrBlank()) {
            if (words.length > DESIGN_MAX_TEXT - chars - lines.size || lines.size >= 8000) invalidDesign()
            chars += words.length
            lines.add(position, words)
        }
    }

    for (path in pages.distinct()) {
        if (!readJson(path) { root -> layer(root, 0) }) return null
    }
    return lines.joinToString("\n").takeIf(String::isNotBlank)
}

private inline fun JsonReader.readObject(read: JsonReader.(String) -> Unit) {
    beginObject()
    while (hasNext()) read(nextName())
    endObject()
}
