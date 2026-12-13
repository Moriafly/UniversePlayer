package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

const val MAX_LYRIC_CONTAINER_BYTES = 128L * 1024 * 1024
const val MAX_GENERIC_LYRIC_INPUT_BYTES = 8 * 1024 * 1024
private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
private const val MAX_CONSUMED_BYTES = 16 * 1024 * 1024
private const val MAX_CONTAINER_ENTRIES = 4096
private val wrapperNames = setOf("archive", "backup", "bin", "project")
private val genericNames = setOf("csv", "tsv", "json", "yaml", "yml", "rtf", "svg", "xml", "pb", "protobuf")
private val knownLyricNames = LyricsFormat.entries.mapTo(mutableSetOf()) { it.extension } +
    setOf("lrcutf8", "lyricsfile.yaml", "lyricsfile.yml", "webvtt", "ttml2", "dfxp", "itt", "alrc", "elrc", "eslrc")
private val lyricYamlKey = Regex("""^[ \t]*(?:lyrics|plainLyrics|syncedLyrics|lyricLines)[ \t]*:""")
private val rankMetadataName = Regex("""(?i)^(?:lyrics?|lrc|歌词|歌詞)(?:[._ -].*)?$""")

// These suffixes can carry a supported timed/structured payload or an actual archive. A
// suffix is never evidence of a native schema and never enables arbitrary-text import.
internal val recoveryLyricExtensions = setOf(
    "blitz", "c9c", "epc", "fia", "foil", "fq", "jamz", "lsy", "mac", "ppl",
    "qsp", "scr", "shw", "spnmn", "st3", "stm", "vpagd",
    "wsg", "xkm", "xss", "xtrc",
)

