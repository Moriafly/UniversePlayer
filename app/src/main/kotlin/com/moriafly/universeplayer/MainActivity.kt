package com.moriafly.universeplayer

import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.moriafly.universeplayer.ui.main.LocalPlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerDocuments
import com.moriafly.universeplayer.ui.main.PlayerViewModel
import com.moriafly.universeplayer.ui.main.UniversePlayerApp
import com.moriafly.universeplayer.ui.screen.equalizer.EqualizerViewModel
import com.moriafly.universeplayer.ui.screen.lyricseditor.LyricsViewModel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val playerViewModel by viewModels<PlayerViewModel>()
    private val equalizerViewModel by viewModels<EqualizerViewModel> {
        viewModelFactory {
            initializer { EqualizerViewModel(application, playerViewModel.service) }
        }
    }
    private val lyricsViewModel by viewModels<LyricsViewModel> {
        viewModelFactory {
            initializer { LyricsViewModel(application, playerViewModel.service) }
        }
    }
    private lateinit var documents: PlayerDocuments

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        enableEdgeToEdge()

        documents = PlayerDocuments(
            activity = this,
            playerViewModel = playerViewModel,
            equalizerViewModel = equalizerViewModel,
            lyricsViewModel = lyricsViewModel,
        )
        documents.restore(savedInstanceState)
        documents.observeRequests()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                playerViewModel.syncPlaylists(automatic = true)
                playerViewModel.service.filterNotNull().first().resumeSavedPlayback()
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                playerViewModel.libraryRestarts.collect {
                    startActivity(
                        Intent(this@MainActivity, LibraryRestartActivity::class.java)
                            .putExtra(LibraryRestartActivity.PreviousPid, android.os.Process.myPid()),
                    )
                }
            }
        }
        setContent {
            CompositionLocalProvider(LocalPlayerDocuments provides documents) {
                UniversePlayerApp(
                    viewModel = playerViewModel,
                    equalizerViewModel = equalizerViewModel,
                    lyricsViewModel = lyricsViewModel,
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        documents.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        playerViewModel.service.value?.checkpointPlayback()
        lyricsViewModel.checkpointLyricsEditor()
        super.onStop()
    }
}
