package com.mekki.exynos2200.perf

import android.hardware.display.DisplayManager
import android.view.Display
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.ui.screens.DisplayRefreshSection
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisplayRefreshSectionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun coldSystemTabOffersRealRatesWhileManagedDisplayReadIsUnavailable() {
        val displays = RuntimeEnvironment.getApplication().getSystemService(DisplayManager::class.java)
        val active = displays.getDisplay(Display.DEFAULT_DISPLAY).mode
        fun mode(id: Int, hz: Float) = ShadowDisplayManager.ModeBuilder.modeBuilder(id)
            .setWidth(active.physicalWidth).setHeight(active.physicalHeight).setRefreshRate(hz).build()
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, mode(active.modeId, 60f), mode(17, 120f))

        val commands = mutableListOf<String>()
        val modes = """{"capability_hash":"cap","prior_hash":"prior","physical":{"modes":[{"id":1,"width":${active.physicalWidth},"height":${active.physicalHeight},"rate_hz":120.00001}]}}"""
        val snapshot = "===MOD===\nINST=1\nEN=1\n===COMMON===\nBOOT=test\n===SYSFS===\nCFLM_WALT=0\n===MANAGED_V1===\nREVISION=8\n===PRIO===\n"
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                commands += command
                val reply = when {
                    "managed request" in command -> """{"result":"APPLIED"}"""
                    "===MOD===" in command -> snapshot
                    "printf 'DISP='" in command -> "BOOT=test\nREVISION=8\nDISP=$modes"
                    "managed display-state" in command -> return CommandResult(2, "", "busy")
                    else -> error("Unexpected display request")
                }
                return CommandResult(0, reply, "")
            }
        }
        val backend = PerfBackend(runner, displays)
        val snap = runBlocking { backend.readFullState(includeDisplay = false) }
        val state = ExynosPerfUiState(bootId = snap.bootId, module = snap.module, display = snap.display)
        assertTrue(state.module.active)
        assertEquals(null, state.display.capHash)
        var clicked: Int? = null
        compose.setContent {
            DisplayRefreshSection(state, { clicked = it }, {}, {}, {}, {})
        }
        compose.onNodeWithText("System").assertExists()
        compose.onNodeWithText("60 Hz").assertExists()
        compose.onNodeWithText("120 Hz").performClick()
        assertEquals(17, clicked)
        val result = runBlocking { backend.applyDisplayRate(state, clicked) }
        assertTrue(result.ok, result.message)
        assertEquals(1, commands.count { "managed request" in it })
        assertTrue(" 8 app display-mode 1 cap prior" in commands.last())
    }
}
