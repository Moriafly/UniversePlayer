package com.moriafly.universeplayer.data.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moriafly.universeplayer.data.PlayerDatabase
import com.moriafly.universeplayer.data.library.AudioFileChanged
import com.moriafly.universeplayer.data.library.EditableTag
import com.moriafly.universeplayer.data.library.LocalMusicImport
import com.moriafly.universeplayer.data.library.MusicLibraryRepository
import com.moriafly.universeplayer.data.library.TagChanges
import com.moriafly.universeplayer.data.library.TrackTagEditor
import com.moriafly.universeplayer.data.library.audioFileStamp
import com.moriafly.universeplayer.playback.AudioPlayer
import com.moriafly.universeplayer.playback.MeasuredReplayGain
import com.moriafly.universeplayer.playback.ReplayGainAdjustment
import com.moriafly.universeplayer.playback.ReplayGainMode
import com.moriafly.universeplayer.playback.ReplayGainSettings
import com.moriafly.universeplayer.playback.inspectAudioFile
import com.moriafly.universeplayer.playback.readEmbeddedReplayGain
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagState
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagWork
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayGainTagBatchTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun writesScannedTrackAndAlbumTagsKeepsAudioAndCanRetry() = runBlocking {
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "replay-gain-tags-").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir(): File = directory
        }
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        val name = "gain-tags-test-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(context, library)
            val editor = TrackTagEditor(context)
            val files = listOf(directory.resolve("A.wav"), directory.resolve("B.wav"))
            val payloads = listOf(tone(0.2), tone(0.4))
            val uris = files.zip(payloads).map { (file, payload) ->
                file.writeBytes(wav(payload))
                Uri.fromFile(file).also { uri ->
                    editor.write(uri, "wav", TagChanges(mapOf(EditableTag.ALBUM to "ReplayGain test album")))
                }
            }
            assertEquals(2, importer.files(uris).imported)
            val original = library.observeSongs().first()
            library.toggleFavorite(original.first().id)
            scanReplayGain(context, preferences, original).last()
            val batch = ReplayGainTagBatch(context, preferences, library, importer, editor)
            val plan = batch.prepare(original)
            assertEquals(2, plan.entries.size)
            assertEquals(0, plan.unavailable)
            assertEquals(setOf(original.first().albumId), batch.albumsStillCurrent(plan, plan.entries, emptyMap()))

            val refreshed = plan.entries.associate { entry ->
                val result = batch.write(entry, entry.uri)
                assertEquals(ReplayGainTagOutcome.WRITTEN, result.outcome)
                entry.song.id to checkNotNull(result.refreshedSong)
            }
            batch.finish(plan, refreshed)
            files.zip(payloads).forEach { (file, payload) -> assertArrayEquals(payload, wavAudio(file.readBytes())) }

            val first = inspectAudioFile(app.contentResolver, uris.first(), ReplayGainFields).tags
            val second = inspectAudioFile(app.contentResolver, uris.last(), ReplayGainFields).tags
            assertEquals(first["replaygain_album_gain"], second["replaygain_album_gain"])
            assertNotNull(first["replaygain_album_gain"])
            assertNotNull(first["replaygain_album_peak"])
            assertTrue(first["replaygain_track_gain"] != second["replaygain_track_gain"])
            assertEquals(0.40, checkNotNull(second["replaygain_track_peak"]).toDouble(), 0.002)
            assertEquals("ReplayGain test album", editor.readFields(uris.first())[EditableTag.ALBUM])
            val current = library.observeSongs().first()
            assertEquals(original.map { it.id }, current.map { it.id })
            assertTrue(current.first().isFavorite)

            val again = batch.prepare(current)
            val bytesBeforeRetry = files.map(File::readBytes)
            assertEquals(2, again.entries.size)
            for (entry in again.entries) {
                assertEquals(ReplayGainTagOutcome.UNCHANGED, batch.write(entry, entry.uri).outcome)
            }
            bytesBeforeRetry.zip(files).forEach { (bytes, file) -> assertArrayEquals(bytes, file.readBytes()) }

            files.last().writeBytes(wav(tone(0.3)))
            val externallyChanged = files.last().readBytes()
            assertTrue(batch.albumsStillCurrent(again, again.entries, emptyMap()).isEmpty())
            assertEquals(ReplayGainTagOutcome.SKIPPED, batch.write(again.entries.last(), uris.last()).outcome)
            assertArrayEquals(externallyChanged, files.last().readBytes())
            val afterChange = batch.prepare(current)
            assertEquals(1, afterChange.entries.size)
            assertNull(afterChange.entries.single().adjustment.album)
        } finally {
            database.close()
            directory.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun protectsSharedCueFilesAndRejectsDifferentTarget() = runBlocking {
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "replay-gain-cue-").toFile()
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        val name = "gain-cue-write-test-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val file = directory.resolve("disc.wav").apply { writeBytes(wav(tone(0.2))) }
            val uri = Uri.fromFile(file)
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(app, library)
            val editor = TrackTagEditor(app)
            assertEquals(1, importer.files(listOf(uri)).imported)
            val song = library.observeSongs().first().single()
            val cue = song.copy(id = UUID.randomUUID(), isCueTrack = true, durationMillis = 750L)
            val change = ReplayGainAdjustment(-4.0, 0.2)
            ReplayGainCatalog.Scan(preferences).apply {
                track(song, change)
                track(cue, change)
                publish()
            }
            val batch = ReplayGainTagBatch(app, preferences, library, importer, editor)
            assertEquals(2, batch.prepare(listOf(song, cue)).unavailable)
            assertTrue(batch.prepare(listOf(song, cue)).entries.isEmpty())

            val other = directory.resolve("other.wav").apply { writeBytes(wav(tone(0.35))) }
            val otherBytes = other.readBytes()
            val result = runCatching {
                editor.writeReplayGain(uri, Uri.fromFile(other), "wav", app.contentResolver.audioFileStamp(uri), MeasuredReplayGain(track = change))
            }
            assertTrue(result.isFailure)
            assertArrayEquals(otherBytes, other.readBytes())
        } finally {
            database.close()
            directory.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun writesOpusR128TagsAndRejectsAStaleSourceWithoutChangingIt() = runBlocking {
        val file = File.createTempFile("replay-r128-", ".opus", app.cacheDir)
        try {
            val audio = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("OpusHead".encodeToByteArray()).put(1).put(1).putShort(0).putInt(48_000).putShort(0).put(0)
            }.array()
            val comments = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("OpusTags".encodeToByteArray()).putInt(0).putInt(0)
            }.array()
            file.writeBytes(oggPage(0, 0L, 2, head) + oggPage(1, 0L, 0, comments) + oggPage(2, 960L, 4, audio))
            val uri = Uri.fromFile(file)
            val expected = app.contentResolver.audioFileStamp(uri)
            val editor = TrackTagEditor(app)
            assertTrue(editor.writeReplayGain(
                uri, uri, "opus", expected,
                MeasuredReplayGain(track = ReplayGainAdjustment(-4.25, 0.8), album = ReplayGainAdjustment(1.5, 0.9)),
            ))
            val after = file.readBytes()
            assertTrue(after.takeLast(audio.size).toByteArray().contentEquals(audio))
            val tags = inspectAudioFile(app.contentResolver, uri, ReplayGainFields + setOf("r128_track_gain", "r128_album_gain")).tags
            assertEquals("-2368", tags["r128_track_gain"])
            assertEquals("-896", tags["r128_album_gain"])
            assertTrue(ReplayGainFields.none(tags::containsKey))
            val error = runCatching {
                editor.writeReplayGain(uri, uri, "opus", expected, MeasuredReplayGain(track = ReplayGainAdjustment(3.0)))
            }.exceptionOrNull()
            assertTrue(error is AudioFileChanged)
            assertArrayEquals(after, file.readBytes())
        } finally {
            file.delete()
        }
    }

    @Test
    fun mediaStoreBatchWaitsForConfirmationAndPreservesThePcm() = runBlocking {
        val resolver = app.contentResolver
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        val name = "gain-media-write-test-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$name.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            val pcm = tone(0.25)
            val original = wav(pcm)
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(original) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(app, library)
            val editor = TrackTagEditor(app)
            assertEquals(1, importer.files(listOf(uri)).imported)
            val songs = library.observeSongs()
            val gain = ReplayGainAdjustment(2.2, 0.25)
            ReplayGainCatalog.Scan(preferences).apply {
                track(songs.first().single(), gain)
                publish()
            }
            val work = ReplayGainTagWork(
                resolver, CoroutineScope(coroutineContext + Dispatchers.Main.immediate),
                ReplayGainTagBatch(app, preferences, library, importer, editor), songs, MutableStateFlow(null),
            )
            withContext(Dispatchers.Main) { work.prepare() }
            val review = withTimeout(3_000) { work.state.first { it.status is ReplayGainTagState.Review }.status }
            assertEquals(ReplayGainTagState.Review(1, 0), review)
            assertArrayEquals(original, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })
            withContext(Dispatchers.Main) { work.dismissReview() }
            assertEquals(ReplayGainTagState.Idle, work.state.value.status)
            assertArrayEquals(original, checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() })

            withContext(Dispatchers.Main) { work.prepare() }
            withTimeout(3_000) { work.state.first { it.status is ReplayGainTagState.Review } }
            withContext(Dispatchers.Main) { work.confirm() }
            val complete = withTimeout(3_000) {
                work.state.first { it.status is ReplayGainTagState.Finished || it.status is ReplayGainTagState.Failed }.status
            } as ReplayGainTagState.Finished
            assertEquals(1, complete.report.written)
            assertEquals(0, complete.report.refreshFailed)
            assertArrayEquals(pcm, wavAudio(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }))
            assertEquals("+2.20 dB", inspectAudioFile(resolver, uri, ReplayGainFields).tags["replaygain_track_gain"])
        } finally {
            resolver.delete(uri, null, null)
            database.close()
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun singleTrackScanCanBeSavedOrWrittenWithoutReplacingAlbumOrNeighborValues() = runBlocking {
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "single-replay-gain-").toFile()
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        val name = "single-replay-gain-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val editor = TrackTagEditor(app)
            val payload = tone(0.2)
            val firstFile = directory.resolve("A.wav").apply { writeBytes(wav(payload)) }
            val secondFile = directory.resolve("B.wav").apply { writeBytes(wav(tone(0.4))) }
            val uris = listOf(Uri.fromFile(firstFile), Uri.fromFile(secondFile))
            for (uri in uris) editor.write(uri, "wav", TagChanges(mapOf(EditableTag.ALBUM to "Single scan")))
            val firstUri = uris.first()
            val fileAlbumGain = ReplayGainAdjustment(-5.0, 0.8)
            val oldTrackGain = ReplayGainAdjustment(-3.0, 0.7)
            editor.writeReplayGain(
                firstUri, firstUri, "wav", app.contentResolver.audioFileStamp(firstUri),
                MeasuredReplayGain(oldTrackGain, fileAlbumGain),
            )
            val settingsBefore = readEmbeddedReplayGain(app.contentResolver, firstUri)
            assertEquals(oldTrackGain, settingsBefore.track)
            assertEquals(fileAlbumGain, settingsBefore.album)
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(app, library)
            assertEquals(2, importer.files(uris).imported)
            val songs = library.observeSongs().first()
            val first = songs[0]
            val second = songs[1]
            val storedAlbum = ReplayGainAdjustment(-6.0, 0.45)
            val storedNeighbor = ReplayGainAdjustment(4.2, 0.4)
            ReplayGainCatalog.Scan(preferences).apply {
                track(second, storedNeighbor)
                album(checkNotNull(first.albumId), songs, storedAlbum)
                publish()
            }
            val work = ReplayGainTagWork(
                app.contentResolver, CoroutineScope(coroutineContext + Dispatchers.Main.immediate),
                ReplayGainTagBatch(app, preferences, library, importer, editor), library.observeSongs(), MutableStateFlow(null),
            )
            val measured = checkNotNull(LocalTrackAnalysis.replayGainSource(app, first).suggestedReplayGain)
            assertEquals(-1.0, measured.gainDb, 0.15)
            val original = firstFile.readBytes()
            val neighbor = secondFile.readBytes()
            withContext(Dispatchers.Main) { work.saveTrack(first, measured) }
            withTimeout(3_000) { work.state.first { it.status == ReplayGainTagState.SavedLocally } }
            val lookup = ReplayGainCatalog(preferences).apply { updateLibrary(songs) }
            assertEquals(measured, lookup.adjustment(first)?.track)
            assertEquals(storedAlbum, lookup.adjustment(first)?.album)
            assertEquals(storedNeighbor, lookup.adjustment(second)?.track)
            assertArrayEquals(original, firstFile.readBytes())

            withContext(Dispatchers.Main) { work.prepareTrack(first, measured) }
            val review = withTimeout(3_000) { work.state.first { it.status is ReplayGainTagState.Review } }
            assertEquals(first.id, review.trackId)
            assertEquals(ReplayGainTagState.Review(1, 0), review.status)
            assertArrayEquals(original, firstFile.readBytes())
            withContext(Dispatchers.Main) { work.confirm() }
            val result = withTimeout(3_000) {
                work.state.first { it.status is ReplayGainTagState.Finished }.status
            } as ReplayGainTagState.Finished
            assertEquals(1, result.report.written)
            assertEquals(first.id, result.refreshedTrack?.id)
            val tags = readEmbeddedReplayGain(app.contentResolver, firstUri)
            assertEquals(measured.gainDb, checkNotNull(tags.track).gainDb, 0.0051)
            assertEquals(fileAlbumGain, tags.album)
            assertArrayEquals(payload, wavAudio(firstFile.readBytes()))
            assertArrayEquals(neighbor, secondFile.readBytes())
            val refreshed = library.observeSongs().first()
            lookup.updateLibrary(refreshed)
            assertEquals(storedAlbum, lookup.adjustment(refreshed[0])?.album)
            assertEquals(storedNeighbor, lookup.adjustment(refreshed[1])?.track)
        } finally {
            database.close()
            directory.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }

    @Test
    fun cueSegmentUsesItsSavedTrackGainEvenWithAnEmbeddedFileTrackGain(): Unit = runBlocking {
        val directory = Files.createTempDirectory(app.cacheDir.toPath(), "cue-replay-gain-").toFile()
        val database = Room.inMemoryDatabaseBuilder(app, PlayerDatabase::class.java).build()
        val name = "cue-replay-gain-${UUID.randomUUID()}"
        val preferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(app).apply {
                setUsesAudioFocus(false)
                setReplayGain(ReplayGainSettings(mode = ReplayGainMode.TRACK))
            }
        }
        try {
            val editor = TrackTagEditor(app)
            val file = directory.resolve("Audio.wav").apply { writeBytes(wav(tone(0.2))) }
            val uri = Uri.fromFile(file)
            editor.writeReplayGain(
                uri, uri, "wav", app.contentResolver.audioFileStamp(uri),
                MeasuredReplayGain(track = ReplayGainAdjustment(6.0, 0.2)),
            )
            val cue = directory.resolve("Disc.cue").apply {
                writeText("""
                    TITLE "Disc"
                    FILE "Audio.wav" WAVE
                      TRACK 01 AUDIO
                        TITLE "First"
                        INDEX 01 00:00:00
                      TRACK 02 AUDIO
                        TITLE "Second"
                        INDEX 01 00:00:37
                """.trimIndent())
            }
            val library = MusicLibraryRepository(database)
            val importer = LocalMusicImport(app, library)
            assertEquals(2, importer.files(listOf(uri, Uri.fromFile(cue))).imported)
            val songs = library.observeSongs().first()
            val first = songs.first { it.trackNumber == 1 }
            assertTrue(first.isCueTrack)
            val measurement = checkNotNull(LocalTrackAnalysis.replayGainSource(app, first).suggestedReplayGain)
            val batch = ReplayGainTagBatch(app, preferences, library, importer, editor)
            val unchanged = file.readBytes()
            assertTrue(batch.saveTrack(first, measurement))
            assertTrue(batch.prepareTrack(songs, first, measurement).entries.isEmpty())
            val measured = checkNotNull(ReplayGainCatalog(preferences).adjustment(first))
            assertEquals(measurement, measured.track)
            assertArrayEquals(unchanged, file.readBytes())

            withContext(Dispatchers.Main) {
                player.load(uri, measuredReplayGain = measured)
                player.play()
            }
            val whole = withTimeout(3_000) { checkNotNull(player.spectrumLevels.first { it != null }).max() }
            withContext(Dispatchers.Main) {
                player.load(uri, range = checkNotNull(first.playbackRange), measuredReplayGain = measured)
                player.play()
            }
            val split = withTimeout(3_000) { checkNotNull(player.spectrumLevels.first { it != null }).max() }
            assertEquals(6.0 - measurement.gainDb, (whole - split) * 66.0, 0.25)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            database.close()
            directory.deleteRecursively()
            app.deleteSharedPreferences(name)
        }
    }

    private fun tone(amp: Double): ByteArray = ByteBuffer.allocate(48_000 * Short.SIZE_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(48_000) { frame -> putShort((amp * 32768 * sin(2 * PI * frame / 48)).roundToInt().toShort()) }
        }.array()

    private fun wav(data: ByteArray): ByteArray = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".encodeToByteArray()).putInt(36 + data.size).put("WAVEfmt ".encodeToByteArray())
        putInt(16).putShort(1).putShort(1).putInt(48_000).putInt(96_000).putShort(2).putShort(16)
        put("data".encodeToByteArray()).putInt(data.size).put(data)
    }.array()

    private fun wavAudio(bytes: ByteArray): ByteArray {
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        input.position(12)
        while (input.remaining() >= 8) {
            val kind = ByteArray(4).also(input::get).decodeToString()
            val size = input.int
            if (kind == "data") return ByteArray(size).also(input::get)
            input.position(input.position() + size + size % 2)
        }
        error("WAV data chunk missing")
    }

    private fun oggPage(sequence: Int, position: Long, flags: Byte, packet: ByteArray): ByteArray {
        val page = ByteBuffer.allocate(28 + packet.size).order(ByteOrder.LITTLE_ENDIAN)
        page.put("OggS".encodeToByteArray()).put(0).put(flags).putLong(position).putInt(19).putInt(sequence)
        page.putInt(0).put(1).put(packet.size.toByte()).put(packet)
        var checksum = 0
        for (value in page.array()) {
            checksum = checksum xor ((value.toInt() and 0xff) shl 24)
            repeat(8) { checksum = (checksum shl 1) xor if (checksum < 0) 0x04c11db7 else 0 }
        }
        page.putInt(22, checksum)
        return page.array()
    }

    private companion object {
        val ReplayGainFields = setOf("replaygain_track_gain", "replaygain_track_peak", "replaygain_album_gain", "replaygain_album_peak")
    }
}
