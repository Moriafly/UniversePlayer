package com.moriafly.universeplayer.lyrics

import java.io.File
import java.io.IOException

private val emailExtensions = setOf("eml", "msg", "mbox")
private val fontExtensions = setOf("ttf", "otf", "woff", "woff2")
private val executableExtensions = setOf("exe", "dll", "so", "elf")
private val scientificExtensions = setOf("mat", "h5", "hdf5", "nc", "npy", "npz")
private val objectExtensions = setOf("kml", "kmz", "geojson", "gpx", "pdb", "cif", "mol", "sdf", "fits", "fit", "fts")
private val projectExtensions = setOf("aep", "prproj", "fcpxml", "unity", "tscn", "tres", "uasset")
private val notationExtensions = setOf("musicxml", "mxl", "mscx", "mscz", "abc", "ly", "ily", "hum", "krn", "kern", "mei")
private val presentationFiles = setOf("pro4", "pro5", "pro6", "ews", "show", "sng")
private val presentationBFiles = setOf("onsong", "onsongarchive", "osj", "ospres", "osservice", "ossong", "sbp", "sbpbackup", "sbs", "songpro")
private val modernPresentationFiles = setOf("probundle", "proplaylist")
private val singingSynthJsonFiles = setOf("ds", "dspx", "nn", "s5p", "svp", "ppsf")
private val singingSynthNativeFiles = setOf("dv", "sk", "mtp", "svip3")
private val singingSynthBFiles = setOf("tlp", "tlpx", "ust", "ustx", "ufdata", "tssln", "tsmsln", "vog", "vfp", "vsq", "vsqx", "vpr", "vprx")
private val captureExtensions = setOf("har", "pcap", "pcapng")

/** Bounds for the originally uploaded document. Inner parsers impose separate work and text limits. */
fun additionalLyricFileLimit(name: String): Long? = when (name.substringAfterLast('.', "").lowercase()) {
    "har", in emailExtensions -> 64L * 1024 * 1024
    "pcap", "pcapng", "svip", "pk2", "pkd", in singingSynthBFiles -> 16L * 1024 * 1024
    "prproj" -> 16L * 1024 * 1024
    "aep" -> 32L * 1024 * 1024
    in executableExtensions, "kmz", "fits", "fit", "fts" -> 32L * 1024 * 1024
    in legacyScoreLyricExtensions, "musx", "ove", "scw", "cap" -> 24L * 1024 * 1024
    in presentationBFiles, in modernPresentationFiles -> 32L * 1024 * 1024
    in objectExtensions, in presentationFiles -> 2L * 1024 * 1024
    in fontExtensions, in scientificExtensions, in projectExtensions, in notationExtensions,
    in singingSynthJsonFiles, in singingSynthNativeFiles, "gj", "ps_project", "msq", "nwc", "nwz" -> 8L * 1024 * 1024
    else -> null
}

fun decodeAdditionalLyricDocument(file: File, name: String, checkActive: () -> Unit = {}): String? {
    val limit = additionalLyricFileLimit(name) ?: return null
    if (!file.isFile || file.length() !in 1L..limit) return null
    val extension = name.substringAfterLast('.').lowercase()
    checkActive()
    return try {
        val text = when (extension) {
            in captureExtensions -> decodeNetworkLyricFile(file, extension, checkActive)
            in scientificExtensions -> decodeScientificLyricFile(file, extension)
            in notationExtensions -> decodeNotationScoreLyrics(file, extension)
            else -> {
                val bytes = file.inputStream().buffered().use { it.readNBytes(limit.toInt() + 1) }
                if (bytes.size > limit) return null
                checkActive()
                when (extension) {
                    in singingSynthJsonFiles -> decodeSingingSynthALyrics(bytes, extension)
                    in singingSynthNativeFiles -> decodeSingingSynthANativeLyrics(bytes, extension)
                    in singingSynthBFiles -> decodeSingingSynthBLyrics(bytes, extension)
                    "gj" -> decodeGjgjLyrics(bytes)
                    "svip" -> decodeXStudioNrbfLyrics(bytes)
                    "ps_project" -> decodePocketSingerLyrics(bytes)
                    "msq" -> decodeMikotoSequenceLyrics(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
                    in legacyScoreLyricExtensions -> decodeLegacyScoreLyrics(bytes, extension)
                    "musx" -> decodeFinaleScoreLyrics(bytes)
                    "cap" -> decodeCapellaBinaryScoreLyrics(bytes)
                    "nwc", "nwz" -> decodeNoteWorthyBinaryScoreLyrics(bytes)
                    "pk2", "pkd" -> decodePowerKaraokeLyrics(bytes, extension)
                    "ove", "scw" -> decodeOvertureScoreLyrics(bytes)
                    in presentationFiles -> decodeStagePresentationLyrics(bytes, extension)
                    in presentationBFiles -> decodeStagePresentationBLyrics(bytes, extension)
                    in modernPresentationFiles -> decodeProPresenter7LyricSource(bytes, extension)
                        ?: decodeStagePresentationLyrics(bytes, extension)
                    in emailExtensions -> decodeEmailLyrics(bytes, extension)
                    in fontExtensions -> decodeFontLyrics(bytes, extension)
                    in executableExtensions -> decodeExecutableLyricMetadata(bytes, extension)
                    "aep" -> decodeAfterEffectsProjectLyrics(bytes)
                    "prproj" -> decodePremiereProjectLyricSource(bytes)
                    "uasset" -> decodeUnrealStringTableLyrics(bytes)
                    in objectExtensions -> decodeGeoAstroLyrics(bytes, extension)
                    in projectExtensions -> decodeEditorProjectLyricSource(bytes, extension)
                    else -> null
                }
            }
        }
        checkActive()
        text?.takeIf { it.isNotBlank() && '\u0000' !in it && it.encodeToByteArray().size <= 1_048_576 && canSaveLyrics(it) }
    } catch (_: IOException) {
        null
    }
}