fun isLyricRecoveryFile(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in recoveryLyricExtensions

fun isLyricRecoveryArchive(head: ByteArray): Boolean =
    zipMagic(head) || gzipMagic(head) || tarHeader(head)

fun isLyricContainer(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in wrapperNames + setOf("zip", "gz")

/** Opening a package never extracts to a filesystem, follows links, or descends into nested archives. */
fun decodeLyricContainer(file: File, name: String, checkActive: () -> Unit = {}): String? {
    val length = file.length()
    if (length !in 1..MAX_LYRIC_CONTAINER_BYTES) return null
    return try {
        val head = file.inputStream().buffered().use { it.readNBytes(512) }
        val extension = name.substringAfterLast('.', "").lowercase()
        when {
            extension == "zip" && !zipMagic(head) -> null
            extension == "gz" && !gzipMagic(head) -> null
            zipMagic(head) -> scanGenericLyricZip(file, name, checkActive)
            gzipMagic(head) -> file.inputStream().buffered().use { gzipLyric(it, name, checkActive) }
            tarHeader(head) -> scanGenericLyricTar(file, name, checkActive)
            length <= MAX_GENERIC_LYRIC_INPUT_BYTES -> file.inputStream().use { stream ->
                val data = readBoundedLyric(stream, MAX_GENERIC_LYRIC_INPUT_BYTES, checkActive)
                data?.let { directLyricPayload(it, name, plainAllowed = false) }
            }
            else -> null
        }?.takeIf { it.isNotBlank() && '\u0000' !in it && it.encodeToByteArray().size <= 1_048_576 }
    } catch (_: IOException) {
        null
    }
}

internal fun decodeGzipLyricBytes(bytes: ByteArray, name: String): String? =
    gzipLyric(ByteArrayInputStream(bytes), name, {})

internal fun decodeWrappedLyricBytes(bytes: ByteArray, name: String): String? {
    if (bytes.size !in 1..MAX_GENERIC_LYRIC_INPUT_BYTES) return null
    return when {
        gzipMagic(bytes) -> decodeGzipLyricBytes(bytes, name)
        zipMagic(bytes) || tarHeader(bytes) -> null // use the seekable file API for archives
        else -> directLyricPayload(bytes, name, plainAllowed = false)
    }
}

internal fun decodeRecoveredLyrics(bytes: ByteArray, name: String): String? {
    if (bytes.isEmpty() || bytes.size > MAX_GENERIC_LYRIC_INPUT_BYTES || isLyricRecoveryArchive(bytes)) return null
    if (bytes.size >= 2 && bytes[0] == 'M'.code.toByte() && bytes[1] == 'Z'.code.toByte()) return null
    val source = genericLyricText(bytes)
    if (source != null) {
        val value = source.trimStart()
        if (value.contains("<!DOCTYPE", true) || value.contains("<!ENTITY", true)) return null
        if (value.startsWith('<') && value.startsWith("<svg", true)) return null
        directLyricPayload(bytes, name, plainAllowed = false)?.let { return it }
        // Inline application data is only imported when it declares a known lyric structure.
        if (value.startsWith('{')) decodeGenericStructuredLyrics(source, "json")?.let { return it }
        return null
    }
    // Known binary karaoke signatures only; never probe arbitrary executables or media.
    if (hasMidiKaraokeHeader(bytes)) return decodeMidiKaraoke(bytes)
    if (hasBinaryKrcHeader(bytes)) return decodeBinaryKrc(bytes)
    if (hasBinaryQrcHeader(bytes)) return decodeBinaryQrc(bytes)
    return null
}

private fun directLyricPayload(bytes: ByteArray, name: String, plainAllowed: Boolean): String? {
    if (bytes.isEmpty() || bytes.size > MAX_GENERIC_LYRIC_INPUT_BYTES || zipMagic(bytes) || gzipMagic(bytes)) return null
    val leaf = name.substringAfterLast('/')
    val suffix = leaf.substringAfterLast('.', "").lowercase()
    if (suffix in genericNames) return decodeLyricFile(bytes, leaf)
    if (suffix in knownLyricNames || leaf.lowercase().endsWith(".lyricsfile.yaml") || leaf.lowercase().endsWith(".lyricsfile.yml")) {
        val own = decodeLyricFile(bytes, leaf) ?: return null
        return own.takeIf { (plainAllowed || lyricsFormat(it) != LyricsFormat.TEXT) && canSaveLyrics(it) }
    }
    val utf = genericLyricText(bytes)
    val inferred = utf?.let { text ->
        val first = text.trimStart()
        when {
            first.startsWith("{\\rtf") -> decodeLyricFile(bytes, "lyrics.rtf")
            first.startsWith('{') -> decodeLyricFile(bytes, "lyrics.json")
            first.startsWith('[') -> {
                val line = first.lineSequence().firstOrNull().orEmpty()
                if (lrcLineTimings(line).isNotEmpty() || lrcHeader.matches(line)) {
                    text.takeIf { canSaveLyrics(it) }
                } else {
                    decodeLyricFile(bytes, "lyrics.json")
                }
            }
            first.startsWith('<') -> decodeLyricFile(bytes, "lyrics.xml")
            first.startsWith("---") || first.lineSequence().take(200).any { line -> lyricYamlKey.containsMatchIn(line) } ->
                decodeLyricFile(bytes, "lyrics.yaml")
            else -> text.takeIf {
                (lyricsFormat(it) != LyricsFormat.TEXT || plainAllowed) && canSaveLyrics(it)
            }
        }
    }
    if (!inferred.isNullOrBlank()) return inferred
    if (utf != null) return null
    val binary = decodeLyricFile(bytes, null)
    if (binary != null && lyricsFormat(binary) != LyricsFormat.TEXT && canSaveLyrics(binary)) return binary
    return decodeProtobufLyrics(bytes)
}

private fun gzipLyric(input: InputStream, name: String, checkActive: () -> Unit): String? = try {
    GZIPInputStream(input, 32 * 1024).use { decoded ->
        val data = readBoundedLyric(decoded, MAX_GENERIC_LYRIC_INPUT_BYTES, checkActive) ?: return null
        val base = if (name.endsWith(".gz", true)) name.dropLast(3) else name.substringBeforeLast('.', name)
        // A gzip file is a single explicitly selected lyric stream, unlike an arbitrary text member in a ZIP.
        if (tarHeader(data)) {
            scanGenericLyricTar(data.size.toLong(), base, checkActive) { offset, count ->
                data.copyOfRange(offset.toInt(), offset.toInt() + count)
            }
        } else {
            if (isLyricRecoveryFile(name)) decodeRecoveredLyrics(data, name)
            else directLyricPayload(data, base, plainAllowed = true)
        }
    }
} catch (_: IOException) {
    null
}

private data class LyricMember(val name: String, val size: Long, val offset: Long = 0)

private fun memberScore(path: String, packageName: String): Int {
    if (path.length > 2048 || path.startsWith('/') || '\\' in path || '\u0000' in path) return -1
    val parts = path.split('/')
    if (parts.any { it in setOf("", ".", "..", "__MACOSX") || it.startsWith('.') || ':' in it }) return -1
    val file = parts.last()
    val lower = file.lowercase()
    val extension = lower.substringAfterLast('.', "")
    val stem = file.substringBeforeLast('.')
    val lyricNamed = rankMetadataName.matches(stem) || parts.dropLast(1).any(rankMetadataName::matches)
    val matchingName = stem.equals(packageName.substringBeforeLast('.').substringBeforeLast(".json"), true)
    val type = when {
        lower.endsWith(".json.gz") || lower.endsWith(".lyricsfile.yaml") || lower.endsWith(".lyricsfile.yml") -> 36
        extension == "txt" -> if (lyricNamed || matchingName) 12 else return -1
        extension in knownLyricNames -> 44
        extension in genericNames -> if (extension in setOf("rtf", "svg") && !lyricNamed && !matchingName) return -1 else 24
        else -> return -1
    }
    return type + (if (lyricNamed) 58 else 0) + (if (matchingName) 27 else 0)
}

private fun pickMember(entries: List<LyricMember>, name: String, read: (LyricMember) -> ByteArray?): String? {
    val candidates = entries.mapNotNull { member ->
        if (member.size !in 1..MAX_ENTRY_BYTES.toLong()) null else {
            val rank = memberScore(member.name, name)
            if (rank < 0) null else member to rank
        }
    }.sortedWith(compareByDescending<Pair<LyricMember, Int>> { it.second }.thenBy { it.first.name.lowercase() })
    var remaining = MAX_CONSUMED_BYTES.toLong()
    for ((member) in candidates.take(32)) {
        if (member.size > remaining) continue
        remaining -= member.size
        val bytes = read(member) ?: continue
        val text = if (member.name.endsWith(".json.gz", true)) decodeGzipLyricBytes(bytes, member.name) else {
            directLyricPayload(bytes, member.name, plainAllowed = member.name.endsWith(".txt", true))
        }
        if (text != null && canSaveLyrics(text)) return text
    }
    return null
}

private fun scanGenericLyricZip(file: File, name: String, checkActive: () -> Unit): String? =
    ZipFile(file).use { zip ->
        if (zip.size() > MAX_CONTAINER_ENTRIES) return null
        val entries = ArrayList<LyricMember>()
        val duplicates = HashSet<String>()
        val unique = HashSet<String>()
        for (e in zip.entries().asSequence()) {
            checkActive()
            if (e.isDirectory || e.size < 0) continue
            if (!unique.add(e.name)) duplicates.add(e.name)
            entries += LyricMember(e.name, e.size)
        }
        pickMember(entries.filterNot { it.name in duplicates }, name) { member ->
            checkActive()
            val e = zip.getEntry(member.name)
            zip.getInputStream(e).use { input ->
                readBoundedLyric(input, member.size.toInt(), checkActive)?.takeIf { it.size.toLong() == member.size }
            }
        }
    }

private fun scanGenericLyricTar(file: File, name: String, checkActive: () -> Unit): String? =
    RandomAccessFile(file, "r").use { tar ->
        scanGenericLyricTar(tar.length(), name, checkActive) { offset, count ->
            tar.seek(offset)
            ByteArray(count).also(tar::readFully)
        }
    }

private fun scanGenericLyricTar(
    length: Long,
    name: String,
    checkActive: () -> Unit,
    read: (offset: Long, count: Int) -> ByteArray,
): String? {
    var offset = 0L
    val members = ArrayList<LyricMember>()
    repeat(MAX_CONTAINER_ENTRIES) {
        checkActive()
        if (offset > length - 512) return null
        val header = read(offset, 512)
        if (header.all { it == 0.toByte() }) {
            val groups = members.groupingBy(LyricMember::name).eachCount()
            return pickMember(members.filter { groups[it.name] == 1 }, name) { member ->
                checkActive()
                read(member.offset, member.size.toInt())
            }
        }
        if (!tarHeader(header)) return null
        val size = tarOctal(header, 124, 12) ?: return null
        if (size > MAX_LYRIC_CONTAINER_BYTES) return null
        val next = offset + 512 + ((size + 511) / 512) * 512
        if (next > length || next <= offset) return null
        val type = header[156].toInt()
        if (type == 0 || type == '0'.code) {
            val leaf = tarName(header, 0, 100) ?: return null
            val prefix = tarName(header, 345, 155).orEmpty()
            val path = if (prefix.isEmpty()) leaf else "$prefix/$leaf"
            members += LyricMember(path, size, offset + 512)
        }
        // Hard links, symlinks, special files and extended headers are never resolved.
        offset = next
    }
    return null
}

private fun tarName(bytes: ByteArray, offset: Int, width: Int): String? {
    val end = (offset until offset + width).firstOrNull { bytes[it] == 0.toByte() } ?: offset + width
    return genericLyricText(bytes.copyOfRange(offset, end))
}

private fun tarHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 512 || bytes.decodeToString(257, 262) != "ustar") return false
    val expected = tarOctal(bytes, 148, 8) ?: return false
    val checksum = (0 until 512).sumOf { i -> if (i in 148..155) 32L else bytes[i].toLong() and 255 }
    return checksum == expected
}

