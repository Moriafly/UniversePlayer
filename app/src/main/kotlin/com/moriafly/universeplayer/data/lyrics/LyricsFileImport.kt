package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.moriafly.universeplayer.data.library.readLocalBytes
import com.moriafly.universeplayer.lyrics.decodeBlendLyrics
import com.moriafly.universeplayer.lyrics.additionalLyricFileLimit
import com.moriafly.universeplayer.lyrics.decodeAdditionalLyricDocument
import com.moriafly.universeplayer.lyrics.decodeUnrealStringTableLyrics
import com.moriafly.universeplayer.lyrics.MAX_HOSTER_KMA_LYRIC_BYTES
import com.moriafly.universeplayer.lyrics.hosterKmaLyricCues
import com.moriafly.universeplayer.lyrics.MAX_UNREAL_LYRIC_BYTES
import com.moriafly.universeplayer.lyrics.decodeVideoLyricSource
import com.moriafly.universeplayer.lyrics.decodeVideoBitmapLyricCues
import com.moriafly.universeplayer.lyrics.decodeWebBookLyrics
import com.moriafly.universeplayer.lyrics.decodeExtendedLyricArchive
import com.moriafly.universeplayer.playback.readVideoLyricRecords
import com.moriafly.universeplayer.lyrics.decodeDesignPackageLyrics
import com.moriafly.universeplayer.lyrics.decodeDiskImageLyrics
import com.moriafly.universeplayer.lyrics.decodeDwgLyricRecords
import com.moriafly.universeplayer.lyrics.decodeLyricContainer
import com.moriafly.universeplayer.lyrics.decodeLyricFile
import com.moriafly.universeplayer.lyrics.isLyricDiskImage
import com.moriafly.universeplayer.lyrics.isLyricContainer
import com.moriafly.universeplayer.lyrics.isLyricRecoveryArchive
import com.moriafly.universeplayer.lyrics.isLyricRecoveryFile
import com.moriafly.universeplayer.lyrics.decodeLyricsArchive
import com.moriafly.universeplayer.lyrics.decodeOfficeLyrics
import com.moriafly.universeplayer.lyrics.decodeTabularLyrics
import com.moriafly.universeplayer.lyrics.MAX_TABULAR_LYRIC_BYTES
import com.moriafly.universeplayer.lyrics.MAX_GENERIC_LYRIC_INPUT_BYTES
import com.moriafly.universeplayer.lyrics.MAX_LYRIC_CONTAINER_BYTES
import com.moriafly.universeplayer.lyrics.MAX_MODEL_LYRIC_BYTES
import com.moriafly.universeplayer.lyrics.MAX_RASTER_LYRIC_DESIGN_BYTES
import com.moriafly.universeplayer.playback.readDwgLyricRecords
import com.moriafly.universeplayer.playback.readWimLyricCandidate
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun lyricsFileName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment

internal data class ImportedLyrics(
    val source: String,
    val audioTranscription: Boolean = false,
    val limited: Boolean = false,
)

