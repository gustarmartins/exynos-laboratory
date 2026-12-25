package com.mekki.exynos2200.perf

import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThermalBypassControllerTest {

    @Test fun cameraDetailRequiresRunningModuleSupport() {
        val old = """{"schema":2,"boot":"a","active":false,"disabled_zones":[]}"""
        val capable = old.dropLast(1) + ""","camera_cpu_supported":true}"""
        val state = ThermalBypassController.parseStatusJson(capable, ThermalBypassState())!!
        assertTrue(state.supportsCameraCpu)
        assertFalse(ThermalBypassController.parseStatusJson(old, state)!!.supportsCameraCpu)
    }

    @Test fun reportedLayersDecideSupportOnEveryChip() {
        val base = """{"schema":2,"boot":"a","active":false,"disabled_zones":[]"""
        fun parse(layers: String, saved: ThermalBypassState) =
            ThermalBypassController.parseStatusJson("$base$layers}", saved)!!
        val qualcommDefault = ThermalBypassState(supported = false)
        val ultra = parse(""","layers":{"cpu_tmu":true,"gpu_tmu":true,"aux_tmu":true,"direct_limits":true,"charging_guard":false}""", qualcommDefault)
        assertTrue(ultra.supported && ultra.hasCpuLayer && ultra.hasGpuLayer && ultra.hasDirectLimits)
        assertFalse(ultra.hasChargingGuard)
        val none = parse(""","layers":{"cpu_tmu":false,"gpu_tmu":false,"aux_tmu":false,"direct_limits":true,"charging_guard":false}""", ThermalBypassState())
        assertFalse(none.supported)
        // No layers reported: Exynos keeps every control, Snapdragon stays off.
        val oldExynos = parse("", ThermalBypassState())
        assertTrue(oldExynos.supported && oldExynos.hasChargingGuard && oldExynos.hasAuxLayer)
        assertFalse(parse("", qualcommDefault).supported)
    }

    @Test fun recoveryOverrideOnlyChangesThisSession() = runBlocking {
        var commandSeen = ""
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                commandSeen = command
                return CommandResult(0, """{"schema":2,"boot":"boot","active":true,"watchdog":false,"disabled_zones":["BIG"]}""", "")
            }
        }
        val controller = ThermalBypassController(RuntimeEnvironment.getApplication(), runner)
        val saved = ThermalBypassState(cpuTmuBypass = true, gpuTmuBypass = false, directLimitRelease = false,
            watchdogEnabled = true, chargingLrpGuard = true)
        controller.savePreferences(saved)
        val (result, live) = controller.apply(true, "/ctl", saved.copy(watchdogEnabled = false, chargingLrpGuard = false), saveConfig = false)
        assertTrue(result.ok)
        assertTrue(commandSeen.contains("apply 1 0 0 0 0 "))
        assertFalse(live.watchdogEnabled)
        assertTrue(controller.loadPreferences().watchdogEnabled)
        assertTrue(controller.loadPreferences().chargingLrpGuard)
    }

    @Test
    fun requestedWatchdogCannotConfirmSuccessWhenCompanionSkippedTheWorker() = runBlocking {
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String) = CommandResult(
                0, """{"schema":2,"boot":"current","active":true,"watchdog":false,"watchdog_alive":false,"disabled_zones":["BIG"]}""", "",
            )
        }
        val controller = ThermalBypassController(RuntimeEnvironment.getApplication(), runner)
        val target = ThermalBypassState(watchdogEnabled = true, watchdogBatMaxC = 0, watchdogSocMaxC = 0)
        val (result, readback) = controller.apply(true, "/test/controller", target)
        assertFalse(result.ok)
        assertFalse(readback.watchdogAlive)
        assertTrue(result.message.contains("watchdog"))
    }

    @Test
    fun oldHelperCannotConfirmRestoreWithOrphanedCpuZones() {
        val status = ThermalBypassController.parseStatusJson(
            """{"schema":1,"boot":"boot-abc","active":false,"disabled_zones":["BIG","MID","LITTLE"]}""",
            ThermalBypassState(),
        )!!
        assertTrue(status.staleStateDetected)
        assertEquals(status.disabledZoneNames, status.orphanedDisabledZoneNames)
        assertNull(ThermalBypassController.parseStatusJson("{}", ThermalBypassState()))
    }

    @Test
    fun parsesActiveGuardedStatusJson() {
        val saved = ThermalBypassState(acknowledgedWarning = true)
        val raw = """
            {"schema":1,"boot":"boot-abc","active":true,"cpu_tmu":true,"gpu_tmu":true,"aux_tmu":false,"direct_limits":true,"watchdog":true,"watchdog_alive":true,"watchdog_pid":4321,"bat_limit_c":48,"soc_limit_c":100,"disabled_zones":["BIG","MID","LITTLE","G3D"],"tripped":false,"trip_reason":""}
        """.trimIndent()
        val parsed = ThermalBypassController.parseStatusJson(raw, saved)
        assertNotNull(parsed)
        assertTrue(parsed!!.active)
        assertTrue(parsed.cpuTmuBypass)
        assertTrue(parsed.gpuTmuBypass)
        assertFalse(parsed.auxTmuBypass)
        assertTrue(parsed.directLimitRelease)
        assertTrue(parsed.watchdogEnabled)
        assertTrue(parsed.watchdogAlive)
        assertEquals(48, parsed.watchdogBatMaxC)
        assertEquals(100, parsed.watchdogSocMaxC)
        assertEquals(3, parsed.activeLayersCount)
        assertEquals(listOf("BIG", "MID", "LITTLE", "G3D"), parsed.disabledZoneNames)
        assertNull(parsed.lastTripMessage)
        assertTrue(parsed.acknowledgedWarning)
    }

    @Test
    fun parsesTrippedStatusJsonAndPreservesSavedPrefsWhenInactive() {
        val saved = ThermalBypassState(
            cpuTmuBypass = true,
            gpuTmuBypass = false,
            auxTmuBypass = true,
            directLimitRelease = true,
            watchdogBatMaxC = 45,
            watchdogSocMaxC = 95,
            acknowledgedWarning = true,
        )
        val raw = """
            {"schema":1,"boot":"boot-abc","active":false,"cpu_tmu":false,"gpu_tmu":false,"aux_tmu":false,"direct_limits":false,"watchdog":false,"watchdog_alive":false,"watchdog_pid":0,"bat_limit_c":48,"soc_limit_c":100,"disabled_zones":[],"tripped":true,"trip_reason":"Battery reached 48C (limit 48C)"}
        """.trimIndent()
        val parsed = ThermalBypassController.parseStatusJson(raw, saved)
        assertNotNull(parsed)
        assertFalse(parsed!!.active)
        assertFalse(parsed.watchdogAlive)
        assertEquals(0, parsed.activeLayersCount)
        assertTrue(parsed.cpuTmuBypass)
        assertFalse(parsed.gpuTmuBypass)
        assertTrue(parsed.auxTmuBypass)
        assertEquals(45, parsed.watchdogBatMaxC)
        assertEquals(95, parsed.watchdogSocMaxC)
        assertEquals("Battery reached 48C (limit 48C)", parsed.lastTripMessage)
    }

    @Test
    fun parsesSchemaV2ChargingGuardAndStaleStateFields() {
        val saved = ThermalBypassState(acknowledgedWarning = true)
        val raw = """
            {"schema":2,"boot":"boot-xyz","active":true,"cpu_tmu":true,"gpu_tmu":true,"aux_tmu":false,"direct_limits":true,"watchdog":true,"watchdog_alive":true,"watchdog_pid":999,"bat_limit_c":48,"soc_limit_c":100,"charging_guard":true,"charge_bat_max_c":45,"charging_guard_active":true,"lrp_test":350,"disabled_zones":["BIG","MID","LITTLE","G3D"],"orphaned_disabled_zones":[],"stale_state_detected":false,"stuck_cdevs":["thermal-cpufreq-2:3"],"tripped":false,"trip_reason":""}
        """.trimIndent()
        val parsed = ThermalBypassController.parseStatusJson(raw, saved)
        assertNotNull(parsed)
        assertTrue(parsed!!.chargingLrpGuard)
        assertEquals(45, parsed.chargingGuardBatMaxC)
        assertTrue(parsed.chargingGuardActive)
        assertEquals(350, parsed.lrpTestValue)
        assertEquals(listOf("thermal-cpufreq-2:3"), parsed.stuckCdevs)
        assertFalse(parsed.staleStateDetected)
    }

    @Test
    fun detectsStaleLrpTestWhenWatchdogDeadEvenWithoutExplicitFlag() {
        val saved = ThermalBypassState()
        val raw = """
            {"schema":1,"boot":"boot-xyz","active":false,"watchdog":false,"watchdog_alive":false,"lrp_test":350,"disabled_zones":["BIG"],"orphaned_disabled_zones":["BIG"],"tripped":false,"trip_reason":""}
        """.trimIndent()
        val parsed = ThermalBypassController.parseStatusJson(raw, saved)
        assertNotNull(parsed)
        assertTrue(parsed!!.staleStateDetected)
        assertEquals(listOf("BIG"), parsed.orphanedDisabledZoneNames)
        assertEquals(350, parsed.lrpTestValue)
    }

    @Test fun mismatchedTemperatureLayerOrChargingToggleFailsVerification() = kotlinx.coroutines.runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val target = ThermalBypassState(watchdogEnabled = true, chargingLrpGuard = true, chargingGuardBatMaxC = 45)
        val ok = """{"schema":2,"boot":"test","active":true,"disabled_zones":["BIG","G3D"],
            "cpu_tmu":true,"gpu_tmu":true,"aux_tmu":false,"direct_limits":true,
            "watchdog":true,"watchdog_alive":true,"bat_limit_c":48,"soc_limit_c":100,
            "charging_guard":true,"charge_bat_max_c":45}"""
        var response = ok
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String) = CommandResult(0, response, "")
        }
        val controller = ThermalBypassController(app, runner)
        assertTrue(controller.apply(true, "/ctl", target, false).first.ok)
        for (bad in listOf(ok.replace("45", "43"), ok.replace("48", "50"),
            ok.replace("100", "105"), ok.replace("gpu_tmu\":true", "gpu_tmu\":false"),
            ok.replace("charging_guard\":true", "charging_guard\":false"))) {
            response = bad
            assertFalse(controller.apply(true, "/ctl", target, false).first.ok)
        }
    }

    @Test fun presetTurningBypassOffSendsPresetRestoreAndDisarmsWatch() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        var commandSeen = ""
        val runner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                commandSeen = command
                return CommandResult(
                    0,
                    """{"schema":2,"boot":"boot","active":false,"watchdog":false,"watchdog_alive":false,"disabled_zones":[],"tripped":true,"trip_reason":"Preset turned thermal bypass off."}""",
                    "",
                )
            }
        }
        val watch = com.mekki.exynos2200.ThermalWatch(app)
        val ticket = watch.beginEnable()
        watch.finishEnable(ticket, true)
        val controller = ThermalBypassController(app, runner)
        val module = ModuleStatus(installed = true, enabled = true, ctlPath = "/ctl")
        val result = controller.applyPresetBypass(module, ThermalBypassState(active = false))
        assertTrue(result.ok)
        assertTrue(commandSeen.contains("thermal-bypass restore preset"))
        assertFalse(watch.needsObservation())
    }

    @Test fun applySurfacesSpecificWatchdogFailureReasons() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val target = ThermalBypassState(watchdogEnabled = true)
        for (stderr in listOf(
            "Thermal watchdog timed out before becoming ready.",
            "Watchdog could not enter the root cgroup.",
            "Thermal watchdog exited before becoming ready.",
        )) {
            val runner = object : RootCommandRunner {
                override suspend fun hasRoot() = true
                override suspend fun run(command: String) = CommandResult(1, "", "$stderr\n")
            }
            val controller = ThermalBypassController(app, runner)
            val (result, _) = controller.apply(true, "/ctl", target, saveConfig = false)
            assertFalse(result.ok)
            assertEquals("Thermal bypass failed: $stderr", result.message)
        }
    }
}
