package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerfBackendDispatchTest {
    private class RecordingRunner(
        private val handler: (String) -> CommandResult,
    ) : RootCommandRunner {
        val commands = mutableListOf<String>()
        override suspend fun hasRoot(): Boolean = true
        override suspend fun run(command: String): CommandResult {
            commands += command
            return handler(command)
        }
    }

    @Test fun frameworkChecksOnlyRunOnFeAndRequireAnEnabledModule() = runBlocking {
        val runner = RecordingRunner { CommandResult(0, "", "") }
        val backend = PerfBackend(runner)
        backend.checkFrameworkClocks("dm3q")
        assertTrue(runner.commands.isEmpty())
        backend.checkFrameworkClocks("r11s")
        val check = runner.commands.single()
        assertTrue("managed framework-check" in check)
        assertTrue("/disable" in check && "/remove" in check)
        assertFalse("thermal-bypass apply" in check || "managed boot" in check)
    }

    @Test fun priorityRestoreAsksTheModuleOnceAndNeverTouchesThermalBypass() = runBlocking {
        val runner = RecordingRunner { CommandResult(0, "", "") }
        val backend = PerfBackend(runner)
        assertFalse(backend.restorePriorityAfterReboot("dm3q").ok)
        assertTrue(runner.commands.isEmpty())
        assertTrue(backend.restorePriorityAfterReboot("r11s").ok)
        val call = runner.commands.single()
        assertTrue("managed priority-restore" in call)
        assertTrue("'priority-restore)'" in call && "/disable" in call && "/remove" in call)
        assertFalse("thermal-bypass" in call || "managed boot" in call)
        val failing = PerfBackend(RecordingRunner { CommandResult(75, "", "") })
        assertFalse(failing.restorePriorityAfterReboot("r11s").ok)
        // Without the command (module 1.0.0) nothing was restored, so a later update must try again.
        assertTrue("(exit 3)" in call)
        val old = PerfBackend(RecordingRunner { CommandResult(3, "", "") }).restorePriorityAfterReboot("r11s")
        assertFalse(old.ok)
        assertEquals(appString(R.string.priority_restore_needs_update), old.message)
    }

    @Test
    fun recoverRestoresLanesFromAnEarlierBoot() = runBlocking {
        fun lane(resource: PriorityResource, thisBoot: Boolean) = resource to PriorityLaneState(
            resource = resource, enabled = true, workerStopped = true, workerSession = "ws-1", sessionCurrentBoot = thisBoot,
        )
        val earlier = recoveryState().copy(
            priorities = mapOf(lane(PriorityResource.CPU_UFC, false), lane(PriorityResource.GPU, false)),
        )
        val runner = RecordingRunner { CommandResult(0, "", "") }
        val submitted = PerfBackend(runner).submitPriorityRecovery(earlier)
        assertTrue(submitted.result.ok)
        assertEquals(null, submitted.txId)
        assertTrue("managed priority-restore" in runner.commands.single())
        assertFalse("frequency-recover" in runner.commands.single())

        // A dead worker of this boot still goes through recovery.
        val mixed = earlier.copy(priorities = earlier.priorities + lane(PriorityResource.GPU, true))
        val recovery = RecordingRunner { CommandResult(0, "", "") }
        PerfBackend(recovery).submitPriorityRecovery(mixed)
        assertTrue("frequency-recover ws-1" in recovery.commands.first())
    }

    @Test
    fun pendingPriorityWaitsForTheRequestedClockAndCurrentObservation() = runBlocking {
        val state = directRootExynosState().copy(
            module = ModuleStatus(installed = true, enabled = true), bootId = "boot",
        )
        var transaction = ""
        var polls = 0
        val runner = RecordingRunner { command ->
            if ("managed request " in command) {
                transaction = command.substringAfter("managed request ").substringBefore(" ")
                CommandResult(0, """{"id":"$transaction","result":"PENDING"}""", "")
            } else {
                assertTrue("managed frequency-states" in command)
                polls++
                val khz = if (polls == 1) 1306000 else 711000
                val observed = if (polls == 2) 4 else 5
                val operation = if (polls == 3) "obsolete" else transaction
                CommandResult(0, """STATES={"gpu":{"operation":"$operation","resource_revision":5,"observed_revision":$observed,"desired_enabled":true,"max_khz":$khz,"observed_status":"ACTIVE"}}""", "")
            }
        }
        val result = PerfBackend(runner).applyPriorityLane(state, PriorityResource.GPU, true, "711")
        assertTrue(result.ok, result.message)
        assertEquals(4, polls)
    }

    @Test
    fun priorityRecoveryRequiresTheMatchingReceipt() = runBlocking {
        val state = directRootExynosState().copy(
            module = ModuleStatus(installed = true, enabled = true), bootId = "boot",
            priorityWorkerSession = "session",
        )
        val empty = PerfBackend(RecordingRunner { CommandResult(0, "", "") })
        assertFalse(empty.recoverPriority(state).ok)
        for (outcome in listOf("APPLIED", "SUPERSEDED", "UNCERTAIN", "EMPTY", "WRONG_ID", "BUSY")) {
            var id = ""
            val runner = RecordingRunner { command ->
                if ("managed request " in command) {
                    id = command.substringAfter("managed request ").substringBefore(" ")
                    CommandResult(0, """{"id":"$id","result":"PENDING"}""", "")
                } else {
                    assertTrue("frequency-recovery-result" in command)
                    when (outcome) {
                        "BUSY" -> CommandResult(75, "", "controller busy")
                        "EMPTY" -> CommandResult(0, "", "")
                        "WRONG_ID" -> CommandResult(0, """{"id":"old","result":"APPLIED"}""", "")
                        else -> CommandResult(0, """{"id":"$id","result":"$outcome"}""", "")
                    }
                }
            }
            assertEquals(outcome == "APPLIED", fastPolling(PerfBackend(runner)).recoverPriority(state).ok, outcome)
        }
    }

    private class LaneRunner(
        private val handler: (ShellLane, String) -> CommandResult,
    ) : RootCommandRunner {
        val calls = mutableListOf<Pair<ShellLane, String>>()
        override suspend fun hasRoot(): Boolean = true
        override suspend fun run(command: String): CommandResult = run(ShellLane.CONTROL, command)
        override suspend fun run(lane: ShellLane, command: String): CommandResult {
            calls += lane to command
            return handler(lane, command)
        }
    }

    private fun recoveryState() = directRootExynosState().copy(
        module = ModuleStatus(installed = true, enabled = true), bootId = "boot",
        priorityWorkerSession = "ws-1", revision = 7,
    )

    private fun prioritySnapshot(workerSession: String, workerAlive: Boolean, revision: Long = 9) =
        """STATES={"schema":1,"gpu":{"desired_enabled":true,"max_khz":999000,"revision":$revision,"resource_revision":5,"worker_session":"$workerSession","worker_phase":"RUNNING","worker_alive":$workerAlive,"observed_status":"${if (workerAlive) "ACTIVE" else "UNCERTAIN"}"},"cpu_ufc":{"desired_enabled":false},"little_headroom":{"desired_enabled":false},"recovery":{"available":${!workerAlive},"worker_session":"$workerSession"}}"""

    private fun fastPolling(backend: PerfBackend) = backend.apply {
        recoveryPolling = PerfBackend.RecoveryPolling(initialIntervalMs = 1L, maxIntervalMs = 1L)
    }

    @Test
    fun priorityRecoveryUsesTheControlLaneOutlastsBusyPollsAndReportsStages() = runBlocking {
        var id = ""
        var polls = 0
        val runner = LaneRunner { _, command ->
            if ("managed request " in command) {
                id = command.substringAfter("managed request ").substringBefore(" ")
                CommandResult(0, """{"id":"$id","result":"PENDING"}""", "")
            } else {
                assertTrue("frequency-recovery-result" in command)
                polls++
                when {
                    polls <= 6 -> CommandResult(2, "", "controller busy")
                    polls == 7 -> CommandResult(0, """{"id":"$id","result":"PENDING","stage":"verifying","message":"m"}""", "")
                    polls == 8 -> CommandResult(0, """{"id":"$id","result":"PENDING","stage":"confirming","message":"m"}""", "")
                    else -> CommandResult(0, """{"id":"$id","result":"APPLIED"}""", "")
                }
            }
        }
        val backend = fastPolling(PerfBackend(runner))
        val submitted = backend.submitPriorityRecovery(recoveryState())
        val txId = assertNotNull(submitted.txId, submitted.result.message)
        val stages = mutableListOf<String?>()
        val result = backend.awaitRecoveryReceipt(recoveryState().module.ctlPath, txId) { stage, _ -> stages += stage }
        assertTrue(result.ok, result.message)
        assertEquals(listOf<String?>("verifying", "confirming"), stages)
        assertTrue(runner.calls.all { it.first == ShellLane.CONTROL }, runner.calls.toString())
    }

    @Test
    fun priorityRecoveryStopsQuicklyWhenTheTransactionIsMissing() = runBlocking {
        var polls = 0
        val runner = LaneRunner { _, command ->
            if ("managed request " in command) {
                val id = command.substringAfter("managed request ").substringBefore(" ")
                CommandResult(0, """{"id":"$id","result":"PENDING"}""", "")
            } else { polls++; CommandResult(1, "", "") }
        }
        val result = fastPolling(PerfBackend(runner)).recoverPriority(recoveryState())
        assertFalse(result.ok)
        assertEquals(3, polls)
    }

    @Test
    fun priorityRecoveryReportsWorkersThatAnotherRecoveryAlreadyRestarted() = runBlocking {
        val runner = LaneRunner { _, command ->
            when {
                "managed request " in command -> CommandResult(1, "", "Request rejected")
                "frequency-states" in command -> CommandResult(0, prioritySnapshot("ws-2", workerAlive = true), "")
                else -> CommandResult(0, "", "")
            }
        }
        val result = fastPolling(PerfBackend(runner)).recoverPriority(recoveryState())
        assertTrue(result.ok, result.message)
        assertEquals(1, runner.calls.count { "managed request " in it.second })
    }

    @Test
    fun priorityRecoveryResubmitsOnceForANewlyStoppedWorker() = runBlocking {
        var id = ""
        val runner = LaneRunner { _, command ->
            when {
                "managed request " in command && "frequency-recover ws-1" in command -> CommandResult(1, "", "Request rejected")
                "managed request " in command -> {
                    id = command.substringAfter("managed request ").substringBefore(" ")
                    assertTrue(" 9 app " in command, command)
                    CommandResult(0, """{"id":"$id","result":"PENDING"}""", "")
                }
                "frequency-states" in command -> CommandResult(0, prioritySnapshot("ws-2", workerAlive = false), "")
                else -> CommandResult(0, """{"id":"$id","result":"APPLIED"}""", "")
            }
        }
        val result = fastPolling(PerfBackend(runner)).recoverPriority(recoveryState())
        assertTrue(result.ok, result.message)
        assertTrue(runner.calls.any { "frequency-recover ws-2" in it.second })
        assertEquals(2, runner.calls.count { "managed request " in it.second })
    }

    @Test
    fun tilePresetArmsAndDisarmsThermalLossTracking() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val watch = com.mekki.exynos2200.ThermalWatch(app)
        watch.manualOff()
        val runner = RecordingRunner { command ->
            val active = "thermal-bypass apply" in command
            CommandResult(0, """{"schema":2,"boot":"boot","active":$active,"disabled_zones":[],
                "watchdog":$active,"watchdog_alive":$active}""", "")
        }
        val backend = PerfBackend(runner)
        val thermal = ThermalBypassController(app, runner)
        for (enabled in listOf(true, false)) {
            val state = directRootExynosState().copy(module = ModuleStatus(installed = true, enabled = true),
                thermalBypass = ThermalBypassState(active = !enabled, acknowledgedWarning = true))
            val preset = PerfPreset("tile", "Test", "", mapOf("thermalBypass.active" to enabled.toString()))
            assertTrue(backend.applyPreset(state, preset, thermalBypass = thermal).ok)
            assertEquals(enabled, watch.needsObservation())
        }
    }

    @Test
    fun panelReadbackCanDifferFromAndroidModeAndUserSelection() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(0, """{"selected":"1","active":{"id":1,"rate_hz":120.0},"panel_rate_hz":60}""", "")
        }
        val observed = requireNotNull(PerfBackend(runner).fetchModuleDisplay("/test/controller"))
        assertEquals("1", observed.selected)
        assertEquals(120f, observed.activeRateHz)
        assertEquals(60, observed.panelRateHz)
    }

    private fun directRootExynosState(): ExynosPerfUiState {
        val c0 = PerfCluster(
            id = "policy0", cores = "0 1 2 3", governor = "energy_aware",
            governors = listOf("energy_step", "energy_aware", "schedutil"),
            currentKhz = 1200000L, minKhz = 400000L, maxKhz = 1824000L, effectiveMaxKhz = 1824000L,
            requestedMaxKhz = null, frequenciesKhz = listOf(400000L, 1536000L, 1728000L, 1824000L),
        )
        val c4 = PerfCluster(
            id = "policy4", cores = "4 5 6", governor = "energy_aware",
            governors = listOf("energy_step", "energy_aware", "schedutil"),
            currentKhz = 1500000L, minKhz = 576000L, maxKhz = 2515000L, effectiveMaxKhz = 2515000L,
            requestedMaxKhz = null, frequenciesKhz = listOf(576000L, 1728000L, 1824000L, 1920000L, 2016000L, 2112000L, 2208000L, 2515000L),
        )
        val c7 = PerfCluster(
            id = "policy7", cores = "7", governor = "energy_aware",
            governors = listOf("energy_step", "energy_aware", "schedutil"),
            currentKhz = 1800000L, minKhz = 576000L, maxKhz = 2803000L, effectiveMaxKhz = 2803000L,
            requestedMaxKhz = null, frequenciesKhz = listOf(576000L, 1728000L, 1824000L, 1920000L, 2016000L, 2112000L, 2208000L, 2304000L, 2400000L, 2515000L, 2707000L, 2803000L),
        )
        val gpu = PerfGpuControl(
            kind = "sgpu", path = "/sys/class/devfreq/16e00000.sgpu", hzMultiplier = 1000L,
            governor = "sgpu_governor", governors = listOf("sgpu_governor"),
            current = 500000L, min = 303000L, max = 1306000L,
            frequencies = listOf(303000L, 404000L, 500000L, 711000L, 807000L, 903000L, 999000L, 1095000L, 1210000L, 1306000L),
        )
        return ExynosPerfUiState(
            phase = HydrationPhase.READY,
            hasRoot = true,
            module = ModuleStatus(installed = false, enabled = false),
            clusters = listOf(c0, c4, c7),
            gpu = gpu,
            samsung = SamsungControlsState(isSamsung = true, lowHeatMode = 0, enhancedProcessing = 1, cpuResponsiveness = 0),
        )
    }

    @Test
    fun coldDisplayTapDoesNotCrossKernelBoots() = runBlocking {
        val runner = RecordingRunner { command ->
            if ("printf 'DISP='" in command) {
                CommandResult(0, "BOOT=new\nREVISION=1\nDISP={}", "")
            } else CommandResult(2, "", "busy")
        }
        val state = ExynosPerfUiState(bootId = "old", module = ModuleStatus(installed = true, enabled = true))
        assertFalse(PerfBackend(runner).applyDisplayRate(state, null).ok)
        assertTrue(runner.commands.none { "managed request" in it })
    }

    @Test
    fun moduleOnlyControlsRespondCleanlyWhenModuleIsAbsent() = runBlocking {
        val runner = RecordingRunner { CommandResult(0, "", "") }
        val backend = PerfBackend(runner)
        val state = directRootExynosState()

        val r1 = backend.applyPriorityLane(state, PriorityResource.GPU, true, "999")
        assertFalse(r1.ok)
        assertTrue(r1.requiresModule)
        assertTrue(r1.message.contains("exynos2200_perf"))

        val r2 = backend.applyBootPolicy(state, "policy0", true)
        assertFalse(r2.ok)
        assertTrue(r2.requiresModule)

        val r3 = backend.applyDisplayRate(state, 1)
        assertFalse(r3.ok)
        assertTrue(r3.requiresModule)

        assertTrue(runner.commands.isEmpty())
    }

    @Test
    fun directRootCpuAndPresetWritesWorkWithoutModule() = runBlocking {
        val runner = RecordingRunner { cmd ->
            when {
                "scaling_governor" in cmd && "policy0" in cmd -> CommandResult(0, "GOV=energy_step\nMAX=1728000\n", "")
                "scaling_governor" in cmd && "policy4" in cmd -> CommandResult(0, "GOV=energy_step\nMAX=1920000\n", "")
                "scaling_governor" in cmd && "policy7" in cmd -> CommandResult(0, "GOV=energy_step\nMAX=2112000\n", "")
                "sgpu" in cmd -> CommandResult(0, "GOV=sgpu_governor\nMIN=500000\nMAX=1095000\n", "")
                else -> CommandResult(0, "", "")
            }
        }
        val backend = PerfBackend(runner)
        val state = directRootExynosState()

        val preset = PerfPresets.builtInPresets(state).first { it.id == "builtin:exynos2200-gaming-sustained" }
        val result = backend.applyPreset(state, preset)
        assertTrue(result.ok, result.message)
        assertTrue(result.showNotice)
        assertTrue(result.message.contains("directly", ignoreCase = true))
        assertTrue(runner.commands.size == 4)
        assertTrue(runner.commands.last().contains("/sys/kernel/gpu/gpu_min_clock"))
    }

    @Test
    fun aPresetTurnsOnProcessingSupportLastAndAPickSendsOnlyItsOwnSettings() = runBlocking {
        val runner = RecordingRunner { cmd ->
            when {
                "kill -TERM" in cmd -> CommandResult(0, "OLD=100\nNEW=200\nAPPLIED=200\n", "")
                "enhanced_processing 1" in cmd -> CommandResult(0, "ENH=1\nRESP=0\n", "")
                "scaling_governor" in cmd -> CommandResult(0, "GOV=energy_step\nMAX=2016000\n", "")
                "sgpu" in cmd -> CommandResult(0, "GOV=sgpu_governor\nMIN=500000\nMAX=903000\n", "")
                else -> CommandResult(0, "", "")
            }
        }
        val base = directRootExynosState()
        val state = base.copy(
            samsung = base.samsung.copy(enhancedProcessing = 0, cpuResponsiveness = 0),
            sdhms = base.sdhms.copy(hookActive = true),
        )
        val preset = PerfPresets.builtInPresets(state).first { it.id == "builtin:exynos2200-gaming-sustained" }
        assertTrue(PerfBackend(runner).applyPreset(state, preset).ok)
        val level = runner.commands.indexOfFirst { "enhanced_processing 1" in it }
        val support = runner.commands.indexOfFirst { "kill -TERM" in it }
        assertTrue(level in 0 until support, runner.commands.toString())

        runner.commands.clear()
        val diff = PresetDiff.of(preset, state)
        val pick = diff.pick(preset, diff.changes.filter { it.id == "samsung.processing" })
        val outcome = PerfBackend(runner).applyPresetSteps(state, PerfPresets.withProcessingSupport(pick, state))
        assertEquals(listOf("samsung.processing"), outcome.applied)
        assertEquals(1, runner.commands.size)
    }

    @Test
    fun directRootBlocksCflmWaltUnsafeGovernorBeforeShellExecution() = runBlocking {
        val runner = RecordingRunner { CommandResult(0, "", "") }
        val backend = PerfBackend(runner)
        val guardedCluster = PerfCluster(
            id = "policy0", cores = "0 1 2 3", governor = "walt",
            governors = listOf("walt", "schedutil"), currentKhz = 1000000L, minKhz = 300000L,
            maxKhz = 2000000L, effectiveMaxKhz = 2000000L, requestedMaxKhz = null,
            frequenciesKhz = listOf(300000L, 2000000L), cflmWaltGuarded = true,
        )
        val state = directRootExynosState().copy(clusters = listOf(guardedCluster))
        val res = backend.applyCpuPolicy(state, guardedCluster, "schedutil", "2000")
        assertFalse(res.ok)
        assertTrue(res.message.contains("kernel panic", ignoreCase = true))
        assertTrue(runner.commands.isEmpty())
    }

    @Test
    fun directRootSamsungProfileAndMaximumProcessingUseExactSdhmsEncoding() = runBlocking {
        val runner = RecordingRunner { cmd ->
            when {
                "sem_low_heat_mode" in cmd -> CommandResult(0, "VAL=1\n", "")
                "enhanced_processing 2" in cmd -> CommandResult(0, "ENH=2\nRESP=1\n", "")
                else -> CommandResult(0, "", "")
            }
        }
        val backend = PerfBackend(runner)
        val light = backend.applySamsungLightProfile(true)
        assertTrue(light.ok, light.message)
        val proc = backend.applySamsungProcessing(SamsungProcessingLevel.MAXIMUM)
        assertTrue(proc.ok, proc.message)
        assertEquals(SamsungProcessingLevel.MAXIMUM, SamsungProcessingLevel.fromSettings(2, 1))
        assertEquals(SamsungProcessingLevel.HIGH, SamsungProcessingLevel.fromSettings(1, 0))
        assertEquals(SamsungProcessingLevel.OPTIMIZED, SamsungProcessingLevel.fromSettings(0, 0))
    }

    @Test
    fun processingSupportIsProvenByTheNewSdhmsProcessAndRolledBackWithoutTheHook() = runBlocking {
        fun runner(applied: String) = RecordingRunner { cmd ->
            if ("kill -TERM" in cmd) CommandResult(0, "OLD=100\nNEW=200\nAPPLIED=$applied\n", "")
            else CommandResult(0, "", "")
        }
        val rollback = "settings --user 0 put global exynos2200_sdhms_processing_support 0"
        val working = runner("200")
        assertTrue(PerfBackend(working).applyProcessingSupport(true, "boot").ok)
        assertFalse(working.commands.any { it == rollback })
        for (applied in listOf("100", "null")) {
            val stale = runner(applied)
            assertFalse(PerfBackend(stale).applyProcessingSupport(true, "boot").ok)
            assertEquals(rollback, stale.commands.last())
        }
        assertTrue(PerfBackend(runner("100")).applyProcessingSupport(false, "boot").ok)
    }

    @Test
    fun moduleModeHydratesInSingleBatchedReadAndUsesExactWireContracts() = runBlocking {
        val workerUuid = "6ed1ef35-906a-42e3-a7a2-4421b4f0c29a"
        val capHash = "a".repeat(64)
        val priorHash = "b".repeat(64)
        val powerHash = "c".repeat(64)
        val runner = RecordingRunner { cmd ->
            when {
                "===MOD===" in cmd -> CommandResult(
                    0,
                    """
                    ===MOD===
                    INST=1
                    EN=1
                    PEND=0
                    VER=1.0.0
                    ===COMMON===
                    BOOT=boot-1
                    MODEL=SM-S711B
                    MANUF=samsung
                    CHIP=s5e9925
                    PLAT=s5e9925
                    LOW_HEAT=0
                    ENH_PROC=1
                    CPU_RESP=0
                    ===SYSFS===
                    CFLM_WALT=0
                    POLICY|policy0|0 1 2 3|energy_step|energy_aware energy_step schedutil|400000 1728000 1824000|1248000|400000|1728000|1824000||0
                    POLICY|policy4|4 5 6|energy_step|energy_aware energy_step schedutil|576000 2016000 2208000 2515000|1536000|576000|2208000|2515000||0
                    POLICY|policy7|7|energy_step|energy_aware energy_step schedutil|576000 2400000 2707000 2803000|1728000|576000|2400000|2803000||0
                    GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 500000 999000 1306000|0|500000|999000|0
                    ===STAT===
                    ===THERMAL===
                    ===CLOCK_OBSERVE===
                    CLOCK_OBSERVE_RC=0
                    {"schema":1,"boot":"boot-1","revision":42,"clock_only":true,"hardware":{"schema":1,"cflm_walt_guard":false,"policies":[{"id":"policy0","boot":1,"saved":true,"desired":{"governor":"energy_step","max":"1728000","cores":"0 1 2 3"}}],"boot_gpu":0,"gpu_saved":true,"gpu_desired":{"kind":"sgpu","hz_multiplier":1000,"governor":"sgpu_governor","min":"500000","max":"999000"}}}
                    ===PRIO===
                    STATES={"schema":1,"gpu":{"desired_enabled":true,"max_khz":999000,"resource_revision":40,"worker_session":"$workerUuid","worker_phase":"RUNNING","observed_status":"ACTIVE","receipt":{"result":"APPLIED"}
                    },"cpu_ufc":{"desired_enabled":true,"max_khz":2707000,"resource_revision":41,"worker_session":"$workerUuid","worker_phase":"RUNNING","observed_status":"ACTIVE","receipt":{"result":"APPLIED"}
                    },"little_headroom":{"desired_enabled":true,"max_khz":1824000,"resource_revision":42,"worker_session":"$workerUuid","worker_phase":"RUNNING","observed_status":"ACTIVE","receipt":{"result":"APPLIED"}
                    },"recovery":{"available":true,"worker_session":"$workerUuid"}}
                    CAPS={"schema":1,"boot":"boot-1","resources":{"gpu":{"available":true,"ceilings_khz":[500000,999000,1095000]},"cpu_ufc":{"available":true,"ceilings_khz":[2400000,2707000]},"little_headroom":{"available":true}}}
                    DISP={"schema":1,"boot":"boot-1","capability_hash":"$capHash","prior_hash":"$priorHash","physical":{"identity":"local:0","modes":[{"id":1,"width":1080,"height":2340,"rate_hz":120.00001},{"id":2,"width":1080,"height":2340,"rate_hz":60.0}]},"selected":"system","active":{"id":1,"width":1080,"height":2340,"rate_hz":120.00001},"power":{"supported":true,"available":true,"hash":"$powerHash","selected":"system"}}
                    """.trimIndent(),
                    "",
                )
                "managed request" in cmd -> {
                    val id = cmd.substringAfter("managed request ").substringBefore(" ")
                    CommandResult(0, """{"id":"$id","result":"APPLIED","message":"OK"}""", "")
                }
                else -> CommandResult(0, "", "")
            }
        }
        val backend = PerfBackend(runner)
        val snap = backend.readFullState()

        assertEquals(1, runner.commands.size)
        assertFalse(runner.commands.first().contains("frequency-capabilities-all"))
        assertTrue(snap.module.active)
        assertFalse(snap.module.pendingReboot)
        assertEquals(3, snap.clusters.size)
        assertTrue(snap.clusters.first().frequenciesKhz.contains(1728000L))
        assertTrue(snap.clusters.first().bootEnabled)
        assertTrue(snap.gpu != null && snap.gpu.kind == "sgpu" && snap.gpu.frequencies.contains(999000L))
        assertTrue(snap.priorities[PriorityResource.GPU]?.verifiedActive == true)
        assertEquals(40L, snap.priorities[PriorityResource.GPU]?.resourceRevision)
        assertEquals(listOf(500000, 999000, 1095000), snap.priorities[PriorityResource.GPU]?.ceilingsKhz)
        assertTrue(snap.priorities[PriorityResource.CPU_UFC]?.verifiedActive == true)
        assertEquals(listOf(2400000, 2707000), snap.priorities[PriorityResource.CPU_UFC]?.ceilingsKhz)
        assertTrue(snap.priorities[PriorityResource.LITTLE_HEADROOM]?.verifiedActive == true)
        assertEquals(workerUuid, snap.priorityWorkerSession)
        assertEquals(capHash, snap.display.capHash)
        assertEquals(priorHash, snap.display.priorHash)
        assertEquals(2, snap.display.availableModes.size)
        assertTrue(snap.display.powerSupported && snap.display.powerHash == powerHash)

        val state = ExynosPerfUiState(
            phase = HydrationPhase.READY,
            hasRoot = true,
            bootId = snap.bootId,
            revision = snap.revision,
            priorityWorkerSession = snap.priorityWorkerSession,
            module = snap.module,
            clusters = snap.clusters,
            gpu = snap.gpu,
            priorities = snap.priorities,
            display = snap.display,
        )

        val gpuRes = backend.applyGpuPolicy(state, snap.gpu, "sgpu_governor", "500", "999")
        assertTrue(gpuRes.ok, gpuRes.message)
        assertTrue(runner.commands.last().contains("gpu-policy sgpu sgpu_governor 500000 999000 sgpu_governor 500000 999000"))

        val prioRes = backend.applyPriorityLane(state, PriorityResource.GPU, true, "1095")
        assertTrue(prioRes.ok, prioRes.message)
        assertTrue(runner.commands.last().contains("at-boot boot-1 frequency-priority gpu 1 1095000 40"))

        val litRes = backend.applyPriorityLane(state, PriorityResource.LITTLE_HEADROOM, true, "")
        assertTrue(litRes.ok, litRes.message)
        assertTrue(runner.commands.last().contains("at-boot boot-1 frequency-priority little_headroom 1 1824000 42"))

        val offRes = backend.applyPriorityLane(state, PriorityResource.CPU_UFC, false, "")
        assertTrue(offRes.ok, offRes.message)
        assertTrue(runner.commands.last().contains("at-boot boot-1 frequency-priority cpu_ufc 0 0 41"))

        val recRes = backend.recoverPriority(state)
        assertTrue(recRes.ok, recRes.message)
        assertTrue(runner.commands.last().contains("at-boot boot-1 frequency-recover $workerUuid"))

        val dispRes = backend.applyDisplayRate(state, 1)
        assertTrue(dispRes.ok, dispRes.message)
        assertTrue(runner.commands.last().contains("display-mode 1 $capHash $priorHash"))

        val dispPowerRes = backend.applyDisplayPower(state, "allow")
        assertTrue(dispPowerRes.ok, dispPowerRes.message)
        assertTrue(runner.commands.last().contains("display-power allow $capHash $powerHash"))
    }

    @Test
    fun capsResourcesMarksUnsupportedLanesOnNonExynosDevices() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                PEND=0
                VER=1.0.0
                ===COMMON===
                BOOT=boot-2
                MODEL=SM-S918B
                MANUF=samsung
                CHIP=kalama
                PLAT=kalama
                ===SYSFS===
                CFLM_WALT=1
                ===STAT===
                ===THERMAL===
                ===CLOCK_OBSERVE===
                CLOCK_OBSERVE_RC=0
                {"schema":1,"boot":"boot-2","revision":1,"clock_only":true,"hardware":{"schema":1,"cflm_walt_guard":true,"policies":[]}}
                ===PRIO===
                STATES={"schema":1,"gpu":{"desired_enabled":false},"cpu_ufc":{"desired_enabled":false},"little_headroom":{"desired_enabled":false}}
                CAPS={"schema":1,"boot":"boot-2","resources":{"gpu":{"available":false},"cpu_ufc":{"available":false},"little_headroom":{"available":false}}}
                DISP={}
                """.trimIndent(),
                "",
            )
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = true)
        assertTrue(snap.module.active)
        assertFalse(snap.priorities[PriorityResource.GPU]!!.supported)
        assertFalse(snap.priorities[PriorityResource.CPU_UFC]!!.supported)
        assertFalse(snap.priorities[PriorityResource.LITTLE_HEADROOM]!!.supported)
        assertTrue(snap.priorities[PriorityResource.GPU]!!.summary.contains("Unsupported", ignoreCase = true))
    }

    @Test
    fun stagedModuleInModulesUpdateReportsPendingReboot() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(
                0,
                """
                ===MOD===
                INST=0
                EN=0
                PEND=1
                VER=1.0.0
                ===COMMON===
                BOOT=boot-1
                MODEL=SM-S711B
                MANUF=samsung
                CHIP=s5e9925
                PLAT=s5e9925
                ===SYSFS===
                CFLM_WALT=0
                ===STAT===
                ===THERMAL===
                """.trimIndent(),
                "",
            )
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = true)
        assertFalse(snap.module.active)
        assertTrue(snap.module.pendingReboot)
        assertTrue(snap.priorities[PriorityResource.GPU]!!.summary.contains("activate", ignoreCase = true))
    }

    @Test
    fun activeModuleBusyControllerReportsBusyInsteadOfMissingModule() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                PEND=0
                VER=1.0.0
                ===COMMON===
                BOOT=boot-1
                MODEL=SM-S711B
                MANUF=samsung
                CHIP=s5e9925
                PLAT=s5e9925
                ===SYSFS===
                CFLM_WALT=0
                ===STAT===
                ===THERMAL===
                ===CLOCK_OBSERVE===
                CLOCK_OBSERVE_RC=2
                ===PRIO===
                STATES=
                CAPS=
                DISP=
                """.trimIndent(),
                "",
            )
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = true)
        assertTrue(snap.module.active)
        assertTrue(snap.error?.contains("busy", ignoreCase = true) == true)
        val summary = snap.priorities[PriorityResource.GPU]!!.summary
        assertTrue(summary.contains("busy", ignoreCase = true))
        assertFalse(summary.contains("Requires exynos2200_perf", ignoreCase = true))
    }

    @Test
    fun managedV1FastPathHydratesWithoutClockObserve() = runBlocking {
        val workerUuid = "e6e451a8-58ea-4f09-b6a4-405c6c9045b4"
        val runner = RecordingRunner {
            CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                PEND=0
                VER=1.0.0
                ===COMMON===
                BOOT=boot-fast
                MODEL=SM-S711B
                MANUF=samsung
                CHIP=s5e9925
                PLAT=s5e9925
                LOW_HEAT=0
                ENH_PROC=2
                CPU_RESP=1
                ===SYSFS===
                CFLM_WALT=0
                POLICY|policy0|0 1 2 3|energy_aware|energy_aware energy_step|400000 1728000 1824000|1248000|400000|1824000|1824000||0
                GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 500000 999000 1306000|500000|500000|999000|12
                ===STAT===
                ===THERMAL===
                ===MANAGED_V1===
                REVISION=48
                FREQUENCY_WORKER_SESSION=$workerUuid
                BOOT_policy0=1
                CPU_policy0_GOVERNOR=energy_aware
                CPU_policy0_MAX=1824000
                GPU_GOVERNOR=sgpu_governor
                BOOT_GPU=1
                ===PRIO===
                STATES={"schema":1,"gpu":{"desired_enabled":true,"max_khz":999000,"resource_revision":47,"observed_status":"ACTIVE"},"cpu_ufc":{"desired_enabled":true,"max_khz":2803000,"resource_revision":48,"observed_status":"ACTIVE"},"little_headroom":{"desired_enabled":true,"max_khz":1824000,"resource_revision":46,"observed_status":"ACTIVE"}}
                """.trimIndent(),
                "",
            )
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = false, includeDisplay = false)
        assertTrue(snap.module.active)
        assertEquals(48L, snap.revision)
        assertEquals(workerUuid, snap.priorityWorkerSession)
        assertTrue(snap.clusters.first().bootEnabled)
        assertTrue(snap.clusters.first().saved)
        assertEquals(1824000L, snap.clusters.first().requestedMaxKhz)
        assertTrue(snap.gpu?.bootEnabled == true)
        assertEquals(SamsungProcessingLevel.MAXIMUM, snap.samsung.processingLevel)
        assertEquals(2803000, snap.priorities[PriorityResource.CPU_UFC]?.maxKhz)
        assertTrue(snap.priorities[PriorityResource.LITTLE_HEADROOM]?.verifiedActive == true)
    }

    @Test
    fun systemDefaultsShowTheTopSpeedAndNotTheNoLimitMarker() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                ===COMMON===
                BOOT=boot-defaults
                ===SYSFS===
                CFLM_WALT=1
                POLICY|policy0|0 1 2|walt|walt performance|307200 1900800 2016000|902400|307200|2016000|2016000||1
                POLICY|policy3|3 4 5 6|walt|walt performance|499200 2457600 2803200|1000000|499200|2457600|2803200||1
                ===STAT===
                ===THERMAL===
                ===MANAGED_V1===
                REVISION=9
                CPU_policy0_GOVERNOR=walt
                CPU_policy0_MAX=2147483647
                CPU_policy3_GOVERNOR=walt
                CPU_policy3_MAX=2147483647
                ===PRIO===
                STATES={"schema":1}
                """.trimIndent(),
                "",
            )
        }
        val backend = PerfBackend(runner)
        val full = backend.readFullState(includeCaps = false, includeDisplay = false).clusters
        val live = requireNotNull(backend.readClockSyncState(moduleActive = true)).clusters
        for (clusters in listOf(full, live)) {
            assertEquals(listOf(2016000L, 2803200L), clusters.map { it.requestedMaxKhz })
        }
        assertNull(live[0].activeLimiter)
        assertEquals(2457600L, live[1].effectiveMaxKhz)
        assertTrue(live[1].activeLimiter != null)
    }

    @Test
    fun applyPresetReappliesClusterWhenLiveEffectiveMaxDriftedFromDesired() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(0, """{"schema":1,"id":"tx","revision":11,"result":"ACCEPTED","message":"OK"}""", "")
        }
        val base = directRootExynosState()
        val driftedClusters = base.clusters.map { cluster ->
            when (cluster.id) {
                "policy0" -> cluster.copy(saved = true, governor = "energy_step", requestedMaxKhz = 1728000L, effectiveMaxKhz = 1728000L)
                "policy4" -> cluster.copy(saved = true, governor = "energy_step", requestedMaxKhz = 1920000L, effectiveMaxKhz = 2515000L)
                "policy7" -> cluster.copy(saved = true, governor = "energy_step", requestedMaxKhz = 2112000L, effectiveMaxKhz = 2707000L)
                else -> cluster
            }
        }
        val matchingPriorities = mapOf(
            PriorityResource.CPU_UFC to PriorityLaneState(PriorityResource.CPU_UFC, enabled = true, verifiedActive = true, maxKhz = 2707000, resourceRevision = 9),
            PriorityResource.LITTLE_HEADROOM to PriorityLaneState(PriorityResource.LITTLE_HEADROOM, enabled = true, verifiedActive = true, maxKhz = 1824000, resourceRevision = 8),
            PriorityResource.GPU to PriorityLaneState(PriorityResource.GPU, enabled = true, verifiedActive = true, maxKhz = 1095000, resourceRevision = 7),
        )
        val state = base.copy(
            revision = 10L,
            bootId = "boot-drift",
            module = ModuleStatus(installed = true, enabled = true),
            clusters = driftedClusters,
            gpu = base.gpu?.copy(saved = true, min = 500000L, max = 1095000L),
            priorities = matchingPriorities,
            sdhms = SdhmsThermalState(
                enabled = true,
                thermalDeltaC = 6,
                releaseBrightness = true,
                releaseCpuCaps = true,
                releaseGpuCaps = true,
            ),
        )
        val preset = PerfPresets.builtInPresets(state).first { it.id == "builtin:exynos2200-gaming-sustained" }
        val result = PerfBackend(runner).applyPreset(state, preset)
        assertTrue(result.ok, result.message)
        assertEquals(2, runner.commands.size)
        assertTrue(runner.commands[0].contains("policy policy4 energy_step 1920000"))
        assertTrue(runner.commands[1].contains("policy policy7 energy_step 2112000"))
    }

    @Test
    fun `readFullState retries on control lane when background lane returns empty`() = runBlocking {
        val lanes = mutableListOf<ShellLane>()
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot(): Boolean = true
            override suspend fun run(command: String): CommandResult = CommandResult(0, "", "")
            override suspend fun run(lane: ShellLane, command: String): CommandResult {
                lanes += lane
                return if (lane == ShellLane.BACKGROUND) {
                    CommandResult(-1, "", "read interrupted by close() on another thread")
                } else {
                    CommandResult(
                        0,
                        """
                        ===MOD===
                        INST=0
                        EN=0
                        PEND=0
                        VER=
                        ===COMMON===
                        BOOT=boot-1
                        MODEL=SM-S711B
                        MANUF=samsung
                        PLAT=universal9925
                        ===SYSFS===
                        CFLM_WALT=0
                        POLICY|policy0|0 1 2 3|energy_aware|energy_aware schedutil|400000 1824000|1824000|400000|1824000|1824000||0
                        """.trimIndent(),
                        "",
                    )
                }
            }
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = false, includeDisplay = false)
        assertEquals(listOf(ShellLane.BACKGROUND, ShellLane.CONTROL), lanes)
        assertEquals(1, snap.clusters.size)
        assertEquals("policy0", snap.clusters.single().id)
        assertEquals(null, snap.error)
    }

    @Test
    fun `readFullState returns explicit error when both lanes fail to return hardware`() = runBlocking {
        val lanes = mutableListOf<ShellLane>()
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot(): Boolean = true
            override suspend fun run(command: String): CommandResult = CommandResult(0, "", "")
            override suspend fun run(lane: ShellLane, command: String): CommandResult {
                lanes += lane
                return CommandResult(-1, "", "shell dead")
            }
        }
        val snap = PerfBackend(runner).readFullState(includeCaps = false, includeDisplay = false)
        assertEquals(listOf(ShellLane.BACKGROUND, ShellLane.CONTROL), lanes)
        assertTrue(snap.clusters.isEmpty())
        assertTrue(snap.error?.contains("shell dead") == true)
    }

    @Test fun ultraUsesWaltAndAdrenoHzWithoutExynosWrites() = runBlocking {
        val fixture = """
            ===MOD===
            INST=0
            EN=0
            ===COMMON===
            MODEL=SM-S918B
            MANUF=samsung
            BOOT=ultra
            CHIP=SM8550
            PLAT=kalama
            ===SYSFS===
            CFLM_WALT=1
            POLICY|policy0|0 1 2|walt|walt conservative powersave performance schedutil|307200 1305600 2016000|307200|307200|2016000|2016000||1
            POLICY|policy3|3 4 5 6|walt|walt conservative powersave performance schedutil|499200 2054400 2707200 2803200|499200|499200|2803200|2803200||1
            POLICY|policy7|7|walt|walt conservative powersave performance schedutil|595200 2092800 2956800 3187200 3360000|595200|595200|3360000|3360000||1
            GPU|kgsl|/sys/class/kgsl/kgsl-3d0/devfreq|1|msm-adreno-tz|msm-adreno-tz|719000000 680000000 615000000 550000000 475000000 401000000 348000000 295000000 220000000 124800000|475000000|124800000|719000000|0
        """.trimIndent()
        val runner = RecordingRunner { cmd ->
            when {
                "===MOD===" in cmd -> CommandResult(0, fixture, "")
                "scaling_max_freq" in cmd -> CommandResult(0, "GOV=walt\nMAX=2016000", "")
                else -> CommandResult(0, "GOV=msm-adreno-tz\nMIN=124800000\nMAX=719000000", "")
            }
        }
        val backend = PerfBackend(runner)
        val snap = backend.readFullState()
        val state = ExynosPerfUiState(clusters = snap.clusters, gpu = snap.gpu, module = snap.module,
            thermalBypass = ThermalBypassState(supported = false))
        assertFalse(state.isExynos2200Topology)
        assertTrue(PerfPresets.captureCurrentValues(state.copy(thermalBypass = ThermalBypassState())).any { it.key.startsWith("thermalBypass.") })
        assertEquals(listOf("policy0", "policy3", "policy7"), state.clusters.map { it.id })
        assertTrue(state.clusters.all { "schedutil" !in PerfGovernorGuard.allowedGovernors(it) })
        assertTrue(PerfPresets.captureCurrentValues(state).none { it.key.startsWith("thermalBypass.") })
        val presets = PerfPresets.builtInPresets(state)
        assertEquals(3, presets.size)
        val target = presets.last()
        assertEquals("124.8", target.values["gpu.min"])
        assertEquals("719", target.values["gpu.max"])
        assertEquals("walt", target.values["policy3.governor"])
        assertEquals("2803.2", target.values["policy3.max"])
        assertEquals("3360", target.values["policy7.max"])
        assertTrue(runner.commands.first().contains("scaling_boost_frequencies"))
        runner.commands.clear()
        assertFalse(backend.applyPreset(state, target.copy(values = target.values + ("thermalBypass.active" to "true"))).ok)
        assertTrue(runner.commands.isEmpty())
        assertTrue(backend.applyPreset(state, target).ok)
        assertTrue(runner.commands.none { "thermal-bypass" in it || "sgpu" in it || "/sys/kernel/gpu" in it })
        assertTrue(runner.commands.last().let { "124800000" in it && "719000000" in it && "kgsl-3d0" in it })
    }

    @Test fun ultraPriorityUsesPhysicalKhzInTheAppAndSamsungSelectorsOnTheWire() = runBlocking {
        val gpu = PerfGpuControl("kgsl", "/sys/class/kgsl/kgsl-3d0/devfreq", 1,
            "msm-adreno-tz", listOf("msm-adreno-tz"), 475000000, 124800000, 719000000,
            frequencies = listOf(719000000, 680000000, 615000000, 550000000, 475000000, 401000000,
                348000000, 295000000, 220000000, 124800000))
        val caps = """{"boot":"ultra","resources":{"gpu":{"available":true,"ceilings_khz":[124,220,295,348,401,475,550,615,680,719]},
            "cpu_ufc":{"available":false},"little_headroom":{"available":false}}}"""
        val unused = """{"owner_kind":"none","desired_enabled":null,"session":null,"worker_alive":false}"""
        var id = ""
        var value = 0
        val runner = RecordingRunner { cmd ->
            when {
                "managed request" in cmd -> {
                    id = cmd.substringAfter("managed request ").substringBefore(" ")
                    value = cmd.substringAfter("frequency-priority gpu 1 ").substringBefore(" ").toInt()
                    CommandResult(0, """{"id":"$id","result":"PENDING"}""", "")
                }
                "managed frequency-states" in cmd -> {
                    val live = if (value == 0) unused else """{"boot":"ultra","operation":"$id","desired_enabled":true,
                        "max_khz":$value,"revision":1,"worker_alive":true,"observed_status":"ACTIVE"}"""
                    CommandResult(0, """STATES={"gpu":$live,"cpu_ufc":$unused,"little_headroom":$unused}""", "")
                }
                else -> {
                    assertFalse("read -r _gmx < /sys/kernel/gpu/gpu_max_clock" in cmd)
                    assertTrue("kgsl-3d0/devfreq" in cmd)
                    CommandResult(0, "GPU_CUR=475000000\nGPU_MIN=124800000\nGPU_MAX=719000000\nGPU_SIOP=719\nGPU_PMQOS=680\n", "")
                }
            }
        }
        val backend = PerfBackend(runner)
        val blank = requireNotNull(backend.fetchPriorityStates("/ctl", "ultra", gpu, emptyList()))
        assertFalse(blank.priorities.getValue(PriorityResource.GPU).supported)
        val loaded = backend.applyCapabilities(blank.priorities, caps, gpu, emptyList())
        val lane = loaded.getValue(PriorityResource.GPU)
        assertTrue(lane.supported)
        assertEquals(gpu.frequencies.map { (it / 1000).toInt() }.sorted(), lane.ceilingsKhz)
        assertFalse(loaded.getValue(PriorityResource.CPU_UFC).supported)
        assertFalse(loaded.getValue(PriorityResource.LITTLE_HEADROOM).supported)
        val current = ExynosPerfUiState(bootId = "ultra", gpu = gpu, module = ModuleStatus(true, true), priorities = loaded)
        backend.seedCapsCache("ultra", caps)
        for ((label, selector) in listOf("124.8" to 124, "719" to 719)) {
            val res = backend.applyPriorityLane(current, PriorityResource.GPU, true, label)
            assertTrue(res.ok, res.message)
            assertEquals(selector, value)
            val read = requireNotNull(backend.fetchPriorityStates("/ctl", "ultra", gpu, emptyList()))
            assertEquals(perfRawFrequency(label)?.toInt(), read.priorities.getValue(PriorityResource.GPU).maxKhz)
        }
        val unknown = backend.applyCapabilities(blank.priorities, caps.replace("124,220", "125,220"), gpu, emptyList())
        assertFalse(unknown.getValue(PriorityResource.GPU).supported)
        val sample = requireNotNull(backend.readTelemetrySample(gpu, includeHalThermal = false).first)
        assertEquals(719000000L, sample.gpuEffectiveMax)
        assertEquals(475000000L, sample.gpuCurrent)
    }

    @Test fun ultraDisplayOnlyOffersRatesForTheActiveResolution() = runBlocking {
        val runner = RecordingRunner {
            CommandResult(0, """{"boot":"ultra","physical":{"modes":[
                {"id":1,"width":1440,"height":3088,"rate_hz":120.00001},
                {"id":3,"width":1440,"height":3088,"rate_hz":60},
                {"id":8,"width":1080,"height":2316,"rate_hz":120.00001},
                {"id":10,"width":1080,"height":2316,"rate_hz":60},
                {"id":15,"width":720,"height":1544,"rate_hz":120.00001}]},
                "active":{"id":3,"width":1440,"height":3088,"rate_hz":60}}""", "")
        }
        val display = requireNotNull(PerfBackend(runner).fetchModuleDisplay("/ctl","ultra"))
        assertEquals(listOf(1, 3), display.availableModes.map { it.id })
    }

    @Test fun missingDirectGpuReadbackCannotClaimSuccess() = runBlocking {
        val state = directRootExynosState()
        val runner = RecordingRunner { CommandResult(0, "GOV=sgpu_governor\nMIN=\nMAX=", "") }
        assertFalse(PerfBackend(runner).applyGpuPolicy(state, state.gpu!!, "sgpu_governor", "303", "711").ok)
    }

    @Test fun unsupportedPriorityCannotSubmitAnEnableRequest() = runBlocking {
        val state = directRootExynosState().copy(module = ModuleStatus(installed = true, enabled = true),
            priorities = mapOf(PriorityResource.GPU to PriorityLaneState(PriorityResource.GPU, supported = false)))
        val runner = RecordingRunner { error("Unsupported priority dispatched") }
        assertFalse(PerfBackend(runner).applyPriorityLane(state, PriorityResource.GPU, true, "711").ok)
    }

    @Test fun allFalseEarlyBootCapsAreNotCachedAndRecoverWhenAvailable() = runBlocking {
        val allFalse = """{"schema":1,"boot":"boot-fe","resources":{"gpu":{"available":false},"cpu_ufc":{"available":false},"little_headroom":{"available":false}}}"""
        val allTrue = """{"schema":1,"boot":"boot-fe","resources":{"gpu":{"available":true,"ceilings_khz":[500000,999000]},"cpu_ufc":{"available":true,"ceilings_khz":[2112000,2803000]},"little_headroom":{"available":true,"ceilings_khz":[1824000]}}}"""
        var capsOut = allFalse
        val runner = RecordingRunner { cmd ->
            if ("frequency-capabilities-all" in cmd) CommandResult(0, capsOut, "")
            else CommandResult(0, "", "")
        }
        val backend = PerfBackend(runner)
        assertFalse(backend.hasAnyAvailableCapability(allFalse))
        assertTrue(backend.hasAnyAvailableCapability(allTrue))

        backend.seedCapsCache("boot-fe", allFalse)
        assertFalse(backend.hasCachedCapsFor("boot-fe"))

        val first = backend.fetchModuleCapabilities("/ctl", "boot-fe")
        assertEquals(allFalse, first)
        assertFalse(backend.hasCachedCapsFor("boot-fe"))

        val offMap = PriorityResource.entries.associateWith { PriorityLaneState(it, supported = true, summary = "Off") }
        val markedUnsupported = backend.applyCapabilities(offMap, allFalse, gpu = null, clusters = emptyList())
        assertFalse(markedUnsupported.getValue(PriorityResource.GPU).supported)
        assertTrue(markedUnsupported.getValue(PriorityResource.GPU).summary.contains("Unsupported", ignoreCase = true))

        capsOut = allTrue
        val second = backend.fetchModuleCapabilities("/ctl", "boot-fe")
        assertEquals(allTrue, second)
        assertTrue(backend.hasCachedCapsFor("boot-fe"))

        val recovered = backend.applyCapabilities(markedUnsupported, allTrue, gpu = null, clusters = emptyList())
        assertTrue(recovered.getValue(PriorityResource.GPU).supported)
        assertTrue(recovered.getValue(PriorityResource.CPU_UFC).supported)
        assertTrue(recovered.getValue(PriorityResource.LITTLE_HEADROOM).supported)
        assertFalse(recovered.getValue(PriorityResource.GPU).summary.contains("Unsupported", ignoreCase = true))

        backend.clearCapsCache()
        assertFalse(backend.hasCachedCapsFor("boot-fe"))
    }

    @Test fun bypassPresetNeedsAcknowledgementBeforeAnyWrite() = runBlocking {
        val state = directRootExynosState()
        val runner = RecordingRunner { error("A preset must wait for acknowledgement") }
        val preset = PerfPresets.builtInPresets(state).single { it.values["thermalBypass.active"] == "true" }
        val thermal = ThermalBypassController(org.robolectric.RuntimeEnvironment.getApplication(), runner)
        assertFalse(PerfBackend(runner).applyPreset(state, preset, thermalBypass = thermal).ok)
        assertTrue(runner.commands.isEmpty())
    }
}
