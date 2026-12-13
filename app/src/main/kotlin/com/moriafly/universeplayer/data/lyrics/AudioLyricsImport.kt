package com.moriafly.universeplayer.data.lyrics

import android.content.Context
import android.net.Uri
import com.moriafly.universeplayer.lyrics.audioTranscriptionSource
import com.moriafly.universeplayer.lyrics.canSaveLyrics
import java.util.Locale

internal val audioLyricExtensions = setOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac", "ape", "wma", "aiff")

internal class AudioLyricsModelRequired : IllegalArgumentException()
internal class AudioLyricsModelRejected : IllegalArgumentException()
internal class AudioLyricsDraftExists : IllegalArgumentException()

private val audioModelNames = OfflineLyricsLanguage.entries.associateBy(OfflineLyricsLanguage::archiveName)

internal suspend fun readAudioLyrics(
    context: Context,
    source: Uri,
    displayName: String,
    model: Uri?,
    modelName: String?,
    beforeTranscription: suspend () -> Unit,
): ImportedLyrics? {
    val text = readEmbeddedAudioLyrics(context.contentResolver, source, displayName)
        ?.takeIf { '\u0000' !in it && lyricSourceFits(it) && canSaveLyrics(it) }
    if (text != null) return ImportedLyrics(text)
    // M4A was requested as an embedded-lyrics import only.
    if (displayName.endsWith(".m4a", ignoreCase = true)) return null
    beforeTranscription()

    val preference = context.getSharedPreferences("offline_lyrics_model", Context.MODE_PRIVATE)
    val language = if (model != null) {
        val selected = modelName?.lowercase(Locale.ROOT)?.let(audioModelNames::get) ?: throw AudioLyricsModelRejected()
        if (!installOfflineLyricsModel(context, model, selected)) throw AudioLyricsModelRejected()
        preference.edit().putString("language", selected.name).apply()
        selected
    } else {
        val previous = OfflineLyricsLanguage.entries.firstOrNull { it.name == preference.getString("language", null) }
        val default = if (Locale.getDefault().language == "zh") OfflineLyricsLanguage.CHINESE else OfflineLyricsLanguage.ENGLISH
        (listOfNotNull(previous, default) + OfflineLyricsLanguage.entries).distinct()
            .firstOrNull { hasOfflineLyricsModel(context, it) } ?: throw AudioLyricsModelRequired()
    }
    val result = transcribeOfflineLyrics(context, source, language)
    val lyrics = audioTranscriptionSource(result.lines) ?: return null
    return ImportedLyrics(lyrics, audioTranscription = true, limited = result.limited)
}
