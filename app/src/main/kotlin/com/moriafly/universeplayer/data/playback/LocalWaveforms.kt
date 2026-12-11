package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.util.AtomicFile
import android.util.LruCache
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.PlaybackRange
import com.moriafly.universeplayer.playback.inspectAudioWaveform
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class WaveformSource(
    val uri: String,
    val revision: Long,
    val range: PlaybackRange?,
    val trackId: UUID? = null,
    val fileModifiedAtMillis: Long = 0L,
    val fileSizeBytes: Long = 0L,
) {
    fun cacheKey(version: Int): String {
        val revisionStamp = if (fileModifiedAtMillis > 0 && fileSizeBytes > 0) "file:$fileModifiedAtMillis:$fileSizeBytes"
        else revision.toString()
        val identity = listOf(version, uri, revisionStamp, range?.startMillis, range?.endMillis).joinToString("\u0000")
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}

internal fun Song.waveformSource(): WaveformSource = WaveformSource(
    uri = uri,
    revision = artworkRevision,
    range = playbackRange,
    trackId = id,
    fileModifiedAtMillis = fileModifiedAtMillis,
    fileSizeBytes = fileSizeBytes,
)

internal object LocalWaveforms {
    private const val CacheVersion = 1
    private const val PeakBins = 192
    private const val MaxDiskEntries = 1_024
    private val memory = LruCache<String, FloatArray>(32)
    private val lock = Mutex()

    suspend fun load(context: Context, source: WaveformSource): FloatArray? = withContext(Dispatchers.IO) {
        val directory = context.cacheDir.resolve("waveforms")
        val key = source.cacheKey(CacheVersion)
        lock.withLock {
            memory.get(key)?.let { return@withLock it }
            LocalTrackAnalysis.preloadedWaveform(context, source)?.let { peaks ->
                memory.put(key, peaks)
                return@withLock peaks
            }
            val target = directory.resolve("$key.bin")
            read(target)?.let { peaks ->
                target.setLastModified(System.currentTimeMillis())
                memory.put(key, peaks)
                return@withLock peaks
            }
            val peaks = try {
                inspectAudioWaveform(context.contentResolver, source.uri.toUri(), source.range, PeakBins)
            } catch (_: IOException) {
                ensureActive()
                null
            } catch (_: SecurityException) {
                ensureActive()
                null
            } ?: return@withLock null

            ensureActive()
            memory.put(key, peaks)
            if ((directory.isDirectory || directory.mkdirs()) && write(target, peaks)) {
                trim(directory)
            }
            peaks
        }
    }

    private fun read(file: File): FloatArray? = try {
        DataInputStream(AtomicFile(file).openRead()).use { stream ->
            val count = stream.readInt()
            if (count !in 1..PeakBins) {
                null
            } else {
                val peaks = FloatArray(count) { stream.readFloat() }
                peaks.takeIf { stream.read() == -1 && it.all { peak -> peak.isFinite() && peak in 0f..1f } }
            }
        }
    } catch (_: IOException) {
        null
    }

    private fun write(file: File, peaks: FloatArray): Boolean {
        val atomic = AtomicFile(file)
        val stream = try {
            atomic.startWrite()
        } catch (_: IOException) {
            return false
        }
        return try {
            val data = DataOutputStream(stream)
            data.writeInt(peaks.size)
            peaks.forEach(data::writeFloat)
            data.flush()
            atomic.finishWrite(stream)
            true
        } catch (_: IOException) {
            atomic.failWrite(stream)
            false
        }
    }

    private fun trim(directory: File) {
        val entries = directory.listFiles { file -> file.extension == "bin" }.orEmpty()
        val overflow = entries.size - MaxDiskEntries
        if (overflow > 0) entries.sortedBy(File::lastModified).take(overflow).forEach(File::delete)
    }
}
