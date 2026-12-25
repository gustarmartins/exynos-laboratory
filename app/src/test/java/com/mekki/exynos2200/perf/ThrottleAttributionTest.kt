package com.mekki.exynos2200.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ThrottleAttributionTest {

    @Test
    fun idleLowClockWithoutCapIsNotThrottled() {
        val raw = """
            FQOS|policy7|0: 2800000: Active(init_freq_qos:101)
            CDEV|thermal-dev-0|1
            CDEV|thermal-isp-0|1
            UFC_MAX=-1
            UFC_LIT=-1
        """.trimIndent()
        val signals = ThrottleAttribution.parseSignals(raw)
        assertTrue(ThrottleAttribution.activeCpuGpuTmuCdevs(signals).isEmpty())
        val limiter = ThrottleAttribution.classifyClusterLimiter(
            policyId = "policy7",
            hwMaxKhz = 2_800_000L,
            userTargetMaxKhz = 2_800_000L,
            effectiveMaxKhz = 2_800_000L,
            signals = signals,
        )
        assertNull(limiter)
    }

    @Test
    fun snapdragonSharedLimitIsNamedForEveryCluster() {
        // S23 Ultra with a leftover 2726 MHz HyPer request.
        val capped = ThrottleAttribution.parseSignals("UFC_MAX=2726400\nUFC_SHARED=1")
        fun limiter(policy: String, hw: Long, now: Long, s: ThrottleSignals) =
            ThrottleAttribution.classifyClusterLimiter(policy, hw, hw, now, s)
        for ((policy, hw, now) in listOf(
            Triple("policy0", 2_016_000L, 1_900_800L), Triple("policy3", 2_803_200L, 2_457_600L), Triple("policy7", 3_360_000L, 2_726_400L),
        )) {
            val found = limiter(policy, hw, now, capped)!!
            assertEquals("UFCC / HyPer", found.agent)
            assertEquals(now, found.limitKhz)
        }
        val free = ThrottleAttribution.parseSignals("UFC_MAX=-1\nUFC_SHARED=1")
        assertNull(limiter("policy7", 3_360_000L, 3_360_000L, free))
        assertEquals("Kernel / Thermal Cap", limiter("policy7", 3_360_000L, 2_956_800L, free)!!.agent)
        val hot = ThrottleAttribution.parseSignals("CDEV|cpufreq-cpu3|2\nUFC_MAX=-1\nUFC_SHARED=1")
        assertEquals("Kernel TMU", limiter("policy3", 2_803_200L, 2_592_000L, hot)!!.agent)
    }

    @Test
    fun stockLittleHoldIsNeutralInfoHold() {
        val raw = """
            FQOS|policy0|1: 1728000: Active(ufc_init_freq_qos:1461)
            UFC_MAX=-1
            UFC_LIT=-1
        """.trimIndent()
        val signals = ThrottleAttribution.parseSignals(raw)
        val limiter = ThrottleAttribution.classifyClusterLimiter(
            policyId = "policy0",
            hwMaxKhz = 1_824_000L,
            userTargetMaxKhz = 1_824_000L,
            effectiveMaxKhz = 1_728_000L,
            signals = signals,
        )
        assertNotNull(limiter)
        assertEquals("UFCC Little Hold", limiter!!.agent)
        assertEquals(ThrottleSeverity.INFO_HOLD, limiter.severity)
        assertEquals(1_728_000L, limiter.limitKhz)
    }

    @Test
    fun realTmuAndAfmAndUfccAreThrottled() {
        val raw = """
            FQOS|policy7|2: 1920000: Active(__cpufreq_cooling_register:420)
            FQOS|policy4|3: 2112000: Active(init_afm_domain:215)
            CDEV|thermal-cpufreq-2|3
            CDEV|thermal-dev-0|1
            UFC_MAX=2112000
        """.trimIndent()
        val signals = ThrottleAttribution.parseSignals(raw)
        assertEquals(listOf("thermal-cpufreq-2"), ThrottleAttribution.activeCpuGpuTmuCdevs(signals))

        val prime = ThrottleAttribution.classifyClusterLimiter(
            policyId = "policy7",
            hwMaxKhz = 2_800_000L,
            userTargetMaxKhz = 2_800_000L,
            effectiveMaxKhz = 1_920_000L,
            signals = signals,
        )
        assertNotNull(prime)
        assertEquals("Kernel TMU", prime!!.agent)
        assertEquals(ThrottleSeverity.THROTTLED, prime.severity)

        val mid = ThrottleAttribution.classifyClusterLimiter(
            policyId = "policy4",
            hwMaxKhz = 2_520_000L,
            userTargetMaxKhz = 2_520_000L,
            effectiveMaxKhz = 2_112_000L,
            signals = signals,
        )
        assertNotNull(mid)
        assertEquals("AFM / OCP", mid!!.agent)
        assertEquals(ThrottleSeverity.THROTTLED, mid.severity)
    }

    @Test
    fun gpuSiopVsIdleClockClassification() {
        val gpu = PerfGpuControl(
            kind = "sgpu",
            path = "/sys/kernel/gpu",
            hzMultiplier = 1000L,
            governor = "interactive",
            governors = listOf("interactive", "static"),
            current = 202_000L,
            min = 202_000L,
            max = 1_306_000L,
            frequencies = listOf(202_000L, 800_000L, 1_306_000L),
        )
        val idleSignals = ThrottleAttribution.parseSignals(
            """
            GPU_DEVFREQ_MAX=1306000
            GPU_SIOP=1306000
            GPU_PMQOS=2147483647
            """.trimIndent(),
        )
        val (effIdle, limIdle) = ThrottleAttribution.classifyGpuLimiter(gpu, 1_306_000L, 1_306_000L, idleSignals)
        assertEquals(1_306_000L, effIdle)
        assertNull(limIdle)

        val siopSignals = ThrottleAttribution.parseSignals(
            """
            GPU_DEVFREQ_MAX=800000
            GPU_SIOP=800000
            GPU_PMQOS=2147483647
            """.trimIndent(),
        )
        val (effSiop, limSiop) = ThrottleAttribution.classifyGpuLimiter(gpu, 1_306_000L, 1_306_000L, siopSignals)
        assertEquals(800_000L, effSiop)
        assertNotNull(limSiop)
        assertEquals("SGPU SIOP", limSiop!!.agent)
        assertEquals(ThrottleSeverity.THROTTLED, limSiop.severity)
    }

    @Test
    fun secPmHolderLabelsAsSamsungPowerMgrSmpl() {
        val raw = """
            FQOS|policy7|2: 2016000: Active(__sec_pm_cpufreq_register:512)
        """.trimIndent()
        val signals = ThrottleAttribution.parseSignals(raw)
        val prime = ThrottleAttribution.classifyClusterLimiter(
            policyId = "policy7",
            hwMaxKhz = 2_800_000L,
            userTargetMaxKhz = 2_800_000L,
            effectiveMaxKhz = 2_016_000L,
            signals = signals,
        )
        assertNotNull(prime)
        assertEquals("Samsung Power Mgr / SMPL", prime!!.agent)
        assertEquals(ThrottleSeverity.THROTTLED, prime.severity)
    }

    @Test
    fun parsesCleanAndLrpThrottledChargingTelemetry() {
        val cleanRaw = """
            CHG|ac=1|usb=0|pd=0|wls=0|type=Fast|siop=100|cnow=2639|temp=383|lrp=374|btt=32767 32767 32767 32767 32767 32767 0
            CHGVOTER|ICL: VOTER_CABLE:			en=1 v=3000 p=0
            CHGVOTER|ICL: voter=VOTER_CABLE type=Min v=3000
            CHGVOTER|FCC: VOTER_CABLE:			en=1 v=3240 p=0
            CHGVOTER|FCC: voter=VOTER_CABLE type=Min v=3240
        """.trimIndent()
        val clean = ChargingTelemetryParser.parse(cleanRaw)
        assertNotNull(clean)
        assertTrue(clean!!.online)
        assertEquals("Fast", clean.chargeType)
        assertEquals(3000, clean.iclMa)
        assertEquals(3240, clean.fccMa)
        assertEquals(100, clean.siopLevel)
        assertEquals(2639, clean.currentNowMa)
        assertEquals(38.3f, clean.batteryTempC!!, 0.01f)
        assertEquals(37.4f, clean.lrpTempC!!, 0.01f)
        assertEquals(0, clean.lrpTest)
        assertTrue(!clean.lrpVoterActive)
        assertEquals(listOf("VOTER_CABLE"), clean.activeVoters)

        val throttledRaw = """
            CHG|ac=1|usb=0|pd=0|wls=0|type=Fast|siop=70|cnow=-450000|temp=402|lrp=350|btt=32767 32767 32767 32767 32767 32767 350
            CHGVOTER|ICL: VOTER_LRP_TEMP:			en=1 v=1700 p=0
            CHGVOTER|ICL: voter=VOTER_LRP_TEMP type=Min v=1700
            CHGVOTER|FCC: VOTER_SIOP:			en=1 v=2400 p=0
            CHGVOTER|FCC: voter=VOTER_SIOP type=Min v=2400
        """.trimIndent()
        val throttled = ChargingTelemetryParser.parse(throttledRaw)
        assertNotNull(throttled)
        assertEquals(1700, throttled!!.iclMa)
        assertEquals(2400, throttled.fccMa)
        assertEquals(70, throttled.siopLevel)
        assertEquals(-450, throttled.currentNowMa)
        assertEquals(350, throttled.lrpTest)
        assertTrue(throttled.lrpVoterActive)
        assertEquals(listOf("VOTER_LRP_TEMP", "VOTER_SIOP"), throttled.activeVoters)
    }
}
