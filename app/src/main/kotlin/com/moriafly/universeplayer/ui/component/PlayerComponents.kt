package com.moriafly.universeplayer.ui.component

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.artwork.cachedArtwork
import com.moriafly.universeplayer.data.artwork.loadArtwork
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.playback.DsdOutput
import com.moriafly.universeplayer.playback.PlaybackFailure
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.icons.GlasmioIcon
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import java.util.Locale

@Composable
internal fun rememberCoverBitmap(song: Song?, pixels: Int): Bitmap? {
    val context = LocalContext.current
    val uri = song?.uri
    val revision = song?.artworkRevision
    var image by remember(uri, revision, pixels) { mutableStateOf(cachedArtwork(song, pixels)) }
    LaunchedEffect(uri, revision, pixels) {
        image = song?.let { loadArtwork(context, it, pixels) }
    }
    return image
}

@Composable
internal fun Cover(
    song: Song?,
    modifier: Modifier = Modifier,
    radius: Dp = 14.dp,
    pixels: Int = 320,
    showPlaceholder: Boolean = true,
) {
    val bitmap = rememberCoverBitmap(song, pixels)
    Box(modifier.clip(RoundedCornerShape(radius)), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else if (showPlaceholder) {
            val seed = song?.albumId?.hashCode() ?: song?.id?.hashCode() ?: 0
            val tint = Color.hsv(Math.floorMod(seed, 360).toFloat(), 0.47f, 0.48f)
            Box(
                Modifier.fillMaxSize().background(Brush.radialGradient(
                    colors = listOf(tint, Color(0xFF161731)),
                    center = Offset(0f, 0f),
                )),
                contentAlignment = Alignment.Center,
            ) {
                GlasmioIcon("music.note", null, tint = Color.White.copy(alpha = 0.82f))
            }
        }
    }
}

@Composable
internal fun PlayerIcon(
    icon: Int,
    label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = GlasmioTheme.colors.content,
    enabled: Boolean = true,
    size: Dp? = null,
    iconSize: Dp = 22.dp,
    systemName: String? = null,
) {
    val description = stringResource(label)
    val accessible = modifier.semantics { contentDescription = description }
    val iconTint = if (enabled) tint else tint.copy(alpha = 0.38f)
    val glyph: @Composable () -> Unit = {
        if (systemName != null) GlasmioIcon(systemName, null, tint = iconTint, size = iconSize)
        else AppSymbol(icon, null, tint = iconTint, size = iconSize)
    }
    if (GlasmioTheme.appearance.liquidGlassEnabled) {
        GlasmioIconButton(
            onClick = onClick,
            modifier = accessible,
            enabled = enabled,
            style = GlassSurfaceStyle.Navigation,
            size = size,
        ) {
            glyph()
        }
    } else {
        Box(
            accessible.size(size ?: GlasmioTheme.dimensions.iconButtonSize)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            glyph()
        }
    }
}

@Composable
internal fun AppSymbol(
    icon: Int,
    label: String?,
    modifier: Modifier = Modifier,
    tint: Color = GlasmioTheme.colors.content,
    size: Dp = 22.dp,
) {
    val symbol = when (icon) {
        R.drawable.ic_library -> "square.stack.fill"
        R.drawable.ic_search -> "magnifyingglass"
        R.drawable.ic_settings -> "gearshape"
        R.drawable.ic_add -> "plus"
        R.drawable.ic_arrow -> "chevron.right"
        R.drawable.ic_back -> "chevron.left"
        R.drawable.ic_down -> "chevron.down"
        R.drawable.ic_play -> "play.fill"
        R.drawable.ic_pause -> "pause.fill"
        R.drawable.ic_previous -> "backward.fill"
        R.drawable.ic_next -> "forward.fill"
        R.drawable.ic_more -> "ellipsis"
        R.drawable.ic_song -> "music.note"
        R.drawable.ic_disc -> "music.note"
        R.drawable.ic_heart -> "heart"
        R.drawable.ic_lyrics -> "text.bubble"
        R.drawable.ic_queue -> "music.note.list"
        R.drawable.ic_shuffle -> "shuffle"
        R.drawable.ic_repeat -> "repeat"
        R.drawable.ic_folder -> "folder"
        R.drawable.ic_person -> "person.fill"
        R.drawable.ic_clock -> "clock"
        else -> null
    }
    if (symbol == null) {
        Image(
            androidx.compose.ui.res.painterResource(icon), label, modifier.size(size),
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint),
        )
    } else {
        GlasmioIcon(symbol, label, modifier, tint, size)
    }
}

