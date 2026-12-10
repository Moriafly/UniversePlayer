package com.moriafly.universeplayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.moriafly.universeplayer.player.PlayerScreen
import com.moriafly.universeplayer.player.PlayerViewModel

class MainActivity : ComponentActivity() {
    private val playerViewModel by viewModels<PlayerViewModel>()
    private val openAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(playerViewModel::openAudio)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            PlayerScreen(
                viewModel = playerViewModel,
                onOpenAudio = { openAudio.launch(arrayOf("*/*")) },
            )
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            playerViewModel.onBackgrounded()
        }
    }
}
