package com.moriafly.universeplayer.lyrics

import com.github.luben.zstd.ZstdInputStreamNoFinalizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.cpio.CpioArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream

private const val MemberCount = 4096
private const val MemberBytes = 4 * 1024 * 1024
private const val CandidateBytes = 16 * 1024 * 1024
private const val ArchiveWorkBytes = 32 * 1024 * 1024
private val lyricName = Regex("(?i)^(lyrics?|lrc|歌词|歌詞)(?:[. _-].*)?$")
private val structuredSuffixes = setOf("json", "yaml", "yml", "rtf", "svg", "xml", "pb", "protobuf", "csv", "tsv", "txt")
private val nativeSuffixes = LyricsFormat.entries.mapTo(HashSet()) { it.extension } +
    setOf("lrcutf8", "alrc", "elrc", "eslrc", "ttml2", "dfxp", "itt", "webvtt", "bcc", "kleproj", "emk")

/**
 * Find a lyric member in a selected archive, never install or extract members to a filesystem.
 * RPM v4 payload layout: https://rpm.org/docs/latest/manual/format_v4.html
 * Debian binary layout: https://manpages.debian.org/deb.5
 * An APK is read solely as a bounded ZIP; no manifests, DEX or signing data are executed.
 */
fun decodeExtendedLyricArchive(file: File, name: String, checkActive: () -> Unit = {}): String? {
    if (file.length() !in 1..MAX_LYRIC_CONTAINER_BYTES) return null
    val extension = name.substringAfterLast('.', "").lowercase()
    val target = ArchiveLyrics(name, checkActive)
    return try {
        val success = when (extension) {
            "tar" -> file.inputStream().buffered().use { scanLyricTar(it, target) }
            "bz2", "xz", "zst" -> file.inputStream().buffered().use { input ->
                val unpacked = openLyricCompression(input, extension) ?: return null
                unpacked.use {
                    val base = name.substringBeforeLast('.')
                    val content = it.buffered()
                    val head = content.snapshot(512)
                    if (base.endsWith(".tar", true) || lyricTarMagic(head)) scanLyricTar(content, target)
                    else {
                        val bytes = memberBytes(content, MemberBytes, checkActive) ?: return null
                        val suffix = base.substringAfterLast('.', "").lowercase()
                        val text = decodeLyricFile(bytes, base.takeIf { suffix in nativeSuffixes || suffix in structuredSuffixes })
                        return text?.takeIf(::validArchiveLyric)
                    }
                }
            }
            "deb" -> file.inputStream().buffered().use { scanLyricDeb(it, target) }
            "rpm" -> file.inputStream().buffered().use { scanLyricRpm(it, target) }
            "apk" -> scanLyricApk(file, target)
            "7z" -> scanLyric7z(file, target)
            "cab" -> scanCabinetLyricMembers(file, checkActive, target::isCandidate, target::offer)
            "rar" -> scanStoredRarLyricMembers(file, checkActive, target::offer)
            else -> false
        }
        if (success) target.result() else null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        // Commons TAR recursively reads chains of PAX metadata. Reject excessive nesting.
        null
    } catch (_: LinkageError) {
        // Optional native zstd may not be bundled for every ABI.
        null
    }
}

private fun validArchiveLyric(text: String) =
    text.isNotBlank() && '\u0000' !in text && text.encodeToByteArray().size <= 1_048_576 && canSaveLyrics(text)

