package com.mekki.exynos2200

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mekki.exynos2200.ui.screens.ThermalLossDialog
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Native graphics measures real text; the narrow screen makes the actions wrap.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp")
class ThermalLossDialogTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val trip = ThermalLoss(0, "Android skin severity 4. Battery measured 46.2°C.")

    private fun bounds(label: Int): Rect =
        compose.onNodeWithText(app.getString(label)).fetchSemanticsNode().boundsInRoot

    @Test
    fun stackedActionsStayInOrderWithoutOverlapping() {
        compose.setContent { ThermalLossDialog(trip, error = null, onRecover = {}, onKeepOff = {}, onDefer = {}) }
        val actions = listOf(R.string.thermal_loss_recover, R.string.thermal_loss_override, R.string.thermal_loss_keep_off)
            .map(::bounds)
        actions.zipWithNext().forEach { (upper, lower) ->
            assertFalse(upper.overlaps(lower), "$upper overlaps $lower")
            assertTrue(upper.bottom <= lower.top, "$upper is not above $lower")
        }
    }

    @Test
    fun eachActionReachesItsHandler() {
        val calls = mutableListOf<String>()
        compose.setContent {
            ThermalLossDialog(
                trip,
                error = null,
                onRecover = { calls += if (it) "override" else "recover" },
                onKeepOff = { calls += "keep-off" },
                onDefer = { calls += "defer" },
            )
        }
        listOf(R.string.thermal_loss_recover, R.string.thermal_loss_override, R.string.thermal_loss_keep_off)
            .forEach { compose.onNodeWithText(app.getString(it)).performClick() }
        assertEquals(listOf("recover", "override", "keep-off"), calls)
    }
}
