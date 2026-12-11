package com.moriafly.universeplayer.data.equalizer

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.moriafly.universeplayer.playback.EqualizerBand
import com.moriafly.universeplayer.playback.EqualizerFilter
import com.moriafly.universeplayer.playback.EqualizerMode
import com.moriafly.universeplayer.playback.EqualizerProfile
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EqualizerPresetsTest {
    @Test
    fun nativeFileKeepsTheOtherModeAndTheFullSignalSettings() {
        val profile = EqualizerProfile(
            enabled = false,
            mode = EqualizerMode.PARAMETRIC,
            graphicGains = listOf(5, 3, 0, -1, 0),
            bands = listOf(EqualizerBand(EqualizerFilter.HIGH_SHELF, 3_500.0, -4.5, 0.707, enabled = false)),
            preampDb = -9.5,
            automaticHeadroom = true,
            limiter = true,
        )
        val preset = EqualizerPreset(UUID.randomUUID(), "Desk speakers", profile)
        val restored = readEqualizerPreset(preset.export(EqualizerFileType.NATIVE, 48_000), "Alternative name")
        assertEquals(preset.name, restored.name)
        assertEquals(profile, restored.profile)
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
