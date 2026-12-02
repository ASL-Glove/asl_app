package com.asl.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.asl.app.ui.display.DisplayScreen
import com.asl.app.ui.setup.SetupScreen
import com.asl.app.ui.theme.ASLAppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ASLAppTheme {
                // Single source of truth: the activity-scoped BleSetupViewModel.
                val setupViewModel: BleSetupViewModel = viewModel()
                val uiState by setupViewModel.state.collectAsStateWithLifecycle()

                // "Continue" only gates the transition; the real connection
                // decides whether staying on the display screen is valid.
                var confirmed by rememberSaveable { mutableStateOf(false) }

                when {
                    uiState.connected && confirmed -> DisplayScreen()
                    else -> SetupScreen(
                        onConnected = { confirmed = true },
                        viewModel = setupViewModel,
                    )
                }
            }
        }
    }
}
