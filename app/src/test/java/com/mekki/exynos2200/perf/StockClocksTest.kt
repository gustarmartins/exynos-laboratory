package com.mekki.exynos2200.perf

import android.os.Looper
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.ui.components.PerfFrequencyControl
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StockClocksTest {
    @get:Rule val compose = createComposeRule()

    /** A phone with one module. Requests change the saved values the way the controller does. */
    private class Phone(
        var governor: String? = "energy_step", var max: String? = "2611000", var appliedBoot: String = "boot-1",
        var gpuMin: String? = "303000", var gpuMax: String? = "1306000", val module: Boolean = true,
    ) : RootCommandRunner {
        val requests = mutableListOf<String>()
        var revision = 5
        var liveGovernor = "energy_step"
        private fun liveMax() = if (max == null || max == "keep" || appliedBoot != "boot-1") 2803000L else minOf(2803000L, max!!.toLong())

        override suspend fun hasRoot() = true
        override suspend fun run(command: String): CommandResult {
            if ("managed request" in command) {
                requests += command
                revision++
                Regex("policy policy7 (\\S+) (\\S+) ").find(command)?.destructured?.let { (g, m) ->
                    governor = g; liveGovernor = g; appliedBoot = "boot-1"
                    if (m != "keep") max = m
                }
                Regex("gpu-policy sgpu \\S+ (\\S+) (\\S+) ").find(command)?.destructured?.let { (lo, hi) ->
                    if (lo != "keep") gpuMin = lo
                    if (hi != "keep") gpuMax = hi
                }
                return CommandResult(0, """{"result":"APPLIED","message":"OK"}""", "")
            }
            if ("===SYSFS===" !in command) return CommandResult(0, "", "")
            val live = liveMax()
            return CommandResult(0, buildString {
                appendLine("===MOD==="); appendLine(if (module) "INST=1\nEN=1" else "INST=0\nEN=0")
                appendLine("===COMMON===\nBOOT=boot-1\nVENDOR_GOV=energy_aware\nKERNEL_GOV=performance")
                appendLine("===SYSFS===")
                appendLine("POLICY|policy7|7|$liveGovernor|energy_step energy_aware performance|576000 2016000 2611000 2803000|576000|576000|$live|2803000||0")
                appendLine("GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 999000 1306000|0|303000|1306000|0")
                if (live < 2803000) appendLine("FQOS|policy7|1: $live: Active(cpufreq_fops_open:967)")
                if (module) {
                    appendLine("===MANAGED_V1===\nREVISION=$revision")
                    governor?.let { appendLine("CPU_policy7_GOVERNOR=$it\nCPU_policy7_MAX=$max\nBASE_policy7_BOOT=$appliedBoot") }
                    gpuMin?.let { appendLine("GPU_GOVERNOR=sgpu_governor\nGPU_MIN=$it\nGPU_MAX=$gpuMax\nBASE_GPU_BOOT=$appliedBoot") }
                    appendLine("===PRIO===\nSTATES={\"schema\":1}")
                }
            }, "")
        }
    }

    private fun read(phone: Phone) = runBlocking { PerfBackend(phone).readFullState(includeCaps = false, includeDisplay = false) }

    @Test fun aLimitFromTweaksIsNeitherStockNorThrottling() {
        val cpu = read(Phone()).clusters.single()
        assertFalse(cpu.stockMax)
        assertEquals(2611000L, cpu.requestedMaxKhz)
        assertNull(cpu.activeLimiter)
        assertEquals("energy_aware", cpu.stockGovernor)
    }

    @Test fun removedUntouchedAndGovernorOnlyClocksAreStock() {
        for (phone in listOf(
            Phone(max = "2147483647", gpuMin = "0", gpuMax = "0"),
            Phone(governor = null, max = null, gpuMin = null, gpuMax = null),
            Phone(max = "keep", gpuMin = "keep", gpuMax = "keep"),
        )) {
            val snap = read(phone)
            val cpu = snap.clusters.single()
            assertTrue(cpu.stockMax)
            assertEquals(2803000L, cpu.requestedMaxKhz)
            assertNull(cpu.idleMaxKhz)
            val gpu = assertNotNull(snap.gpu)
            assertTrue(gpu.stockMin && gpu.stockMax)
        }
        // The top step is a chosen limit, not stock.
        assertFalse(read(Phone(max = "2803000")).clusters.single().stockMax)
    }

    @Test fun clocksSavedBeforeARestartAreShownAsIdleNotAsActive() {
        val snap = read(Phone(appliedBoot = "boot-0"))
        val cpu = snap.clusters.single()
        assertTrue(cpu.stockMax)
        assertEquals(2611000L, cpu.idleMaxKhz)
        assertEquals(303000L to 1306000L, snap.gpu?.let { it.idleMin to it.idleMax })
    }

    @Test fun samsungThrottlingStaysVisibleOnStockClocks() {
        val limiter = ThrottleAttribution.classifyClusterLimiter(
            "policy7", 2803000L, 2803000L, 1920000L,
            ThrottleAttribution.parseSignals("FQOS|policy7|1: 1920000: Active(ufc_init_freq_qos:1452)"),
        )
        assertEquals(1920000L, limiter?.limitKhz)
        assertEquals(ThrottleSeverity.THROTTLED, limiter?.severity)
    }

    @Test fun clockAndGovernorReturnToStockSeparately() {
        val phone = Phone()
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), phone)
        fun settle(ready: () -> Boolean) {
            val end = System.currentTimeMillis() + 3_000
            while (!ready() && System.currentTimeMillis() < end) {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(15)); Thread.sleep(5)
            }
        }
        fun cpu() = vm.state.value.clusters.single()
        fun act(key: String, block: () -> Unit) { block(); settle { key !in vm.state.value.busyControls } }
        settle { vm.state.value.clusters.isNotEmpty() }

        act("policy7") { vm.applyCpuPolicy(cpu(), "energy_step", STOCK_CLOCK) }
        assertTrue(" policy policy7 energy_step 2147483647 " in phone.requests.last())
        assertTrue(cpu().stockMax)
        assertEquals("energy_step", cpu().governor)
        assertNull(vm.state.value.feedback["policy7"])

        act("policy7") { vm.applyCpuPolicy(cpu(), "energy_aware", "") }
        assertTrue(" policy policy7 energy_aware keep " in phone.requests.last())
        assertTrue(cpu().stockMax)

        act("policy7") { vm.applyCpuPolicy(cpu(), "energy_aware", "2016") }
        assertFalse(cpu().stockMax)
        assertEquals(2016000L, cpu().requestedMaxKhz)

        val gpu = assertNotNull(vm.state.value.gpu)
        act("gpu") { vm.applyGpuPolicy(gpu, gpu.governor, "", STOCK_CLOCK) }
        assertTrue(" gpu-policy sgpu sgpu_governor keep 0 " in phone.requests.last())
        assertTrue(vm.state.value.gpu?.stockMax == true)
        assertFalse(vm.state.value.gpu?.stockMin == true)
        assertNull(vm.state.value.feedback["gpu"])
    }

    @Test fun limitsSetWithoutTheModuleAreRememberedForThisBootOnly() = runBlocking {
        val notes = DirectClocks(RuntimeEnvironment.getApplication())
        val phone = Phone(module = false)
        val backend = PerfBackend(phone, directClocks = notes)
        assertTrue(backend.readFullState().clusters.single().stockMax)
        notes.record("boot-1", mapOf("policy7" to 2016000L, DirectClocks.GPU_MAX to 999000L))
        val held = backend.readFullState()
        assertEquals(2016000L, held.clusters.single().requestedMaxKhz)
        assertFalse(held.clusters.single().stockMax)
        assertTrue(held.gpu?.stockMin == true && held.gpu.stockMax.not())
        notes.record("boot-1", mapOf("policy7" to null))
        assertTrue(backend.readFullState().clusters.single().stockMax)
        assertTrue(notes.limits("boot-2").isEmpty())
    }

    @Test fun presetsStoreAndMatchStock() {
        val base = PerfPresetsTest.presetTestState(moduleActive = true)
        val state = base.copy(
            clusters = base.clusters.map { if (it.id == "policy7") it.copy(saved = true, stockMax = true, requestedMaxKhz = 2803000L) else it },
            gpu = base.gpu?.copy(saved = true, stockMin = true),
        )
        val values = PerfPresets.captureCurrentValues(state)
        assertEquals(STOCK_CLOCK, values["policy7.max"])
        assertEquals("1920", values["policy4.max"])
        assertEquals(STOCK_CLOCK to "1095", values["gpu.min"] to values["gpu.max"])
        val stock = PerfPreset("custom:a", "A", "", mapOf("policy7.max" to STOCK_CLOCK))
        val top = PerfPreset("custom:b", "B", "", mapOf("policy7.max" to "2803"))
        assertTrue(PerfPresets.matchesState(stock, state))
        assertFalse(PerfPresets.matchesState(top, state))
        val phone = Phone()
        runBlocking {
            PerfBackend(phone).applyPreset(state, stock)
            assertTrue(phone.requests.isEmpty())
            PerfBackend(phone).applyPreset(base, stock)
        }
        assertTrue(" policy policy7 energy_step 2147483647 " in phone.requests.single())
    }

    @Test fun anInterruptedReturnToStockResumes() {
        val state = ExynosPerfUiState(
            hasRoot = true, bootId = "boot-1", module = ModuleStatus(installed = true, enabled = true),
            clusters = read(Phone()).clusters,
        )
        val change = PendingChanges.Change("policy7", "boot-1", true, listOf("energy_step", STOCK_CLOCK))
        assertTrue(change.plan(state) is PendingPlan.Send)
        assertEquals(PendingPlan.Done, change.plan(state.copy(clusters = read(Phone(max = "2147483647")).clusters)))
    }

    @Test fun kgslMaximumNeedsAModuleThatCanRemoveIt() = runBlocking {
        val gpu = PerfGpuControl(
            kind = "kgsl", path = "/sys/class/kgsl/kgsl-3d0/devfreq", hzMultiplier = 1L, governor = "msm-adreno-tz",
            governors = listOf("msm-adreno-tz"), current = 0L, min = 124800000L, max = 719000000L, frequencies = listOf(124800000L, 719000000L),
        )
        fun state(code: Int) = ExynosPerfUiState(module = ModuleStatus(installed = true, enabled = true, versionCode = code), gpu = gpu)
        val phone = Phone()
        assertFalse(PerfBackend(phone).applyGpuPolicy(state(121), gpu, "msm-adreno-tz", "", STOCK_CLOCK).ok)
        assertTrue(phone.requests.isEmpty())
        assertTrue(PerfBackend(phone).applyGpuPolicy(state(122), gpu, "msm-adreno-tz", "", STOCK_CLOCK).ok)
        assertTrue(" gpu-policy kgsl msm-adreno-tz keep 0 " in phone.requests.single())
    }

    @Test fun kgslPresetRetriesAfterGpuPriorityShiftsLiveMax() = runBlocking {
        val gpu = PerfGpuControl(
            kind = "kgsl", path = "/sys/class/kgsl/kgsl-3d0/devfreq", hzMultiplier = 1L, governor = "msm-adreno-tz",
            governors = listOf("msm-adreno-tz"), current = 220000000L, min = 220000000L, max = 719000000L,
            frequencies = listOf(220000000L, 525000000L, 719000000L),
        )
        var liveMax = 719000000L
        var revision = 10L
        val commands = mutableListOf<String>()
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                commands += command
                return when {
                    "managed request " in command && "frequency-priority gpu " in command -> {
                        val id = command.substringAfter("managed request ").substringBefore(' ')
                        liveMax = 525000000L
                        revision++
                        CommandResult(0, """{"id":"$id","result":"APPLIED","revision":$revision}""", "")
                    }
                    "managed request " in command && "gpu-policy kgsl " in command -> {
                        val id = command.substringAfter("managed request ").substringBefore(' ')
                        val priorMax = command.trim().substringAfterLast(' ').toLongOrNull()
                        if (priorMax != liveMax) {
                            CommandResult(
                                2,
                                """{"id":"$id","result":"REJECTED","message":"Unsupported operation or changed prior value. Refresh and review the control."}""",
                                "",
                            )
                        } else {
                            revision++
                            CommandResult(0, """{"id":"$id","result":"APPLIED","revision":$revision}""", "")
                        }
                    }
                    "===SYSFS===" in command -> CommandResult(
                        0,
                        """
                        ===SYSFS===
                        GPU|kgsl|/sys/class/kgsl/kgsl-3d0/devfreq|1|msm-adreno-tz|msm-adreno-tz|220000000 525000000 719000000|220000000|220000000|$liveMax|0
                        ===MANAGED_V1===
                        REVISION=$revision
                        """.trimIndent(),
                        "",
                    )
                    else -> CommandResult(0, "", "")
                }
            }
        }
        val state = ExynosPerfUiState(
            hasRoot = true,
            bootId = "boot-1",
            revision = revision,
            module = ModuleStatus(installed = true, enabled = true, versionCode = 122),
            gpu = gpu,
            priorities = mapOf(
                PriorityResource.GPU to PriorityLaneState(
                    resource = PriorityResource.GPU,
                    supported = true,
                    enabled = false,
                    ceilingsKhz = listOf(220000, 525000, 719000),
                    selectorByKhz = mapOf(220000 to 220, 525000 to 525, 719000 to 719),
                ),
            ),
        )
        val preset = PerfPreset(
            id = "builtin:snapdragon-daily-heavy",
            name = "Daily (heavy)",
            summary = "Higher multitasking WALT ceilings with CPU and GPU priority lanes.",
            values = mapOf(
                "gpuPriority.enabled" to "true",
                "gpuPriority.maximum" to "525",
                "gpu.governor" to "msm-adreno-tz",
                "gpu.min" to "220",
                "gpu.max" to "525",
            ),
        )
        val outcome = PerfBackend(runner).applyPresetSteps(state, preset)
        assertTrue(outcome.failed.isEmpty(), "Expected clean retry without failure, got: ${outcome.failed}")
        assertTrue("gpuPriority" in outcome.applied)
        assertTrue("gpu" in outcome.applied)
        val gpuReqs = commands.filter { "gpu-policy kgsl " in it }
        assertEquals(2, gpuReqs.size)
        assertTrue(gpuReqs[0].trim().endsWith(" 719000000"))
        assertTrue(gpuReqs[1].trim().endsWith(" 525000000"))
    }

    @Test fun stockGovernorFollowsTheVendorThenWalt() {
        fun pick(all: String, vendor: String? = null, kernel: String? = "performance", seen: String? = null) =
            PerfGovernorGuard.stockGovernor(all.split(' '), vendor, kernel, seen)
        assertEquals("energy_aware", pick("energy_step energy_aware schedutil", vendor = "energy_aware"))
        assertEquals("walt", pick("walt conservative performance schedutil"))
        assertEquals("energy_aware", pick("energy_step energy_aware schedutil", seen = "energy_aware"))
        assertEquals("schedutil", pick("energy_step schedutil", kernel = "schedutil"))
        assertNull(pick("performance powersave"))
    }

    @Test @Config(qualifiers = "w411dp-h891dp") fun theControlShowsStockWithoutAThumbAndOffersIt() {
        var value by mutableStateOf("2611")
        val edits = mutableListOf<String>()
        compose.setContent {
            PerfFrequencyControl(
                "cpu", "Max", value, listOf("576", "2016", "2611", "2803"),
                onValue = {}, onSettle = { edits += it; value = it }, onStock = { edits += STOCK_CLOCK; value = "" },
            )
        }
        compose.onNodeWithTag("frequency-cpu-stock").performClick()
        compose.onNodeWithText("Stock").assertExists()
        compose.onNodeWithTag("frequency-cpu-stock").assertDoesNotExist()
        compose.onNodeWithTag("frequency-cpu-pick").performClick()
        compose.onNodeWithTag("frequency-picker-stock").assertIsSelected()
        compose.onNodeWithText("2016 MHz").performClick()
        compose.runOnIdle { assertEquals(listOf(STOCK_CLOCK, "2016"), edits) }
    }
}
