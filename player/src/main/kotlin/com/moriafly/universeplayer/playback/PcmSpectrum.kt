package com.moriafly.universeplayer.playback

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PcmSpectrum(scope: CoroutineScope, private val playing: () -> Boolean) {
    private val mutableLevels = MutableStateFlow<FloatArray?>(null)
    private val listenerCount = mutableLevels.subscriptionCount
    private val generation = AtomicLong()
    private val windows = Channel<SpectrumWindow>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { it.release() },
    )
    val levels = mutableLevels.asStateFlow()
    val hasListeners: Boolean get() = listenerCount.value > 0
    val currentGeneration: Long get() = generation.get()

    init {
        scope.launch { listenerCount.collect { if (it == 0) invalidate() } }
        scope.launch(Dispatchers.Default) {
            var analysis: SpectrumAnalysis? = null
            for (window in windows) {
                try {
                    if (window.generation != currentGeneration || !hasListeners) continue
                    val fft = analysis?.takeIf { it.format == window.format } ?: SpectrumAnalysis(window.format)
                        .also { analysis = it }
                    val computed = fft.levels(window.samples)
                    withContext(Dispatchers.Main.immediate) {
                        if (window.generation == currentGeneration && hasListeners && playing()) {
                            mutableLevels.value = computed
                        }
                    }
                } finally {
                    window.release()
                }
            }
        }
    }

    fun invalidate() {
        generation.incrementAndGet()
        mutableLevels.value = null
    }

    fun capture(format: PlaybackFormat.Pcm): PcmSpectrumCapture = PcmSpectrumCapture(format, windows)

    fun close() {
        invalidate()
        windows.cancel()
    }
}

internal class PcmSpectrumCapture(
    playbackFormat: PlaybackFormat.Pcm,
    private val windows: Channel<SpectrumWindow>,
) {
    private val format = SpectrumFormat(playbackFormat.sampleRateHz, playbackFormat.channels)
    private val ring = FloatArray(format.sampleCount)
    private val available = Channel<FloatArray>(2).apply { repeat(2) { trySend(FloatArray(format.sampleCount)) } }
    private var generation = Long.MIN_VALUE
    private var cursor = 0
    private var untilWindow = ring.size
    private val hop = (format.sampleRateHz / 24).coerceAtLeast(1) * format.channels

    fun write(buffer: ByteBuffer, start: Int, bytes: Int, revision: Long) {
        if (generation != revision) {
            cursor = 0
            untilWindow = ring.size
            generation = revision
        }
        val alignedBytes = bytes - bytes % (format.channels * Float.SIZE_BYTES)
        if (alignedBytes == 0) return
        val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).apply {
            limit(start + alignedBytes)
            position(start)
        }.asFloatBuffer()
        while (samples.hasRemaining()) {
            val copied = minOf(samples.remaining(), ring.size - cursor, untilWindow)
            samples.get(ring, cursor, copied)
            cursor = (cursor + copied) % ring.size
            untilWindow -= copied
            if (untilWindow == 0) {
                untilWindow = hop
                val block = available.tryReceive().getOrNull() ?: continue
                ring.copyInto(block, startIndex = cursor)
                ring.copyInto(block, destinationOffset = ring.size - cursor, endIndex = cursor)
                val window = SpectrumWindow(format, revision, block, available)
                if (windows.trySend(window).isFailure) window.release()
            }
        }
    }
}

internal data class SpectrumFormat(val sampleRateHz: Int, val channels: Int) {
    val size = (Integer.highestOneBit((sampleRateHz / 12 - 1).coerceAtLeast(1)) shl 1).coerceIn(1_024, 16_384)
    val sampleCount = size * channels
}

internal class SpectrumWindow(
    val format: SpectrumFormat,
    val generation: Long,
    val samples: FloatArray,
    private val pool: Channel<FloatArray>,
) {
    fun release() {
        pool.trySend(samples)
    }
}

internal class SpectrumAnalysis(val format: SpectrumFormat) {
    private val size = format.size
    private val real = FloatArray(size)
    private val imaginary = FloatArray(size)
    private val reversed = IntArray(size) { Integer.reverse(it) ushr Integer.numberOfLeadingZeros(size - 1) }
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / (size - 1))).toFloat() }
    private val cosines = FloatArray(size / 2) { cos(2 * PI * it / size).toFloat() }
    private val sines = FloatArray(size / 2) { -sin(2 * PI * it / size).toFloat() }
    private val normalization = window.sum().toDouble().let { 1.0 / (it * it) }
    private val upperHz = minOf(20_000.0, format.sampleRateHz / 2.0)
    private val edges = DoubleArray(Bands + 1) { 32.0 * (upperHz / 32.0).pow(it.toDouble() / Bands) }

    fun levels(samples: FloatArray): FloatArray {
        for (i in 0 until size) {
            val first = samples[i * format.channels].takeIf(Float::isFinite) ?: 0f
            val second = if (format.channels == 1) first else samples[i * format.channels + 1].takeIf(Float::isFinite) ?: 0f
            real[reversed[i]] = window[i] * first
            imaginary[reversed[i]] = window[i] * second
        }
        var length = 2
        while (length <= size) {
            val half = length / 2
            val stride = size / length
            for (start in 0 until size step length) {
                for (i in 0 until half) {
                    val upper = start + i
                    val lower = upper + half
                    val cosine = cosines[i * stride]
                    val sine = sines[i * stride]
                    val r = real[lower] * cosine - imaginary[lower] * sine
                    val j = real[lower] * sine + imaginary[lower] * cosine
                    real[lower] = real[upper] - r
                    imaginary[lower] = imaginary[upper] - j
                    real[upper] += r
                    imaginary[upper] += j
                }
            }
            length *= 2
        }
        return FloatArray(Bands) { band ->
            val low = floor(edges[band] * size / format.sampleRateHz).toInt().coerceAtLeast(1)
            val high = ceil(edges[band + 1] * size / format.sampleRateHz).toInt().coerceAtMost(size / 2 - 1)
            var power = 0.0
            for (bin in low..high) {
                val mirror = size - bin
                // The mirrored complex bins preserve the energy of each packed stereo channel.
                power = maxOf(power, square(real[bin]) + square(imaginary[bin]) +
                    square(real[mirror]) + square(imaginary[mirror]))
            }
            val decibels = 10 * log10(power * normalization)
            ((decibels + 66) / 66).coerceIn(0.0, 1.0).toFloat()
        }
    }

    private fun square(value: Float): Double = value.toDouble() * value

    private companion object {
        const val Bands = 32
    }
}
