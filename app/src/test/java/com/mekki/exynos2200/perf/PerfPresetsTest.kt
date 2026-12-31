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
                currentKhz = 1500000L, minKhz = 576000L, maxKhz = 2515000L, effectiveMaxKhz = 1920000L,
                requestedMaxKhz = 1920000L,
                frequenciesKhz = listOf(576000L, 1440000L, 1632000L, 1728000L, 1824000L, 1920000L, 2016000L, 2112000L, 2208000L, 2515000L),
            )
            val c7 = PerfCluster(
                id = "policy7", cores = "7", governor = "energy_step",
                governors = listOf("energy_step", "energy_aware", "schedutil"),
                currentKhz = 1800000L, minKhz = 576000L, maxKhz = 2803000L, effectiveMaxKhz = 2112000L,
                requestedMaxKhz = 2112000L,
                frequenciesKhz = listOf(576000L, 1728000L, 1824000L, 1920000L, 2016000L, 2112000L, 2208000L, 2304000L, 2400000L, 2515000L, 2707000L, 2803000L),
            )
            val gpu = PerfGpuControl(
                kind = "sgpu", path = "/sys/class/devfreq/16e00000.sgpu", hzMultiplier = 1000L,
                governor = "sgpu_governor", governors = listOf("sgpu_governor"),
                current = 500000L, min = 500000L, max = 1095000L,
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
    fun producesSimplifiedFourExynos2200PresetsWithoutGenericDuplicates() {
        val noMod = PerfPresets.builtInPresets(exynosState(moduleActive = false))
        val withMod = PerfPresets.builtInPresets(exynosState(moduleActive = true))
        val expectedIds = listOf(
            "builtin:exynos2200-light",
            "builtin:exynos2200-daily",
            "builtin:exynos2200-gaming-sustained",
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
        assertEquals("1728", lightPreset.values["policy4.max"])
        assertEquals("1728", lightPreset.values["policy7.max"])
        assertEquals("500", lightPreset.values["gpu.min"])

        val dailyPreset = withMod.first { it.id == "builtin:exynos2200-daily" }
        assertEquals("energy_step", dailyPreset.values["policy0.governor"])
        assertEquals("1728", dailyPreset.values["policy0.max"])
        assertEquals("1920", dailyPreset.values["policy4.max"])
        assertEquals("1920", dailyPreset.values["policy7.max"])
        assertEquals("500", dailyPreset.values["gpu.min"])
        assertEquals("903", dailyPreset.values["gpu.max"])
        assertEquals("true", dailyPreset.values["littleHeadroom.enabled"])
        assertEquals("2707", dailyPreset.values["cpuPriority.maximum"])
        assertEquals("903", dailyPreset.values["gpuPriority.maximum"])

        val gamingPreset = withMod.first { it.id == "builtin:exynos2200-gaming-sustained" }
        assertEquals("energy_step", gamingPreset.values["policy0.governor"])
        assertEquals("1728", gamingPreset.values["policy0.max"])
        assertEquals("1920", gamingPreset.values["policy4.max"])
        assertEquals("2112", gamingPreset.values["policy7.max"])
        assertEquals("1095", gamingPreset.values["gpu.max"])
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
        assertEquals(listOf("policy0.max", "policy4.max", "policy7.max", "cpu.governor", "gpu.range", "thermalBypass"), diff.changes.map { it.id })
        assertTrue(diff.unchanged.map { it.id }.contains("gpu.governor"))
        val gpu = diff.changes.first { it.id == "gpu.range" }
        assertEquals(listOf("500", "1095"), gpu.current)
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
            listOf("gaming-sustained", "maximum"),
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
        val gaming = PerfPresets.builtInPresets(direct).first { it.id == "builtin:exynos2200-gaming-sustained" }
        val rows = PresetDiff.of(gaming, direct)
        assertTrue((rows.changes + rows.unchanged).none { it.id.endsWith("Priority") || it.id == "littleHeadroom" })
        assertTrue(rows.changes.none { it.warning })
    }

    @Test
    fun producesAllSixOneUiSnapdragonPresetsForS23UltraAndS25UltraTopologies() {
        // S23 Ultra (SM-S918B / Snapdragon 8 Gen 2: 3 Silver + 4 Gold + 1 Prime, Adreno 740 KGSL)
        val s23uState = ExynosPerfUiState(
            module = ModuleStatus(installed = true, enabled = true),
            samsung = SamsungControlsState(isSamsung = true),
            clusters = listOf(
                PerfCluster(
                    id = "policy0", cores = "0 1 2", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 1555200L, minKhz = 307200L,
                    maxKhz = 2016000L, effectiveMaxKhz = 2016000L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(307200L, 1228800L, 1459200L, 1555200L, 1670400L, 1785600L, 1900800L, 2016000L),
                    cflmWaltGuarded = true,
                ),
                PerfCluster(
                    id = "policy3", cores = "3 4 5 6", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 1785600L, minKhz = 499200L,
                    maxKhz = 2803200L, effectiveMaxKhz = 2803200L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(499200L, 1536000L, 1651200L, 1785600L, 1920000L, 2054400L, 2188800L, 2457600L, 2803200L),
                    cflmWaltGuarded = true,
                ),
                PerfCluster(
                    id = "policy7", cores = "7", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 1843200L, minKhz = 595200L,
                    maxKhz = 3360000L, effectiveMaxKhz = 3360000L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(595200L, 1593600L, 1843200L, 2227200L, 2592000L, 2841600L, 2956800L, 3360000L),
                    cflmWaltGuarded = true,
                ),
            ),
            gpu = PerfGpuControl(
                kind = "kgsl", path = "/sys/class/kgsl/kgsl-3d0/devfreq", hzMultiplier = 1L,
                governor = "msm-adreno-tz", governors = listOf("msm-adreno-tz", "performance"),
                current = 475_000_000L, min = 124_800_000L, max = 719_000_000L,
                frequencies = listOf(
                    124_800_000L, 220_000_000L, 295_000_000L, 348_000_000L,
                    401_000_000L, 475_000_000L, 550_000_000L, 615_000_000L, 680_000_000L, 719_000_000L,
                ),
            ),
            priorities = mapOf(
                PriorityResource.CPU_UFC to PriorityLaneState(
                    resource = PriorityResource.CPU_UFC,
                    supported = true,
                    ceilingsKhz = listOf(1843200, 2227200, 2592000, 2841600, 2956800, 3360000),
                ),
                PriorityResource.GPU to PriorityLaneState(
                    resource = PriorityResource.GPU,
                    supported = true,
                    ceilingsKhz = listOf(401000, 475000, 550000, 615000, 680000, 719000),
                ),
                PriorityResource.LITTLE_HEADROOM to PriorityLaneState(
                    resource = PriorityResource.LITTLE_HEADROOM,
                    supported = false,
                ),
            ),
        )

        val s23uPresets = PerfPresets.builtInPresets(s23uState)
        assertEquals(
            listOf(
                "builtin:snapdragon-light",
                "builtin:snapdragon-daily",
                "builtin:snapdragon-daily-heavy",
                "builtin:snapdragon-gaming-sustained",
                "builtin:snapdragon-gaming-high-fps",
                "builtin:snapdragon-maximum",
            ),
            s23uPresets.map { it.id },
        )

        // All presets preserve WALT and never emit unsupported littleHeadroom on S23U.
        s23uPresets.forEach { preset ->
            assertEquals("walt", preset.values["policy0.governor"])
            assertEquals("walt", preset.values["policy3.governor"])
            assertEquals("walt", preset.values["policy7.governor"])
            assertEquals("msm-adreno-tz", preset.values["gpu.governor"])
            assertEquals("124.8", preset.values["gpu.min"])
            assertTrue("littleHeadroom.enabled" !in preset.values)
        }

        val gamingSustained = s23uPresets.first { it.id == "builtin:snapdragon-gaming-sustained" }
        assertEquals("1555.2", gamingSustained.values["policy0.max"])
        assertEquals("1785.6", gamingSustained.values["policy3.max"])
        assertEquals("1843.2", gamingSustained.values["policy7.max"])
        assertEquals("615", gamingSustained.values["gpu.max"])
        assertEquals("true", gamingSustained.values["cpuPriority.enabled"])
        assertEquals("2841.6", gamingSustained.values["cpuPriority.maximum"])
        assertEquals("true", gamingSustained.values["gpuPriority.enabled"])
        assertEquals("615", gamingSustained.values["gpuPriority.maximum"])
        assertEquals("true", gamingSustained.values["sdhms.enabled"])
        assertEquals("6", gamingSustained.values["sdhms.thermalDeltaC"])

        // S25 Ultra (Snapdragon 8 Elite: 2-cluster 6+2 Oryon, Adreno 830 KGSL)
        val s25uState = s23uState.copy(
            clusters = listOf(
                PerfCluster(
                    id = "policy0", cores = "0 1 2 3 4 5", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 2745600L, minKhz = 748800L,
                    maxKhz = 3532800L, effectiveMaxKhz = 3532800L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(748800L, 2400000L, 2745600L, 2995200L, 3168000L, 3532800L),
                    cflmWaltGuarded = true,
                ),
                PerfCluster(
                    id = "policy6", cores = "6 7", governor = "walt",
                    governors = listOf("walt", "performance"), currentKhz = 2496000L, minKhz = 960000L,
                    maxKhz = 4473600L, effectiveMaxKhz = 4473600L, requestedMaxKhz = null,
                    frequenciesKhz = listOf(960000L, 2496000L, 3033600L, 3475200L, 4012800L, 4473600L),
                    cflmWaltGuarded = true,
                ),
            ),
            gpu = PerfGpuControl(
                kind = "kgsl", path = "/sys/class/kgsl/kgsl-3d0/devfreq", hzMultiplier = 1L,
                governor = "msm-adreno-tz", governors = listOf("msm-adreno-tz"),
                current = 600_000_000L, min = 250_000_000L, max = 1_100_000_000L,
                frequencies = listOf(250_000_000L, 600_000_000L, 730_000_000L, 850_000_000L, 940_000_000L, 1_040_000_000L, 1_100_000_000L),
            ),
            priorities = emptyMap(),
        )
        val s25uPresets = PerfPresets.builtInPresets(s25uState)
        assertEquals(6, s25uPresets.size)
        val s25Daily = s25uPresets.first { it.id == "builtin:snapdragon-daily" }
        assertEquals("2995.2", s25Daily.values["policy0.max"])
        assertEquals("3033.6", s25Daily.values["policy6.max"])
        assertEquals("730", s25Daily.values["gpu.max"])
    }
}
