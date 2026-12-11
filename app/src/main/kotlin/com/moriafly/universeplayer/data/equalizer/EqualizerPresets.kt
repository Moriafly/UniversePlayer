package com.moriafly.universeplayer.data.equalizer

import android.content.SharedPreferences
import com.moriafly.universeplayer.playback.CompressorSettings
import com.moriafly.universeplayer.playback.EqualizerBand
import com.moriafly.universeplayer.playback.EqualizerFilter
import com.moriafly.universeplayer.playback.EqualizerMode
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.PeakLimiterSettings
import com.moriafly.universeplayer.playback.equalizerFrequencies
import com.moriafly.universeplayer.playback.equalizerResponse
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

internal const val EqualizerProfileKey = "equalizer_profile"
internal const val EqualizerPresetsKey = "equalizer_presets"
internal const val MaxEqualizerPresets = 128
internal const val MaxEqualizerPresetName = 64

internal data class EqualizerPreset(val id: UUID, val name: String, val profile: EqualizerProfile)

internal data class EqualizerSettingsState(
    val profile: EqualizerProfile,
    val presets: List<EqualizerPreset> = emptyList(),
)

internal data class EqualizerExportRequest(val id: UUID, val filename: String, val mimeType: String)

internal enum class EqualizerFileType(val extension: String, val mimeType: String) {
    NATIVE("json", "application/json"),
    FILTER_TEXT("txt", "text/plain"),
}

internal fun SharedPreferences.readEqualizer(): EqualizerProfile {
    val stored = getString(EqualizerProfileKey, null)?.let { runCatching { readProfile(JSONObject(it)) }.getOrNull() }
    if (stored != null) return stored
    val legacy = getString("equalizer", null).orEmpty().split(',').map(String::toIntOrNull)
    return if (legacy.size == equalizerFrequencies.size && legacy.none { it == null }) {
        EqualizerProfile(graphicGains = legacy.filterNotNull().map { it.coerceIn(-12, 12) })
    } else EqualizerProfile()
}

internal fun SharedPreferences.readEqualizerSettings(): EqualizerSettingsState {
    val source = runCatching { JSONArray(getString(EqualizerPresetsKey, "[]")) }.getOrNull()
    val presets = if (source == null) emptyList() else (0 until minOf(source.length(), MaxEqualizerPresets)).mapNotNull { index ->
        runCatching {
            val item = source.getJSONObject(index)
            EqualizerPreset(
                UUID.fromString(item.getString("id")),
                validatedName(item.getString("name")),
                readProfile(item.getJSONObject("profile")),
            )
        }.getOrNull()
    }.distinctBy(EqualizerPreset::id)
    return EqualizerSettingsState(readEqualizer(), presets)
}

internal fun SharedPreferences.saveEqualizer(value: EqualizerSettingsState, previous: EqualizerSettingsState) {
    val writer = edit()
    if (value.profile != previous.profile) writer.putString(EqualizerProfileKey, encodeProfile(value.profile).toString())
    if (value.presets != previous.presets) {
        val presets = value.presets.map {
            JSONObject().put("id", it.id.toString()).put("name", it.name).put("profile", encodeProfile(it.profile))
        }
        writer.putString(EqualizerPresetsKey, JSONArray(presets).toString())
    }
    writer.apply()
}

internal fun readEqualizerPreset(text: String, fallbackName: String): EqualizerPreset {
    val input = text.trim()
    if (input.startsWith('{')) {
        val root = JSONObject(input)
        require(root.getInt("version") == 1 && root.getString("format") == "UniversePlayer EQ")
        return EqualizerPreset(
            UUID.randomUUID(), validatedName(root.optString("name", fallbackName)),
            readProfile(root.getJSONObject("profile")),
        )
    }
    return EqualizerPreset(UUID.randomUUID(), validatedName(fallbackName), readFilterText(input))
}

