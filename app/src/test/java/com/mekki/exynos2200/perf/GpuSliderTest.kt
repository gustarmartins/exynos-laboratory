package com.mekki.exynos2200.perf

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import com.mekki.exynos2200.ui.components.PerfFrequencyControl
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GpuSliderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tapsCommitTheSelectedStepOnceEvenWithRecomposition() {
        val choices = listOf("303", "500", "605", "711", "807", "999", "1306")
        val edits = mutableListOf<String>()
        var priority by mutableStateOf("1306")
        var minimum by mutableStateOf("500")
        compose.setContent {
            Column {
                PerfFrequencyControl(
                    "gpu-priority-max", "Priority", priority, choices,
                    onValue = { priority = it }, onSettle = { edits += "priority $it" },
                )
                PerfFrequencyControl(
                    "gpu-min", "Minimum", minimum, choices,
                    onValue = {}, onSettle = { minimum = it; edits += "minimum $it" },
                )
            }
        }
        compose.onNodeWithTag("frequency-gpu-priority-max-slider").performTouchInput { click(center) }
        // Material expands the accessibility bounds by 10 dp per side. Hit the first step inside the track.
        compose.onNodeWithTag("frequency-gpu-min-slider").performTouchInput { click(Offset(width * .055f, center.y)) }
        compose.runOnIdle { assertEquals(listOf("priority 711", "minimum 303"), edits) }
    }

    @Test fun draggingToTheLeftEdgeCommitsMinimumOnce() {
        val edits = mutableListOf<String>()
        compose.setContent {
            PerfFrequencyControl(
                "gpu-min", "Minimum", "500", listOf("303", "500", "711"),
                onValue = {}, onSettle = { edits += it },
            )
        }
        compose.onNodeWithTag("frequency-gpu-min-slider").performTouchInput {
            swipe(center, Offset(1f, center.y))
        }
        compose.runOnIdle { assertEquals(listOf("303"), edits) }
    }
}
