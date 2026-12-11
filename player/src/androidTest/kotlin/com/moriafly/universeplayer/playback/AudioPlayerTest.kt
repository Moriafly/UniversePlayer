package com.moriafly.universeplayer.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class AudioPlayerTest {
    @Test
    fun exclusivePreferenceFallsBackToAndroidWithoutAnAttachedDac() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(android.hardware.usb.UsbManager::class.java)
        org.junit.Assume.assumeTrue(manager.playbackDevices().isEmpty())
        val file = File.createTempFile("usb-pcm-fallback-", ".wav", context.cacheDir)
        file.writeBytes(pcmWav(ByteArray(48_000 * 4)))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setUsbPcmPreferred(true)
                load(Uri.fromFile(file))
                play()
            }
        }
        try {
            val playing = withTimeout(3_000) { player.state.first { it.phase == PlaybackPhase.PLAYING } }
            assertEquals(PlaybackFormat.Pcm(48_000, 2, fromDsd = false), playing.format)
            assertTrue(!playing.usbPcmVerified)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    @Test
    fun appliesCrossfeedOnLivePcmAndKeepsItAcrossSeek() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("crossfeed-output", ".wav", context.cacheDir)
        val pcm = ByteBuffer.allocate(7 * 48_000 * 2 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(7 * 48_000) { frame ->
            val sample = (16_384 * sin(2 * PI * 46.875 * frame / 48_000)).roundToInt().toShort()
            pcm.putShort(sample).putShort((-sample).toShort())
        }
        file.writeBytes(pcmWav(pcm.array()))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                load(Uri.fromFile(file))
                play()
            }
        }
        try {
            val original = withTimeout(3_000) { player.spectrumLevels.first { it != null } }!!.max()
            withContext(Dispatchers.Main) { player.setCrossfeed(CrossfeedSettings(CrossfeedPreset.STRONG, mixPercent = 75)) }
            val processed = player.spectrumAfterAudioSettles()
            assertEquals(8.1, (original - processed) * 66.0, 0.5)
            withContext(Dispatchers.Main) { player.seekTo(1_000L) }
            val afterSeek = withTimeout(3_000) { player.spectrumLevels.first { it != null } }!!.max()
            assertEquals(processed, afterSeek, 0.009f)
            withContext(Dispatchers.Main) { player.setCrossfeed(CrossfeedSettings()) }
            val restored = player.spectrumAfterAudioSettles()
            assertEquals(original, restored, 0.003f)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    @Test
    fun appliesMeasuredGainDuringPlaybackAndKeepsItAcrossSeek() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("replay-gain-output", ".wav", context.cacheDir)
        val frames = 4 * 48_000
        val pcm = ByteBuffer.allocate(frames * 2 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { frame ->
            val sample = (16_384 * sin(2 * PI * 375 * frame / 48_000)).roundToInt().toShort()
            pcm.putShort(sample).putShort(sample)
        }
        file.writeBytes(pcmWav(pcm.array()))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setReplayGain(ReplayGainSettings(mode = ReplayGainMode.TRACK, preampDb = 3))
                load(Uri.fromFile(file))
                play()
            }
        }
        try {
            val original = withTimeout(3_000) { player.spectrumLevels.first { it != null } }!!.max()
            withContext(Dispatchers.Main) {
                player.setMeasuredReplayGain(MeasuredReplayGain(track = ReplayGainAdjustment(-12.0)))
            }
            val normalized = player.spectrumAfterAudioSettles()
            assertEquals(9.0, (original - normalized) * 66.0, 0.2)
            withContext(Dispatchers.Main) {
                player.seekTo(1_000L)
            }
            val afterSeek = withTimeout(3_000) { player.spectrumLevels.first { it != null } }!!.max()
            assertEquals(normalized, afterSeek, 0.003f)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    private suspend fun AudioPlayer.spectrumAfterAudioSettles(): Float = withTimeout(3_000) {
        // A spectrum window can still include PCM captured before a live settings change.
        val afterTransition = state.value.renderedAudioMillis + 300L
        state.first { it.renderedAudioMillis >= afterTransition }
        checkNotNull(spectrumLevels.first { it != null }).max()
    }

    @Test
    fun adjacentRangesTransitionOnTheSameOutputAndStopAtTheSecondBoundary() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("adjacent-tracks", ".wav", context.cacheDir)
        file.writeBytes(pcmWav(ByteArray(4 * 48_000 * 4)))
        val uri = Uri.fromFile(file)
        val transitions = Channel<TrackTransition>(1)
        val next = TrackTransition(2, uri, overlapMillis = 0, range = PlaybackRange(1_500, 2_400))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context) { transitions.trySend(it).isSuccess }.apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(next)
                load(uri, range = PlaybackRange(500, 1_500))
                play()
            }
        }
        try {
            assertEquals(next, withTimeout(3_000) { transitions.receive() })
            val end = withTimeout(4_000) { player.state.first { it.phase == PlaybackPhase.ENDED } }
            assertEquals(2_400L, end.durationMillis)
            assertEquals(2_400L, end.positionMillis)
            assertTrue(end.renderedAudioMillis in 1_875..1_925)
            withContext(Dispatchers.Main) {
                player.seekTo(700)
                assertEquals(1_500L, player.state.value.positionMillis)
            }
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    @Test
    fun boundedPlaybackStopsAtTheSegmentEndAndRestartsFromItsStart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("bounded-track", ".wav", context.cacheDir)
        file.writeBytes(pcmWav(ByteArray(4 * 48_000 * 4)))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                load(Uri.fromFile(file), range = PlaybackRange(1_200, 1_700))
                assertEquals(1_200L, state.value.positionMillis)
                seekTo(0)
                assertEquals(1_200L, state.value.positionMillis)
                seekTo(3_000)
                assertEquals(1_699L, state.value.positionMillis)
                seekTo(1_200)
                play()
            }
        }
        try {
            val firstEnd = withTimeout(3_000) { player.state.first { it.phase == PlaybackPhase.ENDED } }
            assertEquals(1_700L, firstEnd.positionMillis)
            assertEquals(1_700L, firstEnd.durationMillis)
            assertTrue(firstEnd.renderedAudioMillis in 480..520)
            withContext(Dispatchers.Main) {
                player.play()
                assertEquals(1_200L, player.state.value.positionMillis)
            }
            val replayEnd = withTimeout(3_000) { player.state.first { it.phase == PlaybackPhase.ENDED } }
            assertEquals(1_700L, replayEnd.positionMillis)
            assertTrue(replayEnd.renderedAudioMillis - firstEnd.renderedAudioMillis in 480..520)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            file.delete()
        }
    }

    @Test
    fun crossfadeMixesBothStreamsAcrossBufferBoundaries() {
        fun pcm(vararg values: Float): ByteBuffer = ByteBuffer.allocateDirect(values.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .apply { values.forEach(::putFloat); flip() }

        val fade = PcmCrossfade(channels = 1, lengthFrames = 5, incoming = pcm(0.4f, 0.4f, 0.4f, 0.4f, 0.4f, 0.9f))
        val first = pcm(0.1f, 0.2f, 0.2f, 0.2f)
        fade.mix(first, startFrame = 1, outgoingGain = 1.0, incomingGain = 1.0)
        assertEquals(0.1f, first.getFloat(0), 0.00001f)
        assertEquals(0.2f, first.getFloat(4), 0.00001f)
        assertEquals(0.424264f, first.getFloat(12), 0.00001f)

        val last = pcm(0.2f, 0.2f, 0.3f)
        fade.mix(last, startFrame = 0, outgoingGain = 1.0, incomingGain = 1.0)
        assertEquals(2 * Float.SIZE_BYTES, last.remaining())
        assertEquals(0.4f, last.getFloat(4), 0.00001f)
        assertTrue(fade.finished)
        assertEquals(0.9f, fade.remainingIntro().order(ByteOrder.nativeOrder()).getFloat(), 0.00001f)
    }

    @Test
    fun crossfadeKeepsAnActiveOutputAndSeekUsesTheIncomingFile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = File.createTempFile("fade-out", ".wav", context.cacheDir)
        val second = File.createTempFile("fade-in", ".wav", context.cacheDir)
        first.writeBytes(pcmWav(ByteArray(3 * 48_000 * 4)))
        second.writeBytes(pcmWav(data = ByteArray(7 * 44_100 * 2), sampleRateHz = 44_100, channels = 1))
        val accepted = Channel<TrackTransition>(1)
        val target = TrackTransition(key = 2, uri = Uri.fromFile(second), overlapMillis = 1_000)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context) { accepted.trySend(it).isSuccess }.apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(target)
                load(Uri.fromFile(first))
                play()
            }
        }

        try {
            assertEquals(target, withTimeout(5_000) { accepted.receive() })
            val incoming = withTimeout(2_000) { player.state.first { it.durationMillis == 7_000L && it.positionMillis > 100 } }
            assertEquals(PlaybackPhase.PLAYING, incoming.phase)
            assertEquals(PlaybackFormat.Pcm(48_000, 2, false), incoming.format)

            val paused = withContext(Dispatchers.Main) { player.pause(); player.state.value.positionMillis }
            delay(300)
            assertEquals(PlaybackPhase.PAUSED, player.state.value.phase)
            assertEquals(paused, player.state.value.positionMillis)
            withContext(Dispatchers.Main) { player.play() }
            withTimeout(2_000) { player.state.first { it.positionMillis > paused + 300 } }

            withContext(Dispatchers.Main) { player.seekTo(2_500) }
            val seeked = withTimeout(2_000) {
                player.state.first { it.phase == PlaybackPhase.PLAYING && it.positionMillis >= 2_500 }
            }
            assertEquals(PlaybackFormat.Pcm(44_100, 1, false), seeked.format)
            assertEquals(7_000L, seeked.durationMillis)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            first.delete()
            second.delete()
        }
    }

    @Test
    fun unloadingAQueueClearsItsSourceAndPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("queue-source", ".wav", context.cacheDir)
        file.writeBytes(pcmWav(ByteArray(3 * 48_000 * 4)))
        try {
            withContext(Dispatchers.Main) {
                AudioPlayer(context).use { player ->
                    player.setUsesAudioFocus(false)
                    player.load(Uri.fromFile(file), positionMillis = 1_200, durationMillis = 3_000)
                    player.setUpcomingTransition(TrackTransition(2, Uri.fromFile(file), overlapMillis = 1_000))
                    player.unload()
                    player.play()
                    assertEquals(PlaybackPhase.EMPTY, player.state.value.phase)
                    assertEquals(0L, player.state.value.positionMillis)
                    assertEquals(0L, player.state.value.durationMillis)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun smartMixTrimsQuietEdgesAndAlignsCompatibleBeats() {
        val format = DecodedFormat.Pcm(sampleRateHz = 1_000, channels = 1, fromDsd = false)
        fun audio(signal: (Int) -> Float): ByteBuffer = ByteBuffer.allocateDirect(8_000 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).apply {
                repeat(8_000) { putFloat(signal(it)) }
                flip()
            }
        val trim = AdaptiveTransition.plan(
            tail = audio { if (it < 7_530) 0.25f else 0f },
            intro = audio { if (it < 340) 0f else 0.25f },
            format = format,
            maxOverlapMillis = 6_000,
        )
        assertEquals(CrossfadeCue(overlapMillis = 1_500, skipIntroMillis = 340, trimTailMillis = 470), trim)

        fun beat(phase: Int, period: Int) = audio { millis ->
            if (Math.floorMod(millis - phase, period) < 30) 0.6f else 0.02f
        }
        val aligned = AdaptiveTransition.plan(beat(100, 500), beat(320, 500), format, maxOverlapMillis = 6_000)
        assertEquals(4_220L, aligned.overlapMillis)
        val matched = AdaptiveTransition.plan(beat(100, 500), beat(320, 520), format, maxOverlapMillis = 6_000)
        assertEquals(1.04, matched.incomingSpeed, 0.000001)
        assertEquals(4_208L, matched.overlapMillis)
        val unmatched = AdaptiveTransition.plan(beat(100, 500), beat(320, 620), format, maxOverlapMillis = 6_000)
        assertEquals(1_500L, unmatched.overlapMillis)
    }

    @Test
    fun tempoMatchingPublishesTheMediaClockAndSeekingReturnsToNativeSpeed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outgoing = File.createTempFile("beat-out", ".wav", context.cacheDir)
        val incoming = File.createTempFile("beat-in", ".wav", context.cacheDir)
        val rate = 16_000
        fun beatTrack(seconds: Int, intervalMillis: Int): ByteArray {
            val samples = ByteBuffer.allocate(seconds * rate * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(seconds * rate) { frame ->
                val millis = frame * 1_000 / rate
                val amplitude = if (millis % intervalMillis < 35) 13_000 else 900
                samples.putShort((if (frame % 36 < 18) amplitude else -amplitude).toShort())
            }
            return pcmWav(data = samples.array(), sampleRateHz = rate, channels = 1)
        }
        outgoing.writeBytes(beatTrack(seconds = 9, intervalMillis = 500))
        incoming.writeBytes(beatTrack(seconds = 15, intervalMillis = 530))
        val target = TrackTransition(key = 2, uri = Uri.fromFile(incoming), overlapMillis = 6_000, adaptive = true)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(target)
                load(Uri.fromFile(outgoing))
                play()
            }
        }
        try {
            val matching = withTimeout(9_000) { player.state.first { it.mix == PlaybackMix.TEMPO_MATCH } }
            assertEquals(15_000L, matching.durationMillis)
            assertEquals(PlaybackPhase.PLAYING, matching.phase)
            assertTrue("Reported speed ${matching.playbackSpeed}", matching.playbackSpeed > 1.035f)
            withTimeout(2_000) { player.state.first { it.positionMillis > 400 && it.mix == PlaybackMix.TEMPO_MATCH } }
            withContext(Dispatchers.Main) { player.setPlaybackRate(PlaybackRate(speedPercent = 125)) }
            withTimeout(2_000) { player.state.first { it.mix == PlaybackMix.TEMPO_MATCH && it.playbackSpeed > 1.29f } }

            val paused = withContext(Dispatchers.Main) {
                player.pause()
                player.state.value.positionMillis
            }
            delay(200)
            assertEquals(paused, player.state.value.positionMillis)
            withContext(Dispatchers.Main) { player.play() }
            withTimeout(2_000) { player.state.first { it.positionMillis > paused + 200 } }

            withContext(Dispatchers.Main) { player.seekTo(8_000) }
            val seeked = withTimeout(3_000) {
                player.state.first { it.phase == PlaybackPhase.PLAYING && it.positionMillis >= 8_000 }
            }
            assertEquals(15_000L, seeked.durationMillis)
            assertEquals(1.25f, seeked.playbackSpeed, 0f)
            assertEquals(null, seeked.mix)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            outgoing.delete()
            incoming.delete()
        }
    }

    @Test
    fun manualRateChangesTheSourceClockAndCanBeSetWhilePaused(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File.createTempFile("manual-rate", ".wav", context.cacheDir)
        audio.writeBytes(pcmWav(ByteArray(12 * 192_000)))
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setPlaybackRate(PlaybackRate(speedPercent = 200))
                load(Uri.fromFile(audio))
                play()
            }
        }
        try {
            val fast = withTimeout(4_000) {
                player.state.first { it.playbackSpeed == 2f && it.positionMillis >= 300 }
            }
            delay(650)
            val atSpeed = player.state.value
            assertTrue("The PCM head must consume source frames faster at 2×", atSpeed.positionMillis - fast.positionMillis >= 950)
            assertTrue(
                "Audio output time is independent of source speed",
                atSpeed.renderedAudioMillis - fast.renderedAudioMillis in 400..900,
            )

            withContext(Dispatchers.Main) { player.setPlaybackRate(PlaybackRate(speedPercent = 50, pitchSemitones = 6)) }
            val slow = withTimeout(2_000) { player.state.first { it.playbackSpeed == 0.5f && !it.rateAdjustmentRejected } }
            delay(650)
            val delta = player.state.value.positionMillis - slow.positionMillis
            assertTrue("0.5× advanced $delta milliseconds", delta in 140..500)

            val paused = withContext(Dispatchers.Main) {
                player.pause()
                player.setPlaybackRate(PlaybackRate(speedPercent = 175, pitchSemitones = -7))
                player.state.value
            }
            delay(250)
            assertEquals(PlaybackPhase.PAUSED, player.state.value.phase)
            assertEquals(paused.positionMillis, player.state.value.positionMillis)
            assertEquals(paused.renderedAudioMillis, player.state.value.renderedAudioMillis)
            withContext(Dispatchers.Main) { player.seekTo(6_000L) }
            assertEquals(paused.renderedAudioMillis, player.state.value.renderedAudioMillis)
            withContext(Dispatchers.Main) { player.play() }
            withTimeout(2_000) {
                player.state.first {
                    it.phase == PlaybackPhase.PLAYING && it.playbackSpeed == 1.75f && it.positionMillis > 6_000L
                }
            }
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            audio.delete()
        }
    }

    @Test
    fun smartMixBeginsTheIncomingTrackAtItsAudibleOpening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = File.createTempFile("smart-out", ".wav", context.cacheDir)
        val second = File.createTempFile("smart-in", ".wav", context.cacheDir)
        fun samples(seconds: Int, active: (Int) -> Boolean): ByteArray {
            return ByteBuffer.allocate(seconds * 48_000 * Short.SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN).apply {
                    repeat(seconds * 48_000) { frame ->
                        putShort(if (active(frame / 48)) 2_000 else 0)
                    }
                }.array()
        }
        first.writeBytes(pcmWav(data = samples(3) { it < 2_600 }, channels = 1))
        second.writeBytes(pcmWav(data = samples(5) { it >= 350 }, channels = 1))
        val target = TrackTransition(key = 2, uri = Uri.fromFile(second), overlapMillis = 6_000, adaptive = true)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(target)
                load(Uri.fromFile(first))
                play()
            }
        }
        try {
            val incoming = withTimeout(4_000) { player.state.first { it.durationMillis == 5_000L } }
            assertEquals(PlaybackPhase.PLAYING, incoming.phase)
            assertEquals(350L, incoming.positionMillis)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            first.delete()
            second.delete()
        }
    }

    @Test
    fun stalledPrefetchDoesNotHoldNaturalEnd() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File.createTempFile("fade-stalled", ".wav", context.cacheDir)
        wav.writeBytes(pcmWav(ByteArray(2 * 192_000)))
        val gate = StalledAudioProvider.OpenGate(wav)
        StalledAudioProvider.gate = gate
        var accepted = false
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context) { accepted = true; true }.apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(
                    TrackTransition(
                        key = 2,
                        uri = Uri.parse("content://com.moriafly.universeplayer.playback.test.stalled-audio/track"),
                        overlapMillis = 1_000,
                    ),
                )
                load(Uri.fromFile(wav))
                play()
            }
        }
        try {
            assertTrue(gate.started.await(3, TimeUnit.SECONDS))
            val ended = withTimeout(4_000) { player.state.first { it.phase == PlaybackPhase.ENDED } }
            assertEquals(2_000L, ended.positionMillis)
            assertEquals(1L, gate.resume.count)
            assertEquals(false, withContext(Dispatchers.Main) { accepted })
        } finally {
            gate.resume.countDown()
            withContext(Dispatchers.Main) { player.close() }
            wav.delete()
        }
    }

    @Test
    fun changingUpcomingTrackWhileItIsBeingPreparedUsesTheReplacement() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = File.createTempFile("transition-original", ".wav", context.cacheDir)
        val replacement = File.createTempFile("transition-replacement", ".wav", context.cacheDir)
        original.writeBytes(pcmWav(ByteArray(3 * 192_000)))
        replacement.writeBytes(pcmWav(ByteArray(5 * 192_000)))
        val gate = StalledAudioProvider.OpenGate(original)
        StalledAudioProvider.gate = gate
        val accepted = Channel<TrackTransition>(1)
        val pending = TrackTransition(
            key = 2,
            uri = Uri.parse("content://com.moriafly.universeplayer.playback.test.stalled-audio/track"),
            overlapMillis = 1_000,
        )
        val next = TrackTransition(key = 3, uri = Uri.fromFile(replacement), overlapMillis = 1_000)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context) { accepted.trySend(it).isSuccess }.apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(pending)
                load(Uri.fromFile(original))
                play()
            }
        }
        try {
            assertTrue(gate.started.await(3, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) { player.setUpcomingTransition(next) }
            assertEquals(next, withTimeout(5_000) { accepted.receive() })
            assertEquals(1L, gate.resume.count)
        } finally {
            gate.resume.countDown()
            withContext(Dispatchers.Main) { player.close() }
            original.delete()
            replacement.delete()
        }
    }

    @Test
    fun gaplessPlaybackAppendsCompatiblePcmAtTheActualEnd() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = File.createTempFile("gapless-out", ".wav", context.cacheDir)
        val second = File.createTempFile("gapless-in", ".wav", context.cacheDir)
        first.writeBytes(pcmWav(ByteArray(2 * 192_000)))
        second.writeBytes(pcmWav(ByteArray(4 * 192_000)))
        val target = TrackTransition(key = 2, uri = Uri.fromFile(second), overlapMillis = 0)
        val player = withContext(Dispatchers.Main) {
            AudioPlayer(context).apply {
                setUsesAudioFocus(false)
                setUpcomingTransition(target)
                load(Uri.fromFile(first))
                play()
            }
        }
        try {
            withTimeout(4_000) {
                player.state.first { it.durationMillis == 2_000L && it.positionMillis >= 1_750 }
            }
            val incoming = withTimeout(2_000) { player.state.first { it.durationMillis == 4_000L } }
            assertEquals(PlaybackPhase.PLAYING, incoming.phase)
            assertEquals(PlaybackFormat.Pcm(48_000, 2, false), incoming.format)
            assertTrue(incoming.positionMillis < 350)
        } finally {
            withContext(Dispatchers.Main) { player.close() }
            first.delete()
            second.delete()
        }
    }

    @Test
    fun stalledSourceOpenDoesNotHoldTheNextTracksOutput() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val wav = File.createTempFile("next-track", ".wav", context.cacheDir)
        wav.writeBytes(pcmWav(ByteArray(192_000)))
        val gate = StalledAudioProvider.OpenGate(wav)
        StalledAudioProvider.gate = gate

        val player = withContext(Dispatchers.Main) { AudioPlayer(context) }
        try {
            withContext(Dispatchers.Main) {
                player.load(Uri.parse("content://com.moriafly.universeplayer.playback.test.stalled-audio/track"))
                player.play()
            }
            assertTrue(gate.started.await(3, TimeUnit.SECONDS))
            withContext(Dispatchers.Main) {
                player.load(Uri.fromFile(wav))
                player.play()
            }
            val playing = withTimeout(4_000) {
                player.state.first { it.phase == PlaybackPhase.PLAYING || it.phase == PlaybackPhase.FAILED }
            }
            assertEquals(PlaybackPhase.PLAYING, playing.phase)
            assertEquals(
                PlaybackFormat.Pcm(
                    sampleRateHz = 48_000,
                    channels = 2,
                    fromDsd = false,
                ),
                playing.format,
            )
            assertEquals(1L, gate.resume.count)
        } finally {
            gate.resume.countDown()
            withContext(Dispatchers.Main) { player.close() }
            wav.delete()
        }
    }
}

class StalledAudioProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val request = gate
        request.started.countDown()
        if (!request.resume.await(10, TimeUnit.SECONDS)) {
            throw FileNotFoundException("Timed out waiting for the test to finish")
        }
        return ParcelFileDescriptor.open(request.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "audio/wav"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    internal class OpenGate(val file: File) {
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
    }

    companion object {
        @Volatile
        internal lateinit var gate: OpenGate
    }
}