internal suspend fun readImportedLyrics(
    context: Context,
    sources: List<Uri>,
    beforeAudioTranscription: suspend () -> Unit = {},
): ImportedLyrics? {
    if (sources.isEmpty() || sources.size > 4) return null
    val named = sources.associateWith { lyricsFileName(context, it) }
    val audio = sources.filter { named.getValue(it)?.substringAfterLast('.', "")?.lowercase() in audioLyricExtensions }
    if (audio.isNotEmpty()) {
        val file = audio.singleOrNull() ?: return null
        val models = sources.filter { it != file }
        if (models.size > 1) return null
        val model = models.singleOrNull()
        val name = named.getValue(file)
        return readAudioLyrics(context, file, requireNotNull(name), model, model?.let(named::get), beforeAudioTranscription)
            ?.takeIf { lyricSourceFits(it.source) }
    }
    if (sources.size == 2) {
        val asset = sources.singleOrNull { named.getValue(it)?.endsWith(".uasset", true) == true }
        val payload = sources.singleOrNull { named.getValue(it)?.endsWith(".uexp", true) == true }
        if (asset != null && payload != null) {
            val sameName = named.getValue(asset)?.substringBeforeLast('.')?.equals(
                named.getValue(payload)?.substringBeforeLast('.'), ignoreCase = true,
            )
            if (sameName != true) return null
            val header = readLocalBytes(context, asset, MAX_UNREAL_LYRIC_BYTES) ?: return null
            val exports = readLocalBytes(context, payload, MAX_UNREAL_LYRIC_BYTES) ?: return null
            return decodeUnrealStringTableLyrics(header, exports)?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
        }
    }
    val modelDocuments = sources.filter { named.getValue(it)?.endsWith(".traineddata", true) == true }
    val subtitles = sources.filterNot(modelDocuments::contains)
    val index = subtitles.singleOrNull { named.getValue(it)?.endsWith(".idx", true) == true }
    val bitmapFile = subtitles.singleOrNull()?.let { file ->
        val extension = named.getValue(file)?.substringAfterLast('.', "")?.lowercase()
        if (extension in setOf("sup", "cdg")) file to requireNotNull(extension) else null
    }
    val hosterKma = subtitles.singleOrNull()?.takeIf { named.getValue(it)?.endsWith(".kma", true) == true }
    val pdf = subtitles.singleOrNull()?.takeIf { named.getValue(it)?.endsWith(".pdf", true) == true }
    val raster = subtitles.singleOrNull()?.let { file ->
        val extension = named.getValue(file)?.substringAfterLast('.', "")?.lowercase()
        if (extension in lyricRasterExtensions) file to requireNotNull(extension) else null
    }
    val video = subtitles.singleOrNull()?.takeIf { file ->
        named.getValue(file)?.substringAfterLast('.', "")?.lowercase() in lyricVideoExtensions
    }
    val decoded = when {
        index != null && subtitles.size == 2 -> {
            val pair = subtitles.first { it != index }
            readBitmapSubtitleLyrics(context, index, pair, "idx", modelDocuments)
        }
        bitmapFile != null -> readBitmapSubtitleLyrics(
            context, bitmapFile.first, null, bitmapFile.second, modelDocuments,
        )
        hosterKma != null -> withTemporaryLyricDocument(context, hosterKma, ".kma", MAX_HOSTER_KMA_LYRIC_BYTES) {
            recognizeTimedBitmapLyrics(context, hosterKmaLyricCues(it), modelDocuments)
        }
        pdf != null -> withTemporaryLyricDocument(context, pdf, ".pdf", MAX_PDF_LYRIC_BYTES.toLong()) {
            readPdfDocumentLyrics(context, it, modelDocuments)
        }
        video != null -> readLyricsFromVideo(context, video, modelDocuments)
        raster != null -> withTemporaryLyricDocument(context, raster.first, ".raster", MAX_RASTER_LYRIC_BYTES.toLong()) {
            withLyricDocumentOcr(context, modelDocuments) { recognize ->
                readRasterImageLyrics(it, raster.second, recognize)
            }
        }
        subtitles.size == 1 && modelDocuments.isEmpty() -> {
            val file = subtitles.single()
            val name = named.getValue(file)
            if (name != null && isLyricDiskImage(name)) {
                return readImageLyrics(context, file, name)?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
            }
            if (name != null && isLyricRecoveryFile(name)) {
                val archive = context.contentResolver.openInputStream(file)?.use {
                    isLyricRecoveryArchive(it.readNBytes(512))
                } == true
                if (archive) {
                    val coroutine = currentCoroutineContext()
                    val contents = withTemporaryLyricDocument(context, file, ".lyric-data", MAX_LYRIC_CONTAINER_BYTES) { local ->
                        decodeLyricContainer(local, name) { coroutine.ensureActive() }
                    }
                    return contents?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
                }
                val contents = readLocalBytes(context, file, MAX_GENERIC_LYRIC_INPUT_BYTES)
                    ?.let { decodeLyricFile(it, name) }
                return contents?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
            }
            val extendedLimit = name?.let(::additionalLyricFileLimit)
            if (extendedLimit != null) {
                val coroutine = currentCoroutineContext()
                val contents = withTemporaryLyricDocument(context, file, ".lyric-projection", extendedLimit) { local ->
                    decodeAdditionalLyricDocument(local, requireNotNull(name)) { coroutine.ensureActive() }
                }
                return contents?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
            }
            val extension = name?.substringAfterLast('.', "")?.lowercase()
            if (name != null && (isLyricContainer(name) || extension in setOf("db", "sqlite", "sqlite3"))) {
                val coroutine = currentCoroutineContext()
                val packaged = withTemporaryLyricDocument(context, file, ".lyric-data", MAX_LYRIC_CONTAINER_BYTES) { local ->
                    val sqlite = local.inputStream().use {
                        it.readNBytes(16).contentEquals("SQLite format 3\u0000".encodeToByteArray())
                    }
                    if (sqlite && extension in setOf("db", "sqlite", "sqlite3", "archive", "backup", "bin", "project")) {
                        readSqliteLyrics(local)
                    } else if (extension in setOf("db", "sqlite", "sqlite3")) {
                        null
                    } else {
                        decodeLyricContainer(local, name) { coroutine.ensureActive() }
                    }
                }
                return packaged?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
            }
            when (extension) {
                "ewpx" -> withTemporaryLyricDocument(context, file, ".ewpx", 128L * 1024 * 1024) {
                    readEasyWorshipPresentationLyrics(it, context.cacheDir)
                }
                "ewsx" -> withTemporaryLyricDocument(context, file, ".ewsx", 128L * 1024 * 1024) {
                    readEasyWorshipScheduleLyrics(it, context.cacheDir)
                }
                in lyricWebBookExtensions -> withTemporaryLyricDocument(context, file, ".webbook", MAX_LYRIC_DOC_SIZE) {
                    decodeWebBookLyrics(it, requireNotNull(extension))
                }
                in lyricExtendedArchives -> withTemporaryLyricDocument(context, file, ".package", MAX_LYRIC_CONTAINER_BYTES) {
                    val coroutine = currentCoroutineContext()
                    decodeExtendedLyricArchive(it, requireNotNull(name)) { coroutine.ensureActive() }
                }
                "csv", "tsv", "kleproj", "emk", "json", "yaml", "yml", "xml", "rtf", "svg", "pb", "protobuf",
                "mid", "midi", "kar", "rmi", "rmid" ->
                    decodeLyricFile(readLocalBytes(context, file, MAX_GENERIC_LYRIC_INPUT_BYTES) ?: return null, name)
                "osz", "oszl", "yargsong", "kai" -> withTemporaryLyricDocument(context, file, ".archive", MAX_LYRIC_ARCHIVE_SIZE) {
                    decodeLyricsArchive(it, requireNotNull(name))
                }
                "docx", "docm", "odt", "pages" -> withTemporaryLyricDocument(context, file, ".archive", MAX_LYRIC_DOC_SIZE) {
                    decodeOfficeLyrics(it, requireNotNull(name))
                }
                "xls", "xlsx", "xlsm", "xlsb", "ods", "numbers", "parquet", "feather", "avro", "dbf" ->
                    withTemporaryLyricDocument(context, file, ".data", MAX_TABULAR_LYRIC_BYTES) {
                        decodeTabularLyrics(it, requireNotNull(name))
                    }
                "psd", "psb", "xcf" -> decodeLyricFile(
                    readLocalBytes(context, file, MAX_RASTER_LYRIC_DESIGN_BYTES) ?: return null, name,
                )
                "obj", "gltf", "dxf" -> decodeLyricFile(
                    readLocalBytes(context, file, MAX_MODEL_LYRIC_BYTES) ?: return null, name,
                )
                "fig", "sketch", "kra" -> withTemporaryLyricDocument(context, file, ".design", MAX_LYRIC_DOC_SIZE) {
                    decodeDesignPackageLyrics(it, requireNotNull(name).substringAfterLast('.').lowercase())
                }
                "blend" -> withTemporaryLyricDocument(context, file, ".blend", MAX_LYRIC_DOC_SIZE, ::decodeBlendLyrics)
                "dwg" -> withTemporaryLyricDocument(context, file, ".dwg", 8L * 1024 * 1024) {
                    readDwgLyricRecords(it)?.let(::decodeDwgLyricRecords)
                }
                "ai" -> readIllustratorLyrics(context, file, requireNotNull(name))
                "doc" -> decodeLyricFile(
                    readLocalBytes(context, file, MAX_LYRIC_WORD_SIZE) ?: return null, name,
                )
                "kfn", "kary" -> decodeLyricFile(
                    readLocalBytes(context, file, 64 * 1024 * 1024) ?: return null, name,
                )
                else -> decodeLyricFile(readLocalBytes(context, file) ?: return null, name)
            }
        }
        else -> null
    }
    return decoded?.takeIf(::lyricSourceFits)?.let(::ImportedLyrics)
}

