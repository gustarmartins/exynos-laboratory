package com.mekki.exynos2200

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mekki.exynos2200.perf.ModuleStatus
import com.mekki.exynos2200.ui.components.OutdatedModuleLabel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class OutdatedModuleTest {
    @get:Rule val compose = createComposeRule()

    private fun module(code: Int?, enabled: Boolean = true, staged: Boolean = false) =
        ModuleStatus(installed = true, enabled = enabled, pendingReboot = staged, version = "v1.0.0", versionCode = code)

    @Test
    fun onlyAnActiveOlderModuleIsOutdated() {
        val bundled = BuildConfig.MODULE_VERSION_CODE
        assertTrue(module(100).outdated)
        assertFalse(module(bundled).outdated)
        assertFalse(module(bundled + 1).outdated)
        assertFalse(module(null).outdated)
        assertFalse(module(100, staged = true).outdated)
        assertFalse(module(100, enabled = false).outdated)
    }

    @Test
    fun chipFitsBesideTheVersionAndOpensTheUpdate() {
        var taps = 0
        // Room left beside four action icons on a 360 dp screen.
        compose.setContent { Column(Modifier.width(152.dp)) { OutdatedModuleLabel("v1.0.0") { taps++ } } }
        val chip = compose.onNodeWithText("Update", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val version = compose.onNodeWithText("Module v1.0.0", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(version.right <= chip.left && chip.right <= 152 * compose.density.density)
        compose.onNodeWithTag("module-update").performClick()
        assertEquals(1, taps)
    }
}