internal fun EqualizerPreset.export(type: EqualizerFileType, sampleRate: Int): String = when (type) {
    EqualizerFileType.NATIVE -> JSONObject()
        .put("format", "UniversePlayer EQ")
        .put("version", 1)
        .put("name", name)
        .put("profile", encodeProfile(profile))
        .toString(2)
    EqualizerFileType.FILTER_TEXT -> buildString {
        val preamp = equalizerResponse(profile, sampleRate).effectivePreampDb
        appendLine("Preamp: $preamp dB")
        profile.selectedBands.forEachIndexed { index, band ->
            val mode = if (profile.enabled && band.enabled) "ON" else "OFF"
            append("Filter ").append(index + 1).append(": ").append(mode)
            append(' ').append(filterNames.getValue(band.filter))
            append(" Fc ").append(band.frequencyHz).append(" Hz")
            if (band.filter.usesGain) append(" Gain ").append(band.gainDb).append(" dB")
            append(" Q ").appendLine(band.q)
        }
    }
}

private fun validatedName(input: String): String = input.trim().take(MaxEqualizerPresetName).also {
    require(it.isNotBlank())
}

private fun encodeProfile(profile: EqualizerProfile) = JSONObject()
    .put("enabled", profile.enabled)
    .put("mode", profile.mode.name)
    .put("graphic", JSONArray(profile.graphicGains))
    .put("bands", JSONArray(profile.bands.map {
        JSONObject()
            .put("enabled", it.enabled)
            .put("type", it.filter.name)
            .put("frequencyHz", it.frequencyHz)
            .put("gainDb", it.gainDb)
            .put("q", it.q)
    }))
    .put("preampDb", profile.preampDb)
    .put("automaticHeadroom", profile.automaticHeadroom)
    .put("limiter", profile.limiter)
    .put("compressor", JSONObject()
        .put("enabled", profile.compressor.enabled)
        .put("thresholdDb", profile.compressor.thresholdDb)
        .put("ratio", profile.compressor.ratio)
        .put("attackMillis", profile.compressor.attackMillis)
        .put("releaseMillis", profile.compressor.releaseMillis)
        .put("makeupGainDb", profile.compressor.makeupGainDb)
        .put("kneeDb", profile.compressor.kneeDb))
    .put("peakLimiter", profile.peakLimiter?.let { limiter ->
        JSONObject()
            .put("enabled", limiter.enabled)
            .put("inputGainDb", limiter.inputGainDb)
            .put("ceilingDb", limiter.ceilingDb)
            .put("releaseMillis", limiter.releaseMillis)
    })

private fun readProfile(value: JSONObject): EqualizerProfile {
    val graphic = value.getJSONArray("graphic")
    require(graphic.length() == equalizerFrequencies.size)
    val filters = value.getJSONArray("bands")
    require(filters.length() <= EqualizerProfile.MaxBands)
    return EqualizerProfile(
        enabled = value.getBoolean("enabled"),
        mode = EqualizerMode.valueOf(value.getString("mode")),
        graphicGains = List(graphic.length()) { graphic.getInt(it) },
        bands = List(filters.length()) { index ->
            val band = filters.getJSONObject(index)
            EqualizerBand(
                enabled = band.getBoolean("enabled"),
                filter = EqualizerFilter.valueOf(band.getString("type")),
                frequencyHz = band.getDouble("frequencyHz"),
                gainDb = band.getDouble("gainDb"),
                q = band.getDouble("q"),
            )
        },
        preampDb = value.getDouble("preampDb"),
        automaticHeadroom = value.getBoolean("automaticHeadroom"),
        limiter = value.getBoolean("limiter"),
        compressor = value.optJSONObject("compressor")?.let { compressor ->
            CompressorSettings(
                enabled = compressor.getBoolean("enabled"),
                thresholdDb = compressor.getDouble("thresholdDb"),
                ratio = compressor.getDouble("ratio"),
                attackMillis = compressor.getDouble("attackMillis"),
                releaseMillis = compressor.getDouble("releaseMillis"),
                makeupGainDb = compressor.getDouble("makeupGainDb"),
                kneeDb = compressor.getDouble("kneeDb"),
            )
        } ?: CompressorSettings(),
        peakLimiter = value.optJSONObject("peakLimiter")?.let { limiter ->
            PeakLimiterSettings(
                enabled = limiter.getBoolean("enabled"),
                inputGainDb = limiter.getDouble("inputGainDb"),
                ceilingDb = limiter.getDouble("ceilingDb"),
                releaseMillis = limiter.getDouble("releaseMillis"),
            )
        },
    )
}

