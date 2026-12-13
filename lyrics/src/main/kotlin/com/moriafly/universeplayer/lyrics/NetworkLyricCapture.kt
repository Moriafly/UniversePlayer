package com.moriafly.universeplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.GZIPInputStream

private const val CAPTURE_BYTES = 16 * 1024 * 1024
private const val CAPTURE_PACKETS = 65_536
private const val CAPTURE_STREAMS = 24
private const val CAPTURE_COPY = 4 * 1024 * 1024
private const val HTTP_BYTES = 1_048_576
private const val HTTP_HEADER = 32_768

/** Inspect only the already saved capture chosen by the user; never opens a socket or replays a request. */
fun decodeNetworkLyricFile(file: File, extension: String, checkActive: () -> Unit = {}): String? {
    val limit = if (extension.trimStart('.').equals("har", true)) MAX_HAR_LYRIC_BYTES else CAPTURE_BYTES.toLong()
    if (file.length() !in 1L..limit) return null
    return try {
        when (extension.trimStart('.').lowercase()) {
            "har" -> onlyDistinctLyric(readHarLyricBodies(file))
            "pcap", "pcapng" -> {
                val bytes = file.inputStream().buffered().use { it.readNBytes(CAPTURE_BYTES + 1) }
                if (bytes.size > CAPTURE_BYTES) return null
                readCapturedHttpLyrics(bytes, extension.trimStart('.').lowercase(), checkActive)
            }
            else -> null
        }
    } catch (_: IOException) {
        null
    } catch (_: BadLyricCapture) {
        null
    }
}

private fun onlyDistinctLyric(values: List<String>): String? = values.map(String::trim)
    .filter { it.isNotBlank() && '\u0000' !in it && it.encodeToByteArray().size <= HTTP_BYTES }
    .distinct().singleOrNull()

private class BadLyricCapture : RuntimeException()
private fun validCapture(test: Boolean) { if (!test) throw BadLyricCapture() }
private fun ByteArray.captureByte(at: Int) = this[at].toInt() and 255
private fun ByteArray.n16(at: Int, le: Boolean = false) =
    if (le) (captureByte(at + 1) shl 8) or captureByte(at) else (captureByte(at) shl 8) or captureByte(at + 1)
private fun ByteArray.n32(at: Int, le: Boolean = false): Long {
    val a = n16(at, le).toLong()
    val b = n16(at + 2, le).toLong()
    return if (le) (b shl 16) or a else (a shl 16) or b
}
private fun ByteArray.textAt(at: Int, end: Int, token: String): Boolean =
    token.length <= end - at && token.indices.all { captureByte(at + it) == token[it].code }

private data class Flow(val source: String, val destination: String, val fromPort: Int, val toPort: Int)
private data class TcpRun(val flow: Flow, val sequence: Long, val start: Int, val end: Int)
private data class Segment(val sequence: Long, val bytes: ByteArray)
private data class ResponseStream(val first: Long, val segments: MutableList<Segment> = mutableListOf())

internal fun readCapturedHttpLyrics(bytes: ByteArray, type: String, check: () -> Unit = {}): String? {
    if (bytes.size !in 24..CAPTURE_BYTES) return null
    return try {
        val streams = linkedMapOf<Flow, ResponseStream>()
        fun visit(action: (TcpRun) -> Unit) {
            val packet: (Int, Int, Int) -> Unit = { at, end, link ->
                check()
                bytes.readTcp(at, end, link)?.let(action)
            }
            when (type) {
                "pcap" -> bytes.packetsPcap(packet)
                "pcapng" -> bytes.packetsNg(packet)
                else -> validCapture(false)
            }
        }
        // Only select directions that actually start a clear-text HTTP response. Requests,
        // TLS, DNS, handshake data, and unrelated payload bytes are not retained.
        visit { run ->
            if (bytes.textAt(run.start, run.end, "HTTP/1.1 ") || bytes.textAt(run.start, run.end, "HTTP/1.0 ")) {
                if (!streams.containsKey(run.flow)) {
                    validCapture(streams.size < CAPTURE_STREAMS)
                    streams[run.flow] = ResponseStream(run.sequence)
                }
            }
        }
        if (streams.isEmpty()) return null
        var copied = 0
        visit { run ->
            val stream = streams[run.flow] ?: return@visit
            val relative = (run.sequence - stream.first).toInt()
            if (relative < 0 || relative >= HTTP_BYTES + HTTP_HEADER) return@visit
            val size = minOf(run.end - run.start, HTTP_BYTES + HTTP_HEADER - relative)
            validCapture(size <= CAPTURE_COPY - copied && stream.segments.size < 4096)
            copied += size
            stream.segments += Segment(relative.toLong(), bytes.copyOfRange(run.start, run.start + size))
        }
        onlyDistinctLyric(streams.values.flatMap { readHttpBodies(reassemble(it.segments)) })
    } catch (_: BadLyricCapture) {
        null
    }
}