@Composable
internal fun SongRow(
    song: Song,
    onClick: () -> Unit,
    current: Boolean,
    modifier: Modifier = Modifier,
    options: @Composable () -> Unit,
) {
    val detail = listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ")
    GlasmioListRow(
        title = song.title,
        modifier = modifier,
        subtitle = detail.takeIf { it.isNotEmpty() },
        titleColor = if (current) GlasmioTheme.colors.accent else Color.Unspecified,
        leading = { Cover(song, Modifier.size(44.dp), pixels = 144, radius = 8.dp) },
        trailing = options,
        onClick = onClick,
    )
}

@Composable
internal fun OptionsMenu(
    itemCount: Int,
    label: Int = R.string.more,
    plainAnchor: Boolean = false,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    GlasmioMenu(
        expanded = open,
        onExpandedChange = { open = it },
        itemCount = itemCount,
        keepAnchorVisible = plainAnchor,
        morphFromAnchor = !plainAnchor,
        anchor = { expand ->
            if (plainAnchor) {
                Box(
                    modifier = Modifier.size(GlasmioTheme.dimensions.iconButtonSize)
                        .clickable(role = Role.Button, onClick = expand),
                    contentAlignment = Alignment.Center,
                ) {
                    SfIcon("ellipsis", stringResource(label), tint = GlasmioTheme.colors.content)
                }
            } else {
                PlayerIcon(R.drawable.ic_more, label, expand, size = 38.dp, iconSize = 17.dp)
            }
        },
        content = { _, close -> content(close) },
    )
}

@Composable
internal fun MenuAction(label: Int, close: () -> Unit, action: () -> Unit) {
    GlasmioMenuItem(
        title = stringResource(label),
        onClick = {
            close()
            action()
        },
    )
}

@Composable
internal fun PlayerText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = GlasmioTheme.colors.content,
    style: TextStyle = GlasmioTheme.typography.bodyLarge,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    BasicText(text, modifier, style.copy(color = color, fontWeight = fontWeight ?: style.fontWeight),
        overflow = overflow, maxLines = maxLines)
}

internal fun playbackTime(position: Long): String {
    val total = position.coerceAtLeast(0) / 1000
    val minutes = total / 60
    return if (minutes >= 60) {
        String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, total % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, total % 60)
    }
}

internal val DsdOutput.label: Int get() = when (this) {
    DsdOutput.D2P -> R.string.output_d2p
    DsdOutput.DOP -> R.string.output_dop
    DsdOutput.NATIVE -> R.string.output_native_dsd
}

internal val PlaybackFailure.label: Int get() = when (this) {
    PlaybackFailure.SOURCE -> R.string.playback_failed
    PlaybackFailure.SYSTEM_OUTPUT -> R.string.system_output_failed
    PlaybackFailure.AUDIO_FOCUS -> R.string.audio_focus_failed
    PlaybackFailure.USB_MISSING -> R.string.usb_dac_missing
    PlaybackFailure.USB_MULTIPLE -> R.string.usb_dac_multiple
    PlaybackFailure.USB_PERMISSION -> R.string.usb_dac_permission_denied
    PlaybackFailure.USB_FORMAT -> R.string.usb_dac_format_failed
    PlaybackFailure.USB_STREAM -> R.string.usb_dac_stream_failed
    PlaybackFailure.USB_DISCONNECTED -> R.string.usb_dac_disconnected
}