private val filterNames = mapOf(
    EqualizerFilter.PEAKING to "PK",
    EqualizerFilter.LOW_SHELF to "LSC",
    EqualizerFilter.HIGH_SHELF to "HSC",
    EqualizerFilter.LOW_PASS to "LPQ",
    EqualizerFilter.HIGH_PASS to "HPQ",
    EqualizerFilter.BAND_PASS to "BP",
    EqualizerFilter.NOTCH to "NO",
    EqualizerFilter.ALL_PASS to "AP",
)
private val textFilters = filterNames.entries.associate { (filter, name) -> name to filter } + mapOf(
    "PEQ" to EqualizerFilter.PEAKING,
    "LS" to EqualizerFilter.LOW_SHELF,
    "HS" to EqualizerFilter.HIGH_SHELF,
    "LP" to EqualizerFilter.LOW_PASS,
    "HP" to EqualizerFilter.HIGH_PASS,
)
private const val NumberPattern = """[+-]?(?:\d+(?:[.,]\d*)?|[.,]\d+)(?:[Ee][+-]?\d+)?"""
private val preampLine = Regex("""Preamp\s*:\s*($NumberPattern)\s*dB""", RegexOption.IGNORE_CASE)
private val offLine = Regex("""Filter(?:\s+\d+)?\s*:\s*OFF""", RegexOption.IGNORE_CASE)
private val filterLine = Regex(
    """Filter(?:\s+\d+)?\s*:\s*(ON|OFF)\s+([A-Za-z]+)(?:\s+($NumberPattern)\s*dB)?\s+Fc\s+($NumberPattern)\s*Hz(?:\s+Gain\s+($NumberPattern)\s*dB)?(?:\s+Q\s+($NumberPattern))?""",
    RegexOption.IGNORE_CASE,
)

private fun readFilterText(text: String): EqualizerProfile {
    val bands = mutableListOf<EqualizerBand>()
    var preamp = 0.0
    var readSetting = false
    for (raw in text.lineSequence()) {
        val line = raw.substringBefore('#').trim().replace('\u00a0', ' ')
        if (line.isEmpty() || offLine.matches(line)) continue
        require(line.length <= 240)
        val gainMatch = preampLine.matchEntire(line)
        if (gainMatch != null) {
            preamp += gainMatch.groupValues[1].audioNumber()
        } else {
            require(bands.size < EqualizerProfile.MaxBands)
            bands += parseFilter(checkNotNull(filterLine.matchEntire(line)))
        }
        readSetting = true
    }
    require(readSetting)
    return EqualizerProfile(mode = EqualizerMode.PARAMETRIC, bands = bands, preampDb = preamp)
}

private fun parseFilter(match: MatchResult): EqualizerBand {
    val (enabled, code, slope, frequency, gain, quality) = match.destructured
    val type = code.uppercase(Locale.ROOT)
    val filter = checkNotNull(textFilters[type])
    val shelf = filter == EqualizerFilter.LOW_SHELF || filter == EqualizerFilter.HIGH_SHELF
    require(slope.isEmpty() || (shelf && quality.isEmpty()))
    require(!filter.usesGain || gain.isNotEmpty())
    require((filter != EqualizerFilter.PEAKING && filter != EqualizerFilter.ALL_PASS) || quality.isNotEmpty())
    var hz = frequency.audioNumber()
    val db = gain.takeIf(String::isNotEmpty)?.audioNumber()?.takeIf { filter.usesGain } ?: 0.0
    val amplitude = 10.0.pow(db / 40.0)
    val shelfFactor = amplitude + 1.0 / amplitude
    val q = when {
        quality.isNotEmpty() -> quality.audioNumber()
        shelf -> {
            val normalizedSlope = if (slope.isEmpty()) 0.9 else slope.audioNumber() / 12.0
            require(normalizedSlope > 0)
            1.0 / sqrt(2.0 + shelfFactor * (1.0 / normalizedSlope - 1.0))
        }
        filter == EqualizerFilter.NOTCH -> 30.0
        else -> sqrt(0.5)
    }
    if (type == "LS" || type == "HS") {
        // APO corner frequencies are converted to the shelf midpoint used by this profile.
        val reciprocalSlope = 1.0 + (1.0 / (q * q) - 2.0) / shelfFactor
        val factor = 10.0.pow(abs(db) * reciprocalSlope / 80.0)
        hz *= if (type == "LS") factor else 1.0 / factor
    }
    return EqualizerBand(filter, hz, db, q, enabled.equals("ON", ignoreCase = true))
}

private fun String.audioNumber(): Double = replace(',', '.').toDouble()