private val lyricWebBookExtensions = setOf("html", "htm", "mhtml", "webarchive", "epub", "mobi", "azw3", "fb2", "djvu", "chm")
private val lyricExtendedArchives = setOf("7z", "rar", "tar", "bz2", "xz", "zst", "cab", "deb", "rpm", "apk")
private val lyricRasterExtensions = setOf("png", "jpg", "jpeg", "bmp", "gif", "tiff", "webp", "heic", "avif", "dng")
private val lyricVideoExtensions = setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts", "mpg")
private const val MAX_CACHED_LYRIC_VIDEO = 256L * 1024 * 1024

private suspend fun readLyricsFromVideo(context: Context, uri: Uri, models: List<Uri>): String? {
    val coroutine = currentCoroutineContext()
    suspend fun read(file: File): String? {
        coroutine.ensureActive()
        val records = readVideoLyricRecords(file) ?: return null
        coroutine.ensureActive()
        return decodeVideoLyricSource(records)
            ?: recognizeTimedBitmapLyrics(context, decodeVideoBitmapLyricCues(records), models)
    }
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
    if (descriptor != null) {
        descriptor.use { local ->
            if (local.statSize > 0) {
                val path = File("/proc/self/fd/${local.fd}")
                if (path.isFile) return read(path)
            }
        }
    }
    return withTemporaryLyricDocument(context, uri, ".video", MAX_CACHED_LYRIC_VIDEO, ::read)
}