private class ArchiveLyrics(private val packageName: String, val check: () -> Unit) {
    private data class Candidate(val path: String, val score: Int, val bytes: ByteArray)
    private val candidates = ArrayList<Candidate>()
    private val seen = HashSet<String>()
    private val duplicated = HashSet<String>()
    private var used = 0
    fun isCandidate(path: String, size: Long): Boolean = size in 1L..MemberBytes.toLong() &&
        extendedMemberScore(path.removePrefix("./"), packageName) >= 0
    fun offer(path: String, size: Long, read: () -> ByteArray?) {
        check()
        val cleaned = path.removePrefix("./")
        val rank = extendedMemberScore(cleaned, packageName)
        if (rank < 0) return
        if (!seen.add(cleaned)) { duplicated += cleaned; return }
        if (size !in 1L..MemberBytes.toLong()) return
        if (candidates.size >= 32 || used > CandidateBytes - size) return
        val data = read()?.takeIf { it.size.toLong() == size } ?: return
        used += data.size
        candidates += Candidate(cleaned, rank, data)
    }
    fun result(): String? {
        for (received in candidates.sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.path })) {
            check()
            if (received.path in duplicated) continue
            val leaf = received.path.substringAfterLast('/')
            val decoded = decodeLyricFile(received.bytes, leaf)
            if (decoded != null && validArchiveLyric(decoded)) return decoded
        }
        return null
    }
}

private fun extendedMemberScore(path: String, packageName: String): Int {
    if (path.length !in 1..2048 || path.any { it < ' ' || it == '\\' }) return -1
    val parts = path.split('/')
    if (parts.any { it.isEmpty() || it.startsWith('.') || ':' in it || it == "__MACOSX" }) return -1
    val leaf = parts.last()
    val suffix = leaf.substringAfterLast('.', "").lowercase()
    val stem = leaf.substringBeforeLast('.')
    val isLyricName = lyricName.matches(stem) || parts.dropLast(1).any(lyricName::matches)
    val sameSong = stem.equals(packageName.substringBeforeLast('.').substringBeforeLast(".tar"), true)
    val native = suffix in nativeSuffixes && suffix !in structuredSuffixes
    if (!native && (!(isLyricName || sameSong) || suffix !in structuredSuffixes)) return -1
    return (if (native) 40 else 10) + (if (isLyricName) 65 else 0) + (if (sameSong) 25 else 0)
}

private fun scanLyricTar(input: InputStream, target: ArchiveLyrics): Boolean {
    val tar = TarArchiveInputStream(ArchiveWorkLimit(input, target.check))
    repeat(MemberCount) {
        target.check()
        val entry = tar.nextEntry ?: return true
        if (entry.isFile && !entry.isLink && !entry.isSymbolicLink && !entry.isSparse && tar.canReadEntryData(entry)) {
            target.offer(entry.name, entry.size) { memberBytes(tar, entry.size.toInt(), target.check) }
        }
    }
    // The capped sequential stream is owned by the caller.
    return false
}

private fun scanLyricDeb(input: InputStream, target: ArchiveLyrics): Boolean {
    val outer = ArArchiveInputStream(input)
    val tag = outer.nextEntry ?: return false
    if (tag.name != "debian-binary" || tag.length != 4L || !outer.readNBytes(4).contentEquals("2.0\n".toByteArray())) return false
    repeat(24) {
        target.check()
        val entry = outer.nextEntry ?: return false
        val name = entry.name
        if (name == "data.tar") return scanLyricTar(outer, target)
        if (!name.startsWith("data.tar.")) return@repeat
        val codec = name.removePrefix("data.tar.")
        val payload = openLyricCompression(NonClosingArchiveStream(outer).buffered(), codec) ?: return false
        return payload.use { scanLyricTar(it, target) }
    }
    return false
}