private fun tarOctal(bytes: ByteArray, offset: Int, size: Int): Long? =
    bytes.decodeToString(offset, offset + size).trim('\u0000', ' ').toLongOrNull(8)?.takeIf { it >= 0 }

private fun gzipMagic(bytes: ByteArray) =
    bytes.size >= 3 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() && bytes[2] == 8.toByte()

private fun zipMagic(bytes: ByteArray) = bytes.size >= 4 && bytes[0] == 'P'.code.toByte() &&
    bytes[1] == 'K'.code.toByte() && ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) ||
        (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))

private fun readBoundedLyric(input: InputStream, cap: Int, checkActive: () -> Unit): ByteArray? {
    val buffer = ByteArray(16 * 1024)
    val output = ByteArrayOutputStream(minOf(cap, 32 * 1024))
    var remaining = cap
    while (true) {
        checkActive()
        val read = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (read < 0) return output.toByteArray()
        if (read <= 0 || read > remaining) return null
        output.write(buffer, 0, read)
        remaining -= read
    }
}

internal fun genericLyricText(bytes: ByteArray): String? {
    val utf16 = bytes.size >= 2 && ((bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) ||
        (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()))
    return try {
        (if (utf16) Charsets.UTF_16 else Charsets.UTF_8).newDecoder().decode(ByteBuffer.wrap(bytes))
            .toString().removePrefix("\uFEFF").takeIf { text ->
                text.none { it < ' ' && it !in "\r\n\t" }
            }
    } catch (_: CharacterCodingException) {
        null
    }
}
