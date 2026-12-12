package com.moriafly.universeplayer.ui.screen.settings

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.settings.LibraryPreferences
import com.moriafly.universeplayer.ui.screen.player.playbackSpeedLabel

internal fun LazyListScope.appearanceSettings(
    preferences: LibraryPreferences,
    onPreferences: (LibraryPreferences) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    item {
        SettingsGroup {
            SettingLink(Setting.THEME, onOpen, stringResource(preferences.theme.label))
            SettingLink(Setting.BACKGROUND, onOpen, stringResource(preferences.playerBackground.label))
            if (preferences.playerBackground.hasMotion) {
                SettingLink(Setting.BACKGROUND_SPEED, onOpen, playbackSpeedLabel(preferences.playerBackgroundSpeed))
            }
        }
    }
    item {
        SettingsGroup {
            SettingSwitch(R.string.waveform_progress, preferences.waveformProgress) {
                onPreferences(preferences.copy(waveformProgress = it))
            }
            SettingLink(Setting.WAVEFORM_HEIGHT, onOpen, stringResource(preferences.waveformHeight.label))
        }
    }
    item {
        SettingsGroup {
            SettingLink(Setting.SPECTRUM_STYLE, onOpen, stringResource(preferences.spectrumStyle.label))
            SettingLink(Setting.SPECTRUM_COLOR, onOpen, stringResource(preferences.spectrumColor.label))
        }
    }
}

internal fun LazyListScope.lyricsSettings(
    preferences: LibraryPreferences,
    onPreferences: (LibraryPreferences) -> Unit,
    onOpen: (SettingsPage) -> Unit,
) {
    val lyrics = preferences.lyricsDisplay
    item {
        SettingsGroup {
            SettingLink(Setting.LYRIC_SIZE, onOpen, preferences.lyricSize.toString())
            SettingLink(Setting.COMPANION_SIZE, onOpen, lyrics.companionSize.toString())
            SettingSwitch(R.string.lyrics_translations, lyrics.translations) {
                onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(translations = it)))
            }
            SettingSwitch(R.string.lyrics_pronunciation, lyrics.pronunciation) {
                onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(pronunciation = it)))
            }
            SettingSwitch(R.string.lyrics_highlight_words, lyrics.highlightWords) {
                onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(highlightWords = it)))
            }
            SettingSwitch(R.string.keep_lyrics_awake, preferences.keepLyricsAwake) {
                onPreferences(preferences.copy(keepLyricsAwake = it))
            }
        }
    }
    item {
        val context = LocalContext.current
        SettingsGroup(R.string.lyrics_overlay_settings) {
            SettingSwitch(R.string.lyrics_overlay, preferences.floatingLyrics) { enabled ->
                onPreferences(preferences.copy(floatingLyrics = enabled))
                if (enabled && !Settings.canDrawOverlays(context)) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri()))
                }
            }
            SettingLink(Setting.OVERLAY_SIZE, onOpen, lyrics.floatingSize.toString())
            SettingSwitch(R.string.lyrics_overlay_translations, lyrics.floatingTranslations) {
                onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(floatingTranslations = it)))
            }
            SettingSwitch(R.string.lyrics_overlay_next_line, lyrics.floatingNextLine) {
                onPreferences(preferences.copy(lyricsDisplay = lyrics.copy(floatingNextLine = it)))
            }
        }
    }
}
