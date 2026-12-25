package com.mekki.exynos2200.perf

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mekki.exynos2200.R
import com.mekki.exynos2200.ui.screens.PriorityLanesSection
import com.mekki.exynos2200.ui.screens.PriorityRecoveryCard
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PriorityRecoveryUiTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun busyRecoveryShowsProgressAndTheCurrentStage() {
        compose.setContent {
            PriorityRecoveryCard(
                busy = true,
                stageMessage = "Checking that the old clock requests are cleared…",
                feedback = null,
                onRecover = {},
                onDismissFeedback = {},
            )
        }
        compose.onNodeWithTag("priority-recover-progress", useUnmergedTree = true).assertExists()
        compose.onNodeWithText(app.getString(R.string.action_recovering), useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Checking that the old clock requests are cleared…").assertExists()
        compose.onNodeWithTag("priority-recover-button").assertIsNotEnabled()
    }

    // Recover sits above the tabs; the tab only names the stopped lane.
    @Test
    fun thePriorityTabDoesNotRepeatTheRecoverBanner() {
        val ui = ExynosPerfUiState(
            module = ModuleStatus(installed = true, enabled = true),
            priorities = mapOf(
                PriorityResource.CPU_UFC to PriorityLaneState(
                    resource = PriorityResource.CPU_UFC, enabled = true, workerStopped = true,
                    needsRecovery = true, hasReadback = true, supported = true,
                ),
            ),
        )
        compose.setContent {
            PriorityLanesSection(
                ui = ui,
                onToggleLane = { _, _, _ -> },
                onDismissFeedback = {},
                onOpenSettings = {},
            )
        }
        assertTrue(ui.priorityNeedsRecovery)
        compose.onNodeWithTag("priority-recovery-banner").assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.priority_header_stopped)).assertExists()
    }

    @Test
    fun onlyALaneLeftOnThatStoppedByItselfNeedsRecovery() {
        fun ui(lane: PriorityLaneState, vararg busy: String, run: PresetRunState? = null) = ExynosPerfUiState(
            module = ModuleStatus(installed = true, enabled = true),
            priorities = mapOf(lane.resource to lane), busyControls = busy.toSet(), presetRun = run,
        )
        val stopped = PriorityLaneState(
            resource = PriorityResource.CPU_UFC, enabled = true, workerStopped = true, workerSession = "w1",
        )
        assertTrue(ui(stopped).priorityNeedsRecovery)
        assertEquals("w1", ui(stopped).deadPriorityWorker)
        assertFalse(ui(stopped.copy(enabled = false)).priorityNeedsRecovery)
        assertFalse(ui(stopped, "cpu-priority").priorityNeedsRecovery)
        assertTrue(ui(stopped, "gpu-priority").priorityNeedsRecovery)
        assertFalse(ui(stopped, run = PresetRunState("p", "P")).priorityNeedsRecovery)
        // A lane saved on an earlier boot is restored, not recovered.
        val earlier = stopped.copy(sessionCurrentBoot = false)
        assertTrue(ui(earlier).priorityNeedsRecovery)
        assertNull(ui(earlier).deadPriorityWorker)
    }
}
