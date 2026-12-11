package com.moriafly.universeplayer.ui.screen.equalizer

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.data.equalizer.EqualizerExportRequest
import com.moriafly.universeplayer.data.equalizer.EqualizerFileType
import com.moriafly.universeplayer.data.equalizer.EqualizerPreset
import com.moriafly.universeplayer.data.equalizer.EqualizerSettingsState
import com.moriafly.universeplayer.data.equalizer.LocalConvolution
import com.moriafly.universeplayer.data.equalizer.LocalConvolutionStore
import com.moriafly.universeplayer.data.equalizer.LocalImpulseResponse
import com.moriafly.universeplayer.data.equalizer.MaxEqualizerPresetName
import com.moriafly.universeplayer.data.equalizer.MaxEqualizerPresets
import com.moriafly.universeplayer.data.equalizer.export
import com.moriafly.universeplayer.data.equalizer.readEqualizerPreset
import com.moriafly.universeplayer.data.equalizer.readEqualizerSettings
import com.moriafly.universeplayer.data.equalizer.saveEqualizer
import com.moriafly.universeplayer.data.library.readLocalText
import com.moriafly.universeplayer.playback.EqualizerProfile
import com.moriafly.universeplayer.playback.PlaybackFormat
import com.moriafly.universeplayer.player.PlaybackService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class EqualizerViewModel(
    private val application: Application,
    private val service: StateFlow<PlaybackService?>,
) : ViewModel() {
    private val playbackSettings = PlayerStorage.active(application).preferences("playback")
    private val mutableEqualizer = MutableStateFlow(playbackSettings.readEqualizerSettings())
    val uiState = mutableEqualizer.asStateFlow()
    private val convolutionStore = LocalConvolutionStore(application)
    private val mutableConvolution = MutableStateFlow(ConvolutionUiState(convolutionStore.read()))
    val convolution = mutableConvolution.asStateFlow()
    private val equalizerExports = Channel<EqualizerExportRequest>(Channel.BUFFERED)
    val equalizerExportRequests = equalizerExports.receiveAsFlow()
    private var pendingEqualizerExport: PendingEqualizerExport? = null

    private val events = Channel<EqualizerMessage>(Channel.BUFFERED)
    val messages = events.receiveAsFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val outputFormat = service
        .flatMapLatest { connection ->
            connection?.state?.map { it.format } ?: flowOf(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), initialValue = service.value?.state?.value?.format)

    fun setEqualizer(profile: EqualizerProfile) = updateEqualizer { it.copy(profile = profile) }

    fun setConvolutionEnabled(enabled: Boolean) = updateConvolution { it.copy(enabled = enabled) }

    fun setConvolutionMix(wetMix: Float) = updateConvolution { it.copy(wetMix = wetMix.coerceIn(0f, 1f)) }

    fun importImpulse(uri: Uri) = replaceImpulse { convolutionStore.importResponse(uri) }

    fun removeImpulse() = replaceImpulse { null }

    private fun replaceImpulse(load: suspend () -> LocalImpulseResponse?) {
        val state = mutableConvolution.value
        if (state.updatingImpulse) return
        mutableConvolution.value = state.copy(updatingImpulse = true)
        edit(failure = EqualizerMessage.IMPULSE_FAILED) {
            try {
                val response = load()
                val value = state.value.copy(response = response, enabled = response != null)
                convolutionStore.replace(previous = state.value, value = value)
                publishConvolution(value)
            } finally {
                mutableConvolution.value = mutableConvolution.value.copy(updatingImpulse = false)
            }
        }
    }

    private fun updateConvolution(transform: (LocalConvolution) -> LocalConvolution) {
        val state = mutableConvolution.value
        if (state.updatingImpulse || state.value.response == null) return
        val value = transform(state.value)
        if (value != state.value) {
            convolutionStore.saveControls(value)
            publishConvolution(value)
        }
    }

    private fun publishConvolution(value: LocalConvolution) {
        mutableConvolution.value = mutableConvolution.value.copy(value = value)
        service.value?.setConvolution(value.settings)
    }

    fun saveEqualizerPreset(name: String) {
        val title = name.trim().take(MaxEqualizerPresetName)
        if (title.isBlank()) return
        updateEqualizer { state ->
            if (state.presets.size >= MaxEqualizerPresets) state else {
                state.copy(presets = state.presets + EqualizerPreset(UUID.randomUUID(), title, state.profile))
            }
        }
    }

    fun loadEqualizerPreset(id: UUID) {
        val preset = mutableEqualizer.value.presets.firstOrNull { it.id == id } ?: return
        setEqualizer(preset.profile)
    }

    fun renameEqualizerPreset(id: UUID, name: String) {
        val title = name.trim().take(MaxEqualizerPresetName)
        if (title.isNotBlank()) updateEqualizer { state ->
            state.copy(presets = state.presets.map { if (it.id == id) it.copy(name = title) else it })
        }
    }

    fun deleteEqualizerPreset(id: UUID) = updateEqualizer { state ->
        state.copy(presets = state.presets.filterNot { it.id == id })
    }

    fun importEqualizer(uri: Uri) = edit {
        val preset = withContext(Dispatchers.IO) {
            val name = application.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
            val fallback = name?.substringBeforeLast('.')?.takeIf(String::isNotBlank)
                ?: application.getString(R.string.eq_imported_name)
            readEqualizerPreset(checkNotNull(readLocalText(application, uri)), fallback)
        }
        check(mutableEqualizer.value.presets.size < MaxEqualizerPresets)
        updateEqualizer { it.copy(profile = preset.profile, presets = it.presets + preset) }
        events.send(EqualizerMessage.IMPORTED)
    }

    fun requestEqualizerExport(type: EqualizerFileType) = edit {
        if (pendingEqualizerExport != null) return@edit
        val id = UUID.randomUUID()
        val profile = mutableEqualizer.value.profile
        val name = application.getString(R.string.equalizer)
        val format = service.value?.state?.value?.format as? PlaybackFormat.Pcm
        val text = withContext(Dispatchers.Default) { EqualizerPreset(id, name, profile).export(type, format?.sampleRateHz ?: 48_000) }
        if (pendingEqualizerExport == null) {
            pendingEqualizerExport = PendingEqualizerExport(id, text)
            equalizerExports.send(EqualizerExportRequest(id, "UniversePlayer-EQ." + type.extension, type.mimeType))
        }
    }

    fun completeEqualizerExport(id: UUID, uri: Uri?) = edit {
        val (pendingId, text) = pendingEqualizerExport ?: return@edit
        if (pendingId != id) return@edit
        pendingEqualizerExport = null
        if (uri != null) {
            withContext(Dispatchers.IO) {
                checkNotNull(application.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
            }
            events.send(EqualizerMessage.EXPORTED)
        }
    }

    private fun updateEqualizer(transform: (EqualizerSettingsState) -> EqualizerSettingsState) {
        val previous = mutableEqualizer.value
        val value = transform(previous)
        if (value == previous) return
        playbackSettings.saveEqualizer(value, previous)
        mutableEqualizer.value = value
        if (value.profile != previous.profile) service.value?.setEqualizer(value.profile)
    }

    private fun edit(failure: EqualizerMessage = EqualizerMessage.FAILED, action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                events.send(failure)
            }
        }
    }

    private data class PendingEqualizerExport(val id: UUID, val text: String)
}

internal data class ConvolutionUiState(val value: LocalConvolution, val updatingImpulse: Boolean = false)

internal enum class EqualizerMessage(@StringRes val text: Int) {
    IMPORTED(R.string.eq_import_success),
    EXPORTED(R.string.eq_export_success),
    IMPULSE_FAILED(R.string.impulse_response_failed),
    FAILED(R.string.operation_failed),
}
