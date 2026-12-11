package com.moriafly.universeplayer.player

import android.media.AudioDeviceInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.backup.BackupPreferences
import com.moriafly.universeplayer.data.playback.PlaybackPreferences
import com.moriafly.universeplayer.data.playback.putPlaybackPreferences
import com.moriafly.universeplayer.data.playback.readPlaybackPreferences
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExternalAudioConnectionsTest {
    @Test
    fun reportsATypeOnlyWhenANewOutputAppearsAndAgainAfterReconnect() {
        val bluetoothTransport = ExternalAudioTransport.fromDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val usbTransport = ExternalAudioTransport.fromDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE)
        assertEquals(ExternalAudioTransport.BLUETOOTH, bluetoothTransport)
        assertEquals(ExternalAudioTransport.USB, usbTransport)
        assertNull(ExternalAudioTransport.fromDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertNull(ExternalAudioTransport.fromDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))

        val headphones = ExternalAudioOutput(checkNotNull(bluetoothTransport), "headphones")
        val dac = ExternalAudioOutput(checkNotNull(usbTransport), "dac")
        val connections = ExternalAudioConnections(setOf(headphones))
        assertTrue(connections.update(setOf(headphones)).isEmpty())
        assertEquals(setOf(ExternalAudioTransport.USB), connections.update(setOf(headphones, dac)))
        assertTrue(connections.update(setOf(headphones, dac)).isEmpty())
        assertTrue(connections.update(setOf(dac)).isEmpty())
        assertEquals(setOf(ExternalAudioTransport.BLUETOOTH), connections.update(setOf(dac, headphones)))
    }

    @Test
    fun restoresTheTwoConnectionPreferencesIndependently() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = PlayerStorage.open(context, UUID.randomUUID().toString())
        val original = storage.preferences("before")
        val restored = storage.preferences("after")
        try {
            assertFalse(original.readPlaybackPreferences().pauseOnUsbAudioConnect)
            assertFalse(original.readPlaybackPreferences().pauseOnBluetoothAudioConnect)
            original.edit().putPlaybackPreferences(PlaybackPreferences(pauseOnBluetoothAudioConnect = true)).commit()
            val backup = BackupPreferences.export(original, playback = false)
            restored.edit().also { BackupPreferences.restore(backup, it, playback = false) }.commit()
            assertFalse(restored.readPlaybackPreferences().pauseOnUsbAudioConnect)
            assertTrue(restored.readPlaybackPreferences().pauseOnBluetoothAudioConnect)
        } finally {
            storage.deletePreferences("before")
            storage.deletePreferences("after")
        }
    }
}
