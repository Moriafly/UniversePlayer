package com.moriafly.universeplayer.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Call the playback controls from the main thread. Closing cancels playback and releases its output.
 */
class AudioPlayer(context: Context) : Closeable {
    private val context = context.applicationContext
    private val audioManager = this.context.getSystemService(AudioManager::class.java)
    private val usbManager = this.context.getSystemService(UsbManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val outputLock = Mutex()
    private val mutableState = MutableStateFlow(
        PlaybackState(
            phase = PlaybackPhase.EMPTY,
            dsdOutput = DsdOutput.D2P,
        )
    )
    val state = mutableState.asStateFlow()

    private var source: Uri? = null
    private var session: Session? = null
    private var playbackJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var closed = false

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> pause()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    @Suppress("DEPRECATION")
                    val removed = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    val deviceName = session?.usbDeviceName
                    if (deviceName != null && deviceName == removed?.deviceName) {
                        cancelSession()
                        publishState(
                            phase = PlaybackPhase.FAILED,
                            failure = PlaybackFailure.USB_DISCONNECTED,
                        )
                    }
                }
            }
        }
    }

    init {
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            this.context.registerReceiver(routeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            this.context.registerReceiver(routeReceiver, filter)
        }
    }

    fun load(uri: Uri) {
        check(!closed)
        cancelSession()
        source = uri
        publishState(phase = PlaybackPhase.READY)
    }

    fun play() {
        check(!closed)
        val uri = source ?: return
        val previous = session
        if (previous != null) {
            if (previous.setPlaying(true)) {
                mutableState.value = mutableState.value.copy(phase = PlaybackPhase.PREPARING)
            }
            return
        }
        val cancellation = try {
            DecoderCancellation()
        } catch (error: IOException) {
            Log.w("UniversePlayer", "Unable to open input cancellation pipe", error)
            publishState(
                phase = PlaybackPhase.FAILED,
                failure = PlaybackFailure.SOURCE,
            )
            return
        }
        val next = Session(
            uri = uri,
            dsdOutput = mutableState.value.dsdOutput,
            cancellation = cancellation,
        )
        session = next
        publishState(phase = PlaybackPhase.PREPARING)
        val job = scope.launch {
            try {
                val format = playSession(next)
                if (session === next) {
                    publishState(
                        phase = PlaybackPhase.ENDED,
                        format = format,
                    )
                }
            } catch (error: PlaybackException) {
                Log.w("UniversePlayer", "Playback failed at ${error.failure}", error.cause)
                if (session === next) {
                    publishState(
                        phase = PlaybackPhase.FAILED,
                        format = mutableState.value.format,
                        failure = error.failure,
                    )
                }
            } finally {
                if (session === next) {
                    session = null
                    playbackJob = null
                    abandonFocus()
                }
            }
        }
        playbackJob = job
        job.invokeOnCompletion {
            try {
                cancellation.close()
            } catch (error: IOException) {
                Log.w("UniversePlayer", "Unable to close input cancellation pipe", error)
            }
        }
    }

    fun setDsdOutput(output: DsdOutput) {
        check(!closed)
        val current = mutableState.value
        if (current.dsdOutput == output) {
            return
        }
        mutableState.value = current.copy(dsdOutput = output)
        val active = session
        val usbFailure = when (current.failure) {
            PlaybackFailure.USB_MISSING,
            PlaybackFailure.USB_MULTIPLE,
            PlaybackFailure.USB_PERMISSION,
            PlaybackFailure.USB_FORMAT,
            PlaybackFailure.USB_STREAM,
            PlaybackFailure.USB_DISCONNECTED -> true
            else -> false
        }
        if (active?.decodedFormat?.fromDsd == true || (active == null && usbFailure)) {
            stop()
        }
    }

    fun pause() {
        val active = session ?: return
        active.setPlaying(false)
        if (active.decodedFormat !is DecodedFormat.Dsd) {
            abandonFocus()
        }
        mutableState.value = mutableState.value.copy(phase = PlaybackPhase.PAUSED)
    }

    fun pauseAndReleaseUsbOutput() {
        if (session?.decodedFormat is DecodedFormat.Dsd) {
            stop()
        } else {
            pause()
        }
    }

    private fun stop() {
        cancelSession()
        publishState(
            phase = if (source == null) PlaybackPhase.EMPTY else PlaybackPhase.READY,
        )
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelSession()
        context.unregisterReceiver(routeReceiver)
        scope.cancel()
    }

    private fun cancelSession() {
        val active = session
        session = null
        playbackJob?.cancel()
        playbackJob = null
        active?.cancellation?.cancel()
        abandonFocus()
    }

    private fun publishState(
        phase: PlaybackPhase,
        format: PlaybackFormat? = null,
        failure: PlaybackFailure? = null,
    ) {
        mutableState.value = mutableState.value.copy(
            phase = phase,
            format = format,
            failure = failure,
        )
    }

    private suspend fun playSession(active: Session): PlaybackFormat = coroutineScope {
        val prepared = CompletableDeferred<DecodedFormat>()
        val freeBuffers = Channel<ByteBuffer>(BUFFER_COUNT)
        val samples = Channel<ByteBuffer>(BUFFER_COUNT - 1)
        repeat(BUFFER_COUNT) {
            freeBuffers.trySend(ByteBuffer.allocateDirect(BUFFER_SIZE_BYTES))
        }
        val reader = launch(Dispatchers.IO) {
            playbackStep(PlaybackFailure.SOURCE) {
                FfmpegDecoder.open(
                    resolver = context.contentResolver,
                    uri = active.uri,
                    passthroughDsd = active.dsdOutput != DsdOutput.D2P,
                    cancellation = active.cancellation,
                ).use { decoder ->
                    prepared.complete(decoder.format)
                    while (true) {
                        val buffer = freeBuffers.receive()
                        if (decoder.read(buffer) == 0) {
                            break
                        }
                        samples.send(buffer)
                    }
                }
                samples.close()
            }
        }
        try {
            val decodedFormat = prepared.await()
            active.decodedFormat = decodedFormat
            if (decodedFormat.fromDsd && active.dsdOutput != mutableState.value.dsdOutput) {
                stop()
                throw CancellationException("DSD output changed during preparation")
            }

            val usbDevice = if (decodedFormat is DecodedFormat.Dsd) {
                active.awaitPlayIntent()
                selectUsbDevice(active)
            } else {
                null
            }
            withContext(Dispatchers.IO) {
                var completedFormat: PlaybackFormat? = null
                while (completedFormat == null) {
                    val intent = active.awaitPlayIntent()
                    // Source preparation and USB permission do not hold the output lock.
                    completedFormat = outputLock.withLock {
                        if (requestFocusIfCurrent(active, intent)) {
                            playOutput(
                                active = active,
                                decodedFormat = decodedFormat,
                                usbDevice = usbDevice,
                                samples = samples,
                                freeBuffers = freeBuffers,
                            )
                        } else {
                            null
                        }
                    }
                }
                completedFormat
            }
        } finally {
            if (!reader.isCompleted) {
                reader.cancel()
                active.cancellation.cancel()
            }
        }
    }

    private suspend fun playOutput(
        active: Session,
        decodedFormat: DecodedFormat,
        usbDevice: UsbDevice?,
        samples: ReceiveChannel<ByteBuffer>,
        freeBuffers: SendChannel<ByteBuffer>,
    ): PlaybackFormat {
        val output = when (decodedFormat) {
            is DecodedFormat.Pcm -> playbackStep(PlaybackFailure.SYSTEM_OUTPUT) {
                PcmOutput.open(
                    format = decodedFormat,
                    attributes = attributes,
                )
            }
            is DecodedFormat.Dsd -> playbackStep(PlaybackFailure.USB_FORMAT) {
                UsbOutput.open(
                    manager = usbManager,
                    device = checkNotNull(usbDevice),
                    source = decodedFormat,
                    dsdOutput = active.dsdOutput,
                )
            }
        }
        val failure = when (decodedFormat) {
            is DecodedFormat.Pcm -> PlaybackFailure.SYSTEM_OUTPUT
            is DecodedFormat.Dsd -> PlaybackFailure.USB_STREAM
        }
        try {
            render(
                active = active,
                output = output,
                outputFailure = failure,
                samples = samples,
                freeBuffers = freeBuffers,
            )
            return output.format
        } finally {
            withContext(NonCancellable) {
                try {
                    output.close()
                } catch (error: Exception) {
                    Log.w("UniversePlayer", "Unable to close audio output", error)
                }
            }
        }
    }

    private suspend fun render(
        active: Session,
        output: AudioOutput,
        outputFailure: PlaybackFailure,
        samples: ReceiveChannel<ByteBuffer>,
        freeBuffers: SendChannel<ByteBuffer>,
    ) {
        var buffer: ByteBuffer? = null
        var playing = false
        var appliedRevision = -1
        var endOfInput = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val intent = active.intent
            if (!intent.playing) {
                if (playing) {
                    playbackStep(outputFailure) { output.setPlaying(false) }
                    playing = false
                }
                active.intentChanges.receive()
                continue
            }
            if (intent.revision != appliedRevision) {
                if (!requestFocusIfCurrent(active, intent)) {
                    continue
                }
                if (!playing) {
                    playbackStep(outputFailure) { output.setPlaying(true) }
                    playing = true
                }
                appliedRevision = intent.revision
                withContext(Dispatchers.Main.immediate) {
                    if (session === active && active.intent == intent) {
                        publishState(
                            phase = PlaybackPhase.PLAYING,
                            format = output.format,
                        )
                    }
                }
            }

            val pending = buffer
            when {
                pending != null -> {
                    if (playbackStep(outputFailure) { output.write(pending) } == 0) {
                        delay(5)
                    }
                    if (!pending.hasRemaining()) {
                        freeBuffers.send(pending)
                        buffer = null
                    }
                }
                endOfInput -> {
                    if (playbackStep(outputFailure) { output.drain() }) {
                        return
                    }
                    delay(5)
                }
                else -> select {
                    active.intentChanges.onReceive { }
                    samples.onReceiveCatching { result ->
                        buffer = result.getOrNull()
                        endOfInput = result.isClosed
                    }
                }
            }
        }
    }

    private suspend fun selectUsbDevice(active: Session): UsbDevice {
        val devices = playbackStep(PlaybackFailure.USB_MISSING) { usbManager.playbackDevices() }
        if (devices.isEmpty()) {
            throw PlaybackException(PlaybackFailure.USB_MISSING)
        }
        if (devices.size != 1) {
            throw PlaybackException(PlaybackFailure.USB_MULTIPLE)
        }
        val device = devices.single()
        active.usbDeviceName = device.deviceName
        val granted = playbackStep(PlaybackFailure.USB_PERMISSION) {
            usbManager.requestPlaybackPermission(
                context = context,
                device = device,
            )
        }
        if (!granted) {
            throw PlaybackException(PlaybackFailure.USB_PERMISSION)
        }
        return device
    }

    private suspend fun requestFocusIfCurrent(
        active: Session,
        intent: PlayIntent,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val current = session === active && active.intent == intent
        if (current) {
            requestFocus(active)
        }
        current
    }

    private suspend fun requestFocus(active: Session) {
        if (hasAudioFocus) {
            return
        }
        abandonFocus()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(
                { change ->
                    if (session === active && focusRequest === request) {
                        hasAudioFocus = change == AudioManager.AUDIOFOCUS_GAIN
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS -> pauseAndReleaseUsbOutput()
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> pause()
                        }
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            .build()
        val result = playbackStep(PlaybackFailure.AUDIO_FOCUS) {
            audioManager.requestAudioFocus(request)
        }
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw PlaybackException(PlaybackFailure.AUDIO_FOCUS)
        }
        focusRequest = request
        hasAudioFocus = true
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        hasAudioFocus = false
        audioManager.abandonAudioFocusRequest(request)
    }

    private data class PlayIntent(
        val playing: Boolean,
        val revision: Int,
    )

    private class Session(
        val uri: Uri,
        val dsdOutput: DsdOutput,
        val cancellation: DecoderCancellation,
    ) {
        @Volatile
        var intent = PlayIntent(playing = true, revision = 0)
            private set
        val intentChanges = Channel<Unit>(Channel.CONFLATED)
        var decodedFormat: DecodedFormat? = null
        var usbDeviceName: String? = null

        fun setPlaying(playing: Boolean): Boolean {
            val previous = intent
            if (previous.playing == playing) {
                return false
            }
            intent = PlayIntent(
                playing = playing,
                revision = previous.revision + 1,
            )
            intentChanges.trySend(Unit)
            return true
        }

        suspend fun awaitPlayIntent(): PlayIntent {
            while (true) {
                val current = intent
                if (current.playing) {
                    return current
                }
                intentChanges.receive()
            }
        }
    }

    private companion object {
        const val BUFFER_COUNT = 3
        const val BUFFER_SIZE_BYTES = 64 * 1024
    }
}

private class PlaybackException(
    val failure: PlaybackFailure,
    cause: Throwable? = null,
) : Exception(cause)

private suspend inline fun <T> playbackStep(
    failure: PlaybackFailure,
    step: () -> T,
): T = try {
    step()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    currentCoroutineContext().ensureActive()
    throw PlaybackException(failure, error)
}
