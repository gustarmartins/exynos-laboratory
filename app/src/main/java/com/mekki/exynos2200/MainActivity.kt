package com.mekki.exynos2200

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.LaunchedEffect
import com.mekki.exynos2200.ui.screens.ExynosPerfScreen
import com.mekki.exynos2200.ui.theme.ExynosTheme
import com.mekki.exynos2200.ui.theme.resolveDarkTheme

class MainActivity : ComponentActivity() {
    private val viewModel by lazy { (application as ExynosPerfApplication).performanceModel() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                ExynosPerfScreen(viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            val optedIn = withContext(Dispatchers.IO) {
                ThermalWatch(application).deliverPending()
                PerfMonitorService.enabled(this@MainActivity)
            }
            if (optedIn && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                PerfMonitorService.resumeIfEnabled(this@MainActivity)
            }
        }
    }
}
