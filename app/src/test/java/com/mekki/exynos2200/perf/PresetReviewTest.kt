package com.mekki.exynos2200.perf

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mekki.exynos2200.R
import com.mekki.exynos2200.ui.components.PresetReviewContent
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PresetReviewTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val state = PerfPresetsTest.presetTestState(moduleActive = true)
    private val preset = PerfPreset(
        id = "custom:review", name = "Review", summary = "Mine",
        values = linkedMapOf("policy0.max" to "1824", "policy4.max" to "1920", "gpu.min" to "500", "gpu.max" to "999"),
    )

    @Test
    fun listsChangesAndAppliesOnlyFromTheButton() {
        var applied = 0
        compose.setContent { PresetReviewContent(preset, state, onDismiss = {}, onApply = { applied++; assertEquals(preset, it) }) }
        compose.onNodeWithTag("preset-row-policy0.max").assertIsDisplayed()
        compose.onNodeWithTag("preset-row-gpu.range").assertIsDisplayed()
        compose.onNodeWithText("500–1095 MHz → 500–999 MHz").assertIsDisplayed()
        assertEquals(0, applied)
        compose.onNodeWithText(app.resources.getQuantityString(R.plurals.preset_review_apply, 2, 2)).performClick()
        assertEquals(1, applied)
    }

    @Test
    fun untickedSettingsAreNotSent() {
        var sent: PerfPreset? = null
        compose.setContent { PresetReviewContent(preset, state, onDismiss = {}, onApply = { sent = it }) }
        compose.onNodeWithTag("preset-row-gpu.range").assertIsOn().performClick().assertIsOff()
        compose.onNodeWithText(app.getString(R.string.preset_review_selected, 1, 2)).assertExists()
        compose.onNodeWithText(app.getString(R.string.preset_review_untouched)).assertExists()
        compose.onNodeWithTag("preset-review-apply").performClick()
        // policy4.max already matches, so it is not sent.
        assertEquals(mapOf("policy0.max" to "1824"), sent?.values)
        assertEquals(true, sent?.picked)

        compose.onNodeWithTag("preset-review-select-all").performClick()
        compose.onNodeWithTag("preset-row-gpu.range").assertIsOn()
        compose.onNodeWithTag("preset-review-select-all").performClick()
        compose.onNodeWithTag("preset-row-policy0.max").assertIsOff()
        compose.onNodeWithTag("preset-review-apply").assertIsNotEnabled()
    }

    @Test
    fun theSupportSwitchFollowsProcessingSpeedButCanBeLeftOut() {
        val speed = PerfPreset("custom:speed", "Speed", "", linkedMapOf("samsung.processing" to "HIGH", "policy0.max" to "1824"))
        val ui = state.copy(
            samsung = SamsungControlsState(isSamsung = true, enhancedProcessing = 0, cpuResponsiveness = 0),
            sdhms = state.sdhms.copy(hookActive = true),
        )
        var sent: PerfPreset? = null
        compose.setContent { PresetReviewContent(speed, ui, onDismiss = {}, onApply = { sent = it }) }
        val support = "preset-row-${PerfPresets.PROCESSING_SUPPORT}"
        compose.onNodeWithTag(support).assertIsOn()
        compose.onNodeWithTag("preset-row-samsung.processing").performClick()
        compose.onNodeWithTag(support).assertIsOff()
        compose.onNodeWithTag("preset-row-samsung.processing").performClick()
        compose.onNodeWithTag(support).assertIsOn().performClick()
        compose.onNodeWithTag("preset-review-apply").performClick()
        assertEquals(mapOf("policy0.max" to "1824", "samsung.processing" to "HIGH"), sent?.values)
        // The apply path adds the switch to whole presets; an unticked one must stay out.
        assertEquals(sent, PerfPresets.withProcessingSupport(sent!!, ui))
    }

    @Test
    fun deleteNeedsASecondTap() {
        var deleted = 0
        compose.setContent {
            PresetReviewContent(preset, state, onDismiss = {}, onApply = {}, onDelete = { deleted++ })
        }
        compose.onNodeWithText(app.getString(R.string.preset_review_delete)).performClick()
        assertEquals(0, deleted)
        compose.onNodeWithText(app.getString(R.string.preset_review_delete_confirm)).performClick()
        assertEquals(1, deleted)
    }
}
