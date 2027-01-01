package com.mekki.exynos2200.perf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PowerTelemetryTest {
    private val bootUuid = "11111111-2222-3333-4444-555555555555"

    @Test
    fun parsesLiveExynos2200FrameAndMatchesAvminfoFormatting() {
        val raw = """
            EXYNOS_POWER_V1
            boot|$bootUuid
            meta|stream|11693
            BATT|samsung=1|level=90|temp_dc=428|status=Discharging|speed=Disch|kind=live|volt_uv=4163000|curr_ua=-773437|power_uw=-3219818|siop=100
            RAIL|little|502415|hw|vdd_cpucl0_lit
            RAIL|mid_prime|282650|hw|vdd_cpucl1_big_mid
            RAIL|gpu|150277|hw|vdd_g3d
            RAIL|mem|347802|hw|vdd_mem
            RAIL|mif_sram|166808|hw|vdd_mif_sram
            RAIL|soc|1449952|hw|pmic_sum
            REG|vdd_cpucl1_big_mid_uv|637500
            end|$bootUuid
            EXYNOS_POWER_END
        """.trimIndent()

        val snap = PowerProbeParser.parse(raw)
        assertNotNull(snap)
        assertEquals(bootUuid, snap.bootId)
        assertEquals("stream", snap.mode)
        assertEquals(11693L, snap.elapsedUs)

        val batt = assertNotNull(snap.battery)
        assertEquals(90, batt.level)
        assertEquals(428, batt.tempDeciC)
        assertEquals("Discharging", batt.status)
        assertEquals("Disch", batt.speed)
        assertEquals(BatteryPowerKind.LIVE, batt.powerKind)
        assertEquals("-3.2W", batt.formattedPower())
        assertEquals("4.16V", batt.formattedVoltage())
        assertEquals("-773mA", batt.formattedCurrent())
        assertNull(batt.formattedEta())
        assertEquals(BatteryPowerTone.NORMAL, batt.powerTone())

        val rails = assertNotNull(snap.rails)
        assertEquals(502415L, rails.littleUw)
        assertEquals(282650L, rails.midPrimeUw)
        assertEquals(785065L, rails.cpuTotalUw)
        assertEquals(150277L, rails.gpuUw)
        assertEquals(514610L, rails.memTotalUw)
        assertEquals(1449952L, rails.socUw)
        assertEquals(637500L, rails.midPrimeVoltageUv)

        assertEquals("0.50 W", snap.clusterPower["policy0"]?.formatted())
        assertEquals(PowerMeasureKind.HARDWARE, snap.clusterPower["policy0"]?.kind)
        assertEquals("0.15 W", snap.gpuPower?.formatted())
        assertEquals(PowerMeasureKind.HARDWARE, snap.gpuPower?.kind)
    }

    @Test
    fun matchesAvminfoChargingTonesAndWeakUsbDrainWarning() {
        val superFast = BatteryPowerSample(
            isSamsung = true, level = 42, status = "Charging", speed = "Super Fast",
            voltageUv = 4_180_000L, currentUa = 5_120_000L, powerUw = 21_401_600L,
            siopLevel = 70, timeToFullSeconds = 3703,
        )
        assertEquals("+21.4W", superFast.formattedPower())
        assertEquals("4.18V", superFast.formattedVoltage())
        assertEquals("+5120mA", superFast.formattedCurrent())
        assertEquals("~1h02m", superFast.formattedEta())
        assertEquals(BatteryPowerTone.ACCENT, superFast.powerTone())

        val weakUsbDrain = BatteryPowerSample(
            isSamsung = true, level = 18, status = "Charging", speed = "Slow",
            voltageUv = 3_715_000L, currentUa = -1_296_000L, powerUw = -4_814_640L,
        )
        assertEquals("-4.8W", weakUsbDrain.formattedPower())
        assertEquals(BatteryPowerTone.DANGER, weakUsbDrain.levelTone())
        assertEquals(BatteryPowerTone.WARNING, weakUsbDrain.speedTone())
        assertEquals(BatteryPowerTone.DANGER, weakUsbDrain.powerTone())

        val heavyDischarge = BatteryPowerSample(
            status = "Discharging", speed = "Disch", powerUw = -8_500_000L,
        )
        assertEquals("-8.5W", heavyDischarge.formattedPower())
        assertEquals(BatteryPowerTone.DANGER, heavyDischarge.powerTone())

        val warmDischarge = BatteryPowerSample(
            status = "Discharging", speed = "Disch", powerUw = -5_000_000L,
        )
        assertEquals(BatteryPowerTone.WARNING, warmDischarge.powerTone())

        val nearZero = BatteryPowerSample(
            status = "Not charging", speed = "Hold", powerUw = -20_000L,
        )
        assertEquals("0.0W", nearZero.formattedPower())
        assertEquals(BatteryPowerTone.ACCENT, nearZero.powerTone())

        val negotiated = BatteryPowerSample(
            status = "Charging", speed = "Super Fast", maxPowerUw = 27_000_000L,
            powerKind = BatteryPowerKind.NEGOTIATED,
        )
        assertEquals("≤27W", negotiated.formattedPower())
    }

    @Test
    fun rejectsMalformedOrMismatchedBootFrames() {
        assertNull(PowerProbeParser.parse(""))
        assertNull(
            PowerProbeParser.parse(
                """
                EXYNOS_POWER_V1
                boot|$bootUuid
                BATT|samsung=1|power_uw=-1000000
                end|00000000-0000-0000-0000-000000000000
                EXYNOS_POWER_END
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun emsSharedRailAttributionConservesExactHardwarePower() {
        val energyTable = """
            [Energy Table: cpu4]
            cap= 163 dyn-power=88
            cap= 546 dyn-power=614
            cap= 715 dyn-power=1319

            [Energy Table: cpu7]
            cap= 210 dyn-power=127
            cap= 841 dyn-power=1162
            cap=1024 dyn-power=2009
        """.trimIndent()
        val staticTable = """
            [cpu4]
                    30℃ 50℃ 70℃
             600mV   30  32  49
             950mV   63  66 101

            [cpu7]
                    30℃ 50℃ 70℃
             600mV   86  92 144
             950mV  175 191 297
        """.trimIndent()
        val ems = assertNotNull(ClusterPowerAttribution.parseEmsTables(energyTable, staticTable))
        val clusters = listOf(
            PerfCluster(
                id = "policy0", cores = "0 1 2 3", governor = "energy_step", governors = listOf("energy_step"),
                currentKhz = 1_536_000L, minKhz = 400_000L, maxKhz = 1_824_000L, effectiveMaxKhz = 1_824_000L,
                requestedMaxKhz = null, frequenciesKhz = listOf(400_000L, 1_536_000L, 1_824_000L),
            ),
            PerfCluster(
                id = "policy4", cores = "4 5 6", governor = "energy_step", governors = listOf("energy_step"),
                currentKhz = 2_515_000L, minKhz = 576_000L, maxKhz = 2_515_000L, effectiveMaxKhz = 2_515_000L,
                requestedMaxKhz = null, frequenciesKhz = listOf(576_000L, 1_920_000L, 2_515_000L),
            ),
            PerfCluster(
                id = "policy7", cores = "7", governor = "energy_step", governors = listOf("energy_step"),
                currentKhz = 576_000L, minKhz = 576_000L, maxKhz = 2_803_000L, effectiveMaxKhz = 2_803_000L,
                requestedMaxKhz = null, frequenciesKhz = listOf(576_000L, 2_304_000L, 2_803_000L),
            ),
        )
        val thermal = HardwareThermalSnapshot(
            boot = bootUuid,
            temperatures = listOf(
                HardwareTemperature("CPU", "MID", 57_000L),
                HardwareTemperature("CPU", "BIG", 55_000L),
            ),
            thermalStatus = 0,
        )

        // Empirical calibration MID_3T_A: 3 Mid cores saturated @ 2515 MHz, Prime idle @ 576 MHz
        val baseMid = PowerTelemetrySnapshot(
            bootId = bootUuid,
            mode = "stream",
            elapsedUs = 12_000L,
            rails = SocPowerRails(
                littleUw = 538_230L,
                midPrimeUw = 2_179_466L,
                gpuUw = 60_270L,
                midPrimeVoltageUv = 968_750L,
            ),
        )
        val midLoaded = ClusterPowerAttribution.attribute(
            snapshot = baseMid,
            clusters = clusters,
            clusterCurrentKhz = mapOf("policy0" to 1_536_000L, "policy4" to 2_515_000L, "policy7" to 576_000L),
            coreUsage = mapOf(4 to 100.0, 5 to 100.0, 6 to 100.0, 7 to 1.0),
            coreOnline = mapOf(4 to true, 5 to true, 6 to true, 7 to true),
            thermal = thermal,
            ems = ems,
        )
        val lit = assertNotNull(midLoaded.clusterPower["policy0"])
        val mid = assertNotNull(midLoaded.clusterPower["policy4"])
        val prime = assertNotNull(midLoaded.clusterPower["policy7"])
        assertEquals(PowerMeasureKind.HARDWARE, lit.kind)
        assertEquals(PowerMeasureKind.SHARED_RAIL_ESTIMATE, mid.kind)
        assertEquals(PowerMeasureKind.SHARED_RAIL_ESTIMATE, prime.kind)
        assertEquals(2_179_466L, mid.microWatts + prime.microWatts)
        assertTrue(mid.microWatts > 1_850_000L, "Mid 3T should take >85% of shared rail, got ${mid.microWatts}")
        assertTrue(prime.microWatts in 50_000L..320_000L, "Idle Prime on high shared buck keeps static leakage, got ${prime.microWatts}")
        assertTrue(mid.formatted().startsWith("~"))
        assertTrue(!lit.formatted().startsWith("~"))

        // Empirical calibration PRIME_1T_A: Prime saturated @ 2803 MHz, Mid idle @ 576 MHz
        val basePrime = baseMid.copy(
            rails = baseMid.rails!!.copy(midPrimeUw = 1_405_974L, midPrimeVoltageUv = 968_750L),
        )
        val primeLoaded = ClusterPowerAttribution.attribute(
            snapshot = basePrime,
            clusters = clusters,
            clusterCurrentKhz = mapOf("policy0" to 1_728_000L, "policy4" to 576_000L, "policy7" to 2_803_000L),
            coreUsage = mapOf(4 to 1.0, 5 to 0.0, 6 to 0.0, 7 to 100.0),
            coreOnline = mapOf(4 to true, 5 to true, 6 to true, 7 to true),
            thermal = thermal,
            ems = ems,
        )
        val midIdle = assertNotNull(primeLoaded.clusterPower["policy4"])
        val primeHot = assertNotNull(primeLoaded.clusterPower["policy7"])
        assertEquals(1_405_974L, midIdle.microWatts + primeHot.microWatts)
        assertTrue(primeHot.microWatts > 1_100_000L, "Prime 1T should dominate shared rail, got ${primeHot.microWatts}")

        // Without per-core usage delta yet, never fabricate a blind Mid/Prime split!
        val noDelta = ClusterPowerAttribution.attribute(
            snapshot = baseMid,
            clusters = clusters,
            clusterCurrentKhz = emptyMap(),
            coreUsage = emptyMap(),
            coreOnline = emptyMap(),
            thermal = thermal,
            ems = ems,
        )
        assertNotNull(noDelta.clusterPower["policy0"])
        assertNull(noDelta.clusterPower["policy4"])
        assertNull(noDelta.clusterPower["policy7"])
    }

    @Test
    fun parsesExtendedTelemetrySectionsAndThermalConvenienceGetters() {
        val raw = """
            EXYNOS_POWER_V1
            boot|$bootUuid
            meta|stream|3210
            BATT|samsung=1|level=84|temp_dc=355|status=Discharging|speed=Disch|kind=live|volt_uv=4100000|curr_ua=-500000|power_uw=-2050000
            CLK|policy0|1824000
            CLK|policy4|2515000
            CLK|policy7|2803000
            GPU|cur_mhz=810|busy=64
            TEMP|CPU|LITTLE|41200
            TEMP|CPU|BIG|58400
            TEMP|GPU|G3D|49500
            TEMP|BATTERY|battery|36200
            TEMP|SKIN|quiet_therm|34800
            TEMP|CPU|bogus_hot|199000
            CPU|total=375|cores=0:500,1:250,7:995
            end|$bootUuid
            EXYNOS_POWER_END
        """.trimIndent()

        val snap = assertNotNull(PowerProbeParser.parse(raw))
        assertEquals(mapOf("policy0" to 1_824_000, "policy4" to 2_515_000, "policy7" to 2_803_000), snap.clusterClocksKhz)
        assertEquals(810, snap.gpuClockMhz)
        assertEquals(64, snap.gpuBusyPercent)
        assertEquals(5, snap.thermalZones.size)
        assertEquals(58.4f, snap.maxCpuTempC)
        assertEquals(49.5f, snap.maxGpuTempC)
        assertEquals(36.2f, snap.batteryTempC)
        assertEquals(34.8f, snap.skinTempC)
        assertEquals(37.5f, snap.cpuTotalBusyPercent)
        assertEquals(mapOf(0 to 50.0f, 1 to 25.0f, 7 to 99.5f), snap.coreBusyPercent)

        // Skin priority: calibrated SKIN / VIRTUAL-SKIN > shell_* > quiet-therm > xo-therm
        val multiSkin = snap.copy(
            thermalZones = listOf(
                ThermalZoneReading(ThermalZoneKind.SKIN, "xo-therm", 41_200),
                ThermalZoneReading(ThermalZoneKind.SKIN, "quiet-therm", 37_500),
                ThermalZoneReading(ThermalZoneKind.SKIN, "shell_back", 35_400),
            ),
        )
        assertEquals(35.4f, multiSkin.skinTempC)
        val withPrimarySkin = multiSkin.copy(
            thermalZones = multiSkin.thermalZones + ThermalZoneReading(ThermalZoneKind.SKIN, "VIRTUAL-SKIN", 34.1f.let { (it * 1000).toInt() }),
        )
        assertEquals(34.1f, withPrimarySkin.skinTempC)

        // First tick with -1 / empty cores and partial GPU reading does not fabricate zeroes
        val firstTick = assertNotNull(
            PowerProbeParser.parse(
                """
                EXYNOS_POWER_V1
                boot|$bootUuid
                meta|stream|900
                BATT|samsung=1|temp_dc=370
                GPU|cur_mhz=555|busy=-1
                CPU|total=-1|cores=
                end|$bootUuid
                EXYNOS_POWER_END
                """.trimIndent(),
            ),
        )
        assertEquals(555, firstTick.gpuClockMhz)
        assertNull(firstTick.gpuBusyPercent)
        assertNull(firstTick.cpuTotalBusyPercent)
        assertTrue(firstTick.coreBusyPercent.isEmpty())
        assertEquals(37.0f, firstTick.batteryTempC)
        assertNull(firstTick.maxCpuTempC)
        assertNull(firstTick.maxGpuTempC)
        assertNull(firstTick.skinTempC)
    }

    @Test
    fun sectionBitmaskAndSharedPowerTelemetryFreshnessWork() {
        assertEquals(0x03, PowerProbeSection.toMask(PowerProbeSection.POWER_ONLY))
        assertEquals(0x3f, PowerProbeSection.toMask(PowerProbeSection.OVERLAY_SECTIONS))
        assertEquals(0x7f, PowerProbeSection.toMask(PowerProbeSection.ALL))
        assertEquals(0x14, PowerProbeSection.toMask(setOf(PowerProbeSection.CPU_CLOCKS, PowerProbeSection.THERMALS)))

        SharedPowerTelemetry.resetForTests()
        try {
            var nowMs = 10_000L
            SharedPowerTelemetry.setClockForTests { nowMs }
            assertNull(SharedPowerTelemetry.latest.value)
            assertNull(SharedPowerTelemetry.latestFresh())
            assertEquals(false, SharedPowerTelemetry.isServiceActive.value)

            SharedPowerTelemetry.setServiceActive(true)
            assertEquals(true, SharedPowerTelemetry.isServiceActive.value)

            val snap = PowerTelemetrySnapshot(
                bootId = bootUuid,
                mode = "stream",
                elapsedUs = 1_200L,
                battery = BatteryPowerSample(level = 75, powerUw = -2_000_000L),
            )
            SharedPowerTelemetry.publish(snap, fromService = true)
            assertEquals(snap, SharedPowerTelemetry.latest.value)
            assertEquals(snap, SharedPowerTelemetry.latestFresh(maxAgeMs = 2_500L))

            nowMs += 2_500L
            assertEquals(snap, SharedPowerTelemetry.latestFresh(maxAgeMs = 2_500L))

            nowMs += 1L
            assertNull(SharedPowerTelemetry.latestFresh(maxAgeMs = 2_500L))
            assertEquals(snap, SharedPowerTelemetry.latest.value)
        } finally {
            SharedPowerTelemetry.resetForTests()
        }
    }
}
