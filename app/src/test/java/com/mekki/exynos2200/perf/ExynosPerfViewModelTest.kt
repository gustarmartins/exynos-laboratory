package com.mekki.exynos2200.perf

import android.app.Application
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import com.mekki.exynos2200.ExynosPerfApplication
import com.mekki.exynos2200.MainActivity
import com.mekki.exynos2200.PerfMonitorService
import com.mekki.exynos2200.ThermalWatch
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import com.mekki.exynos2200.ui.theme.PollingInterval
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExynosPerfViewModelTest {
    private object NoRootRunner : RootCommandRunner {
        override suspend fun hasRoot(): Boolean = false
        override suspend fun run(command: String): CommandResult = CommandResult(1, "", "denied")
    }

    private class SwitchingModuleRunner : RootCommandRunner {
        @Volatile var moduleInstalled = false
        @Volatile var resetCount = 0
        @Volatile var failNextRequest = false
        @Volatile var failFirstPolicyWithExit2 = false
        @Volatile var policy0Max = 1824000L
        @Volatile var livePolicy0Max: Long? = null
        @Volatile var gpuPriorityOn = true
        @Volatile var workerAlive = true
        @Volatile var laneBootCurrent = true
        @Volatile var pendingOffSettlement = false
        @Volatile var offDispatched = false
        @Volatile var admitted = false
        @Volatile var includeInlineCaps = true
        @Volatile var capsResponse: String? = null
        val recordedCommands = mutableListOf<String>()

        override suspend fun hasRoot(): Boolean = true
        override suspend fun resetShell() {
            resetCount++
        }

        override suspend fun run(command: String): CommandResult = when {
            "echo unsent" in command -> CommandResult(0, if (admitted) "submitted" else "unsent", "")
            "===MOD===" in command -> if (moduleInstalled) {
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
                    POLICY|policy0|0 1 2 3|energy_aware|energy_aware energy_step|400000 1536000 1824000|1152000|400000|${livePolicy0Max ?: policy0Max}|1824000||0
                    ===STAT===
                    ===THERMAL===
                    ===MANAGED_V1===
                    REVISION=5
                    CPU_policy0_GOVERNOR=energy_aware
                    CPU_policy0_MAX=$policy0Max
                    ===PRIO===
                    STATES={"schema":1,"gpu":{"desired_enabled":$gpuPriorityOn,"max_khz":999000,"resource_revision":5,"worker_session":"ws-1","worker_phase":"RUNNING","worker_alive":$workerAlive,"session_current_boot":$laneBootCurrent,"observed_status":"${if (gpuPriorityOn) "ACTIVE" else "OFF"}"},"cpu_ufc":{"desired_enabled":false},"little_headroom":{"desired_enabled":false},"recovery":{"available":${!workerAlive},"worker_session":"ws-1"}}
                    ${if (includeInlineCaps) """CAPS={"schema":1,"boot":"boot-1","resources":{"gpu":{"available":true,"ceilings_khz":[999000]}}}""" else ""}
                    DISP={}
                    """.trimIndent(),
                    "",
                )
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
            "managed request" in command -> {
                recordedCommands += command
                if (failFirstPolicyWithExit2 && " policy policy0 " in command) {
                    failFirstPolicyWithExit2 = false
                    CommandResult(2, "", "Controller state changed. Refresh and retry.")
                } else if (failNextRequest) {
                    CommandResult(1, """{"result":"REJECTED","message":"Controller rejected write"}""", "")
                } else {
                    if (" policy policy0 energy_aware 1536000 " in command) policy0Max = 1536000L
                    if ("frequency-priority gpu 0" in command) {
                        gpuPriorityOn = false
                        offDispatched = true
                        if (pendingOffSettlement) {
                            return CommandResult(0, """{"result":"PENDING","message":"Stopping GPU lane"}""", "")
                        }
                    }
                    if ("frequency-priority gpu 1" in command) {
                        gpuPriorityOn = true; workerAlive = true; laneBootCurrent = true
                    }
                    CommandResult(0, """{"result":"APPLIED","message":"OK"}""", "")
                }
            }
            "managed frequency-states" in command -> {
                val obs = if (pendingOffSettlement && !gpuPriorityOn) "PENDING" else if (gpuPriorityOn) "ACTIVE" else "OFF"
                CommandResult(
                    0,
                    """STATES={"schema":1,"gpu":{"desired_enabled":$gpuPriorityOn,"max_khz":999000,"resource_revision":5,"worker_session":"ws-1","worker_phase":"RUNNING","worker_alive":$workerAlive,"session_current_boot":$laneBootCurrent,"observed_status":"$obs"},"cpu_ufc":{"desired_enabled":false},"little_headroom":{"desired_enabled":false},"recovery":{"available":${!workerAlive},"worker_session":"ws-1"}}""",
                    "",
                )
            }
            "managed frequency-capabilities-all" in command -> {
                val body = capsResponse ?: ""
                CommandResult(if (body.isNotEmpty()) 0 else 1, body, "")
            }
            else -> CommandResult(0, "", "")
        }
    }

    private fun drainUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(15))
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private class SliderRunner : RootCommandRunner {
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        var minimum = 500000
        var maximum = 1306000
        var priority = 1306000
        var revision = 5
        var ignoreWrites = false
        val oldRead = kotlinx.coroutines.CompletableDeferred<Unit>()
        var delayRefresh = false
        var capturedRefresh = false
        override suspend fun hasRoot() = true

        override suspend fun run(command: String): CommandResult {
            if ("managed request " in command) {
                module.recordedCommands += command
                if (!ignoreWrites) {
                    if ("gpu-policy sgpu " in command) {
                        val args = command.substringAfter("gpu-policy sgpu ").split(' ')
                        minimum = args[1].toIntOrNull() ?: minimum
                        maximum = args[2].toIntOrNull() ?: maximum
                    }
                    if ("frequency-priority gpu 1 " in command) {
                        priority = command.substringAfter("frequency-priority gpu 1 ").substringBefore(' ').toInt()
                    }
                    revision++
                }
                return CommandResult(0, """{"result":"APPLIED"}""", "")
            }
            if ("===SYSFS===" in command || "managed frequency-states" in command) {
                val full = "===MOD===" in command
                val clocks = "===SYSFS===" in command
                val output = module.run(if (clocks) "===MOD===" else command).stdout
                    .replace("CFLM_WALT=0", "CFLM_WALT=0\nGPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 500000 605000 711000 1306000|500000|500000|$maximum|0")
                    .replace("REVISION=5", "REVISION=$revision\nGPU_MIN=$minimum\nGPU_MAX=$maximum\nGPU_GOVERNOR=sgpu_governor")
                    .replace("999000", priority.toString())
                    .replace(""""resource_revision":5""", """"resource_revision":$revision,"revision":$revision""")
                if (!full && !clocks && delayRefresh) {
                    delayRefresh = false
                    capturedRefresh = true
                    oldRead.await()
                }
                return CommandResult(0, output, "")
            }
            return module.run(command)
        }
    }

    @Test fun gpuEditsInEitherOrderSurviveResumeWithDifferentEffectiveFloor() {
        for (minFirst in listOf(true, false)) {
            val runner = SliderRunner()
            val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
            drainUntil { vm.state.value.gpu != null }
            val gpu = assertNotNull(vm.state.value.gpu)
            fun minimum() = vm.applyGpuPolicy(gpu, gpu.governor, "303", "")
            fun maximum() = vm.applyGpuPolicy(gpu, gpu.governor, "", "711")
            if (minFirst) { minimum(); maximum() } else { maximum(); minimum() }
            vm.refreshOnResume()
            drainUntil { "gpu" !in vm.state.value.busyControls }
            assertTrue("sgpu_governor 303000 711000 " in runner.module.recordedCommands.single())
            vm.refreshOnResume()
            drainUntil { vm.state.value.gpuTarget?.pendingSync == false }
            assertEquals(303000L, vm.state.value.gpuTarget?.min)
            assertEquals(711000L, vm.state.value.gpuTarget?.max)
            assertEquals(500000L, vm.state.value.gpu?.min)
            assertNull(vm.state.value.feedback["gpu"])
        }
    }

    @Test @Config(application = ExynosPerfApplication::class)
    fun leavingBeforeDebounceAndReopeningKeepsBothGpuEdits() {
        val app = RuntimeEnvironment.getApplication() as ExynosPerfApplication
        val runner = SliderRunner()
        val factory = ExynosPerfViewModel.factory(app, runner)
        fun model() = ViewModelProvider(app, factory)[ExynosPerfViewModel::class.java]
        val vm = model()
        val first = Robolectric.buildActivity(MainActivity::class.java).create()
        drainUntil { vm.state.value.gpu != null }
        val gpu = assertNotNull(vm.state.value.gpu)
        vm.applyGpuPolicy(gpu, gpu.governor, "303", "")
        vm.applyPriorityLane(PriorityResource.GPU, true, "711")
        first.destroy()
        val next = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            assertTrue(model() === vm)
            vm.refreshOnResume()
            drainUntil { vm.state.value.busyControls.isEmpty() }
            assertEquals(303000, runner.minimum)
            assertEquals(711000, runner.priority)
            assertEquals(2, runner.module.recordedCommands.size)
        } finally {
            next.destroy()
            app.viewModelStore.clear()
        }
    }

    @Test fun stalePriorityRefreshCannotUndo711OrRewriteClockBounds() {
        val runner = SliderRunner()
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.gpu != null }
        runner.delayRefresh = true
        vm.refreshPriorityStates()
        drainUntil { runner.capturedRefresh }
        assertTrue(runner.capturedRefresh)
        vm.applyPriorityLane(PriorityResource.GPU, true, "711")
        drainUntil { "gpu-priority" !in vm.state.value.busyControls }
        runner.oldRead.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(711000, vm.state.value.priorities[PriorityResource.GPU]?.maxKhz)
        assertEquals(6L, vm.state.value.revision)
        assertNull(vm.state.value.feedback["gpu-priority"])
        assertEquals(500000L, vm.state.value.gpuTarget?.min)
        assertEquals(1306000L, vm.state.value.gpuTarget?.max)
    }

    @Test fun acceptedButUnsavedSlidersReportFailureAndShowStoredValues() {
        val runner = SliderRunner().apply { ignoreWrites = true }
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.gpu != null }
        val gpu = assertNotNull(vm.state.value.gpu)
        vm.applyGpuPolicy(gpu, gpu.governor, "303", "")
        vm.applyPriorityLane(PriorityResource.GPU, true, "711")
        drainUntil { vm.state.value.busyControls.isEmpty() }
        assertTrue(vm.state.value.feedback["gpu"]?.isError == true)
        assertTrue(vm.state.value.feedback["gpu-priority"]?.isError == true)
        assertEquals(500000L, vm.state.value.gpu?.requestedMin)
        assertEquals(1306000, vm.state.value.priorities[PriorityResource.GPU]?.maxKhz)
    }

    @Test fun reopeningResumesOnlyTheLatestCommittedEditAfterTheModelIsDestroyed() {
        val app = RuntimeEnvironment.getApplication()
        val pending = PendingChanges(app)
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val factory = ExynosPerfViewModel.factory(app, runner)
        val firstStore = androidx.lifecycle.ViewModelStore()
        val first = ViewModelProvider(firstStore, factory)[ExynosPerfViewModel::class.java]
        drainUntil { first.state.value.clusters.isNotEmpty() }
        val cluster = first.state.value.clusters.single()
        first.applyCpuPolicy(cluster, "energy_aware", "1824")
        first.applyCpuPolicy(cluster, "energy_aware", "1536")
        firstStore.clear()
        val saved = runBlocking { pending.all() }.single()
        assertEquals(listOf("energy_aware", "1536"), saved.values)
        assertTrue(runner.recordedCommands.isEmpty())
        assertFalse(PerfMonitorService.enabled(app))
        val second = ExynosPerfViewModel(app, runner)
        drainUntil { runner.recordedCommands.isNotEmpty() && second.state.value.busyControls.isEmpty() }
        assertTrue(runner.recordedCommands.single().contains(" policy policy0 energy_aware 1536000 "))
        assertTrue(runner.recordedCommands.single().contains("managed request ${saved.id} "))
        assertEquals(1536000L, second.state.value.clusters.single().requestedMaxKhz)
        assertTrue(runBlocking { pending.all() }.isEmpty())
        second.refreshOnResume()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, runner.recordedCommands.size)
    }

    @Test @Config(application = ExynosPerfApplication::class)
    fun stickyServiceResumesAnUnsentLimitWithoutAnActivityAndStopsOnRequest() {
        val app = RuntimeEnvironment.getApplication() as ExynosPerfApplication
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        var root = false
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = root
            override suspend fun run(command: String) = module.run(command)
        }
        val prefs = PerfMonitorService.preferences(app)
        val pending = PendingChanges(app)
        val state = ExynosPerfUiState(bootId = "boot-1", module = ModuleStatus(installed = true, enabled = true))
        runBlocking { pending.stage(state, "policy0", "energy_aware", "1536").saved.await() }
        val vm = ViewModelProvider(app, ExynosPerfViewModel.factory(app, runner))[ExynosPerfViewModel::class.java]
        drainUntil { vm.state.value.hasRoot == false }
        assertEquals(1, runBlocking { pending.all() }.size)
        root = true
        prefs.edit().putBoolean(PerfMonitorService.ENABLED, true).commit()
        val controller = Robolectric.buildService(PerfMonitorService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(android.app.Service.START_STICKY, service.onStartCommand(null, 0, 1))
            drainUntil { module.recordedCommands.isNotEmpty() && vm.state.value.busyControls.isEmpty() }
            assertEquals(1536000L, module.policy0Max)
            assertTrue(app.performanceModel() === vm)
            assertTrue(runBlocking { pending.all() }.isEmpty())
            assertEquals(1, module.recordedCommands.size)
            assertEquals(android.app.Service.START_NOT_STICKY,
                service.onStartCommand(android.content.Intent(PerfMonitorService.STOP), 0, 2))
            assertFalse(PerfMonitorService.enabled(app))
        } finally {
            controller.destroy()
            app.viewModelStore.clear()
        }
    }

    @Test fun presetSupersedesAnUnsentClockChangeBeforeItCanResume() {
        val app = RuntimeEnvironment.getApplication()
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        val vm = ExynosPerfViewModel(app, module)
        drainUntil { vm.state.value.clusters.isNotEmpty() }
        vm.applyCpuPolicy(vm.state.value.clusters.single(), "energy_aware", "1536")
        vm.applyPreset(PerfPreset("user", "Name", "", mapOf("policy0.max" to "1824"), false))
        drainUntil { vm.state.value.busyControls.isEmpty() }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        assertTrue(module.recordedCommands.none { " 1536000 " in it })
        assertTrue(runBlocking { PendingChanges(app).all() }.isEmpty())
    }

    @Test fun rebootOrStopCannotRearmAPendingThermalLimit() {
        val active = ThermalBypassState(active = true, watchdogAlive = true, liveLimitSession = "boot-1:7:9")
        val state = ExynosPerfUiState(hasRoot = true, bootId = "boot-1", thermalBypass = active)
        val change = PendingChanges.Change("thermal-limits", "boot-1", false, listOf("boot-1:7:9", "0", "0", "43"))
        assertTrue(change.plan(state) is PendingPlan.Send)
        assertEquals(PendingPlan.Discard, change.plan(state.copy(bootId = "boot-2")))
        assertEquals(PendingPlan.Discard, change.plan(state.copy(thermalBypass = active.copy(active = false))))
        assertEquals(PendingPlan.Discard, change.plan(state.copy(thermalBypass = active.copy(liveLimitSession = "boot-1:7:10"))))
        assertEquals(PendingPlan.Done, change.plan(state.copy(thermalBypass = active.copy(watchdogBatMaxC = 0, watchdogSocMaxC = 0))))
    }

    @Test fun aGovernorChangeKeepsTheQueuedMaximumAndChecksTheSavedResult() {
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.clusters.isNotEmpty() }
        val cluster = vm.state.value.clusters.single()
        vm.applyCpuPolicy(cluster, "energy_aware", "1536")
        vm.applyCpuPolicy(cluster, "energy_step", "")
        drainUntil { vm.state.value.busyControls.isEmpty() }
        assertTrue(runner.recordedCommands.single().contains(" policy policy0 energy_step 1536000 "))
        // Accepts the request but never saves energy_step.
        assertTrue(vm.state.value.feedback["policy0"]?.isError == true)
        assertEquals(1824000L, vm.state.value.clusters.single().requestedMaxKhz)
        assertEquals(1824000L, vm.state.value.clusterTargets["policy0"]?.maxKhz)
    }

    @Test fun pendingChangesCannotReplayAdmittedOrAlreadySavedRequestsOrCrossBoots() {
        val app = RuntimeEnvironment.getApplication()
        val pending = PendingChanges(app)
        val state = ExynosPerfUiState(bootId = "boot-1", module = ModuleStatus(installed = true, enabled = true))
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true; admitted = true }
        val old = pending.stage(state, "policy0", "energy_aware", "1824")
        val latest = pending.stage(state, "policy0", "energy_aware", "1536")
        runBlocking {
            assertTrue(latest.saved.await())
            assertFalse(pending.finish(old.change).await())
            assertTrue(pending.current(latest.change))
            pending.stage(state.copy(bootId = "previous"), "gpu", "sgpu_governor", "303", "").saved.await()
        }
        val vm = ExynosPerfViewModel(app, runner)
        drainUntil { vm.state.value.globalBanner?.isError == true && runBlocking { pending.all() }.isEmpty() }
        assertTrue(runBlocking { pending.all() }.isEmpty())
        assertTrue(runner.recordedCommands.isEmpty())
        runner.admitted = false
        runner.livePolicy0Max = 400000L
        runBlocking { pending.stage(state, "policy0", "energy_aware", "1824").saved.await() }
        val reopened = ExynosPerfViewModel(app, runner)
        drainUntil { reopened.state.value.hasRoot == true && runBlocking { pending.all() }.isEmpty() }
        assertTrue(runBlocking { pending.all() }.isEmpty())
        assertTrue(runner.recordedCommands.isEmpty())
    }

    @Test fun busyResumeDoesNotHoldUpAClockWriteOrReplaceItsResult() {
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        val blocked = CompletableDeferred<Unit>()
        var inScan = false
        var block = false
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String) = module.run(command)
            override suspend fun run(lane: ShellLane, command: String): CommandResult {
                val value = module.run(command)
                if (block && "===MOD===" in command && lane == ShellLane.BACKGROUND) {
                    inScan = true
                    blocked.await()
                }
                return value
            }
        }
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.clusters.isNotEmpty() }
        block = true
        vm.refreshOnResume()
        drainUntil { inScan }
        assertTrue(inScan)
        vm.applyCpuPolicy(vm.state.value.clusters.single(), "energy_aware", "1536")
        drainUntil { vm.state.value.busyControls.isEmpty() }
        assertEquals(1536000L, module.policy0Max)
        assertTrue(vm.state.value.busyControls.isEmpty())
        blocked.complete(Unit)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1536000L, vm.state.value.clusters.single().requestedMaxKhz)
    }

    @Test fun restoreDefaultsCancelsPausedBypassEvenWhenZonesAreStock() {
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        val restored = java.util.concurrent.atomic.AtomicBoolean()
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                if (" thermal-bypass " !in command) return module.run(command)
                if ("thermal-bypass restore" in command) restored.set(true)
                val token = if (restored.get()) "" else "boot:11:22:1"
                return CommandResult(0, """{"schema":2,"boot":"boot-1","active":false,"disabled_zones":[],"pause_token":"$token"}""", "")
            }
        }
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.thermalBypass.pauseToken != null }
        assertNotNull(vm.state.value.thermalBypass.pauseToken)
        vm.updateThermalBypassConfig { it.copy(watchdogSocMaxC = it.watchdogSocMaxC) }
        assertFalse(restored.get())
        assertTrue(vm.state.value.busyControls.isEmpty())
        vm.restoreStockDefaults(false)
        drainUntil { restored.get() && "restore-defaults" !in vm.state.value.busyControls }
        assertTrue(restored.get())
        assertNull(vm.state.value.thermalBypass.pauseToken)
    }

    @Test fun repeatedOffIsFreeAndLimitEditsCoalesceWithoutRearming() {
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val holdFirst = CompletableDeferred<Unit>()
        var bat = 0
        var soc = 0
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String) = module.run(command)
            override suspend fun run(lane: ShellLane, command: String): CommandResult {
                if (" thermal-bypass " !in command) return module.run(command)
                assertEquals(ShellLane.THERMAL, lane)
                val args = command.substringAfter(" thermal-bypass ")
                when {
                    args == "reconcile" || args == "status" -> Unit
                    args.startsWith("limits ") -> {
                        requests.add(args)
                        if (requests.size == 1) holdFirst.await()
                        val parts = args.split(" ")
                        assertEquals("$bat:$soc:45", parts[2])
                        bat = parts[3].toInt()
                        soc = parts[4].toInt()
                    }
                    else -> error("A limit edit must not rearm the watchdog")
                }
                return CommandResult(0, """{"schema":2,"boot":"boot-1","active":true,"disabled_zones":["BIG"],
                    "watchdog":true,"watchdog_alive":true,"live_limit_session":"boot-1:62:91",
                    "bat_limit_c":$bat,"soc_limit_c":$soc,"charging_guard":true,"charge_bat_max_c":45}""", "")
            }
        }
        val app = RuntimeEnvironment.getApplication()
        val vm = ExynosPerfViewModel(app, runner)
        drainUntil { vm.state.value.thermalBypass.watchdogAlive }
        assertEquals("boot-1:62:91", vm.state.value.thermalBypass.liveLimitSession)
        repeat(3) {
            vm.updateThermalBypassConfig { it.copy(watchdogBatMaxC = 0) }
            vm.updateThermalBypassConfig { it.copy(watchdogSocMaxC = 0) }
        }
        assertTrue(vm.state.value.busyControls.isEmpty())
        assertTrue(requests.isEmpty())
        vm.updateThermalBypassConfig { it.copy(watchdogBatMaxC = 45) }
        vm.updateThermalBypassConfig { it.copy(watchdogBatMaxC = 48) }
        vm.updateThermalBypassConfig { it.copy(watchdogSocMaxC = 100) }
        drainUntil { requests.isNotEmpty() }
        assertTrue(requests.single().endsWith("0:0:45 48 100 45"))
        vm.updateThermalBypassConfig { it.copy(watchdogSocMaxC = 105) }
        assertEquals(105, vm.state.value.thermalBypass.watchdogSocMaxC)
        holdFirst.complete(Unit)
        drainUntil { vm.state.value.busyControls.isEmpty() }
        assertEquals(2, requests.size)
        assertTrue(requests.last().endsWith("48:100:45 48 105 45"))
        assertEquals(105, vm.state.value.thermalBypass.watchdogSocMaxC)
        assertTrue(vm.state.value.thermalBypass.watchdogAlive)
        assertTrue(runBlocking { PendingChanges(app).all() }.isEmpty())
    }

    @Test fun displayAndPowerReuseVerifiedObservationsWithoutAFullRefresh() {
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        var fullScans = 0
        var displayReads = 0
        var afterReads = 0
        var revision = 5
        var selected = "2"
        var power = "limit"
        val commands = mutableListOf<String>()
        fun display() = """{"boot":"boot-1","capability_hash":"cap","prior_hash":"prior$revision",
            "physical":{"modes":[{"id":1,"width":1080,"height":2340,"rate_hz":120},{"id":2,"width":1080,"height":2340,"rate_hz":60}]},
            "active":{"id":$selected,"rate_hz":60},"selected":"$selected",
            "power":{"available":true,"selected":"$power","hash":"power$revision"}}"""
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String) = module.run(command)
            override suspend fun run(lane: ShellLane, command: String): CommandResult {
                when {
                    "===MOD===" in command -> fullScans++
                    "managed display-state" in command -> {
                        assertEquals(ShellLane.DISPLAY_READ, lane)
                        displayReads++
                        return CommandResult(0, display(), "")
                    }
                    "managed request" in command -> {
                        commands += command
                        val id = command.substringAfter("managed request ").substringBefore(" ")
                        if ("display-mode 1" in command) selected = "1"
                        if ("display-power allow" in command) power = "allow"
                        revision++
                        return CommandResult(0, """{"result":"APPLIED","id":"$id","revision":$revision}""", "")
                    }
                    "after.state" in command -> {
                        assertEquals(ShellLane.CONTROL, lane)
                        afterReads++
                        return CommandResult(0, display(), "")
                    }
                }
                return module.run(command)
            }
        }
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), runner)
        drainUntil { vm.state.value.display.powerSupported }
        vm.applyDisplayRate(1)
        vm.applyDisplayPower("allow")
        assertEquals("1", vm.state.value.display.selected)
        assertEquals("allow", vm.state.value.display.powerSelected)
        drainUntil { vm.state.value.busyControls.isEmpty() }
        assertEquals(2, commands.size)
        assertTrue(commands[0].contains(" 5 app display-mode 1 cap prior5"))
        assertTrue(commands[1].contains(" 6 app display-power allow cap power6"))
        assertEquals(1, fullScans)
        assertEquals(1, displayReads)
        assertEquals(2, afterReads)
        assertEquals(7L, vm.state.value.revision)
        assertEquals("allow", vm.state.value.display.powerSelected)
        assertEquals(2, vm.state.value.display.availableModes.size)
        vm.applyDisplayRate(1)
        vm.applyDisplayPower("allow")
        assertTrue(vm.state.value.busyControls.isEmpty())
    }

    @Test
    fun thermalAlertRequiresAChoiceAndRecoveryUsesOnlyTheThermalController() {
        val app: Application = RuntimeEnvironment.getApplication()
        val watch = ThermalWatch(app)
        watch.finishEnable(watch.beginEnable(), true)
        val module = SwitchingModuleRunner().apply { moduleInstalled = true }
        val writes = java.util.concurrent.CopyOnWriteArrayList<String>()
        var trip: String? = null
        var active = false
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                if (" thermal-bypass " !in command) return module.run(command)
                if (" thermal-bypass apply " in command) {
                    writes.add(command)
                    active = true
                    trip = null
                }
                val guarded = active && writes.last().contains("apply 1 1 0 1 1 ")
                return CommandResult(0, """{"schema":2,"boot":"boot-1","active":$active,"disabled_zones":[],
                    "watchdog":$guarded,"watchdog_alive":$guarded,"tripped":${trip != null},"trip_reason":"${trip.orEmpty()}"}""", "")
            }
        }
        val vm = ExynosPerfViewModel(app, runner)
        drainUntil { vm.thermalLoss.value != null }
        val ordinary = assertNotNull(vm.thermalLoss.value)
        assertFalse(ordinary.watchdogTrip)
        assertTrue(writes.isEmpty())
        vm.recoverThermalBypass(ordinary, withoutWatchdog = false)
        drainUntil { writes.size == 1 && "thermal-bypass" !in vm.state.value.busyControls }
        assertTrue(writes.single().contains("apply 1 1 0 1 1 "))
        active = false
        trip = "Battery reached 48C (limit 48C)"
        vm.refreshOnResume()
        drainUntil { vm.thermalLoss.value?.watchdogTrip == true }
        val watchdog = assertNotNull(vm.thermalLoss.value)
        vm.recoverThermalBypass(ordinary, withoutWatchdog = true)
        assertEquals(1, writes.size)
        vm.recoverThermalBypass(watchdog, withoutWatchdog = true)
        drainUntil { writes.size == 2 && "thermal-bypass" !in vm.state.value.busyControls }
        assertTrue(writes.last().contains("apply 1 1 0 1 0 "))
        vm.updateThermalBypassConfig { it.copy(auxTmuBypass = true) }
        drainUntil { writes.size == 3 && "thermal-bypass" !in vm.state.value.busyControls }
        assertTrue(writes.last().contains("apply 1 1 1 1 0 "))
        assertTrue(module.recordedCommands.isEmpty())
        val saved = ThermalBypassController(app, runner).loadPreferences()
        assertTrue(saved.watchdogEnabled)
        assertTrue(saved.auxTmuBypass)
    }

    @Test
    fun hasPublicSingleArgApplicationConstructorForReflection() {
        val ctor = ExynosPerfViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(ctor)
    }

    @Test
    fun explicitFactoryCreatesViewModelCleanlyWithoutRoot() {
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, NoRootRunner),
        )[ExynosPerfViewModel::class.java]
        assertNotNull(vm)
        drainUntil { vm.state.value.phase == HydrationPhase.NO_ROOT }
        assertEquals(HydrationPhase.NO_ROOT, vm.state.value.phase)
    }

    @Test
    fun refreshOnResumeDetectsNewlyActivatedModuleAndClearsStaleBanners() {
        val runner = SwitchingModuleRunner()
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY }
        assertFalse(vm.state.value.module.active)

        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        drainUntil { vm.state.value.globalBanner?.requiresModule == true }
        assertTrue(vm.state.value.feedback[PriorityResource.GPU.controlKey]?.requiresModule == true)

        runner.moduleInstalled = true
        vm.refreshOnResume()
        drainUntil { vm.state.value.module.active }

        assertTrue(runner.resetCount >= 1)
        assertTrue(vm.state.value.module.active)
        assertNull(vm.state.value.globalBanner)
        assertNull(vm.state.value.feedback[PriorityResource.GPU.controlKey])
        assertEquals(true, vm.state.value.priorities[PriorityResource.GPU]?.verifiedActive)
    }

    @Test
    fun optimisticPriorityToggleIsSilentOnSuccessAndReportsErrorOnFailure() {
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)

        vm.applyPriorityLane(PriorityResource.GPU, false, "")
        assertFalse(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)

        drainUntil { PriorityResource.GPU.controlKey !in vm.state.value.busyControls }
        assertFalse(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertNull(vm.state.value.feedback[PriorityResource.GPU.controlKey])

        runner.failNextRequest = true
        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        drainUntil { vm.state.value.feedback[PriorityResource.GPU.controlKey]?.isError == true }
        assertFalse(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
    }

    @Test
    fun mergeThermalCarriesForwardHalSkinAcrossSysfsOnlyTicks() {
        val halSnap = HardwareThermalSnapshot(
            boot = "boot-1",
            temperatures = listOf(
                HardwareTemperature("CPU", "BIG", 60_000L),
                HardwareTemperature("SKIN", "SKIN", 36_200L),
            ),
            thermalStatus = 0,
        )
        val sysfsOnlySnap = HardwareThermalSnapshot(
            boot = "boot-1",
            temperatures = listOf(
                HardwareTemperature("CPU", "BIG", 58_000L),
                HardwareTemperature("BATTERY", "battery", 34_400L),
            ),
            thermalStatus = null,
        )
        val merged = ExynosPerfViewModel.mergeThermal(halSnap, sysfsOnlySnap)!!
        assertEquals(58_000L, merged.temperature("CPU"))
        assertEquals(36_200L, merged.temperature("SKIN"))
        assertEquals(34_400L, merged.temperature("BATTERY"))
        assertEquals(0, merged.thermalStatus)
    }

    @Test
    fun applyCpuPolicyUsesConfirmedPriorMaxAndRetriesTransientExit2() {
        val runner = SwitchingModuleRunner().apply {
            moduleInstalled = true
            failFirstPolicyWithExit2 = true
        }
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.clusters.isNotEmpty() }
        val little = vm.state.value.clusters.first { it.id == "policy0" }

        vm.applyCpuPolicy(little, "energy_aware", "1536")
        assertEquals(1536000L, vm.state.value.clusters.first().effectiveMaxKhz)

        drainUntil { "policy0" !in vm.state.value.busyControls }
        val policyCmds = runner.recordedCommands.filter { " policy policy0 " in it }
        assertEquals(2, policyCmds.size)
        assertTrue(policyCmds.all { it.contains("policy policy0 energy_aware 1536000 energy_aware 1824000") })
        assertNull(vm.state.value.feedback["policy0"])
    }

    @Test
    fun inlineErrorCanBeDismissedAndDefaultPollingIsOneSecond() {
        assertEquals(PollingInterval.BALANCED, PollingInterval.fromMillis(-1L))
        assertEquals(1000L, PollingInterval.BALANCED.millis)

        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        runner.failNextRequest = true
        vm.applyPriorityLane(PriorityResource.GPU, false, "")
        drainUntil { vm.state.value.feedback[PriorityResource.GPU.controlKey]?.isError == true }

        vm.dismissFeedback(PriorityResource.GPU.controlKey)
        assertNull(vm.state.value.feedback[PriorityResource.GPU.controlKey])
    }

    private class RecoveryRunner(val module: SwitchingModuleRunner) : RootCommandRunner {
        @Volatile var recoveryDone = false
        @Volatile var rejectRecovery = false
        @Volatile var recoveryId = ""
        override suspend fun hasRoot() = true
        override suspend fun run(command: String): CommandResult {
            if ("managed request " in command && "frequency-recover " in command) {
                module.recordedCommands += command
                if (rejectRecovery) return CommandResult(1, """{"result":"REJECTED","message":"Recovery rejected"}""", "")
                recoveryId = command.substringAfter("managed request ").substringBefore(" ")
                return CommandResult(0, """{"id":"$recoveryId","result":"PENDING"}""", "")
            }
            if ("frequency-recovery-result" in command) {
                if (!recoveryDone) {
                    return CommandResult(0, """{"id":"$recoveryId","result":"PENDING","stage":"verifying","message":"m"}""", "")
                }
                module.workerAlive = true
                return CommandResult(0, """{"id":"$recoveryId","result":"APPLIED"}""", "")
            }
            return module.run(command)
        }
    }

    private fun recoveryVm(runner: RecoveryRunner): ExynosPerfViewModel {
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(RuntimeEnvironment.getApplication(), runner),
        )[ExynosPerfViewModel::class.java]
        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        assertTrue(vm.state.value.priorityNeedsRecovery)
        return vm
    }

    @Test
    fun priorityRecoveryReleasesTheControllerQueueAndShowsItsStage() {
        val app = RuntimeEnvironment.getApplication()
        val runner = RecoveryRunner(SwitchingModuleRunner().apply { moduleInstalled = true; workerAlive = false })
        val vm = recoveryVm(runner)
        vm.recoverPriority()
        vm.recoverPriority()
        val verifying = app.getString(com.mekki.exynos2200.R.string.priority_recovery_stage_verifying)
        drainUntil(4_000L) { vm.state.value.priorityRecoveryStage == verifying }
        assertEquals(verifying, vm.state.value.priorityRecoveryStage)
        assertTrue("priority-recovery" in vm.state.value.busyControls)

        vm.applyCpuPolicy(vm.state.value.clusters.first { it.id == "policy0" }, "energy_aware", "1536")
        drainUntil(4_000L) { "policy0" !in vm.state.value.busyControls }
        assertEquals(1536000L, runner.module.policy0Max)
        assertTrue("priority-recovery" in vm.state.value.busyControls)

        runner.recoveryDone = true
        drainUntil(5_000L) { "priority-recovery" !in vm.state.value.busyControls }
        val done = vm.state.value
        assertFalse(done.priorityNeedsRecovery)
        assertNull(done.priorityRecoveryStage)
        assertFalse(assertNotNull(done.feedback["priority-recovery"]).isError)
        assertEquals(1, runner.module.recordedCommands.count { "frequency-recover " in it })
    }

    // Turning a lane on must not show "Priority stopped" while the request runs.
    @Test
    fun turningOnALaneLastUsedOnAnEarlierBootNeverClaimsItStopped() {
        val runner = SwitchingModuleRunner().apply {
            moduleInstalled = true; gpuPriorityOn = false; workerAlive = false; laneBootCurrent = false
        }
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(RuntimeEnvironment.getApplication(), runner),
        )[ExynosPerfViewModel::class.java]
        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        var claimed = vm.state.value.priorityNeedsRecovery
        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        assertTrue(vm.state.value.priorities.getValue(PriorityResource.GPU).enabled)
        drainUntil(4_000L) {
            claimed = claimed || vm.state.value.priorityNeedsRecovery
            PriorityResource.GPU.controlKey !in vm.state.value.busyControls
        }
        assertFalse(claimed || vm.state.value.priorityNeedsRecovery)
        assertTrue(vm.state.value.priorities.getValue(PriorityResource.GPU).verifiedActive)
        assertTrue(runner.recordedCommands.none { "frequency-recover " in it })
    }

    @Test
    fun aDeadWorkerComesBackWithoutATapAndOnlyOnce() {
        val runner = RecoveryRunner(SwitchingModuleRunner().apply { moduleInstalled = true; workerAlive = false })
        runner.recoveryDone = true
        val vm = recoveryVm(runner)
        drainUntil(6_000L) { !vm.state.value.priorityNeedsRecovery }
        assertFalse(vm.state.value.priorityNeedsRecovery)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
        assertEquals(1, runner.module.recordedCommands.count { "frequency-recover " in it })
    }

    @Test
    fun priorityRecoveryFailureStaysVisibleUntilDismissed() {
        val runner = RecoveryRunner(SwitchingModuleRunner().apply { moduleInstalled = true; workerAlive = false })
        runner.rejectRecovery = true
        val vm = recoveryVm(runner)
        vm.recoverPriority()
        drainUntil(4_000L) { vm.state.value.feedback["priority-recovery"]?.isError == true }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(8))
        assertTrue(vm.state.value.feedback["priority-recovery"]?.isError == true)
        assertNull(vm.state.value.priorityRecoveryStage)
    }

    @Test
    fun deadWorkerAfterSoftRebootIsNeverMaskedByStaleActiveStatus() {
        val runner = SwitchingModuleRunner().apply {
            moduleInstalled = true
            policy0Max = 1824000L
            livePolicy0Max = 1344000L
            gpuPriorityOn = true
            workerAlive = false
        }

        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        val state = vm.state.value
        assertEquals(1824000L, state.clusters.first().requestedMaxKhz)
        assertEquals(1344000L, state.clusters.first().effectiveMaxKhz)
        val gpuLane = state.priorities[PriorityResource.GPU]!!
        assertTrue(gpuLane.workerStopped)
        assertFalse(gpuLane.verifiedActive)
        assertTrue(state.priorityNeedsRecovery)
        assertEquals(0, state.activePriorityCount)
    }

    @Test
    fun sdhmsBridgeParsesHookStatusAndAppliesDeltaAndReleaseSwitches() {
        val app = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        android.provider.Settings.Global.putString(
            resolver,
            com.mekki.exynos2200.xposed.SdhmsHookContract.KEY_HOOK_STATUS,
            "boot-1|26819|One UI 8.5|1|observing",
        )
        android.provider.Settings.Global.putString(
            resolver,
            com.mekki.exynos2200.xposed.SdhmsHookContract.KEY_CP_STATE,
            "boot-1:26819:9570:0:0:0:1:0:1",
        )
        android.provider.Settings.Global.putInt(
            resolver,
            com.mekki.exynos2200.xposed.SdhmsHookContract.KEY_ENABLED,
            1,
        )

        val fakeBinder = object : SdhmsBinderTransport {
            var delta = 0
            override fun getThermalDelta(): Int = delta
            override fun getSupportedThermalDelta(): Int = 2
            override fun setThermalDelta(delta: Int): Boolean {
                this.delta = delta
                return true
            }
        }
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner, fakeBinder),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.sdhms.hookActive }
        val initial = vm.state.value.sdhms
        assertTrue(initial.hookActive)
        assertEquals("One UI 8.5", initial.profileLabel)
        assertTrue(initial.cpCooldownQualified)
        assertTrue(initial.enabled)

        vm.setSdhmsThermalDelta(4)
        drainUntil { "sdhms-delta" !in vm.state.value.busyControls }
        assertEquals(4, fakeBinder.delta)
        assertEquals(4, vm.state.value.sdhms.thermalDeltaC)

        vm.setSdhmsModemRelease(true)
        drainUntil { "sdhms-modem" !in vm.state.value.busyControls }
        assertTrue(vm.state.value.sdhms.releaseModem)

        vm.setSdhmsBrightnessRelease(true)
        drainUntil { "sdhms-brightness" !in vm.state.value.busyControls }
        assertTrue(vm.state.value.sdhms.releaseBrightness)

        vm.setSdhmsMultiWindowRelease(true)
        drainUntil { "sdhms-multiwindow" !in vm.state.value.busyControls }
        assertTrue(vm.state.value.sdhms.keepMultiWindow)

        // A delta changed outside the app shows on resume without waiting for the shell.
        fakeBinder.delta = 2
        vm.refreshOnResume()
        drainUntil { vm.state.value.sdhms.thermalDeltaC == 2 }
        assertEquals(2, vm.state.value.sdhms.thermalDeltaC)

        // A status from another boot must not report the hook as active.
        val stale = SdhmsBridge(app, runner, fakeBinder).readState("other-boot")
        assertFalse(stale.hookActive)
        assertEquals("inactive", stale.hookState)
    }

    @Test
    fun rapidOffThenOnPriorityToggleCoalescesWithoutSendingOff() {
        val runner = SwitchingModuleRunner().apply { moduleInstalled = true }
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)

        // OFF then ON within the 120 ms window.
        vm.applyPriorityLane(PriorityResource.GPU, false, "999")
        assertFalse(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertTrue(PriorityResource.GPU.controlKey in vm.state.value.busyControls)

        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertTrue(PriorityResource.GPU.controlKey in vm.state.value.busyControls)

        drainUntil(timeoutMs = 3_000L) { PriorityResource.GPU.controlKey !in vm.state.value.busyControls }
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.verifiedActive)
        assertFalse(runner.recordedCommands.any { "frequency-priority gpu 0" in it })
        assertTrue(runner.recordedCommands.any { "frequency-priority gpu 1" in it })
    }

    @Test
    fun inFlightOffFollowedByOnAndRefreshNeverRevertsSwitchToOff() {
        val runner = SwitchingModuleRunner().apply {
            moduleInstalled = true
            pendingOffSettlement = true
        }
        val app = RuntimeEnvironment.getApplication()
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil { vm.state.value.phase == HydrationPhase.READY && vm.state.value.module.active }
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)

        // Wait until OFF is dispatched and settling.
        vm.applyPriorityLane(PriorityResource.GPU, false, "999")
        drainUntil(timeoutMs = 2_000L) { runner.offDispatched }
        assertTrue(PriorityResource.GPU.controlKey in vm.state.value.busyControls)

        // Turn it back ON and refresh while OFF is still settling.
        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertTrue(PriorityResource.GPU.controlKey in vm.state.value.busyControls)

        vm.refreshPriorityStates()
        vm.refresh()

        // The switch must never dip back to false on the way.
        val deadline = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(15))
            assertTrue(
                vm.state.value.priorities[PriorityResource.GPU]!!.enabled,
                "Switch reverted to OFF while latest ON intent was pending/settling!",
            )
            if (PriorityResource.GPU.controlKey !in vm.state.value.busyControls &&
                runner.recordedCommands.any { "frequency-priority gpu 1" in it }
            ) {
                break
            }
            Thread.sleep(10)
        }
        assertFalse(PriorityResource.GPU.controlKey in vm.state.value.busyControls)
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.verifiedActive)
    }

    @Test
    fun poisonedAllFalseCapsSelfHealWithoutPersistingNegativeCache() {
        val allFalse = """{"schema":1,"boot":"boot-1","resources":{"gpu":{"available":false},"cpu_ufc":{"available":false},"little_headroom":{"available":false}}}"""
        val allTrue = """{"schema":1,"boot":"boot-1","resources":{"gpu":{"available":true,"ceilings_khz":[999000]},"cpu_ufc":{"available":true,"ceilings_khz":[2803000]},"little_headroom":{"available":true,"ceilings_khz":[1824000]}}}"""
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("exynos_perf_topology", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("caps_boot", "boot-1").putString("caps_json", allFalse).commit()

        val runner = SwitchingModuleRunner().apply {
            moduleInstalled = true
            gpuPriorityOn = false
            includeInlineCaps = false
            capsResponse = allFalse
        }
        val vm = ViewModelProvider(
            androidx.lifecycle.ViewModelStore(),
            ExynosPerfViewModel.factory(app, runner),
        )[ExynosPerfViewModel::class.java]

        drainUntil {
            vm.state.value.phase == HydrationPhase.READY &&
                vm.state.value.priorities[PriorityResource.GPU]?.supported == false
        }
        // All-false capabilities must not stay in SharedPreferences.
        assertNull(prefs.getString("caps_json", null))

        // Opening the Priority tab probes again once HyPer is ready.
        runner.capsResponse = allTrue
        vm.refreshPriorityStates()
        drainUntil { vm.state.value.priorities[PriorityResource.GPU]?.supported == true }
        assertTrue(vm.state.value.priorities[PriorityResource.CPU_UFC]!!.supported)
        assertTrue(vm.state.value.priorities[PriorityResource.LITTLE_HEADROOM]!!.supported)
        assertFalse(vm.state.value.priorities[PriorityResource.GPU]!!.summary.contains("Unsupported", ignoreCase = true))
        assertEquals(allTrue, prefs.getString("caps_json", null))

        vm.applyPriorityLane(PriorityResource.GPU, true, "999")
        drainUntil { PriorityResource.GPU.controlKey !in vm.state.value.busyControls }
        assertTrue(vm.state.value.priorities[PriorityResource.GPU]!!.enabled)
    }
}
