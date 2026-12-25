package com.mekki.exynos2200.perf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class PerfGovernorGuardTest {
    private val snapdragonCluster = PerfCluster(
        id = "policy0",
        cores = "0 1 2 3",
        governor = "walt",
        governors = listOf("walt", "schedutil", "conservative", "ondemand", "performance", "powersave"),
        currentKhz = 1200000L,
        minKhz = 300000L,
        maxKhz = 2016000L,
        effectiveMaxKhz = 2016000L,
        requestedMaxKhz = null,
        frequenciesKhz = listOf(300000L, 1200000L, 2016000L),
        cflmWaltGuarded = true,
    )

    private val exynosCluster = PerfCluster(
        id = "policy4",
        cores = "4 5 6",
        governor = "energy_aware",
        governors = listOf("energy_step", "energy_aware", "schedutil", "performance", "powersave"),
        currentKhz = 1248000L,
        minKhz = 504000L,
        maxKhz = 2500000L,
        effectiveMaxKhz = 2500000L,
        requestedMaxKhz = null,
        frequenciesKhz = listOf(504000L, 2016000L, 2500000L),
        cflmWaltGuarded = false,
    )

    @Test
    fun blocksUnsafeGovernorsOnCflmWaltKernels() {
        assertTrue(PerfGovernorGuard.isGovernorAllowed("walt", snapdragonCluster))
        assertTrue(PerfGovernorGuard.isGovernorAllowed("performance", snapdragonCluster))
        assertTrue(PerfGovernorGuard.isGovernorAllowed("powersave", snapdragonCluster))
        assertFalse(PerfGovernorGuard.isGovernorAllowed("schedutil", snapdragonCluster))
        assertFalse(PerfGovernorGuard.isGovernorAllowed("conservative", snapdragonCluster))
        assertFalse(PerfGovernorGuard.isGovernorAllowed("ondemand", snapdragonCluster))
        assertEquals(listOf("walt", "performance", "powersave"), PerfGovernorGuard.allowedGovernors(snapdragonCluster))
    }

    @Test
    fun allowsExynosGovernorsAndEmitsAdvisoryHints() {
        assertTrue(PerfGovernorGuard.isGovernorAllowed("energy_step", exynosCluster))
        assertTrue(PerfGovernorGuard.isGovernorAllowed("energy_aware", exynosCluster))
        assertTrue(PerfGovernorGuard.isGovernorAllowed("schedutil", exynosCluster))
        assertNotNull(PerfGovernorGuard.exynosGovernorHint(exynosCluster, "schedutil"))
        assertNull(PerfGovernorGuard.exynosGovernorHint(exynosCluster, "energy_step"))
    }

    @Test
    fun flagsHighExynosGpuMinimum() {
        val sgpu = PerfGpuControl(
            kind = "sgpu",
            path = "/sys/class/devfreq/16e00000.sgpu",
            hzMultiplier = 1000L,
            governor = "sgpu_governor",
            governors = listOf("sgpu_governor"),
            current = 500000L,
            min = 500000L,
            max = 999000L,
            frequencies = listOf(303000L, 500000L, 711000L, 999000L, 1210000L),
        )
        assertNull(PerfGovernorGuard.exynosGpuMinHint(sgpu, 500000L))
        assertNotNull(PerfGovernorGuard.exynosGpuMinHint(sgpu, 711000L))
    }
}
