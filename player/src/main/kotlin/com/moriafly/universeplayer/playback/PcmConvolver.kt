package com.moriafly.universeplayer.playback

import android.content.ContentResolver
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class PcmConvolver(
    scope: CoroutineScope,
    resolver: ContentResolver,
    format: PlaybackFormat.Pcm,
) : Closeable {
    private val requested = MutableStateFlow<ImpulseResponse?>(null)
    private val prepared = Channel<PreparedImpulse>(
        capacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = PreparedImpulse::close,
    )
    private val worker = scope.launch(Dispatchers.Default) {
        requested.collectLatest { impulse ->
            if (impulse == null) return@collectLatest
            try {
                val decoded = decodeImpulseResponse(resolver, impulse.uri, format.sampleRateHz)
                val gain = impulse.sampleRateHz.toFloat() / format.sampleRateHz
                val handle = NativePlayer.openConvolver(
                    impulse = decoded.samples,
                    impulseChannels = decoded.format.channels,
                    channels = format.channels,
                    sampleRateHz = format.sampleRateHz,
                    gain = gain,
                )
                val response = PreparedImpulse(impulse, handle)
                if (!isActive || prepared.trySend(response).isFailure) response.close()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("UniversePlayer", "Unable to prepare convolution reverb", error)
            }
        }
    }
    private var current: PreparedImpulse? = null
    private var pending: PreparedImpulse? = null

    fun apply(buffer: ByteBuffer, settings: ConvolutionSettings): Boolean {
        val target = settings.impulse.takeIf { settings.enabled && settings.wetMix > 0f }
        if (requested.value != target) requested.value = target
        prepared.tryReceive().getOrNull()?.let { response ->
            if (response.source == current?.source) {
                response.close()
            } else {
                pending?.close()
                pending = response
            }
        }
        if (pending?.source != target) {
            pending?.close()
            pending = null
        }
        if (current == null) {
            current = pending
            pending = null
        }
        val response = current ?: return false
        val wetMix = settings.wetMix.takeIf { response.source == target } ?: 0f
        val wet = NativePlayer.processConvolver(response.handle, buffer, buffer.position(), buffer.remaining(), wetMix)
        if (!wet && wetMix == 0f) {
            response.close()
            current = null
        }
        return true
    }

    override fun close() {
        worker.cancel()
        prepared.cancel()
        pending?.close()
        current?.close()
    }

    private class PreparedImpulse(val source: ImpulseResponse, val handle: Long) : Closeable {
        override fun close() = NativePlayer.closeConvolver(handle)
    }
}
