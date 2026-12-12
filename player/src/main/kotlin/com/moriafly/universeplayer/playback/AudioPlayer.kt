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
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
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
class AudioPlayer(
    context: Context,
    private val onTrackTransition: (TrackTransition) -> Boolean = { true },
) : Closeable {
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
    private val spectrum = PcmSpectrum(scope) { state.value.phase == PlaybackPhase.PLAYING }
    val spectrumLevels = spectrum.levels
    @Volatile private var equalizerProfile = EqualizerProfile()
    @Volatile private var convolutionSettings = ConvolutionSettings()
    @Volatile private var crossfeedSettings = CrossfeedSettings()
    @Volatile private var replayGainSettings = ReplayGainSettings()
    @Volatile private var requestedRate = PlaybackRate()
    @Volatile private var upcomingTransition: TrackTransition? = null

    private var source: Uri? = null
    private var sourceRange: PlaybackRange? = null
    private var sourceReplayGain: MeasuredReplayGain? = null
    private var session: Session? = null
    private var playbackJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var usesAudioFocus = true
    private var preferUsbPcm = false
    private val declinedPcmDevices = mutableSetOf<String>()
    private var closed = false

    private val routeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> pause()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    @Suppress("DEPRECATION")
                    val removed = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    removed?.deviceName?.let(declinedPcmDevices::remove)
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

    fun load(
        uri: Uri,
        positionMillis: Long = 0,
        durationMillis: Long = 0,
        range: PlaybackRange? = null,
        measuredReplayGain: MeasuredReplayGain? = null,
    ) {
        check(!closed)
        cancelSession()
        source = uri
        sourceRange = range
        sourceReplayGain = measuredReplayGain
        mutableState.value = PlaybackState(
            phase = PlaybackPhase.READY,
            dsdOutput = state.value.dsdOutput,
            positionMillis = range?.clamp(positionMillis) ?: positionMillis,
            durationMillis = range?.endMillis ?: durationMillis,
            renderedAudioMillis = state.value.renderedAudioMillis,
        )
    }

    fun unload() {
        check(!closed)
        cancelSession()
        upcomingTransition = null
        source = null
        sourceRange = null
        sourceReplayGain = null
        mutableState.value = PlaybackState(
            PlaybackPhase.EMPTY,
            state.value.dsdOutput,
            renderedAudioMillis = state.value.renderedAudioMillis,
        )
    }

    fun seekTo(positionMillis: Long) {
        val uri = source ?: return
        val current = state.value
        val limit = (current.durationMillis - 1).takeIf { it >= 0 } ?: Long.MAX_VALUE
        load(uri, positionMillis.coerceIn(0, limit), current.durationMillis, sourceRange, sourceReplayGain)
        if (current.phase == PlaybackPhase.PLAYING || current.phase == PlaybackPhase.PREPARING) {
            play()
        }
    }

    fun play() {
        check(!closed)
        val uri = source ?: return
        val previous = session
        if (previous != null) {
            if (previous.intent.request != PlayRequest.WAIT_FOR_FOCUS) {
                if (canSwitchToAttachedDac(previous)) {
                    stop()
                    play()
                    return
                }
                updatePlayRequest(previous, PlayRequest.PLAY)
            }
            return
        }
        val next = Session(
            uri = uri,
            dsdOutput = mutableState.value.dsdOutput,
            preferUsbPcm = preferUsbPcm,
            startPositionMillis = if (state.value.phase == PlaybackPhase.ENDED) sourceRange?.startMillis ?: 0
            else state.value.positionMillis,
            endPositionMillis = sourceRange?.endMillis,
            measuredReplayGain = sourceReplayGain,
        )
        session = next
        mutableState.value = state.value.copy(
            phase = PlaybackPhase.PREPARING,
            positionMillis = next.startPositionMillis,
            failure = null,
        )
        val job = scope.launch {
            try {
                val format = playSession(next)
                if (session === next) {
                    val current = state.value
                    if (current.durationMillis > 0) {
                        mutableState.value = current.copy(positionMillis = current.durationMillis)
                    }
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

    fun setEqualizer(profile: EqualizerProfile) {
        equalizerProfile = profile.copy(graphicGains = profile.graphicGains.toList(), bands = profile.bands.toList())
    }

    fun setReplayGain(settings: ReplayGainSettings) {
        replayGainSettings = settings
    }

    fun setCrossfeed(settings: CrossfeedSettings) {
        crossfeedSettings = settings
    }

    fun setUsbPcmPreferred(enabled: Boolean) {
        if (preferUsbPcm == enabled) return
        preferUsbPcm = enabled
        declinedPcmDevices.clear()
        val active = session ?: return
        if (active.decodedFormat?.fromDsd == true) return
        val routeMayChange = if (enabled) usbPcmDevice() != null else active.attemptedPcmDevice != null
        if (routeMayChange) {
            val resume = active.intent.playing
            stop()
            if (resume) play()
        }
    }

    fun onUsbAudioConnected() {
        val active = session ?: return
        if (active.intent.playing && canSwitchToAttachedDac(active)) {
            stop()
            play()
        }
    }

    fun setMeasuredReplayGain(measured: MeasuredReplayGain?) {
        sourceReplayGain = measured
        session?.let {
            it.measuredReplayGain = measured
            it.currentInput?.measuredReplayGain = measured
        }
    }

    fun setConvolution(settings: ConvolutionSettings) {
        convolutionSettings = settings
    }

    fun setPlaybackRate(rate: PlaybackRate) {
        if (requestedRate == rate) {
            return
        }
        requestedRate = rate
        session?.intentChanges?.trySend(Unit)
    }

    fun setUpcomingTransition(target: TrackTransition?) {
        upcomingTransition = target
    }

    fun pause() {
        val active = session ?: return
        if (active.intent.request == PlayRequest.WAIT_FOR_FOCUS || active.usbDeviceName == null) {
            abandonFocus()
        }
        updatePlayRequest(active, PlayRequest.PAUSE)
    }

    private fun updatePlayRequest(active: Session, request: PlayRequest) {
        if (!active.setPlayRequest(request)) return
        if (request != PlayRequest.PLAY) spectrum.invalidate()
        val phase = when (request) {
            PlayRequest.PLAY -> PlaybackPhase.PREPARING
            PlayRequest.PAUSE -> PlaybackPhase.PAUSED
            PlayRequest.WAIT_FOR_FOCUS -> PlaybackPhase.WAITING_FOR_AUDIO_FOCUS
        }
        mutableState.value = mutableState.value.copy(phase = phase)
    }

    fun pauseAndReleaseUsbOutput() {
        if (session?.usbDeviceName != null) {
            stop()
        } else {
            pause()
        }
    }

    fun setUsesAudioFocus(enabled: Boolean) {
        if (usesAudioFocus == enabled) return
        usesAudioFocus = enabled
        if (!enabled) {
            abandonFocus()
            session?.takeIf { it.intent.request == PlayRequest.WAIT_FOR_FOCUS }?.let {
                updatePlayRequest(it, PlayRequest.PLAY)
            }
        } else if (session?.intent?.playing == true) {
            // A new play-intent revision asks the render loop to acquire focus again.
            pause()
            play()
        }
    }

    /** Stop playback and wait for the active decoder and output to release the source. */
    suspend fun releaseInput() {
        val job = playbackJob
        val input = session?.currentInput
        stop()
        job?.join()
        input?.awaitClosed()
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
        spectrum.close()
        context.unregisterReceiver(routeReceiver)
        scope.cancel()
    }

    private fun cancelSession() {
        val active = session
        session = null
        playbackJob?.cancel()
        playbackJob = null
        spectrum.invalidate()
        active?.cancelInputs()
        abandonFocus()
    }

    private fun publishState(
        phase: PlaybackPhase,
        format: PlaybackFormat? = null,
        failure: PlaybackFailure? = null,
    ) {
        val previous = mutableState.value
        if (phase == PlaybackPhase.ENDED || phase == PlaybackPhase.FAILED) spectrum.invalidate()
        val retainMix = phase == PlaybackPhase.PLAYING || phase == PlaybackPhase.PAUSED
        mutableState.value = previous.copy(
            phase = phase,
            format = format,
            failure = failure,
            mix = previous.mix.takeIf { retainMix },
            playbackSpeed = if (retainMix) previous.playbackSpeed else 1f,
            rateAdjustmentRejected = retainMix && previous.rateAdjustmentRejected,
            usbPcmVerified = retainMix && previous.usbPcmVerified,
        )
    }

    private suspend fun playSession(active: Session): PlaybackFormat = coroutineScope {
        try {
            var preferredDevice = if (active.preferUsbPcm) usbPcmDevice() else null
            active.attemptedPcmDevice = preferredDevice?.deviceName
            var completed: PlaybackFormat? = null
            while (completed == null) {
                val initial = playbackStep(PlaybackFailure.SOURCE) {
                    openInput(
                        this,
                        active,
                        active.uri,
                        active.startPositionMillis,
                        active.endPositionMillis,
                        measuredReplayGain = active.measuredReplayGain,
                        tryIntegerPcm = preferredDevice != null,
                    )
                }
                active.currentInput = initial
                val source = playbackStep(PlaybackFailure.SOURCE) { initial.awaitHeader() }
                try {
                    completed = playPrepared(active, initial, source, preferredDevice)
                } catch (_: UsbPcmSetupFailed) {
                    initial.cancel()
                    initial.awaitClosed()
                    active.usbDeviceName = null
                    preferredDevice = null
                }
            }
            completed
        } finally {
            active.cancelInputs()
            // A speculative input can still be waiting for its ring to empty.
            coroutineContext.cancelChildren()
        }
    }

    private suspend fun playPrepared(
        active: Session,
        initial: PlaybackInput,
        source: PreparedAudio,
        preferredDevice: UsbDevice?,
    ): PlaybackFormat {
        if (session === active && source.durationMillis > 0) {
            mutableState.value = state.value.copy(durationMillis = source.durationMillis)
        }
        val decodedFormat = source.format
        active.decodedFormat = decodedFormat
        if (decodedFormat.fromDsd && active.dsdOutput != mutableState.value.dsdOutput) {
            stop()
            throw CancellationException("DSD output changed during preparation")
        }

        val usbDevice = when (decodedFormat) {
            is DecodedFormat.Dsd -> {
                active.awaitPlayIntent()
                selectUsbDevice(active)
            }
            is DecodedFormat.IntegerPcm -> {
                active.awaitPlayIntent()
                val device = checkNotNull(preferredDevice)
                try {
                    if (!allowUsbDevice(active, device)) {
                        declinedPcmDevices.add(device.deviceName)
                        throw UsbPcmSetupFailed()
                    }
                } catch (error: PlaybackException) {
                    throw UsbPcmSetupFailed(error)
                }
                device
            }
            is DecodedFormat.Pcm -> null
        }
        val reviewUsbAtNextTrack = active.preferUsbPcm && usbPcmDevice() != null
        val transitions = if (decodedFormat is DecodedFormat.Pcm && !decodedFormat.fromDsd && !reviewUsbAtNextTrack) {
            PcmTransitions(
                format = decodedFormat,
                initial = initial,
                startPositionMillis = active.startPositionMillis,
                prefetch = { request, tail ->
                    val gapless = request.overlapMillis == 0L
                    openInput(
                        scope = active.prefetchScope,
                        session = active,
                        uri = request.uri,
                        positionMillis = request.range?.startMillis ?: 0L,
                        endPositionMillis = request.range?.endMillis,
                        pcmOutput = decodedFormat.takeUnless { gapless },
                        introMillis = when {
                            gapless -> 250
                            tail != null -> request.overlapMillis + AdaptiveTransition.SILENCE_LIMIT_MILLIS + TempoMatching.RETURN_MILLIS
                            else -> request.overlapMillis
                        },
                        transitionTail = tail,
                        measuredReplayGain = request.measuredReplayGain,
                    )
                },
                onStart = { request, input, duration, position, mix ->
                    startTransition(active, request, input, duration, position, mix)
                },
            )
        } else {
            null
        }
        return withContext(Dispatchers.IO) {
            var completedFormat: PlaybackFormat? = null
            while (completedFormat == null) {
                val intent = active.awaitPlayIntent()
                // Source preparation and USB permission do not hold the output lock.
                completedFormat = outputLock.withLock {
                    if (requestFocusIfCurrent(active, intent)) {
                        playOutput(
                            active = active,
                            initial = initial,
                            source = source,
                            usbDevice = usbDevice,
                            transitions = transitions,
                        )
                    } else {
                        null
                    }
                }
            }
            completedFormat
        }
    }

    private fun openInput(
        scope: CoroutineScope,
        session: Session,
        uri: Uri,
        positionMillis: Long,
        endPositionMillis: Long? = null,
        pcmOutput: DecodedFormat.Pcm? = null,
        introMillis: Long = 0,
        transitionTail: TransitionTail? = null,
        measuredReplayGain: MeasuredReplayGain?,
        tryIntegerPcm: Boolean = false,
    ): PlaybackInput {
        val cancellation = session.newInput()
        return PlaybackInput(
            scope = scope,
            resolver = context.contentResolver,
            uri = uri,
            startPositionMillis = positionMillis,
            endPositionMillis = endPositionMillis,
            passthroughDsd = session.dsdOutput != DsdOutput.D2P,
            cancellation = cancellation,
            outputFormat = pcmOutput,
            tryIntegerPcm = tryIntegerPcm,
            introMillis = introMillis,
            transitionTail = transitionTail,
            measuredReplayGain = measuredReplayGain,
            onClosed = { session.closeInput(cancellation) },
        )
    }

    private suspend fun startTransition(
        active: Session,
        target: TrackTransition,
        input: PlaybackInput,
        durationMillis: Long,
        positionMillis: Long,
        mix: PlaybackMix?,
    ): Boolean =
        withContext(Dispatchers.Main.immediate) {
            if (session !== active || !active.intent.playing || upcomingTransition != target || !onTrackTransition(target)) {
                return@withContext false
            }
            if (upcomingTransition == target) {
                upcomingTransition = null
            }
            source = target.uri
            sourceRange = target.range
            sourceReplayGain = target.measuredReplayGain
            active.currentInput = input
            mutableState.value = state.value.copy(
                positionMillis = positionMillis,
                positionSampleNanos = System.nanoTime(),
                durationMillis = durationMillis,
                mix = mix,
                playbackSpeed = (input.intro?.tempo?.mediaSpeedAfter(0) ?: 1f) * active.outputSpeed,
            )
            true
        }

    private suspend fun playOutput(
        active: Session,
        initial: PlaybackInput,
        source: PreparedAudio,
        usbDevice: UsbDevice?,
        transitions: PcmTransitions?,
    ): PlaybackFormat {
        val decodedFormat = source.format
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
            is DecodedFormat.IntegerPcm -> try {
                playbackStep(PlaybackFailure.USB_FORMAT) {
                    UsbOutput.open(usbManager, checkNotNull(usbDevice), decodedFormat, active.dsdOutput)
                }
            } catch (error: PlaybackException) {
                Log.w("UniversePlayer", "Exclusive USB PCM setup failed", error.cause)
                throw UsbPcmSetupFailed(error)
            }
        }
        val failure = when (decodedFormat) {
            is DecodedFormat.Pcm -> PlaybackFailure.SYSTEM_OUTPUT
            is DecodedFormat.Dsd, is DecodedFormat.IntegerPcm -> PlaybackFailure.USB_STREAM
        }
        try {
            val convolver = (output.format as? PlaybackFormat.Pcm)?.let { format ->
                PcmConvolver(CoroutineScope(currentCoroutineContext()), context.contentResolver, format)
            }
            convolver.use {
                render(
                    active = active,
                    output = output,
                    outputFailure = failure,
                    initial = initial,
                    transitions = transitions,
                    convolver = convolver,
                )
            }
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
        initial: PlaybackInput,
        transitions: PcmTransitions?,
        convolver: PcmConvolver?,
    ) {
        val pcmFormat = output.format as? PlaybackFormat.Pcm
        val equalizer = pcmFormat?.let(::PcmEqualizer)
        val crossfeed = PcmCrossfeed.forOutput(output.format, crossfeedSettings)
        val pcmOutput = output as? PcmOutput
        val directPcmOutput = (output as? UsbOutput)?.takeIf { it.format is PlaybackFormat.UsbPcm }
        var spectrumCapture: PcmSpectrumCapture? = null
        var buffer: ByteBuffer? = null
        var bufferInput: PlaybackInput? = null
        var playing = false
        var appliedRevision = -1
        var lastPositionUpdate = 0L
        var endOfInput = false
        var renderedMillis = state.value.renderedAudioMillis.toDouble()
        var lastOutputPosition = 0L
        fun sampleOutput(): Long {
            val position = output.positionMillis
            renderedMillis += (position - lastOutputPosition).coerceAtLeast(0L) / active.outputSpeed.toDouble()
            lastOutputPosition = position
            return renderedMillis.toLong()
        }
        fun applyEffects(data: ByteBuffer, amplitude: Double, mixed: Boolean) {
            val reverberating = convolver?.apply(data, convolutionSettings) == true
            val crossfeedApplied = crossfeed?.apply(data, crossfeedSettings) == true
            equalizer?.apply(data, equalizerProfile, amplitude, forceClamp = mixed || reverberating || crossfeedApplied)
        }
        suspend fun stage(data: ByteBuffer, owner: PlaybackInput?) {
            val settings = replayGainSettings
            val amplitude = transitions?.process(data, upcomingTransition, settings) ?: initial.gainAmplitude(settings)
            applyEffects(data, amplitude, mixed = transitions?.mixedBuffer == true)
            buffer = data
            bufferInput = owner
        }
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
            }
            val rate = requestedRate
            if (pcmOutput != null) {
                playbackStep(outputFailure) { pcmOutput.applyRate(rate) }
            }
            val outputSpeed = pcmOutput?.appliedRate?.speed ?: 1f
            val rateRejected = pcmOutput != null && pcmOutput.appliedRate != rate
            if (outputSpeed != active.outputSpeed) sampleOutput()
            active.outputSpeed = outputSpeed
            if (intent.revision != appliedRevision) {
                appliedRevision = intent.revision
                withContext(Dispatchers.Main.immediate) {
                    if (session === active && active.intent == intent) {
                        mutableState.value = state.value.copy(
                            phase = PlaybackPhase.PLAYING,
                            positionSampleNanos = System.nanoTime(),
                            format = output.format,
                            failure = null,
                            playbackSpeed = outputSpeed * (transitions?.speedAt(pcmOutput?.positionFrames ?: 0) ?: 1f),
                            rateAdjustmentRejected = rateRejected,
                            usbPcmVerified = directPcmOutput?.pcmVerified == true,
                        )
                    }
                }
            }

            val pending = buffer
            val now = SystemClock.elapsedRealtime()
            if (playing && now - lastPositionUpdate >= 80) {
                playbackStep(outputFailure) { directPcmOutput?.readPcmStatus() }
                val position = if (transitions != null && pcmOutput != null) {
                    transitions.positionMillis(pcmOutput.positionFrames)
                } else {
                    active.startPositionMillis + output.positionMillis
                }
                val sampledAt = System.nanoTime()
                val mix = if (transitions != null && pcmOutput != null) transitions.mixAt(pcmOutput.positionFrames) else null
                val speed = if (transitions != null && pcmOutput != null) transitions.speedAt(pcmOutput.positionFrames) else 1f
                val rendered = sampleOutput()
                lastPositionUpdate = now
                withContext(Dispatchers.Main.immediate) {
                    if (session === active && active.intent == intent) {
                        val current = state.value
                        val limit = current.durationMillis.takeIf { it > 0 } ?: Long.MAX_VALUE
                        val clampedPosition = position.coerceAtMost(limit)
                        // A stalled output must not refresh the prediction window.
                        val sampleTime = if (clampedPosition == current.positionMillis) current.positionSampleNanos else sampledAt
                        mutableState.value = current.copy(
                            positionMillis = clampedPosition,
                            positionSampleNanos = sampleTime,
                            mix = mix,
                            playbackSpeed = speed * outputSpeed,
                            rateAdjustmentRejected = rateRejected,
                            renderedAudioMillis = rendered,
                            usbPcmVerified = directPcmOutput?.pcmVerified == true,
                        )
                    }
                }
            }
            when {
                pending != null -> {
                    val listening = pcmFormat != null && spectrum.hasListeners
                    val generation = if (listening) spectrum.currentGeneration else 0
                    val start = pending.position()
                    val written = playbackStep(outputFailure) { output.write(pending) }
                    if (written == 0) {
                        delay(5)
                    } else if (listening && pcmFormat != null) {
                        val capture = spectrumCapture ?: spectrum.capture(pcmFormat).also { spectrumCapture = it }
                        capture.write(pending, start, written, generation)
                    } else {
                        spectrumCapture = null
                    }
                    if (!pending.hasRemaining()) {
                        bufferInput?.recycle(pending)
                        buffer = null
                        bufferInput = null
                    }
                }
                endOfInput -> {
                    if (playbackStep(outputFailure) { output.drain() }) {
                        playbackStep(outputFailure) { directPcmOutput?.readPcmStatus() }
                        val rendered = sampleOutput()
                        withContext(Dispatchers.Main.immediate) {
                            if (session === active) {
                                mutableState.value = state.value.copy(
                                    renderedAudioMillis = rendered,
                                    usbPcmVerified = directPcmOutput?.pcmVerified == true,
                                )
                            }
                        }
                        return
                    }
                    delay(5)
                }
                else -> {
                    val intro = transitions?.takeIntro()
                    if (intro != null) {
                        stage(intro, null)
                        continue
                    }
                    val input = transitions?.input ?: initial
                    select {
                        active.intentChanges.onReceive { }
                        input.samples.onReceiveCatching { result ->
                            val samples = result.getOrNull()
                            if (samples != null) {
                                stage(samples, input)
                            } else {
                                val tail = transitions?.continueAfterEof(replayGainSettings)
                                if (tail != null) {
                                    applyEffects(tail, amplitude = 1.0, mixed = true)
                                    buffer = tail
                                } else if (result.exceptionOrNull() != null ||
                                    transitions?.appendGaplessAtEof(upcomingTransition) != true
                                ) {
                                    result.exceptionOrNull()?.let { failure ->
                                        playbackStep(PlaybackFailure.SOURCE) { throw failure }
                                    }
                                    endOfInput = true
                                }
                            }
                        }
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
        if (!allowUsbDevice(active, device)) throw PlaybackException(PlaybackFailure.USB_PERMISSION)
        return device
    }

    private fun usbPcmDevice(): UsbDevice? =
        usbManager.playbackDevices().singleOrNull()?.takeUnless { it.deviceName in declinedPcmDevices }

    private fun canSwitchToAttachedDac(active: Session): Boolean {
        val decoded = active.decodedFormat as? DecodedFormat.Pcm ?: return false
        if (!preferUsbPcm || decoded.fromDsd || state.value.phase == PlaybackPhase.PREPARING) return false
        val device = usbPcmDevice() ?: return false
        return device.deviceName != active.attemptedPcmDevice
    }

    private suspend fun allowUsbDevice(active: Session, device: UsbDevice): Boolean {
        active.usbDeviceName = device.deviceName
        return playbackStep(PlaybackFailure.USB_PERMISSION) {
            usbManager.requestPlaybackPermission(
                context = context,
                device = device,
            )
        }
    }

    private suspend fun requestFocusIfCurrent(
        active: Session,
        intent: PlayIntent,
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        session === active && active.intent == intent && requestFocus(active)
    }

    private suspend fun requestFocus(active: Session): Boolean {
        if (!usesAudioFocus || hasAudioFocus) {
            return true
        }
        abandonFocus()
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(
                { change ->
                    if (session === active && focusRequest === request) {
                        hasAudioFocus = change == AudioManager.AUDIOFOCUS_GAIN
                        when (change) {
                            AudioManager.AUDIOFOCUS_GAIN -> {
                                if (active.intent.request == PlayRequest.WAIT_FOR_FOCUS) {
                                    updatePlayRequest(active, PlayRequest.PLAY)
                                }
                            }
                            AudioManager.AUDIOFOCUS_LOSS -> pauseAndReleaseUsbOutput()
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                                if (active.intent.playing) updatePlayRequest(active, PlayRequest.WAIT_FOR_FOCUS)
                            }
                        }
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            .build()
        val result = playbackStep(PlaybackFailure.AUDIO_FOCUS) {
            audioManager.requestAudioFocus(request)
        }
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted && result != AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            throw PlaybackException(PlaybackFailure.AUDIO_FOCUS)
        }
        focusRequest = request
        hasAudioFocus = granted
        if (!granted) updatePlayRequest(active, PlayRequest.WAIT_FOR_FOCUS)
        return granted
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        hasAudioFocus = false
        audioManager.abandonAudioFocusRequest(request)
    }

    private enum class PlayRequest { PLAY, PAUSE, WAIT_FOR_FOCUS }

    private data class PlayIntent(
        val request: PlayRequest,
        val revision: Int,
    ) {
        val playing: Boolean get() = request == PlayRequest.PLAY
    }

    private class Session(
        val uri: Uri,
        val dsdOutput: DsdOutput,
        val preferUsbPcm: Boolean,
        val startPositionMillis: Long,
        val endPositionMillis: Long?,
        var measuredReplayGain: MeasuredReplayGain?,
    ) {
        private val inputs = mutableSetOf<DecoderCancellation>()
        private var cancelled = false
        val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var currentInput: PlaybackInput? = null
        @Volatile var outputSpeed = 1f
        @Volatile
        var intent = PlayIntent(PlayRequest.PLAY, revision = 0)
            private set
        val intentChanges = Channel<Unit>(Channel.CONFLATED)
        var decodedFormat: DecodedFormat? = null
        var usbDeviceName: String? = null
        var attemptedPcmDevice: String? = null

        fun newInput(): DecoderCancellation = synchronized(inputs) {
            if (cancelled) {
                throw CancellationException("Playback cancelled")
            }
            DecoderCancellation().also(inputs::add)
        }

        fun closeInput(cancellation: DecoderCancellation) = synchronized(inputs) {
            inputs.remove(cancellation)
            try {
                cancellation.close()
            } catch (error: IOException) {
                Log.w("UniversePlayer", "Unable to close input cancellation pipe", error)
            }
        }

        fun cancelInputs() {
            synchronized(inputs) {
                cancelled = true
                inputs.forEach(DecoderCancellation::cancel)
            }
            prefetchScope.cancel()
        }

        fun setPlayRequest(request: PlayRequest): Boolean {
            val previous = intent
            if (previous.request == request) {
                return false
            }
            intent = PlayIntent(
                request = request,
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

}

private class PlaybackException(
    val failure: PlaybackFailure,
    cause: Throwable? = null,
) : Exception(cause)

private class UsbPcmSetupFailed(cause: Throwable? = null) : Exception(cause)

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
