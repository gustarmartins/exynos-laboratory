package com.mekki.exynos2200

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.mekki.exynos2200.overlay.OverlayPreferences
import com.mekki.exynos2200.overlay.TelemetryOverlayController
import com.mekki.exynos2200.ui.screens.ExynosPerfScreen
import com.mekki.exynos2200.ui.theme.ExynosTheme
import com.mekki.exynos2200.ui.theme.resolveDarkTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val viewModel by lazy { (application as ExynosPerfApplication).performanceModel() }
    private var openOverlaySettingsSignal by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            val dark = resolveDarkTheme()
            LaunchedEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            ExynosTheme {
                ExynosPerfScreen(
                    vm = viewModel,
                    openOverlaySettingsSignal = openOverlaySettingsSignal,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val optedIn = withContext(Dispatchers.IO) {
                ThermalWatch(application).deliverPending()
                OverlayPreferences.current(this@MainActivity)
                PerfMonitorService.enabled(this@MainActivity)
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (optedIn) {
                    PerfMonitorService.resumeIfEnabled(this@MainActivity)
                }
                TelemetryOverlayController.syncWithConfig(this@MainActivity)
            }
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(TelemetryOverlayController.EXTRA_OPEN_OVERLAY_SETTINGS, false) == true) {
            openOverlaySettingsSignal++
            intent.removeExtra(TelemetryOverlayController.EXTRA_OPEN_OVERLAY_SETTINGS)
        }
    }
}
