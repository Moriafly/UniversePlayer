package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import androidx.core.net.toUri
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.AudioChannelLevels
import com.moriafly.universeplayer.playback.AudioSpectrogram
import com.moriafly.universeplayer.playback.AudioTrackAnalysis
import com.moriafly.universeplayer.playback.LoudnessHistogram
import com.moriafly.universeplayer.playback.analyzeAudioTrack
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object LocalTrackAnalysis {
    private const val CacheVersion = 4
    private const val RetainedReports = 1_024
    private const val RetainedBytes = 96L * 1024 * 1024
    private val analysisLock = Mutex()

    suspend fun load(
        context: Context,
        song: Song,
        refresh: Boolean,
        requireSpectrogram: Boolean = false,
        onProgress: (Int?) -> Unit,
    ): AudioTrackAnalysis = withContext(Dispatchers.IO) {
        val source = song.waveformSource()
        val directory = context.cacheDir.resolve("track-analysis")
        val target = directory.resolve(source.cacheKey(CacheVersion) + ".gz")
        analysisLock.withLock {
            if (!refresh) {
                readReport(target)?.takeIf { !requireSpectrogram || it.spectrogram != null }?.let { cached ->
                    target.setLastModified(System.currentTimeMillis())
                    return@withLock cached
                }
                if (!requireSpectrogram) {
                    readCompact(context, source)?.let { return@withLock it }
                }
            }
            val result = analyzeAudioTrack(
                resolver = context.contentResolver,
                uri = song.uri.toUri(),
                range = song.playbackRange,
                onProgress = onProgress,
            )
            ensureActive()
            writeCompact(context, source, result)
            if (directory.isDirectory || directory.mkdirs()) {
                writeReport(target, result.toJson())
                trim(directory)
            }
            result
        }
    }

    suspend fun preload(context: Context, song: Song): PreloadOutcome = compact(context, song).outcome

    suspend fun replayGainSource(context: Context, song: Song): AudioTrackAnalysis = compact(context, song).report

    private suspend fun compact(context: Context, song: Song): CompactAnalysis = withContext(Dispatchers.IO) {
        val source = song.waveformSource()
        analysisLock.withLock {
            readCompact(context, source)?.let {
                return@withLock CompactAnalysis(it, PreloadOutcome.REUSED)
            }
            val detailed = context.cacheDir.resolve("track-analysis/${source.cacheKey(CacheVersion)}.gz")
            val existing = readReport(detailed)
            val result = existing ?: analyzeAudioTrack(
                resolver = context.contentResolver,
                uri = source.uri.toUri(),
                range = source.range,
                includeSpectrogram = false,
            )
            ensureActive()
            if (!writeCompact(context, source, result)) throw IOException("Unable to cache the audio analysis")
            CompactAnalysis(result, if (existing == null) PreloadOutcome.ANALYZED else PreloadOutcome.REUSED)
        }
    }

    fun preloadedWaveform(context: Context, source: WaveformSource): FloatArray? =
        readCompactData(context, source)?.let { data -> runCatching { data.waveform().toFloatArray() }.getOrNull() }

    private fun compactPath(context: Context, source: WaveformSource): File? =
        source.trackId?.let { context.cacheDir.resolve("audio-preload/$it.gz") }

    private fun readCompact(context: Context, source: WaveformSource): AudioTrackAnalysis? =
        readCompactData(context, source)?.let { runCatching { it.toReport() }.getOrNull() }

    private fun readCompactData(context: Context, source: WaveformSource): JSONObject? =
        compactPath(context, source)?.let(::readData)?.takeIf { it.optString("source") == source.cacheKey(CacheVersion) }

    private fun writeCompact(context: Context, source: WaveformSource, report: AudioTrackAnalysis): Boolean {
        val file = compactPath(context, source) ?: return false
        val directory = file.parentFile ?: return false
        if (!directory.isDirectory && !directory.mkdirs()) return false
        val data = report.copy(spectrogram = null).toJson().put("source", source.cacheKey(CacheVersion))
        return writeReport(file, data)
    }

    private fun trim(directory: File) {
        val entries = directory.listFiles { file -> file.extension == "gz" || file.extension == "json" }.orEmpty()
        var count = entries.size
        var bytes = entries.sumOf(File::length)
        if (count <= RetainedReports && bytes <= RetainedBytes) return
        for (file in entries.sortedBy(File::lastModified)) {
            val size = file.length()
            if (file.delete()) {
                count--
                bytes -= size
            }
            if (count <= RetainedReports && bytes <= RetainedBytes) break
        }
    }

    private fun writeReport(file: File, report: JSONObject): Boolean {
        val destination = AtomicFile(file)
        val stream = try {
            destination.startWrite()
        } catch (_: IOException) {
            return false
        }
        try {
            val bytes = ByteArrayOutputStream()
            GZIPOutputStream(bytes).use { gzip -> gzip.write(report.toString().toByteArray(Charsets.UTF_8)) }
            bytes.writeTo(stream)
            destination.finishWrite(stream)
            return true
        } catch (_: Exception) {
            destination.failWrite(stream)
            return false
        }
    }

    private fun readData(file: File): JSONObject? = runCatching {
        AtomicFile(file).openRead().use { stream ->
            GZIPInputStream(stream).bufferedReader().use { JSONObject(it.readText()) }
        }
    }.getOrNull()

    private fun readReport(file: File): AudioTrackAnalysis? = readData(file)?.let { data ->
        runCatching { data.toReport() }.getOrNull()
    }

    private fun JSONObject.toReport(): AudioTrackAnalysis {
        val channels = getJSONArray("channels")
        val rate = getInt("sample_rate")
        val frames = getLong("frames")
        require(rate > 0 && frames > 0 && channels.length() in 1..64)
        return AudioTrackAnalysis(
            sampleRateHz = rate,
            frameCount = frames,
            sourceSizeBytes = optLong("source_size", -1L).takeIf { it >= 0L },
            integerBitDepth = optInt("bits").takeIf { it > 0 },
            fromDsd = getBoolean("from_dsd"),
            integratedLufs = measurement("integrated"),
            maxMomentaryLufs = measurement("momentary"),
            maxShortTermLufs = measurement("short_term"),
            loudnessRangeLu = measurement("range"),
            leadingSilenceSeconds = getDouble("leading"),
            trailingSilenceSeconds = getDouble("trailing"),
            leftRightBalanceDb = measurement("balance"),
            sideToMidDb = measurement("side_mid"),
            clippedSamples = getLong("clipped"),
            estimatedDynamicRangeDb = measurement("estimated_dr"),
            channels = List(channels.length()) { index ->
                val values = channels.getJSONObject(index)
                AudioChannelLevels(
                    samplePeakDbfs = values.measurement("sample_peak"),
                    rmsDbfs = values.measurement("rms"),
                    truePeakDbtp = values.measurement("true_peak"),
                )
            },
            waveformPeaks = waveform(),
            loudnessHistogram = optJSONArray("loudness_blocks")?.let { bins ->
                LoudnessHistogram(List(bins.length()) { bins.getInt(it) })
            },
            spectrogram = optJSONObject("spectrogram")?.let { graph -> AudioSpectrogram(
                columns = graph.getInt("columns"),
                bands = graph.getInt("bands"),
                channelViews = graph.getInt("channel_views"),
                minimumHz = graph.getDouble("minimum_hz"),
                maximumHz = graph.getDouble("maximum_hz"),
                framesPerColumn = graph.getLong("frames_per_column"),
                pixels = Base64.decode(graph.getString("levels"), Base64.NO_WRAP),
            ) },
        )
    }

    private fun JSONObject.waveform(): List<Float> {
        val values = getJSONArray("waveform")
        require(values.length() in 1..192)
        return List(values.length()) { index -> values.getDouble(index).toFloat().also { require(it in 0f..1f) } }
    }

    private fun AudioTrackAnalysis.toJson(): JSONObject = JSONObject()
        .put("sample_rate", sampleRateHz)
        .put("frames", frameCount)
        .put("source_size", sourceSizeBytes)
        .put("bits", integerBitDepth)
        .put("from_dsd", fromDsd)
        .put("integrated", integratedLufs)
        .put("momentary", maxMomentaryLufs)
        .put("short_term", maxShortTermLufs)
        .put("range", loudnessRangeLu)
        .put("leading", leadingSilenceSeconds)
        .put("trailing", trailingSilenceSeconds)
        .put("balance", leftRightBalanceDb)
        .put("side_mid", sideToMidDb)
        .put("clipped", clippedSamples)
        .put("estimated_dr", estimatedDynamicRangeDb)
        .put("channels", JSONArray(channels.map { channel ->
            JSONObject().put("sample_peak", channel.samplePeakDbfs)
                .put("rms", channel.rmsDbfs)
                .put("true_peak", channel.truePeakDbtp)
        }))
        .put("waveform", JSONArray(waveformPeaks))
        .put("loudness_blocks", loudnessHistogram?.let { JSONArray(it.binCounts) })
        .put("spectrogram", spectrogram?.let { graph -> JSONObject()
            .put("columns", graph.columns)
            .put("bands", graph.bands)
            .put("channel_views", graph.channelViews)
            .put("minimum_hz", graph.minimumHz)
            .put("maximum_hz", graph.maximumHz)
            .put("frames_per_column", graph.framesPerColumn)
            .put("levels", Base64.encodeToString(graph.encodedLevels(), Base64.NO_WRAP)) })

    private fun JSONObject.measurement(name: String): Double? = optDouble(name).takeIf(Double::isFinite)

    private data class CompactAnalysis(val report: AudioTrackAnalysis, val outcome: PreloadOutcome)
}

internal enum class PreloadOutcome { ANALYZED, REUSED }