private fun scanLyricRpm(input: InputStream, target: ArchiveLyrics): Boolean {
    val lead = input.readNBytes(96)
    if (lead.size != 96 || !lead.startsWithBytes(0xED, 0xAB, 0xEE, 0xDB) || lead[4].toInt() !in 3..4) return false
    val signature = rpmSection(input, target.check) ?: return false
    if (!skipArchiveBytes(input, ((8 - signature % 8) % 8).toLong(), target.check)) return false
    rpmSection(input, target.check) ?: return false
    val body = input.buffered()
    val head = body.snapshot(6)
    val codec = when {
        head.startsWithBytes(0x1F, 0x8B) -> "gz"
        head.startsWithBytes(0x42, 0x5A, 0x68) -> "bz2"
        head.startsWithBytes(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> "xz"
        head.startsWithBytes(0x28, 0xB5, 0x2F, 0xFD) -> "zst"
        head.startsWithBytes(0x30, 0x37, 0x30, 0x37, 0x30) -> ""
        else -> return false
    }
    val payload = if (codec.isEmpty()) body else openLyricCompression(body, codec) ?: return false
    return payload.use {
        val cpio = CpioArchiveInputStream(ArchiveWorkLimit(it, target.check))
        repeat(MemberCount) {
            target.check()
            val entry = cpio.nextEntry ?: return true
            // Hard links or symlinks must never be resolved through the package or outside it.
            if (entry.isRegularFile && entry.numberOfLinks <= 1) {
                target.offer(entry.name, entry.size) { memberBytes(cpio, entry.size.toInt(), target.check) }
            }
        }
        false
    }
}

private fun rpmSection(input: InputStream, check: () -> Unit): Int? {
    val header = input.readNBytes(16)
    if (header.size != 16 || !header.startsWithBytes(0x8E, 0xAD, 0xE8, 0x01)) return null
    fun count(offset: Int): Long = (offset until offset + 4).fold(0L) { n, i -> n * 256 + (header[i].toInt() and 255) }
    val indices = count(8)
    val store = count(12)
    if (indices > 65_536 || store > 8 * 1024 * 1024L) return null
    val skip = indices * 16 + store
    return (16 + skip.toInt()).takeIf { skipArchiveBytes(input, skip, check) }
}

private fun scanLyricApk(file: File, target: ArchiveLyrics): Boolean {
    if (!boundedApkDirectory(file)) return false
    ZipFile.builder().setFile(file).get().use { zip ->
        val entries = zip.entries
        var count = 0
        var manifest = false
        while (entries.hasMoreElements()) {
            target.check()
            if (++count > MemberCount) return false
            val entry = entries.nextElement()
            if (entry.name == "AndroidManifest.xml" && !entry.isDirectory && !entry.isUnixSymlink) manifest = true
            val kind = entry.unixMode and 0xF000
            if (entry.isDirectory || entry.isUnixSymlink || kind != 0 && kind != 0x8000 ||
                entry.generalPurposeBit.usesEncryption() || !zip.canReadEntryData(entry)
            ) continue
            target.offer(entry.name, entry.size) {
                zip.getInputStream(entry).use { stream ->
                    memberBytes(stream, entry.size.toInt(), target.check)
                        ?.takeIf { CRC32().apply { update(it) }.value == entry.crc }
                }
            }
        }
        return manifest
    }
}

private fun boundedApkDirectory(file: File): Boolean = RandomAccessFile(file, "r").use { input ->
    val length = input.length()
    val bytes = ByteArray(minOf(length, 65_557L).toInt())
    if (bytes.size < 22) return@use false
    input.seek(length - bytes.size)
    input.readFully(bytes)
    for (p in bytes.size - 22 downTo 0) {
        if (bytes[p] != 80.toByte() || bytes[p + 1] != 75.toByte() || bytes[p + 2] != 5.toByte() || bytes[p + 3] != 6.toByte()) continue
        fun u16(off: Int): Int = (bytes[p + off].toInt() and 255) or ((bytes[p + off + 1].toInt() and 255) shl 8)
        if (p + 22 + u16(20) != bytes.size) continue
        val count = u16(10)
        val size = u16(12).toLong() or (u16(14).toLong() shl 16)
        val offset = u16(16).toLong() or (u16(18).toLong() shl 16)
        return@use u16(4) == 0 && u16(6) == 0 && u16(8) == count && count in 1..MemberCount &&
            size in count * 46L..(4L * 1024 * 1024) && offset + size == length - bytes.size + p
    }
    false
}

private fun scanLyric7z(file: File, target: ArchiveLyrics): Boolean {
    // Cap packed metadata before library allocation, and cap complete unpack work for solid folders.
    if (!bounded7zHeader(file)) return false
    SevenZFile.builder().setFile(file).setMaxMemoryLimitKiB(32 * 1024).get().use { archive ->
        var count = 0
        var work = 0L
        for (entry in archive.entries) {
            if (++count > MemberCount || entry.size < 0 || entry.size > ArchiveWorkBytes - work) return false
            work += entry.size
        }
        repeat(count + 1) {
            target.check()
            val entry = archive.nextEntry ?: return true
            val attributes = if (entry.hasWindowsAttributes) entry.windowsAttributes else 0
            val mode = attributes ushr 16 and 0xF000
            if (!entry.isDirectory && !entry.isAntiItem && mode != 0xA000 && attributes and 0x400 == 0) {
                target.offer(entry.name, entry.size) {
                    memberBytes(archive.getInputStream(entry), entry.size.toInt(), target.check)
                }
            }
        }
    }
    return false
}

private fun bounded7zHeader(file: File): Boolean = RandomAccessFile(file, "r").use { input ->
    if (input.length() < 32) return@use false
    val header = ByteArray(32).also(input::readFully)
    if (!header.startsWithBytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return@use false
    fun u64(off: Int) = (7 downTo 0).fold(0L) { n, i -> (n shl 8) or (header[off + i].toLong() and 255) }
    val offset = u64(12)
    val size = u64(20)
    offset >= 0 && offset <= input.length() - 32 && size in 1L..minOf(2L * 1024 * 1024, input.length() - 32 - offset)
}

private fun openLyricCompression(input: InputStream, extension: String): InputStream? {
    val stream = if (input.markSupported()) input else input.buffered()
    val head = stream.snapshot(6)
    return when (extension) {
        "gz" -> if (head.startsWithBytes(0x1F, 0x8B)) GZIPInputStream(stream) else null
        "bz2" -> if (head.startsWithBytes(0x42, 0x5A, 0x68)) BZip2CompressorInputStream(stream, false) else null
        "xz" -> if (head.startsWithBytes(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) XZInputStream(stream, 32 * 1024) else null
        "zst" -> if (head.startsWithBytes(0x28, 0xB5, 0x2F, 0xFD)) ZstdInputStreamNoFinalizer(stream).setLongMax(23) else null
        else -> null
    }
}

private fun memberBytes(input: InputStream, limit: Int, check: () -> Unit): ByteArray? {
    val out = ByteArrayOutputStream(minOf(8192, limit))
    val buffer = ByteArray(8192)
    while (true) {
        check()
        val n = input.read(buffer, 0, minOf(buffer.size, limit + 1 - out.size()))
        if (n < 0) return out.toByteArray()
        if (n == 0 || n > limit - out.size()) return null
        out.write(buffer, 0, n)
    }
}

private fun skipArchiveBytes(input: InputStream, count: Long, check: () -> Unit): Boolean {
    val buffer = ByteArray(8192)
    var remaining = count
    while (remaining > 0) {
        check()
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (n <= 0) return false
        remaining -= n
    }
    return true
}

private fun InputStream.snapshot(size: Int): ByteArray {
    mark(size)
    val bytes = readNBytes(size)
    reset()
    return bytes
}

private fun ByteArray.startsWithBytes(vararg marker: Int): Boolean =
    size >= marker.size && marker.indices.all { (this[it].toInt() and 255) == marker[it] }

private fun lyricTarMagic(bytes: ByteArray): Boolean =
    bytes.size >= 512 && bytes.copyOfRange(257, 262).contentEquals("ustar".toByteArray())

private class NonClosingArchiveStream(input: InputStream) : FilterInputStream(input) {
    override fun close() = Unit
}

private class ArchiveWorkLimit(input: InputStream, private val check: () -> Unit) : FilterInputStream(input) {
    private var budget = ArchiveWorkBytes.toLong()
    override fun read(): Int {
        check()
        if (budget <= 0) throw IOException("Archive budget")
        val value = super.read()
        if (value >= 0) budget--
        return value
    }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        check()
        if (budget <= 0) throw IOException("Archive budget")
        val value = super.read(bytes, offset, minOf(length.toLong(), budget).toInt())
        if (value > 0) budget -= value
        return value
    }
    override fun skip(count: Long): Long {
        check()
        if (count <= 0) return 0
        if (budget <= 0) throw IOException("Archive budget")
        return super.skip(minOf(count, budget)).also { budget -= it }
    }
}