private fun ByteArray.packetsPcap(packet: (Int, Int, Int) -> Unit) {
    val magic = n32(0)
    val le = magic == 0xd4c3b2a1L || magic == 0x4d3cb2a1L
    validCapture(le || magic == 0xa1b2c3d4L || magic == 0xa1b23c4dL)
    validCapture(n16(4, le) == 2 && n16(6, le) == 4)
    val link = (n32(20, le) and 0xffff).toInt()
    val snap = n32(16, le)
    var at = 24
    var count = 0
    while (at < size) {
        validCapture(++count <= CAPTURE_PACKETS && at <= size - 16)
        val captured = n32(at + 8, le)
        val original = n32(at + 12, le)
        at += 16
        validCapture(captured <= size - at && captured <= snap && captured <= original)
        val end = at + captured.toInt()
        if (captured == original) packet(at, end, link)
        at = end
    }
}

private fun ByteArray.packetsNg(packet: (Int, Int, Int) -> Unit) {
    val interfaces = ArrayList<Pair<Int, Long>>()
    var le = true
    var section = false
    var at = 0
    var count = 0
    while (at < size) {
        validCapture(++count <= CAPTURE_PACKETS && at <= size - 12)
        val shb = n32(at) == 0x0a0d0d0aL
        if (shb) {
            val order = n32(at + 8)
            validCapture(order == 0x1a2b3c4dL || order == 0x4d3c2b1aL)
            le = order == 0x4d3c2b1aL
        }
        val length = n32(at + 4, le)
        validCapture(length in 12L..(size - at).toLong() && length % 4 == 0L)
        val end = at + length.toInt()
        validCapture(n32(end - 4, le) == length)
        when {
            shb -> {
                validCapture(length >= 28L && n16(at + 12, le) == 1)
                section = true
                interfaces.clear()
            }
            !section -> validCapture(false)
            n32(at, le) == 1L -> {
                validCapture(length >= 20L && interfaces.size < 128)
                interfaces += n16(at + 8, le) to n32(at + 12, le)
            }
            n32(at, le) == 6L -> {
                validCapture(length >= 32L)
                val id = n32(at + 8, le)
                validCapture(id < interfaces.size)
                val (link, snap) = interfaces[id.toInt()]
                val captured = n32(at + 20, le)
                val original = n32(at + 24, le)
                validCapture(captured <= length - 32 && captured <= original && (snap == 0L || captured <= snap))
                if (captured == original) packet(at + 28, at + 28 + captured.toInt(), link)
            }
            n32(at, le) == 3L -> {
                validCapture(length >= 16L && interfaces.isNotEmpty())
                val (link, snap) = interfaces[0]
                val original = n32(at + 8, le)
                if (original <= length - 16 && (snap == 0L || original <= snap)) {
                    packet(at + 12, at + 12 + original.toInt(), link)
                }
            }
        }
        at = end
    }
}

private fun ByteArray.readTcp(start: Int, end: Int, link: Int): TcpRun? {
    if (start >= end) return null
    var at = start
    var family = 0
    when (link) {
        1 -> {
            if (end - at < 14) return null
            family = n16(at + 12)
            at += 14
            repeat(2) {
                if (family == 0x8100 || family == 0x88a8) {
                    if (end - at < 4) return null
                    family = n16(at + 2)
                    at += 4
                }
            }
        }
        113 -> {
            if (end - at < 16) return null
            family = n16(at + 14)
            at += 16
        }
        101, 228, 229 -> family = if (captureByte(at) ushr 4 == 4) 0x0800 else 0x86dd
        else -> return null
    }
    val tcp: Int
    val limit: Int
    val source: Int
    val n: Int
    when (family) {
        0x0800 -> {
            if (end - at < 20 || captureByte(at) ushr 4 != 4 || captureByte(at + 9) != 6 || n16(at + 6) and 0x3fff != 0) return null
            val header = (captureByte(at) and 15) * 4
            val length = n16(at + 2)
            if (header < 20 || length < header + 20 || length > end - at) return null
            tcp = at + header
            limit = at + length
            source = at + 12
            n = 4
        }
        0x86dd -> {
            if (end - at < 60 || captureByte(at) ushr 4 != 6 || captureByte(at + 6) != 6) return null
            val length = n16(at + 4)
            if (length !in 20..(end - at - 40)) return null
            tcp = at + 40
            limit = tcp + length
            source = at + 8
            n = 16
        }
        else -> return null
    }
    val header = (captureByte(tcp + 12) ushr 4) * 4
    if (header < 20 || tcp + header >= limit) return null
    // Use the endpoint bytes internally as key material, never expose addresses or ports.
    val from = String(this, source, n, Charsets.ISO_8859_1)
    val to = String(this, source + n, n, Charsets.ISO_8859_1)
    return TcpRun(Flow(from, to, n16(tcp), n16(tcp + 2)), n32(tcp + 4), tcp + header, limit)
}

