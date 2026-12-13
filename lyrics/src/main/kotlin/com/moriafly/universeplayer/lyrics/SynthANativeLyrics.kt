package com.moriafly.universeplayer.lyrics

/** Native DeepVocal/Sharpkey, MUTA and SVIP3 format field projections. */
internal fun decodeSingingSynthANativeLyrics(bytes: ByteArray, extension: String): String? {
    if (bytes.size !in 16..SynthABytes) return null
    return try {
        when (extension) {
            "dv", "sk" -> readDeepVocalLyrics(bytes)
            "mtp" -> readMutaLyricProject(bytes)
            "svip3" -> readXStudioProtobufLyrics(bytes)
            else -> null
        }
    } catch (_: InvalidSynthA) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Format map: https://github.com/SoulMelody/LibreSVIP/blob/main/libresvip/plugins/dv/model.py */
private fun readDeepVocalLyrics(bytes: ByteArray): String? {
    val file = SynthABin(bytes)
    if (file.ascii(8) != "SHARPKEY" || file.u32() !in 3L..5L) return null
    val root = file.block()
    if (file.left != 0) return null
    val features = BooleanArray(8)
    for (i in 1..7) if (root.left >= 4 && root.peekAscii(4) == "ext$i") {
        root.skip(4); features[i] = true
    }
    val clocks = root.block()
    val rawTempos = List(clocks.count(4096)) {
        SynthATempo(clocks.i32().toDouble(), clocks.u32() / 100.0)
    }
    clocks.end()
    val meters = root.block()
    val metrics = List(meters.count(4096)) {
        val bar = meters.i32().takeIf { it in -128..10_000 } ?: badSynthA()
        val num = meters.u32().takeIf { it in 1..64 } ?: badSynthA()
        val den = meters.u32().takeIf { it in setOf(1L, 2L, 4L, 8L, 16L, 32L) } ?: badSynthA()
        bar to (1920.0 * num / den)
    }.sortedBy { it.first }
    meters.end()
    val before = metrics.takeWhile { it.first <= 1 }
    var prefix = 0.0
    for ((i, item) in before.withIndex()) {
        prefix += ((before.getOrNull(i + 1)?.first ?: 1) - item.first) * item.second
    }
    // The file has an explicit lead-in. There is no inferred count-in if no meter record exists.
    val initial = rawTempos.firstOrNull()?.bpm?.takeIf { it in 10.0..2_000.0 } ?: 120.0
    val clock = SynthAClock(rawTempos.mapIndexed { i, tempo ->
        if (i == 0) tempo.copy(position = 0.0) else tempo.copy(position = tempo.position - prefix + (metrics.firstOrNull()?.second ?: 0.0))
    }, 480.0, initial)
    var notesSeen = 0
    val tracks = ArrayList<List<SynthANote>>()
    repeat(root.count(128)) {
        when (root.u32()) {
            0L -> {
                root.skipString(); root.skip(10)
                val segments = root.block()
                repeat(segments.count(256)) {
                    val at = segments.u32().toDouble() - prefix
                    segments.u32() // segment duration
                    segments.skipString(); segments.skipString()
                    val noteBlock = segments.block()
                    val notes = ArrayList<SynthANote>()
                    repeat(noteBlock.count(SynthANotes)) {
                        if (++notesSeen > SynthANotes) badSynthA()
                        val start = noteBlock.i32() + at
                        val length = noteBlock.u32()
                        noteBlock.skip(8) // key and vibrato mode
                        noteBlock.skipString() // phonetic spelling is not lyric text
                        val word = noteBlock.string(1024)
                        noteBlock.skip(1)
                        noteBlock.skipBlock() // vibrato data
                        noteBlock.skipBlock() // optional model parameter data
                        if (features[1]) noteBlock.skip(18)
                        if (features[2]) noteBlock.skip(16)
                        if (features[4]) noteBlock.skip(4)
                        if (features[7]) { noteBlock.skipString(); noteBlock.skip(4) }
                        if (length > 0) clock.note(start, start + length, word)?.let(notes::add)
                    }
                    noteBlock.end()
                    repeat(3) { segments.skipBlock() }
                    for (feature in intArrayOf(3, 5, 6, 7)) if (features[feature]) segments.skipBlock()
                    if (notes.isNotEmpty()) {
                        if (tracks.size >= 256) badSynthA()
                        tracks += notes
                    }
                }
                segments.end()
            }
            1L -> {
                root.skipString(); root.skip(10); root.skipBlock() // do not open audio paths
            }
            else -> badSynthA()
        }
    }
    root.end()
    return synthATimedSource(tracks)
}

/** MUTA 101 framing. Vocal events only, not generic talk track text. */
private fun readMutaLyricProject(bytes: ByteArray): String? {
    val file = SynthABin(bytes)
    if (file.u32() != 101L) return null
    val tempos = List(file.lineCount(4096)) {
        file.line()
        SynthATempo(file.i32().toDouble(), file.u32() / 100.0)
    }
    repeat(file.lineCount(4096)) { file.line(); file.skip(12) } // meters, positions already reference project time
    val clock = SynthAClock(tempos, 480.0)
    val parts = ArrayList<List<SynthANote>>()
    var noteCount = 0
    repeat(file.lineCount(128)) {
        file.line()
        val type = file.u32()
        val segmentCount = file.count(256)
        file.line()
        file.skip(80) // four Int32 controls, twelve UTF-16LE name bytes, fixed 52-byte metadata
        repeat(segmentCount) {
            file.line()
            val origin = file.u32().toDouble()
            file.u32()
            when (type) {
                1L -> {
                    file.skip(520) // 258 UTF-16 code units and speaker ID
                    file.line()
                    file.skipString()
                    file.line()
                    file.skip(8)
                    repeat(file.lineCount(20_000)) {
                        file.line(); file.skip(10); file.skipBlock()
                    }
                }
                2L -> {
                    file.skip(520)
                    val words = ArrayList<SynthANote>()
                    repeat(file.lineCount(SynthANotes)) {
                        if (++noteCount > SynthANotes) badSynthA()
                        file.line()
                        val at = origin + file.i32()
                        val len = file.u32()
                        file.u32() // key
                        val word = file.text(16, Charsets.UTF_16LE).trimEnd('\u0000')
                        file.skip(56) // pronunciation and five position adjustment pairs
                        if (len > 0) clock.note(at, at + len, word)?.let(words::add)
                    }
                    repeat(8) {
                        val count = file.lineCount(100_000)
                        repeat(count) { file.line(); file.skip(8) }
                    }
                    if (words.isNotEmpty()) {
                        if (parts.size >= 256) badSynthA()
                        parts += words
                    }
                }
                3L -> file.skipString() // archive path is metadata, not opened
                else -> badSynthA()
            }
        }
    }
    file.line()
    file.end()
    return synthATimedSource(parts)
}

/** SVIP3 protobuf schema: https://github.com/SoulMelody/LibreSVIP/blob/main/libresvip/plugins/svip3/svip3_pb.py */
private fun readXStudioProtobufLyrics(bytes: ByteArray): String? {
    val project = SynthAProto(bytes)
    val tempos = ArrayList<SynthATempo>()
    val tracks = ArrayList<SynthAProto>()
    project.scan { field, type, value, data ->
        if (type == 2 && data != null && field == 4) {
            if (tempos.size >= 4096) badSynthA()
            var position = 0
            var tempo = 0
            data.scan { f, t, n, _ ->
                if (t == 0) when (f) { 1 -> position = n.toInt(); 2 -> tempo = n.toInt() }
            }
            if (position >= 0 && tempo in 1000..200_000) tempos += SynthATempo(position.toDouble(), tempo / 100.0)
        } else if (type == 2 && data != null && field == 6) {
            if (tracks.size >= 128) badSynthA()
            tracks += data
        }
    }
    if (tracks.isEmpty() || tempos.isEmpty()) return null
    val clock = SynthAClock(tempos, 480.0)
    val segments = ArrayList<List<SynthANote>>()
    var seen = 0
    for (any in tracks) {
        var name: String? = null
        var track: SynthAProto? = null
        any.scan { field, type, _, data ->
            if (type == 2 && data != null) when (field) {
                1 -> name = data.string(160)
                2 -> track = data
            }
        }
        val isSinging = name == "type.googleapis.com/xstudio.proto.SingingTrack" ||
            name == "type.googleapis.com/xstudio.proto.Svip3SingingTrack"
        if (!isSinging) continue
        val patterns = ArrayList<SynthAProto>()
        track?.scan { field, type, _, data ->
            if (field == 8 && type == 2 && data != null) {
                if (patterns.size >= 256) badSynthA()
                patterns += data
            }
        }
        for (pattern in patterns) {
            var origin = 0
            var realDuration = 0
            var lower = 0
            var visibleDuration = 0
            var muted = false
            val notes = ArrayList<SynthAProto>()
            pattern.scan { field, type, value, data ->
                if (type == 0) when (field) {
                    3 -> origin = value.toInt()
                    4 -> realDuration = value.toInt()
                    5 -> lower = value.toInt()
                    6 -> visibleDuration = value.toInt()
                    7 -> muted = value != 0L
                } else if (field == 8 && type == 2 && data != null) {
                    if (++seen > SynthANotes) badSynthA()
                    notes += data
                }
            }
            if (muted) continue
            val limit = lower.toLong() + (if (visibleDuration > 0) visibleDuration else realDuration)
            if (limit <= lower || segments.size >= 256) continue
            val segment = ArrayList<SynthANote>()
            for (entry in notes) {
                var at = 0
                var dur = 0
                var lyric: String? = null
                entry.scan { f, t, v, d -> when {
                    f == 1 && t == 0 -> at = v.toInt()
                    f == 2 && t == 0 -> dur = v.toInt()
                    f == 4 && t == 2 -> lyric = d?.string(1024)
                } }
                val text = lyric ?: continue
                val end = at.toLong() + dur
                if (at >= lower && dur > 0 && end <= limit) {
                    clock.note(origin.toDouble() + at, origin.toDouble() + end, text)?.let(segment::add)
                }
            }
            if (segment.isNotEmpty()) segments += segment
        }
    }
    return synthATimedSource(segments)
}

private class InvalidSynthA : RuntimeException()
private fun badSynthA(): Nothing = throw InvalidSynthA()

private class SynthABin(private val source: ByteArray, private var at: Int = 0, private val end: Int = source.size) {
    val left: Int get() = end - at
    fun end() { if (left != 0) badSynthA() }
    fun skip(count: Int) { if (count !in 0..left) badSynthA(); at += count }
    fun peekAscii(n: Int): String {
        if (n !in 0..left) badSynthA()
        return String(source, at, n, Charsets.ISO_8859_1)
    }
    fun ascii(n: Int): String = peekAscii(n).also { skip(n) }
    fun u32(): Long {
        if (left < 4) badSynthA()
        return (0..3).fold(0L) { value, shift -> value or ((source[at++].toLong() and 255) shl (shift * 8)) }
    }
    fun i32() = u32().toInt()
    fun count(max: Int) = u32().takeIf { it in 0L..max.toLong() }?.toInt() ?: badSynthA()
    fun line() { if (left < 1 || source[at++].toInt() != 10) badSynthA() }
    fun lineCount(max: Int): Int { line(); return count(max) }
    fun block(): SynthABin {
        val n = count(left - 4)
        if (n > left) badSynthA()
        return SynthABin(source, at, at + n).also { skip(n) }
    }
    fun skipBlock() { val n = count(left - 4); skip(n) }
    fun skipString() = skipBlock()
    fun string(max: Int) = text(count(minOf(max, left - 4)), Charsets.UTF_8)
    fun text(n: Int, charset: java.nio.charset.Charset): String {
        if (n !in 0..left) badSynthA()
        return (synthAStrictText(source.copyOfRange(at, at + n), charset) ?: badSynthA()).also { skip(n) }
    }
}

private class SynthAProto(private val b: ByteArray, private val start: Int = 0, private val end: Int = b.size) {
    fun string(max: Int): String? =
        if (end - start > max) null else synthAStrictText(b.copyOfRange(start, end), Charsets.UTF_8)

    fun scan(consume: (Int, Int, Long, SynthAProto?) -> Unit) {
        var pos = start
        var fields = 0
        fun read(): Long {
            var result = 0L
            for (i in 0..9) {
                if (pos >= end) badSynthA()
                val octet = b[pos++].toInt() and 255
                if (i == 9 && octet > 1) badSynthA()
                result = result or ((octet.toLong() and 127) shl (i * 7))
                if (octet and 128 == 0) return result
            }
            badSynthA()
        }
        fun skip(count: Int) {
            if (count !in 0..end - pos) badSynthA()
            pos += count
        }
        while (pos < end) {
            if (++fields > 150_000) badSynthA()
            val key = read()
            if (key < 8 || key ushr 3 > 0x1fffffffL) badSynthA()
            val field = (key ushr 3).toInt()
            val type = (key and 7).toInt()
            when (type) {
                0 -> consume(field, type, read(), null)
                1 -> skip(8)
                2 -> {
                    val size = read().takeIf { it in 0L..(end - pos).toLong() }?.toInt() ?: badSynthA()
                    val view = SynthAProto(b, pos, pos + size)
                    skip(size)
                    consume(field, type, 0, view)
                }
                5 -> skip(4)
                else -> badSynthA()
            }
        }
    }
}
