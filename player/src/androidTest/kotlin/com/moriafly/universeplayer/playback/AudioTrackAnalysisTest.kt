package com.moriafly.universeplayer.playback

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioTrackAnalysisTest {
    @Test
    fun measuresKnownLoudnessTrimsTheCueRangeAndCountsBothIntegerRails(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("analysis-range-", ".wav", context.cacheDir)
        val rate = 48_000
        val pcm = ByteBuffer.allocate(6 * rate * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        pcm.putShort(0, Short.MAX_VALUE)
        pcm.putShort(2, Short.MIN_VALUE)
        for (frame in 60_000 until 228_000) {
            val level = sin(2 * PI * frame * 1_000 / rate) * 0.1
            pcm.putShort(frame * Short.SIZE_BYTES, (level * 32_768).roundToInt().toShort())
        }
        file.writeBytes(pcmWav(pcm.array(), channels = 1))
        try {
            val uri = Uri.fromFile(file)
            val progress = mutableListOf<Int?>()
            val section = analyzeAudioTrack(context.contentResolver, uri, PlaybackRange(1_000, 5_000), onProgress = progress::add)
            assertEquals(48_000, section.sampleRateHz)
            assertEquals(192_000L, section.frameCount)
            assertEquals(file.length(), section.sourceSizeBytes)
            assertEquals(16, section.integerBitDepth)
            assertEquals(1, section.channels.size)
            assertEquals(-23.0, checkNotNull(section.integratedLufs), 0.4)
            val histogram = checkNotNull(section.loudnessHistogram)
            assertEquals(37, histogram.binCounts.filterIndexed { index, _ -> index % 2 != 0 }.sum())
            assertEquals(checkNotNull(section.integratedLufs), checkNotNull(LoudnessHistogram.integratedLufs(listOf(histogram))), 0.12)
            assertEquals(-23.0, checkNotNull(section.maxMomentaryLufs), 0.15)
            assertEquals(-23.0, checkNotNull(section.maxShortTermLufs), 0.15)
            assertEquals(-20.0, checkNotNull(section.truePeakDbtp), 0.1)
            assertEquals(4.26, checkNotNull(section.estimatedDynamicRangeDb), 0.1)
            assertEquals(0.25, section.leadingSilenceSeconds, 0.0001)
            assertEquals(0.25, section.trailingSilenceSeconds, 0.0001)
            assertEquals(0L, section.clippedSamples)
            assertEquals(0, progress.first())
            assertEquals(99, progress.last())
            val whole = analyzeAudioTrack(context.contentResolver, uri)
            assertEquals(2L, whole.clippedSamples)
            assertTrue(checkNotNull(whole.truePeakDbtp) >= 0.0)
        } finally {
            file.delete()
        }
    }

    @Test
    fun retainsAllSurroundChannelsAndIgnoresLfeOnlyForLoudness(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("analysis-surround-", ".wav", context.cacheDir)
        try {
            val rate = 48_000
            val pcm = ByteBuffer.allocate(4 * rate * 6 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(4 * rate) { frame ->
                val level = (sin(2 * PI * frame * 125 / rate) * 4_096).roundToInt().toShort()
                pcm.putShort((frame * 6 + 3) * Short.SIZE_BYTES, level)
            }
            file.writeBytes(pcmWav(pcm.array(), channels = 6))
            val report = analyzeAudioTrack(context.contentResolver, Uri.fromFile(file))
            assertEquals(6, report.channels.size)
            assertNull(report.integratedLufs)
            assertTrue(checkNotNull(report.loudnessHistogram).binCounts.isEmpty())
            assertNull(report.loudnessRangeLu)
            assertEquals(-18.06, checkNotNull(report.channels[3].samplePeakDbfs), 0.02)
            assertEquals(1, report.channels.count { it.samplePeakDbfs != null })
            val graph = checkNotNull(report.spectrogram)
            assertEquals(6, graph.channelViews)
            assertSpectrumPeak(graph, 48_000 / graph.framesPerColumn, 3, hz = 125.0, db = -18f)
        } finally {
            file.delete()
        }
    }

    @Test
    fun detectsInterSampleOversWithoutReportingClippedPcmSamples(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("analysis-true-peak-", ".wav", context.cacheDir)
        try {
            val pcm = ByteBuffer.allocate(48_000 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(48_000) { frame ->
                val level = sin(PI * frame / 2 + PI / 4) * 1.12
                val ramp = minOf(frame, 47_999 - frame, 960) / 960.0
                pcm.putShort((level * ramp * 32_768).roundToInt().toShort())
            }
            file.writeBytes(pcmWav(pcm.array(), channels = 1))
            val report = analyzeAudioTrack(context.contentResolver, Uri.fromFile(file))
            assertEquals(0L, report.clippedSamples)
            assertTrue(checkNotNull(report.truePeakDbtp) > 0.5)
            assertTrue(checkNotNull(report.channels.single().samplePeakDbfs) < -1.5)
            assertNull(report.maxShortTermLufs)
        } finally {
            file.delete()
        }
    }

    @Test
    fun spectrogramTracksFrequencyChangesPerChannelAndAlignsToTheCueStart(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("analysis-spectrogram-", ".wav", context.cacheDir)
        val rate = 48_000
        try {
            val pcm = ByteBuffer.allocate(4 * rate * 2 * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            repeat(4 * rate) { frame ->
                val frequencies = if (frame < 2 * rate) 375 to 750 else 3_000 to 6_000
                val seconds = frame.toDouble() / rate
                val left = (sin(2 * PI * seconds * frequencies.first) * 16_384).roundToInt().toShort()
                val right = (sin(2 * PI * seconds * frequencies.second) * 8_192).roundToInt().toShort()
                pcm.putShort(left).putShort(right)
            }
            file.writeBytes(pcmWav(pcm.array()))
            val uri = Uri.fromFile(file)
            val full = checkNotNull(analyzeAudioTrack(context.contentResolver, uri).spectrogram)
            assertEquals(2, full.channelViews)
            assertEquals(24_000.0, full.maximumHz, 0.001)
            assertSpectrumPeak(full, column = rate / full.framesPerColumn, channel = 0, hz = 375.0, db = -6f)
            assertSpectrumPeak(full, column = rate / full.framesPerColumn, channel = 1, hz = 750.0, db = -12f)
            assertSpectrumPeak(full, column = 3L * rate / full.framesPerColumn, channel = 0, hz = 3_000.0, db = -6f)
            assertSpectrumPeak(full, column = 3L * rate / full.framesPerColumn, channel = 1, hz = 6_000.0, db = -12f)

            val selected = checkNotNull(analyzeAudioTrack(context.contentResolver, uri, PlaybackRange(2_000, 4_000)).spectrogram)
            assertEquals((96_000 + selected.framesPerColumn - 1) / selected.framesPerColumn, selected.columns.toLong())
            assertSpectrumPeak(selected, column = 12_000 / selected.framesPerColumn, channel = 0, hz = 3_000.0, db = -6f)
        } finally {
            file.delete()
        }
    }

    private fun assertSpectrumPeak(spectrogram: AudioSpectrogram, column: Long, channel: Int, hz: Double, db: Float) {
        val x = column.toInt()
        val band = (0 until spectrogram.bands).maxBy { spectrogram.level(x, it, channel) }
        assertEquals(hz, spectrogram.bandCenterHz(band), hz * 0.06)
        val power = spectrogram.level(x, band, channel)
        assertEquals(db, AudioSpectrogram.decibels(power), 0.6f)
        assertEquals(power, spectrogram.level(x, band))
    }
}
