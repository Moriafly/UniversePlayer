package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import android.os.Build
import com.moriafly.universeplayer.lyrics.LyricLine
import com.moriafly.universeplayer.playback.AUDIO_LYRIC_SAMPLE_RATE_HZ
import com.moriafly.universeplayer.playback.MAX_AUDIO_LYRIC_DURATION_MILLIS
import com.moriafly.universeplayer.playback.AudioLyricPcmStop
import com.moriafly.universeplayer.playback.decodeAudioForLyrics
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

enum class OfflineLyricsLanguage(
    internal val directory: String,
    internal val sha256: String,
) {
    ENGLISH("vosk-model-small-en-us-0.15", "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498"),
    CHINESE("vosk-model-small-cn-0.22", "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba"),
    ;

    val archiveName: String get() = "$directory.zip"
}

/** Generated words are only a rehearsal draft, not a copy of the original lyrics. */
data class OfflineLyricsDraft(val lines: List<LyricLine>, val limited: Boolean)

private val transcriptionGate = Mutex()
private const val maxModelZipBytes = 50L * 1024 * 1024
private const val maxExpandedModelBytes = 100L * 1024 * 1024
private val bufferSize = 64 * 1024
private val modelReadyFiles = listOf("am/final.mdl", "conf/mfcc.conf", "conf/model.conf", "graph/HCLr.fst", "graph/Gr.fst")

private fun modelHome(context: Context) = File(context.noBackupFilesDir, "offline-lyric-models-v1")

fun hasOfflineLyricsModel(context: Context, language: OfflineLyricsLanguage): Boolean {
    val model = File(modelHome(context), language.directory)
    return modelReadyFiles.all { File(model, it).let { f -> f.isFile && f.length() > 0 } } &&
        File(model, "verified.sha256").let { marker ->
            marker.isFile && marker.length() == 64L && runCatching { marker.readText() }.getOrNull() == language.sha256
        }
}

/**
 * Accept the exact publisher-model archive, copied from a user-selected local file. Verify the
 * whole ZIP before unpacking/loading. Neither a document-supplied hash nor arbitrary models are accepted.
 */
suspend fun installOfflineLyricsModel(
    context: Context,
    modelZip: Uri,
    language: OfflineLyricsLanguage,
): Boolean = withContext(Dispatchers.IO) {
    transcriptionGate.withLock {
        if (hasOfflineLyricsModel(context, language)) return@withLock true
        requireLocalPick(modelZip)
        val home = modelHome(context)
        if (!home.exists() && !home.mkdirs()) throw IOException("Cannot create offline model storage")
        val work = java.nio.file.Files.createTempDirectory(home.toPath(), "install-").toFile()
        try {
            val archive = File(work, "source.zip")
            val digest = MessageDigest.getInstance("SHA-256")
            val io = currentCoroutineContext()
            context.contentResolver.openInputStream(modelZip)?.use { input ->
                archive.outputStream().buffered().use { output ->
                    val bytes = ByteArray(bufferSize)
                    var total = 0L
                    while (true) {
                        io.ensureActive()
                        val count = input.read(bytes)
                        if (count < 0) break
                        total += count
                        if (total > maxModelZipBytes) throw IOException("Model ZIP exceeds the size limit")
                        digest.update(bytes, 0, count)
                        output.write(bytes, 0, count)
                    }
                }
            } ?: throw IOException("Cannot read the selected model ZIP")
            val expected = language.sha256
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (actual != expected) return@withLock false

            val files = File(work, "model").also { if (!it.mkdir()) throw IOException("Cannot stage model") }
            unpackVerifiedModel(archive, files, language.directory, io::ensureActive)
            if (!modelReadyFiles.all { File(files, it).let { f -> f.isFile && f.length() > 0 } })
                throw IOException("Model ZIP does not contain the required Vosk files")
            File(files, "verified.sha256").writeText(expected)
            val destination = File(home, language.directory)
            if (destination.exists() && !destination.deleteRecursively()) throw IOException("Cannot replace invalid model")
            if (!files.renameTo(destination)) throw IOException("Cannot install the offline model")
            true
        } finally {
            work.deleteRecursively()
        }
    }
}

