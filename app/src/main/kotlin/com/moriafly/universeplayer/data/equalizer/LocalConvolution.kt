package com.moriafly.universeplayer.data.equalizer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.PlayerStorage
import com.moriafly.universeplayer.playback.ConvolutionSettings
import com.moriafly.universeplayer.playback.ImpulseResponse
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class LocalImpulseResponse(val id: UUID, val title: String, val response: ImpulseResponse)

internal data class LocalConvolution(
    val response: LocalImpulseResponse? = null,
    val enabled: Boolean = false,
    val wetMix: Float = 1f,
) {
    val settings: ConvolutionSettings
        get() = ConvolutionSettings(impulse = response?.response, enabled = enabled, wetMix = wetMix)
}

internal class LocalConvolutionStore(
    context: Context,
    storage: PlayerStorage = PlayerStorage.active(context),
) {
    private val context = context.applicationContext
    private val preferences = storage.preferences("convolution")
    private val directory = storage.files("impulse_responses")

    fun read(): LocalConvolution {
        val id = preferences.getString("impulse", null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val rate = preferences.getInt("sample_rate", 0)
        val response = id?.let {
            val file = fileFor(id)
            if (rate in 1_000..192_000 && file.isFile) {
                LocalImpulseResponse(
                    id = id,
                    title = preferences.getString("title", null) ?: context.getString(R.string.impulse_response),
                    response = ImpulseResponse(Uri.fromFile(file), rate),
                )
            } else null
        }
        return LocalConvolution(
            response = response,
            enabled = response != null && preferences.getBoolean("enabled", false),
            wetMix = preferences.getFloat("wet_mix", 1f).takeIf { it in 0f..1f } ?: 1f,
        )
    }

    fun saveControls(value: LocalConvolution) {
        preferences.edit().putBoolean("enabled", value.enabled).putFloat("wet_mix", value.wetMix).apply()
    }

    suspend fun importResponse(uri: Uri): LocalImpulseResponse {
        val id = UUID.randomUUID()
        val file = fileFor(id)
        var retained = false
        try {
            val title = withContext(Dispatchers.IO) {
                directory.mkdirs()
                val resolver = context.contentResolver
                val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                val input = resolver.openInputStream(uri) ?: throw IOException("Unable to open the impulse response")
                input.use { source ->
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        var remaining = MaxFileBytes
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val size = source.read(buffer)
                            if (size == -1) break
                            remaining -= size
                            if (remaining < 0) throw IOException("The impulse response file is too large")
                            output.write(buffer, 0, size)
                        }
                    }
                }
                (name ?: uri.lastPathSegment?.takeIf { uri.scheme == "file" })
                    ?.trim()?.take(180)?.takeIf(String::isNotBlank) ?: context.getString(R.string.impulse_response)
            }
            val response = ImpulseResponse.inspect(context.contentResolver, Uri.fromFile(file))
            retained = true
            return LocalImpulseResponse(id, title, response)
        } finally {
            if (!retained) withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    suspend fun replace(previous: LocalConvolution, value: LocalConvolution) = withContext(NonCancellable + Dispatchers.IO) {
        if (!commit(value)) {
            commit(previous)
            value.response?.let { fileFor(it.id).delete() }
            throw IOException("Unable to save the impulse response")
        }
        previous.response?.let { fileFor(it.id).delete() }
    }

    private fun commit(value: LocalConvolution): Boolean = preferences.edit()
        .putString("impulse", value.response?.id?.toString())
        .putString("title", value.response?.title)
        .putInt("sample_rate", value.response?.response?.sampleRateHz ?: 0)
        .putBoolean("enabled", value.enabled)
        .putFloat("wet_mix", value.wetMix)
        .commit()

    private fun fileFor(id: UUID) = File(directory, "$id.audio")

    private companion object {
        const val MaxFileBytes = 16 * 1024 * 1024
    }
}