private const val MAX_LYRIC_ARCHIVE_SIZE = 512L * 1024 * 1024
private const val MAX_LYRIC_DOC_SIZE = 128L * 1024 * 1024
private const val MAX_LYRIC_WORD_SIZE = 24 * 1024 * 1024

private suspend fun withTemporaryLyricDocument(
    context: Context,
    source: Uri,
    suffix: String,
    maxBytes: Long,
    read: suspend (File) -> String?,
): String? {
    val archive = File.createTempFile("lyrics-import-", suffix, context.cacheDir)
    try {
        val coroutine = currentCoroutineContext()
        context.contentResolver.openInputStream(source)?.use { input ->
            archive.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    coroutine.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) return null
                    output.write(buffer, 0, count)
                }
            }
        } ?: return null
        coroutine.ensureActive()
        return read(archive)
    } finally {
        archive.delete()
    }
}

private const val MAX_CACHED_LYRIC_IMAGE = 4L * 1024 * 1024 * 1024
private const val CACHE_FREE_HEADROOM = 128L * 1024 * 1024

private suspend fun readImageLyrics(context: Context, uri: Uri, name: String): String? {
    val wim = name.substringAfterLast('.').lowercase() in setOf("wim", "esd")
    val coroutine = currentCoroutineContext()
    fun readWim(file: File): String? {
        coroutine.ensureActive()
        val (member, contents) = readWimLyricCandidate(file, context.cacheDir) ?: return null
        coroutine.ensureActive()
        return decodeLyricFile(contents, member)
    }
    // Real files can be scanned positionally without copying their virtual disks to app storage.
    val fd = context.contentResolver.openFileDescriptor(uri, "r")
    if (fd != null) {
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
            if (fd.statSize > 0) {
                try {
                    if (wim) return readWim(File("/proc/self/fd/${fd.fd}"))
                    return decodeDiskImageLyrics(input.channel, name, checkActive = { coroutine.ensureActive() })
                } catch (_: IOException) {
                    // A provider can advertise size yet supply a descriptor that cannot seek.
                }
            }
        }
    }
    val copyLimit = minOf(MAX_CACHED_LYRIC_IMAGE, context.cacheDir.usableSpace - CACHE_FREE_HEADROOM)
    if (copyLimit <= 0) return null
    return withTemporaryLyricDocument(context, uri, ".disk-image", copyLimit) { local ->
        if (wim) readWim(local) else local.inputStream().use {
            decodeDiskImageLyrics(it.channel, name, checkActive = { coroutine.ensureActive() })
        }
    }
}

private suspend fun readIllustratorLyrics(context: Context, uri: Uri, name: String): String? =
    withTemporaryLyricDocument(context, uri, ".ai", MAX_PDF_LYRIC_BYTES.toLong()) { file ->
        val header = file.inputStream().buffered().use { it.readNBytes(1024).decodeToString() }
        if ("%PDF-" in header && !header.startsWith("%!PS")) {
            readPdfLyrics(file, allowOcr = false) { "" }
        } else if (file.length() in 1L..MAX_MODEL_LYRIC_BYTES.toLong()) {
            decodeLyricFile(file.readBytes(), name)
        } else {
            null
        }
    }