private fun unpackVerifiedModel(archive: File, model: File, directory: String, checkCancelled: () -> Unit) {
    val scratch = ByteArray(bufferSize)
    var total = 0L
    var entries = 0
    ZipInputStream(archive.inputStream().buffered()).use { zip ->
        while (true) {
            checkCancelled()
            val entry = zip.nextEntry ?: break
            if (++entries > 128) throw IOException("Too many files in offline model ZIP")
            if (entry.name == "$directory/" && entry.isDirectory) continue
            val prefix = "$directory/"
            if (!entry.name.startsWith(prefix)) throw IOException("Unexpected offline model ZIP layout")
            val relative = entry.name.removePrefix(prefix).trimEnd('/')
            val parts = relative.split('/')
            if (parts.any { !it.matches(Regex("[A-Za-z0-9._-]{1,96}")) || it == "." || it == ".." } ||
                relative == "verified.sha256") throw IOException("Invalid offline model ZIP path")
            val target = File(model, relative)
            if (entry.isDirectory) {
                if (!target.isDirectory && !target.mkdirs()) throw IOException("Cannot create model folder")
                continue
            }
            val parent = target.parentFile ?: throw IOException("Missing model folder")
            if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create model folder")
            if (!target.createNewFile()) throw IOException("Duplicate offline model file")
            target.outputStream().buffered().use { output ->
                while (true) {
                    checkCancelled()
                    val count = zip.read(scratch)
                    if (count < 0) break
                    total += count
                    if (total > maxExpandedModelBytes) throw IOException("Expanded offline model exceeds the size limit")
                    output.write(scratch, 0, count)
                }
            }
        }
    }
}

private fun requireLocalPick(uri: Uri) {
    // Never pass a URL to an ASR service or read a microphone. SAF reads the provider-selected file.
    if (uri.scheme != "content" && uri.scheme != "file")
        throw IOException("Select an audio or model file through the local file picker")
}

/** Explicit, local file-only transcription. Invokes no microphone or platform speech service. */
suspend fun transcribeOfflineLyrics(
    context: Context,
    audio: Uri,
    language: OfflineLyricsLanguage,
    progress: (Long) -> Unit = {},
): OfflineLyricsDraft = withContext(Dispatchers.IO) {
    transcriptionGate.withLock {
        requireLocalPick(audio)
        if (!hasOfflineLyricsModel(context, language)) throw IOException("Import the requested offline model first")
        if (Build.SUPPORTED_ABIS.none { it in setOf("arm64-v8a", "x86_64") })
            throw IOException("Offline lyric transcription is unavailable for this device")
        val modelDir = File(modelHome(context), language.directory)
        val io = currentCoroutineContext()
        val segments = mutableListOf<LyricLine>()
        var reported = 0L
        try {
            Model(modelDir.absolutePath).use { model ->
                Recognizer(model, AUDIO_LYRIC_SAMPLE_RATE_HZ.toFloat()).use { recognizer ->
                    recognizer.setWords(true)
                    val decoded = decodeAudioForLyrics(context.contentResolver, audio, MAX_AUDIO_LYRIC_DURATION_MILLIS) { samples, count, start ->
                        io.ensureActive()
                        if (recognizer.acceptWaveForm(samples, count)) {
                            parseVoskLyricSegment(recognizer.result, language)?.let(segments::add)
                        }
                        val throughMs = (start + count) * 1000L / AUDIO_LYRIC_SAMPLE_RATE_HZ
                        if (throughMs >= reported + 500) {
                            reported = throughMs
                            progress(throughMs)
                        }
                        true
                    }
                    io.ensureActive()
                    parseVoskLyricSegment(recognizer.finalResult, language)?.let(segments::add)
                    OfflineLyricsDraft(segments.sortedBy(LyricLine::timeMillis).distinct(),
                        decoded.stop == AudioLyricPcmStop.DURATION_LIMIT)
                }
            }
        } catch (failure: LinkageError) {
            throw IOException("Offline recognition engine could not load on this device", failure)
        }
    }
}

internal fun parseVoskLyricSegment(json: String, language: OfflineLyricsLanguage): LyricLine? {
    val state = try { JSONObject(json) } catch (_: org.json.JSONException) { return null }
    val text = state.optString("text").trim().take(2048)
    if (text.isEmpty()) return null
    val words = state.optJSONArray("result") ?: return null
    if (words.length() == 0 || words.length() > 4096) return null
    val start = words.optJSONObject(0)?.optDouble("start") ?: return null
    val end = words.optJSONObject(words.length() - 1)?.optDouble("end") ?: return null
    if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start || end > MAX_AUDIO_LYRIC_DURATION_MILLIS / 1000.0 + 1)
        return null
    val rendered = if (language == OfflineLyricsLanguage.CHINESE) {
        joinHanWords(text)
    } else text
    return LyricLine(kotlin.math.round(start * 1000).toLong(), rendered,
        endMillis = kotlin.math.round(end * 1000).toLong())
}


private fun joinHanWords(text: String): String = buildString(text.length) {
    var i = 0
    while (i < text.length) {
        val codePoint = text.codePointAt(i)
        if (codePoint == ' '.code || codePoint == '\t'.code) {
            val before = i
            do { i++ } while (i < text.length && (text[i] == ' ' || text[i] == '\t'))
            if (before == 0 || i == text.length ||
                Character.UnicodeScript.of(text.codePointBefore(before)) != Character.UnicodeScript.HAN ||
                Character.UnicodeScript.of(text.codePointAt(i)) != Character.UnicodeScript.HAN) {
                append(text, before, i)
            }
        } else {
            appendCodePoint(codePoint)
            i += Character.charCount(codePoint)
        }
    }
}
