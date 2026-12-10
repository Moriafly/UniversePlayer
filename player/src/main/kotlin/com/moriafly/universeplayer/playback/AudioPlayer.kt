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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.ByteBuffer

/** Call the playback controls from the main thread. Closing cancels playback and releases its output. */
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
    private val mutableState = MutableStateFlow(PlaybackState(PlaybackPhase.EMPTY))
    val state = mutableState.asStateFlow()

    private var source: Uri? = null
    private var session: Session? = null
    private var playbackJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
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
                        mutableState.value = mutableState.value.copy(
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
        mutableState.value = PlaybackState(PlaybackPhase.READY)
    }

    fun play(dsdOutput: DsdOutput) {
        check(!closed)
        val uri = source ?: return
        val previous = session
        if (previous != null && previous.dsdOutput == dsdOutput) {
            if (previous.setPlaying(true)) {
                mutableState.value = mutableState.value.copy(phase = PlaybackPhase.PREPARING)
            }
            return
        }
        cancelSession()
        val next = Session(uri, dsdOutput)
        session = next
        mutableState.value = PlaybackState(PlaybackPhase.PREPARING)
        playbackJob = scope.launch {
            try {
                val format = outputLock.withLock { playSession(next) }
                if (session === next) mutableState.value = PlaybackState(PlaybackPhase.ENDED, format)
            } catch (error: PlaybackException) {
                Log.w("UniversePlayer", "Playback failed at ${error.failure}", error.cause)
                if (session === next) {
                    mutableState.value = mutableState.value.copy(
                        phase = PlaybackPhase.FAILED,
                        failure = error.failure,
                    )
                }
            } finally {
                if (session === next) {
                    session = null
                    abandonFocus()
                }
            }
        }
    }

    fun pause() {
        val active = session ?: return
        active.setPlaying(false)
        abandonFocus()
        mutableState.value = mutableState.value.copy(phase = PlaybackPhase.PAUSED)
    }

    fun stop() {
        cancelSession()
        mutableState.value = PlaybackState(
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
        session = null
        playbackJob?.cancel()
        playbackJob = null
        abandonFocus()
    }

    private suspend fun playSession(active: Session): PlaybackFormat = withContext(Dispatchers.IO) {
        val decoder = playbackStep(PlaybackFailure.SOURCE) {
            FfmpegDecoder.open(context.contentResolver, active.uri, active.dsdOutput)
        }
        try {
            val format = decoder.format
            val systemOutput = format.encoding == PlaybackEncoding.PCM ||
                format.encoding == PlaybackEncoding.D2P
            val output = if (systemOutput) {
                playbackStep(PlaybackFailure.SYSTEM_OUTPUT) { PcmOutput.open(format, attributes) }
            } else {
                val device = withContext(Dispatchers.Main.immediate) { selectUsbDevice(active) }
                playbackStep(PlaybackFailure.USB_FORMAT) { UsbOutput.open(usbManager, device, format) }
            }
            val failure = if (systemOutput) PlaybackFailure.SYSTEM_OUTPUT else PlaybackFailure.USB_STREAM
            try {
                render(active, decoder, output, failure)
            } finally {
                withContext(NonCancellable) {
                    try {
                        output.close()
                    } catch (error: Exception) {
                        Log.w("UniversePlayer", "Unable to close audio output", error)
                    }
                }
            }
            format
        } finally {
            try {
                decoder.close()
            } catch (error: Exception) {
                Log.w("UniversePlayer", "Unable to close the audio source", error)
            }
        }
    }

    private suspend fun render(
        active: Session,
        decoder: FfmpegDecoder,
        output: AudioOutput,
        outputFailure: PlaybackFailure,
    ) {
        val buffer = ByteBuffer.allocateDirect(64 * 1024).apply { limit(0) }
        var playing = false
        var appliedRevision = -1
        var endOfInput = false
        while (true) {
            currentCoroutineContext().ensureActive()
            val intent = active.intent.value
            if (!intent.playing) {
                if (playing) {
                    playbackStep(outputFailure) { output.setPlaying(false) }
                    playing = false
                }
                active.intent.first { it.playing }
                continue
            }
            if (intent.revision != appliedRevision) {
                val granted = withContext(Dispatchers.Main.immediate) {
                    if (session === active && active.intent.value == intent) {
                        requestFocus(active)
                        true
                    } else {
                        false
                    }
                }
                if (!granted) continue
                if (!playing) {
                    playbackStep(outputFailure) { output.setPlaying(true) }
                    playing = true
                }
                appliedRevision = intent.revision
                withContext(Dispatchers.Main.immediate) {
                    if (session === active && active.intent.value == intent) {
                        mutableState.value = PlaybackState(PlaybackPhase.PLAYING, decoder.format)
                    }
                }
            }

            when {
                buffer.hasRemaining() -> {
                    if (playbackStep(outputFailure) { output.write(buffer) } == 0) delay(5)
                }
                endOfInput -> {
                    if (playbackStep(outputFailure) { output.drain() }) return
                    delay(5)
                }
                else -> endOfInput = playbackStep(PlaybackFailure.SOURCE) { decoder.read(buffer) } == 0
            }
        }
    }

    private suspend fun selectUsbDevice(active: Session): UsbDevice {
        val devices = playbackStep(PlaybackFailure.USB_MISSING) { usbManager.playbackDevices() }
        if (devices.isEmpty()) throw PlaybackException(PlaybackFailure.USB_MISSING)
        if (devices.size != 1) throw PlaybackException(PlaybackFailure.USB_MULTIPLE)
        val device = devices.single()
        active.usbDeviceName = device.deviceName
        val granted = playbackStep(PlaybackFailure.USB_PERMISSION) {
            usbManager.requestPlaybackPermission(context, device)
        }
        if (!granted) throw PlaybackException(PlaybackFailure.USB_PERMISSION)
        return device
    }

    private fun requestFocus(active: Session) {
        if (focusRequest != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(
                { change -> if (change < 0 && session === active) pause() },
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
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        audioManager.abandonAudioFocusRequest(request)
    }

    private data class PlayIntent(val playing: Boolean, val revision: Int)

    private class Session(val uri: Uri, val dsdOutput: DsdOutput) {
        val intent = MutableStateFlow(PlayIntent(playing = true, revision = 0))
        var usbDeviceName: String? = null

        fun setPlaying(playing: Boolean): Boolean {
            val previous = intent.value
            if (previous.playing == playing) return false
            intent.value = PlayIntent(playing, previous.revision + 1)
            return true
        }
    }
}

private class PlaybackException(val failure: PlaybackFailure, cause: Throwable? = null) : Exception(cause)

private inline fun <T> playbackStep(failure: PlaybackFailure, step: () -> T): T = try {
    step()
} catch (error: CancellationException) {
    throw error
} catch (error: Exception) {
    throw PlaybackException(failure, error)
}
