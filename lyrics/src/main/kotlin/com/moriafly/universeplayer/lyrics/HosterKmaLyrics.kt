package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.CRC32
import org.apache.commons.compress.archivers.zip.ZipFile

const val MAX_HOSTER_KMA_LYRIC_BYTES = 128L * 1024 * 1024
private const val MAX_CDG_BYTES = 24 * 900_000
private const val MAX_ZIP_COMMENT = 65_535L
private const val ZIP_END_SIZE = 22L
private const val MAX_HOSTER_PREFIX = 64 * 1024L

/**
 * Hoster's HDZIP variant prepends its own header to an original karaoke ZIP.
 * Only a single matching CD+G/audio pair is accepted. Audio is not opened or decoded.
 */
fun hosterKmaLyricCues(file: File): List<BitmapSubtitleCue> {
    if (!file.isFile || file.length() !in 1..MAX_HOSTER_KMA_LYRIC_BYTES) return emptyList()
    return try {
        if (!hasHosterZipEnvelope(file)) return emptyList()
        ZipFile.builder().setFile(file).get().use { zip ->
            val entries = zip.entries.asSequence().filterNot { it.isDirectory }.toList()
            val cdg = entries.singleOrNull { it.name.endsWith(".cdg", ignoreCase = true) } ?: return emptyList()
            val audio = entries.singleOrNull {
                it.name.substringAfterLast('.', "").lowercase() in setOf("mp3", "wma", "wav") &&
                    it.name.substringBeforeLast('.').equals(cdg.name.substringBeforeLast('.'), ignoreCase = true)
            } ?: return emptyList()
            if (cdg.isUnixSymlink || audio.isUnixSymlink || !zip.canReadEntryData(cdg) ||
                cdg.size !in 24L..MAX_CDG_BYTES.toLong() || cdg.size % 24L != 0L || audio.size <= 0
            ) return emptyList()
            val bytes = zip.getInputStream(cdg).use { it.readNBytes(cdg.size.toInt() + 1) }
            if (bytes.size.toLong() != cdg.size || CRC32().apply { update(bytes) }.value != cdg.crc) return emptyList()
            cdgSubtitleCues(bytes)
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}

private fun hasHosterZipEnvelope(file: File): Boolean = RandomAccessFile(file, "r").use { input ->
    val tailLength = minOf(input.length(), ZIP_END_SIZE + MAX_ZIP_COMMENT).toInt()
    val tail = ByteArray(tailLength)
    val start = input.length() - tailLength
    input.seek(start)
    input.readFully(tail)
    fun int(offset: Int): Long = (0..3).sumOf { (tail[offset + it].toLong() and 255L) shl (8 * it) }
    fun short(offset: Int): Int = (tail[offset].toInt() and 255) or ((tail[offset + 1].toInt() and 255) shl 8)
    for (end in tail.size - ZIP_END_SIZE.toInt() downTo 0) {
        if (int(end) != 0x06054b50L || end + ZIP_END_SIZE + short(end + 20) != tail.size.toLong()) continue
        val entries = short(end + 10)
        if (short(end + 4) != 0 || short(end + 6) != 0 || short(end + 8) != entries || entries !in 2..64) return false
        val directorySize = int(end + 12)
        if (directorySize !in 92L..512L * 1024) return false
        val centralStart = start + end - directorySize
        val prefix = centralStart - int(end + 16)
        if (prefix !in 1..MAX_HOSTER_PREFIX || centralStart <= prefix) return false
        input.seek(prefix)
        if (input.readInt() != 0x504b0304) return false
        input.seek(centralStart)
        return input.readInt() == 0x504b0102
    }
    false
}
