package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException

private const val MAX_LYRIC_BYTES = 1_048_576
const val MAX_RASTER_LYRIC_DESIGN_BYTES = 48 * 1024 * 1024
const val MAX_MODEL_LYRIC_BYTES = 16 * 1024 * 1024
private val legacyChineseLyrics = setOf("ksc", "trc", "qrc", "lrc", "lrcx")

internal val singingSynthJsonFiles = setOf("ds", "dspx", "nn", "s5p", "svp", "ppsf")
internal val singingSynthNativeFiles = setOf("dv", "sk", "mtp", "svip3")
internal val singingSynthBFiles = setOf("tlp", "tlpx", "ust", "ustx", "ufdata", "tssln", "tsmsln", "tssprj", "vog", "vfp", "vsq", "vsqx", "vpr", "vprx")

/** Convert a local lyric file into the source text used by the editor and player. */
fun decodeLyricFile(bytes: ByteArray, fileName: String? = null): String? {
    val extension = fileName?.substringAfterLast('.', "")?.lowercase()
    when (extension) {
        in singingSynthJsonFiles -> return decodeSingingSynthALyrics(bytes, requireNotNull(extension))?.takeIf(::validLyricSource)
        in singingSynthNativeFiles -> return decodeSingingSynthANativeLyrics(bytes, requireNotNull(extension))?.takeIf(::validLyricSource)
        in singingSynthBFiles -> return decodeSingingSynthBLyrics(bytes, requireNotNull(extension))?.takeIf(::validLyricSource)
        "mus" -> return decodeNativeFinaleMusLyrics(bytes)?.takeIf(::validLyricSource)
        "nep" -> return decodeNEditorProjectLyrics(bytes)?.takeIf(::validLyricSource)
        "vcp" -> return decodeCantorVcpLyrics(bytes)?.takeIf(::validLyricSource)
        "gtp" -> return decodeNativeGtpLyrics(bytes)?.takeIf(::validLyricSource)
        "gp3" -> return decodeGuitarPro3Lyrics(bytes)?.takeIf(::validLyricSource)
        "gj" -> return decodeGjgjLyrics(bytes)?.takeIf(::validLyricSource)
        "svip" -> return decodeXStudioNrbfLyrics(bytes)?.takeIf(::validLyricSource)
        "ps_project" -> return decodePocketSingerLyrics(bytes)?.takeIf(::validLyricSource)
        "msq" -> return bytes.takeIf { it.size in 1..MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let { strictDecode(it, Charsets.UTF_8) }?.removePrefix("\uFEFF")
            ?.let(::decodeMikotoSequenceLyrics)?.takeIf(::validLyricSource)
    }
    val compoundLyricsfile = fileName?.endsWith(".lyricsfile.yaml", true) == true ||
        fileName?.endsWith(".lyricsfile.yml", true) == true
    if (extension == "gz") {
        return bytes.takeIf { it.size <= MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let { decodeGzipLyricBytes(it, requireNotNull(fileName)) }?.takeIf(::validLyricSource)
    }
    if (extension in setOf("archive", "backup", "bin", "project")) {
        return decodeWrappedLyricBytes(bytes, requireNotNull(fileName))?.takeIf(::validLyricSource)
    }
    if (extension in setOf("vl", "rlf", "qsch", "sxf")) {
        return decodeSpecialLyricProject(bytes, if (extension == "sxf") genericLyricText(bytes) else null, requireNotNull(extension))
            ?.takeIf(::validLyricSource)
    }
    if (extension in recoveryLyricExtensions) {
        return decodeRecoveredLyrics(bytes, requireNotNull(fileName))?.takeIf(::validLyricSource)
    }
    val structured = extension in setOf("json", "yaml", "yml") && !compoundLyricsfile
    when (extension) {
        "zip", "db", "sqlite", "sqlite3" -> return null // use the seekable import route
        "txth", "txtm" -> return bytes.takeIf { it.size <= 1_048_576 }
            ?.let(::genericLyricText)?.let { karaokeImportSource(readAeneasQuotedLyrics(it, extension == "txth")) }
            ?.takeIf(::validLyricSource)
        "txml" -> return bytes.takeIf { it.size <= 1_048_576 }?.let(::genericLyricText)
            ?.let(::decodeWordfastTxmlLyrics)?.takeIf(::validLyricSource)
        "pu" -> return bytes.takeIf { it.size <= 1_048_576 }?.let(::genericLyricText)
            ?.let(::decodePlantUmlLyrics)?.takeIf(::validLyricSource)
        "sml" -> {
            val text = bytes.takeIf { it.size <= 1_048_576 }?.let(::genericLyricText) ?: return null
            if (detectMarkupSubtitleLyrics(text) !in setOf(LyricsFormat.SMIL, LyricsFormat.SMILTEXT)) return null
            return text.takeIf { validLyricSource(it) && canSaveLyrics(it) }
        }
        "emk" -> return decodeExtremeKaraokeLyrics(bytes)?.takeIf(::validLyricSource)
        "bcc" -> return bytes.takeIf { it.size <= 1_048_576 }?.let(::genericLyricText)
            ?.let(::decodeBccLyrics)?.takeIf(::validLyricSource)
        "kleproj" -> return bytes.takeIf { it.size <= MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let(::decodeKleProjectLyrics)?.takeIf(::validLyricSource)
        "kai", "kma" -> return null // use the seekable file and bitmap routes
        "mid", "midi", "kar", "rmi", "rmid" ->
            return decodeMidiLyricFile(bytes, extension)?.takeIf(::validLyricSource)
        "ost", "openlyrics", "opensong", "sbsong" ->
            return decodeWorshipSongLyrics(bytes, extension)?.takeIf(::validLyricSource)
        "cho", "chopro", "chordpro", "chord", "pro", "chordtxt", "crd" ->
            return bytes.takeIf { it.size <= MAX_LYRIC_BYTES }?.let(::genericLyricText)
                ?.let { decodeTextChordSheet(it, extension) }?.takeIf(::validLyricSource)
        "cpm" -> return bytes.takeIf { it.size <= 1_048_576 }?.let(::genericLyricText)
            ?.let(::decodeChordProLyrics)?.takeIf(::validLyricSource)
        "csvh", "csvm" -> return bytes.takeIf { it.size <= 1_048_576 }
            ?.let(::genericLyricText)?.let { karaokeImportSource(readAeneasCsvLyrics(it, extension == "csvh")) }
            ?.takeIf(::validLyricSource)
        "csv", "tsv" -> return bytes.takeIf { it.size <= MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let { decodeDelimitedLyrics(it, extension) }?.takeIf(::validLyricSource)
        "pb", "protobuf" -> return bytes.takeIf { it.size <= MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let(::decodeProtobufLyrics)?.takeIf(::validLyricSource)
        "rtf", "svg" -> return bytes.takeIf { it.size <= MAX_GENERIC_LYRIC_INPUT_BYTES }
            ?.let { decodeGenericMarkupLyrics(it, extension) }?.takeIf(::validLyricSource)
        "xml" -> {
            if (bytes.size > MAX_GENERIC_LYRIC_INPUT_BYTES) return null
            val text = genericLyricText(bytes)?.takeIf { it.trimStart().startsWith('<') }
            if (text != null && (text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true))) return null
            if (text != null && validLyricSource(text) && lyricsFormat(text) in xmlLyricFormats && canSaveLyrics(text)) return text
            return decodeGenericMarkupLyrics(bytes, extension)?.takeIf(::validLyricSource)
        }
    }
    if (structured) {
        if (bytes.size > MAX_GENERIC_LYRIC_INPUT_BYTES) return null
        val text = genericLyricText(bytes) ?: return null
        if (extension == "json" && validLyricSource(text) &&
            detectYouTubeSubtitleLyrics(text) == LyricsFormat.JSON3 &&
            readYouTubeSubtitleLyrics(text, LyricsFormat.JSON3).any { it.text.isNotBlank() }
        ) return text
        return decodeGenericStructuredLyrics(text, requireNotNull(extension))?.takeIf(::validLyricSource)
    }
    when (extension) {
        "psd", "psb", "xcf" -> return bytes.takeIf { it.size in 1..MAX_RASTER_LYRIC_DESIGN_BYTES }
            ?.let { decodeRasterDesignLyrics(it, extension) }?.takeIf(::validLyricSource)
        "ai" -> return bytes.takeIf { it.size in 1..MAX_MODEL_LYRIC_BYTES }
            ?.let(::decodeLegacyIllustratorLyrics)?.takeIf(::validLyricSource)
        "dxf" -> return bytes.takeIf { it.size in 1..MAX_MODEL_LYRIC_BYTES }
            ?.let(::decodeDxfLyrics)?.takeIf(::validLyricSource)
        "obj", "gltf" -> return bytes.takeIf { it.size in 1..MAX_MODEL_LYRIC_BYTES }
            ?.let { strictDecode(it, Charsets.UTF_8) }
            ?.removePrefix("\uFEFF")?.takeIf { '\u0000' !in it }
            ?.let { decodeModelMetadataLyrics(it, extension) }?.takeIf(::validLyricSource)
    }
    if (extension in setOf("osz", "oszl")) {
        return parseOsuOrOpenLpArchive(bytes, ::decodeArchiveLyricsMember)?.takeIf(::validLyricSource)
    }
    if (extension in tabularExtensions) return null
    if (extension == "doc") return readBinaryWordLyrics(bytes)?.takeIf(::validLyricSource)
    if (extension in setOf("docx", "docm", "odt", "pages", "pdf")) return null
    if (extension == "kary") return decodeKaryLyrics(bytes)?.takeIf(::validLyricSource)
    if (extension == "wrd") return decodeWrdLyrics(bytes)?.takeIf(::validLyricSource)
    if (extension == "kok") {
        if (bytes.size > MAX_LYRIC_BYTES) return null
        val text = strictDecode(bytes, Charsets.UTF_8) ?: strictDecode(bytes, Charset.forName("windows-1252"))
        return text?.removePrefix("\uFEFF")?.let(::decodeDelKokLyrics)?.takeIf(::validLyricSource)
    }
    if (extension == "kfn") {
        karaokeImportSource(readKaraFunLyrics(bytes))?.takeIf(::validLyricSource)?.let { return it }
        if (bytes.size > MAX_LYRIC_BYTES) return null
        val text = strictDecode(bytes, Charsets.UTF_8)?.removePrefix("\uFEFF") ?: return null
        return karaokeImportSource(readKaraFunSongIni(text))?.takeIf(::validLyricSource)
    }
    if (bytes.isEmpty() || bytes.size > MAX_LYRIC_BYTES) return null
    if (hasMidiKaraokeHeader(bytes)) return decodeMidiKaraoke(bytes)?.takeIf(::validLyricSource)
    if (extension == "yargsong") return null
    if (hasBinaryKrcHeader(bytes)) return decodeBinaryKrc(bytes)?.takeIf(::validLyricSource)
    if (hasBinaryQrcHeader(bytes)) return decodeBinaryQrc(bytes)?.takeIf(::validLyricSource)
    if (hasEbuStlHeader(bytes)) return decodeEbuStl(bytes)?.takeIf(::validLyricSource)
    if (extension == "zrce") {
        decodeBinaryZrce(bytes)?.takeIf(::validLyricSource)?.let { return it }
    }
    if (isBitmapSubtitle(bytes, extension)) return null
    if (extension == "hrc" && hasZlibHeader(bytes)) {
        return readHrcFile(bytes)?.takeIf(::validLyricSource)
    }

    val utf16 = bytes.size >= 2 && (
        (bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte()) ||
            (bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte())
        )
    val unicode = strictDecode(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)
    unicode?.removePrefix("\uFEFF")?.takeIf(::validLyricSource)?.let {
        if (it.trimStart().startsWith("# VobSub index file", ignoreCase = true)) return null
        // .js means JACOsub here, never a JavaScript program or JSONP wrapper.
        if (extension == "js" && lyricsFormat(it) != LyricsFormat.JSS) return null
        if (extension != null && extension in sourceCodeLyricExtensions) {
            return decodeSourceCodeLyrics(it, extension)?.takeIf(::validLyricSource)
        }
        if (extension in setOf("md", "tex", "rst", "adoc")) {
            return decodeDocumentLyrics(it, requireNotNull(extension))?.takeIf(::validLyricSource)
        }
        if (extension == "chart" || extension == "ultrastar") {
            val expected = if (extension == "chart") LyricsFormat.CHART else LyricsFormat.ULTRASTAR
            return it.takeIf { detectRhythmLyrics(it) == expected && readRhythmLyrics(it, expected).isNotEmpty() }
        }
        if (extension == "kbp" || isKaraokeBuilderLyrics(it)) {
            return karaokeImportSource(readKaraokeBuilderLyrics(it))?.takeIf(::validLyricSource)
        }
        if (extension == "mpl" && lyricsFormat(it) != LyricsFormat.MPL2) {
            return readUntimedMpl(it)?.takeIf(::validLyricSource)
        }
        if (extension == "zrce" && lyricsFormat(it) != LyricsFormat.ZRCE) return null
        return retainLyricFormat(it, extension).takeIf(::validLyricSource)
    }
    if (!utf16 && extension == "mrc" && bytes.size % 2 == 0) {
        strictDecode(bytes, Charsets.UTF_16LE)?.takeIf { text ->
            validLyricSource(text) && lyricsFormat(text) in setOf(LyricsFormat.MRC, LyricsFormat.QRC)
        }?.let { return it }
    }
    if (utf16 || unicode != null || extension !in legacyChineseLyrics) return null
    val legacy = strictDecode(bytes, Charset.forName("GB18030")) ?: return null
    return legacy.takeIf { validLyricSource(it) && lyricsFormat(it) != LyricsFormat.TEXT }
        ?.let { retainLyricFormat(it, extension) }?.takeIf(::validLyricSource)
}

private fun validLyricSource(text: String): Boolean =
    text.isNotBlank() && '\u0000' !in text && text.toByteArray(Charsets.UTF_8).size <= MAX_LYRIC_BYTES

private fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun hasZlibHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 2) return false
    val first = bytes[0].toInt() and 0xff
    val second = bytes[1].toInt() and 0xff
    return first and 0x0f == 8 && first ushr 4 <= 7 && (first * 256 + second) % 31 == 0
}


private fun isBitmapSubtitle(bytes: ByteArray, extension: String?): Boolean {
    // .idx stores VobSub offsets, not lyric text; paired .sub may be bitmap or text.
    if (extension == "idx" || extension == "sup" || extension == "cdg") return true
    if (extension != "sub" || bytes.size < 4) return false
    return bytes[0] == 0.toByte() && bytes[1] == 0.toByte() &&
        bytes[2] == 1.toByte() && bytes[3] == 0xba.toByte()
}

// MPlayer 1 stores video frame numbers, but does not declare a frame rate.
private val mplayerFrameRow = Regex("""^(\d+),(\d+),\d+,(.+)$""")

private fun readUntimedMpl(source: String): String? {
    val text = mutableListOf<String>()
    for (raw in source.lineSequence()) {
        if (raw.isBlank()) continue
        val row = mplayerFrameRow.matchEntire(raw.trim()) ?: return null
        val start = row.groupValues[1].toLongOrNull() ?: return null
        val end = row.groupValues[2].toLongOrNull() ?: return null
        if (end < start) return null
        text += row.groupValues[3].replace('|', '\n')
    }
    return text.joinToString("\n").takeIf(String::isNotBlank)
}

/** The caller supplies a local, seekable file rather than materializing a beatmap in memory. */
fun decodeLyricsArchive(file: File, fileName: String? = null): String? {
    val parsed = if (fileName?.endsWith(".kai", true) == true) {
        readKaiKaraokeLyrics(file)
    } else if (fileName?.endsWith(".yargsong", true) == true) {
        FileInputStream(file).use {
            val members = readYargSongLyricMembers(it.channel)
            sequenceOf("notes.chart", "notes.mid").firstNotNullOfOrNull { name ->
                members[name]?.let { bytes -> decodeArchiveLyricsMember(name, bytes) }
            }
        }
    } else {
        parseOsuOrOpenLpArchive(file, ::decodeArchiveLyricsMember)
    }
    return parsed?.takeIf(::validLyricSource)
}

private fun decodeArchiveLyricsMember(name: String, bytes: ByteArray): String? =
    decodeLyricFile(bytes, name)?.takeIf {
        (name.equals("lyrics.txt", true) || lyricsFormat(it) != LyricsFormat.TEXT) && canSaveLyrics(it)
    }

/** Extract Office document content from a local package without expanding archive paths. */
fun decodeOfficeLyrics(file: File, fileName: String): String? =
    readOfficeLyrics(file, fileName.substringAfterLast('.', "").lowercase(), ::readStaticVbaLyrics)
        ?.takeIf(::validLyricSource)

private val xmlLyricFormats = setOf(
    LyricsFormat.TTML, LyricsFormat.SRV1, LyricsFormat.SRV2, LyricsFormat.SRV3,
    LyricsFormat.CMML, LyricsFormat.REALTEXT, LyricsFormat.SAMI, LyricsFormat.SMIL,
    LyricsFormat.SMILTEXT, LyricsFormat.TEXML, LyricsFormat.TTXT, LyricsFormat.USF,
    LyricsFormat.WSY,
)
