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
                var demoMode by rememberSaveable { mutableStateOf(false) }

                if (demoMode) {
                    DisplayScreen(demoMode = true, onExitDemo = { demoMode = false })
                } else {
                    // Single source of truth: the activity-scoped BleSetupViewModel.
                    val setupViewModel: BleSetupViewModel = viewModel()
                    val uiState by setupViewModel.state.collectAsStateWithLifecycle()
                    var confirmed by rememberSaveable { mutableStateOf(false) }

                    when {
                        uiState.connected && confirmed -> DisplayScreen()
                        else ->
                            SetupScreen(
                                onConnected = { confirmed = true },
                                onTryGestureDemo = { demoMode = true },
                                viewModel = setupViewModel,
                            )
                    }
                }
            }
        }
    }
}
