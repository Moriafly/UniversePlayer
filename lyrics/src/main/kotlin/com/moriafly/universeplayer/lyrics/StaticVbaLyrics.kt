package com.moriafly.universeplayer.lyrics

// MS-OVBA module records and compressed source only. No VBA execution, P-code, or evaluation.
// https://learn.microsoft.com/openspecs/office_file_formats/ms-ovba/9a7f6068-6bb4-4000-9fab-08a9612736f1
fun readStaticVbaLyrics(bytes: ByteArray): String? = boundedOffice {
    val cfb = ReadOnlyCompoundFile(bytes)
    val dir = inflateVba(cfb.stream("dir", "VBA") ?: return@boundedOffice null, 0, 524_288)
    val sourceModules = cfb.streams("VBA").toSet()
    val offsets = HashMap<String, Int>()
    for (at in 0..dir.size - 20) {
        if (dir.u16(at) != 0x001a) continue
        val record = boundedOffice record@{
            val ansiLength = dir.i32(at + 2)
            if (ansiLength !in 1..64) return@record null
            var pos = dir.endOf(at + 6, ansiLength)
            if (dir.u16(pos) != 0x0032) return@record null
            val nameLength = dir.i32(pos + 2)
            if (nameLength !in 2..126 || nameLength % 2 != 0) return@record null
            val name = String(dir, pos + 6, dir.endOf(pos + 6, nameLength) - (pos + 6), Charsets.UTF_16LE)
            if (name !in sourceModules) return@record null
            pos += 6 + nameLength
            for ((id, maxLength) in listOf(0x001c to 4096, 0x0048 to 8192)) {
                if (dir.u16(pos) != id) return@record null
                val size = dir.i32(pos + 2)
                if (size !in 0..maxLength) return@record null
                pos = dir.endOf(pos + 6, size)
            }
            if (dir.u16(pos) != 0x0031 || dir.i32(pos + 2) != 4) return@record null
            name to dir.i32(pos + 6)
        } ?: continue
        offsets.putIfAbsent(record.first, record.second)
        if (offsets.size > 64) return@boundedOffice null
    }
    val literals = ArrayList<String>()
    var count = 0
    for ((name, offset) in offsets.toSortedMap()) {
        val module = cfb.stream(name, "VBA") ?: continue
        val source = boundedOffice { inflateVba(module, offset, 262_144) } ?: continue
        count += source.size
        if (count > 2_097_152) return@boundedOffice null
        for (line in String(source, OFFICE_ANSI).lineSequence()) {
            if (line.length > 8192) continue
            val literal = (vbaLyricsLiteral.matchEntire(line) ?: vbaLyricsAssignment.matchEntire(line))
                ?.groupValues?.get(1) ?: continue
            literals.add(literal.replace("\"\"", "\""))
            if (literals.size > 256) return@boundedOffice null
        }
    }
    literals.joinToString("\n").trim().takeIf { it.isNotBlank() }
}

// Accept only explicit lyric declarations with a single direct string literal, never general source.
private val vbaLyricsLiteral = Regex(
    """(?i)\s*(?:(?:Public|Private|Friend)\s+)?Const\s+Lyrics?\w*\s*(?:As\s+String\s*)?=\s*"((?:[^"]++|"")*+)"\s*(?:'.*)?""",
)

private val vbaLyricsAssignment = Regex(
    """(?i)\s*(?:Lyrics?|LyricLines?\d+)\s*=\s*"((?:[^"]++|"")*+)"\s*(?:'.*)?""",
)

private fun inflateVba(data: ByteArray, offset: Int, max: Int): ByteArray {
    if (data.u8(offset) != 1) throw InvalidOfficeFile()
    var pos = offset + 1
    val result = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(4096)
    while (pos < data.size) {
        val header = data.u16(pos)
        val next = data.endOf(pos, (header and 0x0fff) + 3)
        if ((header and 0x7000) != 0x3000) throw InvalidOfficeFile()
        pos += 2
        var count = 0
        if (header and 0x8000 == 0) {
            if (next - pos != 4096) throw InvalidOfficeFile()
            data.copyInto(chunk, 0, pos, next)
            count = 4096
            pos = next
        } else {
            while (pos < next) {
                val flags = data.u8(pos++)
                for (bit in 0..7) {
                    if (pos == next) break
                    if (count >= 4096) throw InvalidOfficeFile()
                    if (flags and (1 shl bit) == 0) {
                        chunk[count++] = data[pos++]
                    } else {
                        if (pos + 2 > next || count == 0) throw InvalidOfficeFile()
                        val token = data.u16(pos)
                        pos += 2
                        val width = (32 - Integer.numberOfLeadingZeros(count - 1)).coerceAtLeast(4)
                        val lengthBits = 16 - width
                        val length = (token and ((1 shl lengthBits) - 1)) + 3
                        val distance = (token ushr lengthBits) + 1
                        if (count < distance || count + length > 4096) throw InvalidOfficeFile()
                        repeat(length) {
                            chunk[count] = chunk[count - distance]
                            count++
                        }
                    }
                }
            }
        }
        if (count > max - result.size()) throw InvalidOfficeFile()
        result.write(chunk, 0, count)
    }
    return result.toByteArray()
}
