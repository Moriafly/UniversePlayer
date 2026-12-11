package com.moriafly.universeplayer.data.library

import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal enum class RipLogTool { EAC, XLD }

internal enum class RipLogResult { ERROR, NO_ERROR_REPORTED, UNKNOWN }

internal enum class RipLogAccuracy { MATCH, MISMATCH, UNKNOWN }

internal data class RipLog(
    val tool: RipLogTool,
    val version: String,
    val album: String?,
    val artist: String?,
    val date: String?,
    val drive: String?,
    val readMode: String?,
    val readOffset: String?,
    val accurateStream: String?,
    val defeatAudioCache: String?,
    val useC2Pointers: String?,
    val result: RipLogResult,
    val reportedAccuracy: RipLogAccuracy,
    val tracks: List<RipLogTrack>,
) {
    companion object {
        fun parse(text: String): RipLog? {
            val lines = text.lineSequence().map { it.trim().removePrefix("\uFEFF") }.toList()
            val toolHeader = lines.take(8).firstOrNull {
                it.startsWith("Exact Audio Copy ", ignoreCase = true) || it.startsWith("X Lossless Decoder ", ignoreCase = true)
            }
            val dateIndex = lines.take(24).indexOfFirst { ExtractionDate.matches(it) }
            val dateLine = lines.getOrNull(dateIndex)?.let(ExtractionDate::matchEntire)
            val tool = when {
                toolHeader?.startsWith("Exact Audio Copy ", ignoreCase = true) == true -> RipLogTool.EAC
                toolHeader?.startsWith("X Lossless Decoder ", ignoreCase = true) == true -> RipLogTool.XLD
                dateLine?.groupValues?.get(1)?.equals("EAC", ignoreCase = true) == true -> RipLogTool.EAC
                dateLine?.groupValues?.get(1)?.equals("XLD", ignoreCase = true) == true -> RipLogTool.XLD
                else -> return null
            }
            if (dateLine == null && lines.none(TrackHeading::matches)) return null
            val source = if (dateIndex < 0) null else lines.drop(dateIndex + 1).firstOrNull(String::isNotBlank)
            val albumHeader = source?.takeIf { " / " in it }
            var drive: String? = null
            var mode: String? = null
            var offset: String? = null
            var accurateStream: String? = null
            var defeatAudioCache: String? = null
            var useC2Pointers: String? = null
            val tracks = mutableListOf<RipLogTrack>()
            var current: TrackBuilder? = null
            var nominalResult = RipLogResult.UNKNOWN
            var reportedAccuracy = RipLogAccuracy.UNKNOWN
            for (line in lines) {
                val heading = TrackHeading.matchEntire(line)
                if (heading != null || line.equals("Range status and errors", ignoreCase = true)) {
                    current?.finish()?.let(tracks::add)
                    current = TrackBuilder(heading?.groupValues?.get(1)?.toIntOrNull())
                    continue
                }
                val label = line.substringBefore(':').trim().lowercase(Locale.ROOT)
                val value = line.substringAfter(':', "").trim().ifBlank { null }
                val normalized = line.lowercase(Locale.ROOT)
                when {
                    normalized == "there were errors" ||
                        normalized.startsWith("error occurred") -> nominalResult = RipLogResult.ERROR
                    normalized == "no errors occurred" && nominalResult == RipLogResult.UNKNOWN ->
                        nominalResult = RipLogResult.NO_ERROR_REPORTED
                    (label == "used drive" || label == "drive") && drive == null -> drive = value
                    (label == "read mode" || label == "ripper mode") && mode == null -> mode = value
                    label == "read offset correction" && offset == null -> offset = value
                    label == "utilize accurate stream" -> accurateStream = value
                    label == "defeat audio cache" -> defeatAudioCache = value
                    label == "make use of c2 pointers" -> useC2Pointers = value
                    normalized == "all tracks accurately ripped" -> reportedAccuracy = RipLogAccuracy.MATCH
                    normalized == "some tracks were not ripped accurately" -> reportedAccuracy = RipLogAccuracy.MISMATCH
                    normalized.startsWith("accuraterip summary") || normalized.startsWith("all tracks") -> {
                        current?.finish()?.let(tracks::add)
                        current = null
                    }
                }
                current?.read(line, label, value, normalized)
            }
            current?.finish()?.let(tracks::add)
            val result = if (tracks.any { it.hasError }) RipLogResult.ERROR else nominalResult
            val accuracy = when {
                reportedAccuracy != RipLogAccuracy.UNKNOWN -> reportedAccuracy
                tracks.any { it.accuracy == RipLogAccuracy.MISMATCH } -> RipLogAccuracy.MISMATCH
                tracks.isNotEmpty() && tracks.all { it.accuracy == RipLogAccuracy.MATCH } -> RipLogAccuracy.MATCH
                else -> RipLogAccuracy.UNKNOWN
            }
            return RipLog(
                tool = tool,
                version = toolHeader?.drop(
                    if (tool == RipLogTool.EAC) "Exact Audio Copy ".length else "X Lossless Decoder ".length,
                ).orEmpty(),
                album = albumHeader?.substringAfter(" / "),
                artist = albumHeader?.substringBefore(" / "),
                date = dateLine?.groupValues?.get(2),
                drive = drive,
                readMode = mode,
                readOffset = offset,
                accurateStream = accurateStream,
                defeatAudioCache = defeatAudioCache,
                useC2Pointers = useC2Pointers,
                result = result,
                reportedAccuracy = accuracy,
                tracks = tracks,
            )
        }

        private val ExtractionDate = Regex("^(EAC|XLD) extraction logfile from (.+)$", RegexOption.IGNORE_CASE)
        private val TrackHeading = Regex("^Track\\s+(\\d{1,3})$", RegexOption.IGNORE_CASE)
    }
}

