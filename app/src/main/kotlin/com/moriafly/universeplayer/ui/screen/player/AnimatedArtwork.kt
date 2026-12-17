package com.moriafly.universeplayer.ui.screen.player

import android.content.ContentUris
import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.moriafly.universeplayer.data.library.Song
import com.moriafly.universeplayer.data.playback.PlaybackPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun Context.findVideo(song: Song, names: String): Uri? {
    val source = Uri.parse(song.uri)
    val files = mutableMapOf<String, Uri>()
    var audio = song.fileName
    if (DocumentsContract.isTreeUri(source)) {
        val id = DocumentsContract.getDocumentId(source)
        val parent = id.substringBeforeLast('/', id.substringBefore(':') + ":")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(source, parent)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        contentResolver.query(children, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val child = cursor.getString(0)
                val name = cursor.getString(1) ?: continue
                if (child == id) audio = name
                else if (name.endsWith(".mp4", true)) {
                    files[name.lowercase()] = DocumentsContract.buildDocumentUriUsingTree(source, child)
                }
            }
        }
    } else {
        val media = if (source.authority == MediaStore.AUTHORITY) source
            else MediaStore.getMediaUri(this, source) ?: return null
        val columns = arrayOf(MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME)
        val (volume, folder) = contentResolver.query(media, columns, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            audio = it.getString(2)
            it.getString(0) to it.getString(1)
        } ?: return null
        val videos = MediaStore.Video.Media.getContentUri(volume)
        contentResolver.query(videos, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
            "relative_path = ?", arrayOf(folder), null)?.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                if (name.endsWith(".mp4", true)) files[name.lowercase()] = ContentUris.withAppendedId(videos, it.getLong(0))
            }
        }
    }
    val track = audio.substringBeforeLast('.') + ".mp4"
    if (!track.equals(audio, true)) files[track.lowercase()]?.let { return it }
    return names.lineSequence().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        .firstNotNullOfOrNull { files[if (it.endsWith(".mp4")) it else "$it.mp4"] }
}

private val LocalArtwork = compositionLocalOf<GraphicsLayer?> { null }
private val LocalArtworkSettings = compositionLocalOf<PlaybackPreferences?> { null }
private val LocalPlayingUri = compositionLocalOf<String?> { null }

// Keep one decoder and one TextureView mounted outside the navigation destinations.
// Each cover draws the same live layer, including during the expansion transition.
@Composable
internal fun ArtworkLayout(
    song: Song?,
    settings: PlaybackPreferences,
    modifier: Modifier,
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    BoxWithConstraints(modifier) {
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val layer = if (song != null && settings.animatedArtwork && lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
            key(song.uri, settings.artworkNames) { artworkSource(song, settings) }
        } else null
        CompositionLocalProvider(
            LocalArtwork provides layer,
            LocalPlayingUri provides song?.uri,
            LocalArtworkSettings provides settings.takeIf {
                it.animatedArtwork && lifecycle.isAtLeast(Lifecycle.State.STARTED)
            },
        ) { content() }
    }
}

@Composable
private fun artworkSource(song: Song, settings: PlaybackPreferences): GraphicsLayer? {
    val uri = rememberVideo(song, settings.artworkNames) ?: return null
    return key(settings.artworkLoopPause, settings.artworkSpeed) {
        val layer = rememberGraphicsLayer()
        var available by remember { mutableStateOf(false) }
        AndroidView(
            factory = {
                ArtworkView(it, uri, settings.artworkLoopPause, settings.artworkSpeed) { visible ->
                    available = visible
                }
            },
            modifier = Modifier.requiredSize(360.dp).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
            },
            onRelease = { it.close() },
        )
        layer.takeIf { available }
    }
}

@Composable
private fun rememberVideo(song: Song, names: String): Uri? {
    val context = LocalContext.current
    return produceState<Uri?>(null, song.uri, names) {
        value = withContext(Dispatchers.IO) { runCatching { context.findVideo(song, names) }.getOrNull() }
    }.value
}

@Composable
internal fun AlbumVideo(song: Song, modifier: Modifier) {
    val settings = LocalArtworkSettings.current ?: return
    if (song.uri == LocalPlayingUri.current) {
        AnimatedArtwork(modifier)
        return
    }
    // Other albums have their own muted preview while the header is mounted.
    key(song.uri, settings.artworkNames) {
        val uri = rememberVideo(song, settings.artworkNames)
        if (uri != null) {
            key(settings.artworkLoopPause, settings.artworkSpeed) {
                AndroidView(
                    factory = { ArtworkView(it, uri, settings.artworkLoopPause, settings.artworkSpeed) },
                    modifier = modifier,
                    onRelease = { it.close() },
                )
            }
        }
    }
}

@Composable
internal fun AnimatedArtwork(modifier: Modifier) {
    val layer = LocalArtwork.current ?: return
    Canvas(modifier) {
        val source = layer.size
        if (source.width > 0 && source.height > 0) {
            scale(size.width / source.width, size.height / source.height, Offset.Zero) {
                drawLayer(layer)
            }
        }
    }
}

private class ArtworkView(
    context: Context,
    private val uri: Uri,
    private val loopPause: Boolean,
    private val speed: Float,
    private val onVisible: ((Boolean) -> Unit)? = null,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var ready = false
    private val replay = Runnable { startVideo() }

    init {
        if (onVisible == null) alpha = 0f
        surfaceTextureListener = this
    }

    private fun showVideo(visible: Boolean) {
        if (onVisible != null) onVisible.invoke(visible) else alpha = if (visible) 1f else 0f
    }

    private fun startVideo() {
        val current = player ?: return
        try {
            current.start()
            if (speed != 1f) current.playbackParams = current.playbackParams.setSpeed(speed)
        } catch (_: RuntimeException) {
            close()
        }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        try {
            val current = MediaPlayer()
            player = current
            current.setOnErrorListener { _, _, _ ->
                if (player === current) close()
                true
            }
            current.setOnPreparedListener {
                if (player === current) {
                    ready = true
                    crop()
                    startVideo()
                }
            }
            current.setOnInfoListener { _, what, _ ->
                if (player === current && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) showVideo(true)
                false
            }
            current.setDataSource(context, uri)
            val surface = Surface(texture)
            try {
                current.setSurface(surface)
            } finally {
                surface.release()
            }
            current.setVolume(0f, 0f)
            current.isLooping = !loopPause
            if (loopPause) {
                current.setOnCompletionListener {
                    if (player === current) {
                        postDelayed(replay, 1_000L)
                    }
                }
            }
            current.prepareAsync()
        } catch (_: Exception) {
            close()
        }
    }

    private fun crop() {
        val current = player ?: return
        if (!ready || width == 0 || height == 0 || current.videoHeight == 0 || current.videoWidth == 0) return
        val ratio = current.videoWidth.toFloat() / current.videoHeight * height / width
        setTransform(Matrix().apply {
            setScale(maxOf(1f, ratio), maxOf(1f, 1f / ratio), width / 2f, height / 2f)
        })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = crop()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
        if (ready) showVideo(true)
    }
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        close()
        return true
    }

    fun close() {
        showVideo(false)
        removeCallbacks(replay)
        ready = false
        player?.release()
        player = null
    }
}
