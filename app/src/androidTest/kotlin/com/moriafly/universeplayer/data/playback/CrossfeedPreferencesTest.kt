package com.moriafly.universeplayer.data.playback

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.backup.BackupPreferences
import com.moriafly.universeplayer.playback.CrossfeedPreset
import com.moriafly.universeplayer.playback.CrossfeedSettings
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

class CrossfeedPreferencesTest {
    @Test
    fun retainsPresetAndMixInThePlaybackPreferencesAndBackup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = UUID.randomUUID().toString()
        val source = context.getSharedPreferences("crossfeed-$name", Context.MODE_PRIVATE)
        val target = context.getSharedPreferences("crossfeed-restore-$name", Context.MODE_PRIVATE)
        try {
            assertEquals(CrossfeedSettings(), source.readPlaybackPreferences().crossfeed)
            val crossfeed = CrossfeedSettings(CrossfeedPreset.GENTLE, mixPercent = 46)
            source.edit().putCrossfeedSettings(crossfeed).apply()
            val backup = BackupPreferences.export(source, playback = false)
            val restored = target.edit()
            BackupPreferences.restore(backup, restored, playback = false)
            restored.apply()
            assertEquals(crossfeed, source.readPlaybackPreferences().crossfeed)
            assertEquals(crossfeed, target.readPlaybackPreferences().crossfeed)
        } finally {
            context.deleteSharedPreferences("crossfeed-$name")
            context.deleteSharedPreferences("crossfeed-restore-$name")
        }
    }
}
