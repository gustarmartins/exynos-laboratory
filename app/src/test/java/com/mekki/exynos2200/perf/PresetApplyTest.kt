package com.mekki.exynos2200.perf

import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PresetApplyTest {
    private fun step(id: String, ok: Boolean = true, onRun: () -> Unit = {}) = PresetStep(id) {
        onRun()
        if (ok) ActionResult.success("ok") else ActionResult.error("$id refused")
    }

    @Test
    fun ownerEditsWinBeforeAndDuringAStep() = runBlocking {
        val touched = mutableSetOf("policy0")
        val ran = mutableListOf<String>()
        val progress = mutableListOf<Triple<String, Int, Int>>()
        val outcome = runPresetSteps(
            "p", "P",
            listOf(
                step("policy0") { ran += "policy0" },
                // A manual change while this step runs.
                step("sdhms.releaseCpuCaps", ok = false) { ran += "cpu-caps"; touched += "sdhms-cpu-caps" },
                step("gpu") { ran += "gpu" },
            ),
            PresetApplyHooks(
                onStep = { id, i, n -> progress += Triple(id, i, n) },
                ownerTouched = { it in touched },
            ),
            skippedModuleLanes = 0,
        )
        assertEquals(listOf("cpu-caps", "gpu"), ran)
        assertEquals(listOf("policy0", "sdhms.releaseCpuCaps"), outcome.kept)
        assertEquals(listOf("gpu"), outcome.applied)
        assertTrue(outcome.failed.isEmpty())
        assertEquals(listOf(Triple("sdhms.releaseCpuCaps", 2, 3), Triple("gpu", 3, 3)), progress)
    }

    @Test
    fun failuresAreListedAndStopLeavesTheRestUntouched() = runBlocking {
        var stop = false
        val outcome = runPresetSteps(
            "p", "P",
            listOf(
                step(PresetSteps.THERMAL, ok = false),
                step("display") { stop = true },
                step("gpu"),
                step("policy7"),
            ),
            PresetApplyHooks(shouldStop = { stop }),
            skippedModuleLanes = 2,
        )
        assertEquals(listOf(PresetStepFailure(PresetSteps.THERMAL, "thermalBypass refused")), outcome.failed)
        assertTrue(outcome.thermalFailed)
        assertEquals(listOf("display"), outcome.applied)
        assertEquals(listOf("gpu", "policy7"), outcome.stopped)
        assertEquals(2, outcome.skippedModuleLanes)
        assertTrue(!outcome.toActionResult().ok)
    }
}