internal data class RipLogTrack(
    val number: Int?,
    val fileName: String?,
    val quality: String?,
    val testCrc: String?,
    val copyCrc: String?,
    val accuracy: RipLogAccuracy,
    val confidence: Int?,
    val hasError: Boolean,
) {
    val crcMatches: Boolean? = if (testCrc != null && copyCrc != null) testCrc.equals(copyCrc, true) else null
}

private class TrackBuilder(private val number: Int?) {
    private var fileName: String? = null
    private var quality: String? = null
    private var testCrc: String? = null
    private var copyCrc: String? = null
    private var accuracy = RipLogAccuracy.UNKNOWN
    private var confidence: Int? = null
    private var hasError = false

    fun read(line: String, label: String, value: String?, normalized: String) {
        val status = normalized.removePrefix("->").trimStart()
        when {
            label == "filename" -> fileName = value?.fileLeaf()
            normalized.startsWith("filename ") -> fileName = line.substringAfter(' ').trim().fileLeaf()
            label == "track quality" -> quality = value
            normalized.startsWith("track quality ") -> quality = line.substring("track quality ".length).trim()
            normalized.startsWith("test crc ") || label == "crc32 hash (test run)" -> testCrc = Crc.find(line)?.value
            normalized.startsWith("copy crc ") || label == "crc32 hash" -> copyCrc = Crc.find(line)?.value
            status.startsWith("accurately ripped") -> {
                accuracy = RipLogAccuracy.MATCH
                confidence = Confidence.find(line)?.groupValues?.get(1)?.toIntOrNull()
            }
            status.startsWith("cannot be verified as accurate") || status.startsWith("ng (") -> {
                accuracy = RipLogAccuracy.MISMATCH
                confidence = Confidence.find(line)?.groupValues?.get(1)?.toIntOrNull()
            }
            status.startsWith("suspicious position") || status.startsWith("timing problem") ||
                status.startsWith("copy aborted") || (label == "read error" && (value?.toIntOrNull() ?: 0) > 0) -> hasError = true
        }
    }

    fun finish(): RipLogTrack = RipLogTrack(number, fileName, quality, testCrc, copyCrc, accuracy, confidence, hasError)

    private companion object {
        val Crc = Regex("\\b[0-9a-fA-F]{8}\\b")
        val Confidence = Regex("confidence\\s*[:=]?[ \\t]*(\\d+)", RegexOption.IGNORE_CASE)
    }
}

internal data class RipLogCandidate(val albumId: UUID, val title: String, val artist: String, val fileName: String)

internal fun RipLog.matchAlbum(candidates: List<RipLogCandidate>): UUID? {
    val groups = candidates.groupBy(RipLogCandidate::albumId)
    val matchingTitles = groups.filterValues { group ->
        group.any { candidate ->
            album != null && album.matchKey() == candidate.title.matchKey() &&
                (artist.isNullOrBlank() || candidate.artist.isBlank() || artist.matchKey() == candidate.artist.matchKey())
        }
    }
    val filenames = tracks.mapNotNull { it.fileName?.fileStem() }.filter(String::isNotBlank).toSet()
    val scores = groups.mapValues { (_, tracks) -> tracks.map { it.fileName.fileStem() }.toSet().intersect(filenames).size }
    val best = scores.values.maxOrNull() ?: 0
    if (best == 0) return matchingTitles.keys.singleOrNull()
    val strongest = scores.keys.filter { scores[it] == best }
    if (matchingTitles.isNotEmpty()) return strongest.singleOrNull { it in matchingTitles }
    return strongest.singleOrNull()?.takeIf { best == filenames.size }
}

private fun String.fileLeaf(): String = removeSurrounding("\"").replace('\\', '/').substringAfterLast('/')

private fun String.fileStem(): String = fileLeaf().substringBeforeLast('.').matchKey()

private fun String.matchKey(): String = Normalizer.normalize(trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
