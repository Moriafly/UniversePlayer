package com.moriafly.universeplayer.lyrics

internal data class MccRate(val nominal: Int, val drop: Boolean) {
    fun millis(frame: Long) = if (drop) frame * 1_001_000L / 30_000 else frame * 1000 / nominal
}

internal fun parseMccRate(source: String): MccRate? = when (
    source.lineSequence().firstOrNull { it.startsWith("Time Code Rate=") }?.substringAfter('=')?.trim()
) {
    "24" -> MccRate(24, false)
    "25" -> MccRate(25, false)
    "30" -> MccRate(30, false)
    "30DF" -> MccRate(30, true)
    "50" -> MccRate(50, false)
    "60" -> MccRate(60, false)
    else -> null
}

private val mccRow = Regex("""^(\d{2}:\d{2}:\d{2}[:;]\d{2})\t([0-9A-Za-z]{12,518})$""")
private val mccAliases = mapOf(
    'P' to listOf(0xfb, 0x80, 0x80),
    'Q' to listOf(0xfc, 0x80, 0x80),
    'R' to listOf(0xfd, 0x80, 0x80),
    'S' to listOf(0x96, 0x69),
    'T' to listOf(0x61, 0x01),
    'U' to listOf(0xe1, 0, 0, 0),
    'Z' to listOf(0),
)
private val hex = "0123456789abcdef"

// MacCaption v1 stores a SMPTE 291M ANC packet per video frame. Extract only valid
// CTA-708 CDP field-1 608 compatibility words; native 708 service blocks are not text here.
internal fun readMccRow(raw: String, rate: MccRate): Pair<Long, List<String>>? {
    val match = mccRow.matchEntire(raw.trim()) ?: return null
    val label = match.groupValues[1]
    if (!rate.drop && label[8] == ';') return null
    val frame = sccTimecode(if (rate.drop) label.replaceRange(8, 9, ";") else label, rate.nominal) ?: return null
    val compressed = match.groupValues[2].uppercase()
    val bytes = ArrayList<Int>(260)
    var i = 0
    while (i < compressed.length) {
        val ch = compressed[i++]
        when {
            ch in 'G'..'O' -> repeat(ch - 'G' + 1) { bytes.addAll(listOf(0xfa, 0, 0)) }
            ch in mccAliases -> bytes.addAll(mccAliases.getValue(ch))
            else -> {
                val hi = ch.digitToIntOrNull(16) ?: return null
                val lo = compressed.getOrNull(i++)?.digitToIntOrNull(16) ?: return null
                bytes.add(hi * 16 + lo)
            }
        }
        if (bytes.size > 259) return null
    }
    if (bytes.size < 15 || bytes[0] != 0x61 || bytes[1] != 0x01 || bytes[3] != 0x96 || bytes[4] != 0x69) return null
    val cdpEnd = 3 + bytes[2]
    if (bytes[5] != bytes[2] || bytes.size !in cdpEnd..cdpEnd + 1 ||
        bytes.subList(3, cdpEnd).sum() and 255 != 0) return null
    val flags = bytes[7]
    if (flags and 0x40 == 0) return null
    val ccAt = if (flags and 0x80 != 0) 15 else 10
    if (ccAt + 2 > cdpEnd - 4 || bytes[ccAt] != 0x72 || bytes[ccAt + 1] and 0xe0 != 0xe0 ||
        bytes[cdpEnd - 4] != 0x74) return null
    val count = bytes[ccAt + 1] and 0x1f
    val start = ccAt + 2
    if (start + count * 3 > cdpEnd - 4) return null
    val words = buildList {
        for (pos in start until start + count * 3 step 3) {
            if (bytes[pos] != 0xfc) continue // cc_valid=1, cc_type=0, reserved marker bits=11111
            val a = bytes[pos + 1]
            val b = bytes[pos + 2]
            if (a == 0x80 && b == 0x80) continue
            add("${hex[a ushr 4]}${hex[a and 15]}${hex[b ushr 4]}${hex[b and 15]}")
        }
    }
    return frame to words
}
