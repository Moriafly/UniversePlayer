package com.moriafly.universeplayer.widget

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.playback.queue.PlaybackQueueStore
import com.moriafly.universeplayer.data.playback.queue.StoredPlaybackQueue
import com.moriafly.universeplayer.playback.PlaybackPhase
import com.moriafly.universeplayer.player.PlaybackService
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackWidgetTest {
    @Test
    fun pendingIntentsRestoreAStoppedServiceAndControlItsQueue() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val preferences = PlayerStorage.active(context).preferences("playback")
        val queueStore = PlaybackQueueStore(preferences)
        val originalQueue = queueStore.readActive()
        assumeTrue("Use an isolated profile with no saved playback queue", originalQueue.entries.isEmpty())
        val services = context.getSystemService(ActivityManager::class.java)
        @Suppress("DEPRECATION") // Android still returns this app's own services.
        fun playbackRunning(): Boolean = services.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == PlaybackService::class.java.name
        }
        assumeTrue("Use an isolated profile with no running playback service", !playbackRunning())
        val started = CompletableDeferred<PlaybackService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                started.complete((binder as PlaybackService.Connection).service)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val serviceIntent = Intent(context, PlaybackService::class.java)
        val library = MusicLibraryRepository(PlayerDatabase.getInstance(context))
        val files = List(2) { File.createTempFile("widget-track-", ".wav", context.cacheDir) }
        val sources = files.map(Uri::fromFile)
        var bound = false
        try {
            files.forEach(File::writeSilentWave)
            assertEquals(2, LocalMusicImport(context, library).files(sources).imported)
            val tracks = library.observeSongs().first().associateBy { it.uri }
            val first = checkNotNull(tracks[sources[0].toString()])
            val second = checkNotNull(tracks[sources[1].toString()])
            val queue = StoredPlaybackQueue().withAppendedSong(first).withAppendedSong(second)
            queueStore.saveActive(queue, includeEntries = true)

            PlaybackWidgetAction.TOGGLE.pendingIntent(context).send()
            bound = context.bindService(serviceIntent, connection, 0)
            assertTrue(bound)
            val service = withTimeout(6_000) { started.await() }
            withTimeout(5_000) { service.state.first { it.phase == PlaybackPhase.PLAYING } }
            assertEquals(first.id, service.queue.value.current?.song?.id)

            PlaybackWidgetAction.NEXT.pendingIntent(context).send()
            withTimeout(5_000) {
                service.queue.first { it.current?.song?.id == second.id }
                service.state.first { it.phase == PlaybackPhase.PLAYING }
            }
            PlaybackWidgetAction.PREVIOUS.pendingIntent(context).send()
            withTimeout(5_000) { service.queue.first { it.current?.song?.id == first.id } }
            PlaybackWidgetAction.TOGGLE.pendingIntent(context).send()
            withTimeout(5_000) { service.state.first { it.phase == PlaybackPhase.PAUSED } }
            withContext(Dispatchers.Main) { service.checkpointForBackup() }
        } finally {
            context.stopService(serviceIntent)
            if (bound) context.unbindService(connection)
            withTimeout(3_000) { while (playbackRunning()) delay(25) }
            instrumentation.waitForIdleSync()
            queueStore.saveActive(originalQueue, includeEntries = true)
            preferences.edit().commit()
            sources.forEach { library.removeAudioFile(it.toString()) }
            files.forEach(File::delete)
        }
    }
}

private fun File.writeSilentWave() {
    val sampleRate = 8_000
    val bytes = 12 * sampleRate * Short.SIZE_BYTES
    val wave = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
    wave.put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
    wave.putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * Short.SIZE_BYTES)
    wave.putShort(Short.SIZE_BYTES.toShort()).putShort(16).put("data".toByteArray()).putInt(bytes)
    writeBytes(wave.array())
}
