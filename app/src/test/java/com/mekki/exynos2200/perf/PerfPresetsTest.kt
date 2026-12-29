package com.mekki.exynos2200.perf

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PerfPresetsTest {
    private fun exynosState(moduleActive: Boolean): ExynosPerfUiState = presetTestState(moduleActive)

    companion object {
        /** Exynos 2200 state shared by the preset tests. */
        internal fun presetTestState(moduleActive: Boolean): ExynosPerfUiState {
            val c0 = PerfCluster(
                id = "policy0", cores = "0 1 2 3", governor = "energy_step",
                governors = listOf("energy_step", "energy_aware", "schedutil"),
                currentKhz = 1000000L, minKhz = 400000L, maxKhz = 1824000L, effectiveMaxKhz = 1728000L,
                requestedMaxKhz = 1728000L,
                frequenciesKhz = listOf(400000L, 1536000L, 1728000L, 1824000L),
            )
            val c4 = PerfCluster(
                id = "policy4", cores = "4 5 6", governor = "energy_step",
                governors = listOf("energy_step", "energy_aware", "schedutil"),
                currentKhz = 1500000L, minKhz = 576000L, maxKhz = 2515000L, effectiveMaxKhz = 2016000L,
                requestedMaxKhz = 2016000L,
                frequenciesKhz = listOf(576000L, 1728000L, 1824000L, 1920000L, 2016000L, 2112000L, 2208000L, 2515000L),
            )
            val c7 = PerfCluster(
                id = "policy7", cores = "7", governor = "energy_step",
                governors = listOf("energy_step", "energy_aware", "schedutil"),
                currentKhz = 1800000L, minKhz = 576000L, maxKhz = 2803000L, effectiveMaxKhz = 2304000L,
                requestedMaxKhz = 2304000L,
                frequenciesKhz = listOf(576000L, 2016000L, 2112000L, 2208000L, 2304000L, 2400000L, 2515000L, 2707000L, 2803000L),
            )
            val gpu = PerfGpuControl(
                kind = "sgpu", path = "/sys/class/devfreq/16e00000.sgpu", hzMultiplier = 1000L,
                governor = "sgpu_governor", governors = listOf("sgpu_governor"),
                current = 500000L, min = 500000L, max = 903000L,
                frequencies = listOf(303000L, 404000L, 500000L, 711000L, 807000L, 903000L, 999000L, 1095000L, 1210000L, 1306000L),
            )
            return ExynosPerfUiState(
                module = ModuleStatus(installed = moduleActive, enabled = moduleActive),
                clusters = listOf(c0, c4, c7),
                gpu = gpu,
                sdhms = SdhmsThermalState(
                    enabled = true,
                    thermalDeltaC = 6,
                    releaseBrightness = true,
                    releaseCpuCaps = true,
                    releaseGpuCaps = true,
                ),
                thermalBypass = ThermalBypassState(active = false),
            )
        }
    }

    @Test
    fun producesAllSixExynos2200PresetsWithoutGenericDuplicates() {
        val noMod = PerfPresets.builtInPresets(exynosState(moduleActive = false))
        val withMod = PerfPresets.builtInPresets(exynosState(moduleActive = true))
        val expectedIds = listOf(
            "builtin:exynos2200-light",
            "builtin:exynos2200-daily",
            "builtin:exynos2200-daily-heavy",
            "builtin:exynos2200-gaming-sustained",
            "builtin:exynos2200-gaming-high-fps",
            "builtin:exynos2200-maximum",
        )
        assertEquals(expectedIds, noMod.map { it.id })
        assertEquals(expectedIds, withMod.map { it.id })
        val maxPreset = withMod.first { it.id == "builtin:exynos2200-maximum" }
        assertEquals("true", maxPreset.values["thermalBypass.active"])
        assertEquals("48", maxPreset.values["thermalBypass.batLimitC"])
        assertEquals("105", maxPreset.values["thermalBypass.socLimitC"])
        val lightPreset = withMod.first { it.id == "builtin:exynos2200-light" }
        assertEquals("true", lightPreset.values["samsung.lightProfile"])
        assertEquals("false", lightPreset.values["thermalBypass.active"])
        assertEquals("1728", lightPreset.values["policy0.max"])
        assertEquals("500", lightPreset.values["gpu.min"])

        val dailyPreset = withMod.first { it.id == "builtin:exynos2200-daily" }
        assertEquals("energy_step", dailyPreset.values["policy0.governor"])
        assertEquals("1728", dailyPreset.values["policy0.max"])
        assertEquals("2016", dailyPreset.values["policy4.max"])
        assertEquals("2304", dailyPreset.values["policy7.max"])
        assertEquals("500", dailyPreset.values["gpu.min"])
        assertEquals("903", dailyPreset.values["gpu.max"])
        assertEquals("true", dailyPreset.values["littleHeadroom.enabled"])
        assertEquals("2707", dailyPreset.values["cpuPriority.maximum"])
        assertEquals("903", dailyPreset.values["gpuPriority.maximum"])

        val heavyPreset = withMod.first { it.id == "builtin:exynos2200-daily-heavy" }
        assertEquals("energy_step", heavyPreset.values["policy0.governor"])
        assertEquals("1728", heavyPreset.values["policy0.max"])
        assertEquals("2208", heavyPreset.values["policy4.max"])
        assertEquals("2400", heavyPreset.values["policy7.max"])
    }

    @Test
    fun fallsBackToGenericPresetsOnNonExynosTopology() {
        val qcomState = ExynosPerfUiState(
            clusters = listOf(
                PerfCluster(
                    id = "policy0", cores = "0 1 2 3", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 1000000L, minKhz = 300000L,
                    maxKhz = 2000000L, effectiveMaxKhz = 2000000L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(300000L, 1300000L, 1700000L, 2000000L), cflmWaltGuarded = true,
                ),
            ),
            gpu = PerfGpuControl(
                kind = "kgsl", path = "/sys/class/kgsl/kgsl-3d0/devfreq", hzMultiplier = 1L,
                governor = "msm-adreno-tz", governors = listOf("msm-adreno-tz"),
                current = 300_000_000L, min = 220_000_000L, max = 680_000_000L,
                frequencies = listOf(220_000_000L, 400_000_000L, 680_000_000L),
            ),
        )
        val presets = PerfPresets.builtInPresets(qcomState)
        assertEquals(listOf("builtin:cool", "builtin:balanced", "builtin:performance"), presets.map { it.id })
    }

    @Test
    fun matchesExynosPresetInDirectRootModeIgnoringPriorityKeys() {
        val state = exynosState(moduleActive = false)
        val sustained = PerfPresets.builtInPresets(state).first { it.id == "builtin:exynos2200-gaming-sustained" }
        assertTrue(PerfPresets.matchesState(sustained, state))
    }

    @Test
    fun capturesAllAppTogglesForCustomPresets() {
        val state = exynosState(moduleActive = true).copy(
            display = DisplayRefreshState(
                availableModes = listOf(DisplayModeOption(id = 1, width = 1080, height = 2340, rateHz = 120f)),
                selected = "120",
            ),
            samsung = SamsungControlsState(isSamsung = true, lowHeatMode = 0, enhancedProcessing = 1, cpuResponsiveness = 0),
            thermalBypass = ThermalBypassState(
                active = true,
                cpuTmuBypass = true,
                gpuTmuBypass = true,
                directLimitRelease = true,
                watchdogEnabled = true,
                watchdogBatMaxC = 48,
                watchdogSocMaxC = 105,
                chargingLrpGuard = true,
                chargingGuardBatMaxC = 45,
            ),
        )
        val captured = PerfPresets.captureCurrentValues(state)
        assertEquals("120", captured["display.refreshRate"])
        assertEquals("false", captured["samsung.lightProfile"])
        assertEquals("HIGH", captured["samsung.processing"])
        assertEquals("true", captured["sdhms.enabled"])
        assertEquals("6", captured["sdhms.thermalDeltaC"])
        assertEquals("true", captured["thermalBypass.active"])
        assertEquals("48", captured["thermalBypass.batLimitC"])
        assertEquals("45", captured["thermalBypass.chargingMaxC"])
        val custom = PerfPreset("custom:all", "Full Custom", "All toggles", captured)
        assertTrue(PerfPresets.matchesState(custom, state))
    }

    @Test
    fun roundTripsCustomPresetsJson() {
        val custom = listOf(
            PerfPreset("custom:1", "Daily 2016", "Cool daily", mapOf("policy4.max" to "2016", "policy4.governor" to "energy_step")),
        )
        val raw = PerfPresets.serializePresetsJson(custom)
        val parsed = PerfPresets.parsePresetsJson(raw)
        assertEquals(custom, parsed)
    }

    @Test
    fun reviewListsOnlyChangesAndFoldsRelatedValues() {
        val state = exynosState(moduleActive = true)
        val preset = PerfPreset(
            id = "custom:review", name = "Review", summary = "",
            values = linkedMapOf(
                "policy0.governor" to "energy_aware", "policy0.max" to "1824",
                "policy4.governor" to "energy_aware", "policy4.max" to "2016",
                "policy7.governor" to "energy_aware", "policy7.max" to "2515",
                "gpu.governor" to "sgpu_governor", "gpu.min" to "500", "gpu.max" to "999",
                "thermalBypass.active" to "true", "thermalBypass.batLimitC" to "48", "thermalBypass.socLimitC" to "105",
            ),
        )
        val diff = PresetDiff.of(preset, state)
        assertEquals(listOf("policy0.max", "policy7.max", "cpu.governor", "gpu.range", "thermalBypass"), diff.changes.map { it.id })
        assertTrue(diff.unchanged.map { it.id }.containsAll(listOf("policy4.max", "gpu.governor")))
        val gpu = diff.changes.first { it.id == "gpu.range" }
        assertEquals(listOf("500", "903"), gpu.current)
        assertEquals(listOf("500", "999"), gpu.target)
        assertTrue(diff.thermalWarning)
        assertEquals("48", diff.changes.last().targetOf("thermalBypass.batLimitC"))
    }

    @Test
    fun presetsThatWantHighOrMaximumAlsoTurnOnTheSupportSwitch() {
        val base = exynosState(moduleActive = true)
        val ui = base.copy(
            samsung = SamsungControlsState(isSamsung = true, enhancedProcessing = 0, cpuResponsiveness = 0),
            sdhms = base.sdhms.copy(hookActive = true),
        )
        val asks = PerfPresets.builtInPresets(ui).filter { PerfPresets.PROCESSING_SUPPORT in PerfPresets.withProcessingSupport(it, ui).values }
        assertEquals(
            listOf("daily-heavy", "gaming-sustained", "gaming-high-fps", "maximum"),
            asks.map { it.id.removePrefix("builtin:exynos2200-") },
        )
        val heavy = asks.first()
        assertEquals(listOf("true"), PresetDiff.of(heavy, ui).changes.first { it.id == PerfPresets.PROCESSING_SUPPORT }.target)
        // No switch needed: already works, in firmware, or no hook to provide it.
        val on = ui.copy(samsung = ui.samsung.copy(processingSupportRequested = true, processingSupportApplied = true))
        assertTrue(PresetDiff.of(heavy, on).changes.none { it.id == PerfPresets.PROCESSING_SUPPORT })
        listOf(
            ui.copy(samsung = ui.samsung.copy(processingInFirmware = true)),
            ui.copy(sdhms = ui.sdhms.copy(hookActive = false)),
        ).forEach { assertEquals(heavy, PerfPresets.withProcessingSupport(heavy, it)) }
        // A saved preset never stores the switch, so an old one cannot turn it off.
        assertTrue(PerfPresets.PROCESSING_SUPPORT !in PerfPresets.captureCurrentValues(ui))
    }

    @Test
    fun matchingPresetHasNothingToApplyAndDirectRootSkipsPriority() {
        val state = exynosState(moduleActive = true)
        val same = PerfPreset("custom:same", "Same", "", PerfPresets.captureCurrentValues(state))
        assertTrue(PresetDiff.of(same, state).changes.isEmpty())
        assertTrue(PerfPresets.matchesState(same, state))

        val direct = exynosState(moduleActive = false)
        val heavy = PerfPresets.builtInPresets(direct).first { it.id == "builtin:exynos2200-daily-heavy" }
        val rows = PresetDiff.of(heavy, direct)
        assertTrue((rows.changes + rows.unchanged).none { it.id.endsWith("Priority") || it.id == "littleHeadroom" })
        assertTrue(rows.changes.none { it.warning })
    }
}