private fun reassemble(parts: List<Segment>): ByteArray {
    val output = ByteArray(HTTP_BYTES + HTTP_HEADER)
    var used = 0
    for (part in parts.sortedBy(Segment::sequence)) {
        val position = part.sequence.toInt()
        if (position > used) break // Do not guess missing bytes.
        val overlap = minOf(used - position, part.bytes.size)
        for (i in 0 until overlap) if (output[position + i] != part.bytes[i]) return byteArrayOf()
        if (position + part.bytes.size > used) {
            part.bytes.copyInto(output, used, overlap)
            used = position + part.bytes.size
        }
    }
    return output.copyOf(used)
}

private fun ByteArray.crlf(start: Int, max: Int): Int {
    for (i in start until minOf(max, size - 1)) if (captureByte(i) == 13 && captureByte(i + 1) == 10) return i
    return -1
}

private fun readHttpBodies(bytes: ByteArray): List<String> {
    val sources = mutableListOf<String>()
    var at = 0
    repeat(24) {
        val rowEnd = bytes.crlf(at, at + 512)
        if (rowEnd < 0) return sources
        if (!bytes.textAt(at, rowEnd, "HTTP/1.1 ") && !bytes.textAt(at, rowEnd, "HTTP/1.0 ")) return sources
        if (rowEnd - at < 12) return sources
        val success = bytes.captureByte(at + 9) == '2'.code
        var pos = rowEnd + 2
        val wanted = setOf("content-type", "transfer-encoding", "content-encoding", "content-length")
        val headers = mutableMapOf<String, String>()
        while (true) {
            val end = bytes.crlf(pos, at + HTTP_HEADER)
            if (end < 0) return sources
            if (end == pos) { pos += 2; break }
            val row = String(bytes, pos, end - pos, Charsets.ISO_8859_1)
            val separator = row.indexOf(':')
            if (separator <= 0 || row[0].isWhitespace()) return sources
            val key = row.substring(0, separator).lowercase()
            if (key in wanted && headers.put(key, row.substring(separator + 1).trim()) != null) return sources
            pos = end + 2
        }
        val encoding = headers["transfer-encoding"]?.lowercase()
        val frame = if (encoding == "chunked" && "content-length" !in headers) {
            readChunks(bytes, pos) ?: return sources
        } else if (encoding == null) {
            val count = headers["content-length"]?.toIntOrNull() ?: return sources
            if (count !in 0..minOf(HTTP_BYTES, bytes.size - pos)) return sources
            bytes.copyOfRange(pos, pos + count) to (pos + count)
        } else return sources
        at = frame.second
        if (success) {
            val data = when (headers["content-encoding"]?.lowercase()) {
                null, "identity" -> frame.first
                "gzip" -> try {
                    GZIPInputStream(ByteArrayInputStream(frame.first)).use { it.readNBytes(HTTP_BYTES + 1) }
                } catch (_: IOException) { null }
                else -> null
            }
            if (data != null && data.size <= HTTP_BYTES) {
                readHttpLyricBody(data, headers["content-type"])?.let(sources::add)
            }
        }
    }
    return sources
}

private fun readChunks(bytes: ByteArray, offset: Int): Pair<ByteArray, Int>? {
    var at = offset
    val out = ByteArrayOutputStream()
    repeat(4096) {
        val e = bytes.crlf(at, at + 128)
        if (e < 0) return null
        val header = String(bytes, at, e - at, Charsets.ISO_8859_1).substringBefore(';').trim()
        if (header.isEmpty() || header.length > 8 || header.any { it.digitToIntOrNull(16) == null }) return null
        val n = header.toLong(16)
        at = e + 2
        if (n == 0L) {
            repeat(50) {
                val end = bytes.crlf(at, at + 2048)
                if (end < 0) return null
                if (end == at) return out.toByteArray() to (at + 2)
                at = end + 2
            }
            return null
        }
        if (n > HTTP_BYTES - out.size() || n > bytes.size - at - 2) return null
        out.write(bytes, at, n.toInt())
        at += n.toInt()
        if (bytes.captureByte(at) != 13 || bytes.captureByte(at + 1) != 10) return null
        at += 2
    }
    return null
}

/** Never returns a generic HTML body, request attributes, or arbitrary plain log text. */
internal fun readHttpLyricBody(bytes: ByteArray, contentType: String?): String? {
    if (bytes.size !in 1..HTTP_BYTES) return null
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return null
    val output = when {
        mime == "application/json" || mime.endsWith("+json") -> decodeLyricFile(bytes, "capture.json")
        mime == "application/ttml+xml" || mime == "application/xml" || mime == "text/xml" -> decodeLyricFile(bytes, "capture.xml")
        mime in setOf("text/plain", "text/lrc", "text/vtt", "application/x-subrip", "application/x-lrc") -> {
            val timed = genericLyricText(bytes) ?: return null
            timed.takeIf { canSaveLyrics(it) && lyricsFormat(it) != LyricsFormat.TEXT }
        }
        else -> null
    }
    return output?.takeIf { canSaveLyrics(it) }
}
