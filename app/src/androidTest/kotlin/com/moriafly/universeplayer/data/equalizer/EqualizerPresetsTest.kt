package com.moriafly.universeplayer.data.equalizer

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.playback.CompressorSettings
import com.moriafly.universeplayer.playback.EqualizerBand
import com.moriafly.universeplayer.playback.EqualizerFilter
import com.moriafly.universeplayer.playback.EqualizerMode
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.PeakLimiterSettings
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class EqualizerPresetsTest {
    @Test
    fun nativeFileKeepsTheOtherModeAndTheFullSignalSettings() {
        val profile = EqualizerProfile(
            enabled = false,
            mode = EqualizerMode.PARAMETRIC,
            graphicGains = listOf(5, 3, 0, -1, 0),
            bands = List(31) { index ->
                EqualizerBand(EqualizerFilter.HIGH_SHELF, 3_500.0 + index * 30, -4.5, 0.707, enabled = false)
            },
            preampDb = -9.5,
            automaticHeadroom = true,
            limiter = true,
            compressor = CompressorSettings(enabled = true, thresholdDb = -52.0, ratio = 16.5, kneeDb = 8.0),
            peakLimiter = PeakLimiterSettings(enabled = true, inputGainDb = 3.5, ceilingDb = -1.2, releaseMillis = 125.0),
        )
        val preset = EqualizerPreset(UUID.randomUUID(), "Desk speakers", profile)
        val restored = readEqualizerPreset(preset.export(EqualizerFileType.NATIVE, 48_000), "Alternative name")
        assertEquals(preset.name, restored.name)
        assertEquals(profile, restored.profile)
    }

    @Test
    fun preservesTheLegacyLimiterStateOnProfilesWithoutDynamicsFields() {
        val preset = EqualizerPreset(UUID.randomUUID(), "Legacy", EqualizerProfile(enabled = false, limiter = true))
        val json = JSONObject(preset.export(EqualizerFileType.NATIVE, 48_000))
        json.getJSONObject("profile").remove("compressor")
        val restored = readEqualizerPreset(json.toString(), "Legacy").profile
        assertFalse(restored.compressor.enabled)
        assertFalse(restored.effectivePeakLimiter.enabled)
        assertTrue(restored.copy(enabled = true).effectivePeakLimiter.enabled)
        assertEquals(-0.3, restored.effectivePeakLimiter.ceilingDb, 0.0)
    }

    @Test
    fun filterTextKeepsQAndDisabledBandsAndRejectsUnsupportedStatements() {
        val text = """
            # Example preset
            Preamp: -4.5 dB
            Filter 1: ON PK Fc 710 Hz Gain +3.5 dB Q 2.1
            Filter 2: OFF HSC Fc 3400 Hz Gain -1.5 dB Q 0.707
        """.trimIndent()
        val preset = readEqualizerPreset(text, "Imported settings")
        assertEquals(-4.5, preset.profile.preampDb, 0.0)
        assertEquals(2, preset.profile.bands.size)
        assertEquals(2.1, preset.profile.bands[0].q, 0.0)
        assertFalse(preset.profile.bands[1].enabled)
        val restored = readEqualizerPreset(preset.export(EqualizerFileType.FILTER_TEXT, 48_000), "Again")
        assertEquals(preset.profile, restored.profile)
        assertTrue(runCatching { readEqualizerPreset(text + "\nInclude: other.txt", "Invalid") }.isFailure)
        assertTrue(runCatching { readEqualizerPreset("Filter: ON PK Fc 701 Hz Gain 900 dB Q 1", "Invalid") }.isFailure)
    }
}
