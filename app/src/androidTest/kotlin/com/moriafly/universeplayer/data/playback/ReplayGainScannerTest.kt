package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.playback.LoudnessHistogram
import com.moriafly.universeplayer.playback.ReplayGainMode
import com.moriafly.universeplayer.playback.ReplayGainSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayGainScannerTest {
    @Test
    fun previouslySavedModeRetainsNeutralPreampAndProtection() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "gain-settings-test-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            preferences.edit().putString("replay_gain", "ALBUM").apply()
            val previous = preferences.readPlaybackPreferences()
            assertEquals(ReplayGainSettings(ReplayGainMode.ALBUM), previous.replayGain)
            val changed = previous.copy(replayGain = previous.replayGain.copy(preampDb = 5, preventClipping = false))
            preferences.edit().putPlaybackPreferences(changed).apply()
            assertEquals(changed, preferences.readPlaybackPreferences())
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun albumMeasurementRejectsBlocksBelowTheRelativeGate() {
        val quiet = LoudnessHistogram(listOf(400, 15))
        val audible = LoudnessHistogram(listOf(500, 40, 530, 20))
        val expected = 10 * log10((40 * 10.0.pow(-19.95 / 10) + 20 * 10.0.pow(-16.95 / 10)) / 60)
        assertEquals(expected, checkNotNull(LoudnessHistogram.integratedLufs(listOf(quiet, audible))), 0.00001)
        assertNull(LoudnessHistogram.integratedLufs(listOf(LoudnessHistogram(emptyList()))))
    }

    @Test
    fun savesTrackAndDurationWeightedAlbumGainsWithContentAndMembershipChecks(): Unit = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "replay-gain-test").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
        }
        val name = "scan-test-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        try {
            val library = MusicLibraryRepository(database)
            val sources = listOf(
                directory.resolve("A.wav").apply { writeTone(1, 0.20) },
                directory.resolve("B.wav").apply { writeTone(3, 0.40) },
                directory.resolve("C.wav"),
            )
            val original = sources.take(2).map(File::readBytes)
            assertEquals(2, LocalMusicImport(context, library).files(sources.take(2).map(Uri::fromFile)).imported)
            val album = UUID.randomUUID()
            val songs = library.observeSongs().first().map { it.copy(albumId = album) }
            val missing = songs.first().copy(id = UUID.randomUUID(), uri = Uri.fromFile(sources.last()).toString())
            val brokenScan = scanReplayGain(context, preferences, songs + missing).last() as ReplayGainScanState.Complete
            assertEquals(ReplayGainScanProgress(total = 3, processed = 3, tracks = 2, albums = 0), brokenScan.progress)

            val scan = scanReplayGain(context, preferences, songs).last() as ReplayGainScanState.Complete
            assertEquals(ReplayGainScanProgress(total = 2, processed = 2, tracks = 2, albums = 1), scan.progress)
            val catalog = ReplayGainCatalog(preferences)
            catalog.updateLibrary(songs.reversed())
            val first = checkNotNull(catalog.adjustment(songs.first()))
            val second = checkNotNull(catalog.adjustment(songs.last()))
            assertEquals(-1.0, checkNotNull(first.track).gainDb, 0.15)
            assertEquals(-7.0, checkNotNull(second.track).gainDb, 0.15)
            val expected = -18.0 - 10 * log10((7 * 10.0.pow(-17.0 / 10) + 27 * 10.0.pow(-11.0 / 10)) / 34)
            assertEquals(expected, checkNotNull(first.album).gainDb, 0.15)
            assertEquals(first.album, second.album)
            assertEquals(0.4, checkNotNull(second.album?.peak), 0.002)
            original.zip(sources).forEach { (bytes, source) -> assertArrayEquals(bytes, source.readBytes()) }

            val changed = songs.last().copy(fileModifiedAtMillis = songs.last().fileModifiedAtMillis + 1)
            catalog.updateLibrary(listOf(songs.first(), changed))
            assertNull(catalog.adjustment(changed))
            assertNull(catalog.adjustment(songs.first())?.album)
            assertNotNull(catalog.adjustment(songs.first())?.track)
            catalog.updateLibrary(songs.take(1))
            assertNull(catalog.adjustment(songs.first())?.album)
        } finally {
            database.close()
            directory.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }
}

private fun File.writeTone(seconds: Int, amplitude: Double) {
    val rate = 48_000
    val size = rate * seconds * Short.SIZE_BYTES
    val buffer = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
    buffer.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * Short.SIZE_BYTES)
    buffer.putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
    repeat(rate * seconds) { frame ->
        buffer.putShort((32_768 * amplitude * sin(2 * PI * 1_000 * frame / rate)).roundToInt().toShort())
    }
    writeBytes(buffer.array())
}
