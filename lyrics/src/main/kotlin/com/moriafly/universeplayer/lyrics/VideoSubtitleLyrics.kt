package com.moriafly.universeplayer.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

private const val MaxRecords = 10_000
private const val MaxBytes = 1024 * 1024
private const val MaxSample = 16_384
private const val MaxTime = 30L * 24 * 60 * 60 * 1000
private val subtitleMarkup = Regex(
    """</?(?:b|i|u|c|v|lang|ruby|rt|font)(?:[. ][^<>]*)?>|<\d{1,4}:\d{2}(?::\d{2})?\.\d{3}>""",
    RegexOption.IGNORE_CASE,
)

/** Decode packet records from the native media importer; no unknown codecs are read as text. */
fun decodeVideoLyricRecords(records: ByteArray): List<LyricLine> {
    if (records.size !in 22..MaxBytes) return emptyList()
    val packet = ByteBuffer.wrap(records)
    val lines = ArrayList<LyricLine>()
    var count = 0
    while (packet.hasRemaining()) {
        if (++count > MaxRecords || packet.remaining() < 21) return emptyList()
        val kind = packet.get().toInt()
        val time = packet.long
        val duration = packet.long
        val size = packet.int
        if (time !in 0..2 * MaxTime || duration !in 0..MaxTime ||
            size !in 1..MaxSample || size > packet.remaining() || kind !in 1..4
        ) return emptyList()
        val payload = ByteArray(size).also { packet.get(it) }
        val text = when (kind) {
            1, 4 -> decodeVideoText(payload)?.let(::stripSubtitleMarkup)
            2 -> decodeVideoText(payload)?.split(',', limit = 9)?.takeIf { it.size == 9 }
                ?.last()?.let(::cleanAssText)
            3 -> decodeMovText(payload)
            else -> null
        }?.trim()
        if (!text.isNullOrEmpty() && '\u0000' !in text) {
            lines += LyricLine(timeMillis = time, text = text, endMillis = (time + duration).takeIf { duration > 0 })
        }
    }
    return lines.sortedBy(LyricLine::timeMillis)
}

private fun stripSubtitleMarkup(text: String): String = text.replace(subtitleMarkup, "")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", "\u00a0").replace("&amp;", "&")

private fun decodeMovText(payload: ByteArray): String? {
    if (payload.size < 2) return null
    val len = (payload[0].toInt() and 255) * 256 + (payload[1].toInt() and 255)
    if (len == 0 || len > payload.size - 2) return null
    val text = payload.copyOfRange(2, 2 + len)
    return decodeVideoText(text, allowUtf16 = true)
}

private fun decodeVideoText(bytes: ByteArray, allowUtf16: Boolean = false): String? = try {
    val charset = if (allowUtf16 && bytes.size >= 2 &&
        ((bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) ||
            (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte()))
    ) Charsets.UTF_16 else Charsets.UTF_8
    charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
} catch (_: CharacterCodingException) {
    null
}

fun decodeVideoLyricSource(records: ByteArray): String? {
    if (records.size in 22..(21 + MaxSample) && records[0] == 5.toByte()) {
        val tag = ByteBuffer.wrap(records)
        tag.get()
        if (tag.long != 0L || tag.long != 0L || tag.int != tag.remaining()) return null
        val bytes = ByteArray(tag.remaining()).also { tag.get(it) }
        return decodeVideoText(bytes)?.trim()?.takeIf { it.isNotBlank() && '\u0000' !in it }
    }
    if (records.firstOrNull() == 6.toByte() && records.size <= MaxBytes) {
        val packets = ByteBuffer.wrap(records)
        repeat(16) {
            if (packets.remaining() < 21 || packets.get() != 6.toByte() ||
                packets.long != 0L || packets.long != 0L
            ) return null
            val count = packets.int
            if (count !in 1..minOf(MaxSample, packets.remaining())) return null
            val data = ByteArray(count).also { packets.get(it) }
            val tag = readId3LyricPacket(data)
            val lyrics = tag?.synchronized ?: tag?.unsynchronized
            if (!lyrics.isNullOrBlank() && canSaveLyrics(lyrics)) return lyrics
            if (!packets.hasRemaining()) return null
        }
        return null
    }
    return karaokeImportSource(decodeVideoLyricRecords(records))
}


/** DVD subpictures in a local MPEG program stream. Without a disc CLUT, retain their alpha shape in gray. */
fun decodeVideoBitmapLyricCues(records: ByteArray): List<BitmapSubtitleCue> {
    if (records.size !in 30..MaxBytes || records[0] != 7.toByte()) return emptyList()
    val input = ByteBuffer.wrap(records)
    val cues = ArrayList<BitmapSubtitleCue>()
    var pixelBudget = 8_000_000
    var count = 0
    while (input.hasRemaining()) {
        if (++count > 512 || input.remaining() < 21 || input.get() != 7.toByte()) break
        val time = input.long
        val duration = input.long
        val size = input.int
        if (time !in 0..2 * MaxTime || duration !in 0..MaxTime || size !in 9..minOf(65535, input.remaining())) {
            return emptyList()
        }
        val packet = ByteArray(size).also { input.get(it) }
        val cue = readEmbeddedDvdSpu(packet, time, pixelBudget) ?: continue
        pixelBudget -= cue.pixels.size
        cues += cue
        if (pixelBudget <= 0) break
    }
    return cues
}
