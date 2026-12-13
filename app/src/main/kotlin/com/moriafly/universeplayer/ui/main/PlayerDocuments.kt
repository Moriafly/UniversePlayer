package com.moriafly.universeplayer.ui.main

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.moriafly.universeplayer.R
import com.moriafly.universeplayer.data.entity.Playlist
import com.moriafly.universeplayer.data.library.CoverEdit
import com.moriafly.universeplayer.data.library.playlistFilename
import com.moriafly.universeplayer.ui.screen.equalizer.EqualizerViewModel
import com.moriafly.universeplayer.ui.screen.lyricseditor.LyricsViewModel
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagAccess
import com.moriafly.universeplayer.ui.screen.settings.ReplayGainTagGrant
import com.moriafly.universeplayer.ui.screen.tracktags.TagAccessRequest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.launch

internal val LocalPlayerDocuments = staticCompositionLocalOf<PlayerDocuments> {
    error("PlayerDocuments is only available inside the player window")
}

internal class PlayerDocuments(
    private val activity: ComponentActivity,
    private val playerViewModel: PlayerViewModel,
    private val equalizerViewModel: EqualizerViewModel,
    private val lyricsViewModel: LyricsViewModel,
) {
    private var lyricsTarget: UUID? = null
    private var lyricsIntoDraft = false
    private var lyricsExportToken: UUID? = null
    private var equalizerExportToken: UUID? = null
    private var playlistExport: Playlist? = null

    private val openAudioLauncher = activity.registerForActivityResult(object : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }) { uris ->
        if (uris.isNotEmpty()) playerViewModel.importFiles(uris)
    }

    private val openFolderLauncher = activity.registerForActivityResult(LocalTree()) { uri -> uri?.let(playerViewModel::importFolder) }

    private val openLyricsLauncher = activity.registerForActivityResult(
        object : ActivityResultContracts.OpenMultipleDocuments() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
    ) { uris ->
        val id = lyricsTarget
        val intoDraft = lyricsIntoDraft
        lyricsTarget = null
        lyricsIntoDraft = false
        if (id != null && uris.isNotEmpty()) {
            if (intoDraft) lyricsViewModel.importLyricsDraft(id, uris) else lyricsViewModel.attachLyrics(id, uris)
        }
    }

    private val saveLyricsLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token = lyricsExportToken
        lyricsExportToken = null
        if (token != null) {
            lyricsViewModel.finishLyricsExport(token, result.data?.data.takeIf { result.resultCode == Activity.RESULT_OK })
        }
    }

    private val openEqualizerLauncher = activity.registerForActivityResult(LocalDocument()) { uri -> uri?.let(equalizerViewModel::importEqualizer) }
    private val openImpulseLauncher = activity.registerForActivityResult(LocalDocument()) { uri ->
        uri?.let(equalizerViewModel::importImpulse)
    }

    private val saveEqualizerLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token = equalizerExportToken
        equalizerExportToken = null
        if (token != null) {
            equalizerViewModel.completeEqualizerExport(token, result.data?.data.takeIf { result.resultCode == Activity.RESULT_OK })
        }
    }

    private val openPlaylistLauncher = activity.registerForActivityResult(LocalDocument()) { uri -> uri?.let(playerViewModel::importPlaylist) }

    private val openBackupLauncher = activity.registerForActivityResult(LocalDocument()) { uri -> uri?.let(playerViewModel::inspectBackup) }

    private val saveBackupLauncher = activity.registerForActivityResult(LocalSaveDocument("application/zip")) { uri -> uri?.let(playerViewModel::exportBackup) }

    private val openPlaylistSyncFolderLauncher = activity.registerForActivityResult(LocalTree()) { uri -> uri?.let(playerViewModel::choosePlaylistSyncFolder) }

    private val savePlaylistLauncher = activity.registerForActivityResult(LocalSaveDocument("application/vnd.apple.mpegurl")) { uri ->
        val playlist = playlistExport
        playlistExport = null
        if (playlist != null && uri != null) {
            playerViewModel.exportPlaylist(playlist, uri)
        }
    }

    private val readAudioPermission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) playerViewModel.scanDevice()
    }

    private val allowMediaWrite = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        playerViewModel.onTagMediaAccessResult(it.resultCode == Activity.RESULT_OK)
    }

    private val selectAudioForWrite = activity.registerForActivityResult(
        object : ActivityResultContracts.OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, tagDocument)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        },
    ) { uri -> playerViewModel.onTagDocumentAccessResult(uri) }
    private var tagDocument: Uri? = null

    private val allowReplayGainMedia = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        playerViewModel.replayGainTags.onGrant(
            if (it.resultCode == Activity.RESULT_OK) ReplayGainTagGrant.Media else ReplayGainTagGrant.Denied,
        )
    }
    private val allowReplayGainFolder = activity.registerForActivityResult(
        object : ActivityResultContracts.OpenDocumentTree() {
            override fun createIntent(context: Context, input: Uri?): Intent =
                super.createIntent(context, input)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        },
    ) { uri ->
        playerViewModel.replayGainTags.onGrant(uri?.let { ReplayGainTagGrant.Folder(it) } ?: ReplayGainTagGrant.Denied)
    }

    private val openTagCoverLauncher = activity.registerForActivityResult(LocalDocument()) { uri ->
        if (uri != null) playerViewModel.changeTagCover(CoverEdit.Replace(uri))
    }

    fun restore(savedInstanceState: Bundle?) {
        equalizerExportToken = savedInstanceState?.getString("equalizer_export_token")?.let(UUID::fromString)
        lyricsTarget = savedInstanceState?.getString("lyrics_target")?.let(UUID::fromString)
        lyricsIntoDraft = savedInstanceState?.getBoolean("lyrics_into_draft") ?: false
        lyricsExportToken = savedInstanceState?.getString("lyrics_export_token")?.let(UUID::fromString)
        val playlistId = savedInstanceState?.getString("playlist_export_id")
        val playlistName = savedInstanceState?.getString("playlist_export_name")
        if (playlistId != null && playlistName != null) {
            playlistExport = Playlist(UUID.fromString(playlistId), playlistName)
        }
    }

    fun save(outState: Bundle) {
        outState.putString("lyrics_target", lyricsTarget?.toString())
        outState.putBoolean("lyrics_into_draft", lyricsIntoDraft)
        outState.putString("lyrics_export_token", lyricsExportToken?.toString())
        outState.putString("equalizer_export_token", equalizerExportToken?.toString())
        outState.putString("playlist_export_id", playlistExport?.id?.toString())
        outState.putString("playlist_export_name", playlistExport?.name)
    }

    fun observeRequests() {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    playerViewModel.tagAccessRequests.collect(::requestTagAccess)
                }
                launch {
                    playerViewModel.replayGainTags.accessRequests.collect(::requestReplayGainAccess)
                }
                launch {
                    lyricsViewModel.lyricsExportRequests.collect { request ->
                        if (lyricsExportToken != null) {
                            lyricsViewModel.finishLyricsExport(request.token, null)
                            return@collect
                        }

                        lyricsExportToken = request.token
                        try {
                            saveLyricsLauncher.launch(createDocumentIntent(request.filename, request.mimeType))
                        } catch (_: ActivityNotFoundException) {
                            lyricsExportToken = null
                            lyricsViewModel.failLyricsExport(request.token)
                        }
                    }
                }
                launch {
                    equalizerViewModel.equalizerExportRequests.collect { request ->
                        equalizerExportToken = request.id
                        try {
                            saveEqualizerLauncher.launch(createDocumentIntent(request.filename, request.mimeType))
                        } catch (_: ActivityNotFoundException) {
                            equalizerExportToken = null
                            equalizerViewModel.completeEqualizerExport(request.id, null)
                        }
                    }
                }
            }
        }
    }

    private fun requestTagAccess(request: TagAccessRequest) {
        try {
            when (request) {
                is TagAccessRequest.Media -> {
                    allowMediaWrite.launch(IntentSenderRequest.Builder(request.sender).build())
                }
                is TagAccessRequest.Document -> {
                    tagDocument = request.originalUri
                    selectAudioForWrite.launch(arrayOf("*/*"))
                }
            }
        } catch (_: ActivityNotFoundException) {
            playerViewModel.tagAccessFailed()
        }
    }

    private fun requestReplayGainAccess(request: ReplayGainTagAccess) {
        try {
            when (request) {
                is ReplayGainTagAccess.Media -> allowReplayGainMedia.launch(IntentSenderRequest.Builder(request.sender).build())
                is ReplayGainTagAccess.Folder -> allowReplayGainFolder.launch(request.initialUri)
            }
        } catch (_: ActivityNotFoundException) {
            playerViewModel.replayGainTags.onGrant(ReplayGainTagGrant.Denied)
        }
    }

    private fun createDocumentIntent(filename: String, mimeType: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, filename)
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }

    fun openAudio() {
        openAudioLauncher.launch(arrayOf("*/*"))
    }

    fun openFolder() {
        openFolderLauncher.launch(null)
    }

    fun chooseLyrics(id: UUID, intoDraft: Boolean = false) {
        lyricsTarget = id
        lyricsIntoDraft = intoDraft
        openLyricsLauncher.launch(arrayOf("*/*"))
    }

    fun chooseTagCover() {
        openTagCoverLauncher.launch(arrayOf("image/jpeg", "image/png"))
    }

    fun openPlaylist() {
        openPlaylistLauncher.launch(arrayOf("*/*"))
    }

    fun exportPlaylist(playlist: Playlist) {
        playlistExport = playlist
        savePlaylistLauncher.launch(playlistFilename(playlist.name, activity.getString(R.string.playlists)))
    }

    fun choosePlaylistSyncFolder() {
        openPlaylistSyncFolderLauncher.launch(playerViewModel.playlistSync.value.folder)
    }

    fun openBackup() {
        openBackupLauncher.launch(arrayOf("*/*"))
    }

    fun saveBackup() {
        saveBackupLauncher.launch("UniversePlayer-" + LocalDate.now() + ".zip")
    }

    fun openEqualizer() {
        openEqualizerLauncher.launch(arrayOf("*/*"))
    }

    fun openImpulseResponse() {
        openImpulseLauncher.launch(arrayOf("*/*"))
    }

    fun scanDevice() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        if (activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            playerViewModel.scanDevice()
        } else {
            readAudioPermission.launch(permission)
        }
    }
}

internal class LocalDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private class LocalTree : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private class LocalSaveDocument(mimeType: String) : ActivityResultContracts.CreateDocument(mimeType) {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}
