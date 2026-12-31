package com.mekki.exynos2200.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyCurveAnalyzerTest {

    private val feEnergyRaw = """
        [Energy Table: cpu0]
        cap=  77 dyn-power=21
        cap= 112 dyn-power=33
        cap= 130 dyn-power=40
        cap= 149 dyn-power=48
        cap= 168 dyn-power=57
        cap= 186 dyn-power=66
        cap= 205 dyn-power=77
        cap= 224 dyn-power=88
        cap= 242 dyn-power=103
        cap= 261 dyn-power=117
        cap= 280 dyn-power=135
        cap= 298 dyn-power=152
        cap= 317 dyn-power=179
        cap= 336 dyn-power=205
        cap= 355 dyn-power=244

        [Energy Table: cpu4]
        cap= 163 dyn-power=88
        cap= 191 dyn-power=110
        cap= 218 dyn-power=135
        cap= 245 dyn-power=163
        cap= 273 dyn-power=193
        cap= 300 dyn-power=225
        cap= 327 dyn-power=261
        cap= 355 dyn-power=295
        cap= 382 dyn-power=329
        cap= 409 dyn-power=373
        cap= 436 dyn-power=413
        cap= 464 dyn-power=455
        cap= 491 dyn-power=498
        cap= 518 dyn-power=554
        cap= 546 dyn-power=614
        cap= 573 dyn-power=688
        cap= 600 dyn-power=768
        cap= 628 dyn-power=878
        cap= 655 dyn-power=1001
        cap= 682 dyn-power=1132
        cap= 715 dyn-power=1319

        [Energy Table: cpu7]
        cap= 210 dyn-power=127
        cap= 245 dyn-power=155
        cap= 280 dyn-power=185
        cap= 315 dyn-power=218
        cap= 350 dyn-power=253
        cap= 385 dyn-power=290
        cap= 420 dyn-power=330
        cap= 455 dyn-power=372
        cap= 490 dyn-power=409
        cap= 526 dyn-power=455
        cap= 561 dyn-power=505
        cap= 596 dyn-power=568
        cap= 631 dyn-power=623
        cap= 666 dyn-power=695
        cap= 701 dyn-power=757
        cap= 736 dyn-power=837
        cap= 771 dyn-power=923
        cap= 806 dyn-power=1046
        cap= 841 dyn-power=1162
        cap= 876 dyn-power=1286
        cap= 918 dyn-power=1473
        cap= 953 dyn-power=1639
        cap= 988 dyn-power=1818
        cap=1024 dyn-power=2009
    """.trimIndent()

    private val feStaticRaw = """
        [cpu4]
                30℃ 35℃ 40℃ 45℃ 50℃ 55℃ 60℃ 65℃ 70℃ 75℃ 80℃ 85℃ 90℃ 95℃ 100℃
         800mV   46   47   47   47   49   53   59   67   76   88  102  117  134  154  175
    """.trimIndent()

    private val feDsuRaw = """
        [Energy Table: DSU]
        freq=400000 dyn-power=12
        freq=1824000 dyn-power=145
    """.trimIndent()

    private fun feClusters() = listOf(
        PerfCluster(
            id = "policy0",
            cores = "0 1 2 3",
            governor = "energy_step",
            governors = listOf("energy_step"),
            currentKhz = 1344000L,
            minKhz = 400000L,
            maxKhz = 1728000L,
            effectiveMaxKhz = 1728000L,
            requestedMaxKhz = 1728000L,
            frequenciesKhz = listOf(400000, 576000, 672000, 768000, 864000, 960000, 1056000, 1152000, 1248000, 1344000, 1440000, 1536000, 1632000, 1728000, 1824000).map { it.toLong() },
        ),
        PerfCluster(
            id = "policy4",
            cores = "4 5 6",
            governor = "energy_step",
            governors = listOf("energy_step"),
            currentKhz = 1536000L,
            minKhz = 576000L,
            maxKhz = 2016000L,
            effectiveMaxKhz = 2016000L,
            requestedMaxKhz = 2016000L,
            frequenciesKhz = listOf(576000, 672000, 768000, 864000, 960000, 1056000, 1152000, 1248000, 1344000, 1440000, 1536000, 1632000, 1728000, 1824000, 1920000, 2016000, 2112000, 2208000, 2304000, 2400000, 2515000).map { it.toLong() },
        ),
        PerfCluster(
            id = "policy7",
            cores = "7",
            governor = "energy_step",
            governors = listOf("energy_step"),
            currentKhz = 1920000L,
            minKhz = 576000L,
            maxKhz = 2400000L,
            effectiveMaxKhz = 2400000L,
            requestedMaxKhz = 2400000L,
            frequenciesKhz = listOf(576000, 672000, 768000, 864000, 960000, 1056000, 1152000, 1248000, 1344000, 1440000, 1536000, 1632000, 1728000, 1824000, 1920000, 2016000, 2112000, 2208000, 2304000, 2400000, 2515000, 2611000, 2707000, 2803000).map { it.toLong() },
        ),
    )

    @Test
    fun exynos2200SweetSpotCliffsAndCrossoverMatchMeasuredSilicon() {
        val model = ClusterPowerAttribution.parseEmsTables(
            energyRaw = feEnergyRaw,
            staticRaw = feStaticRaw,
            dsuRaw = feDsuRaw,
        )!!
        assertEquals(EnergyModelSource.EMS, model.source)
        assertEquals(15, model.capacities["policy0"]?.size)
        assertEquals(21, model.capacities["policy4"]?.size)
        assertEquals(24, model.capacities["policy7"]?.size)

        val analysis = EnergyCurveAnalyzer.analyze(feClusters(), model)
        assertTrue(analysis.hasExactPower)
        assertEquals(3, analysis.clusters.size)

        val little = analysis.clusters[0]
        val mid = analysis.clusters[1]
        val big = analysis.clusters[2]

        // Verified directly against S23 FE /sys/kernel/ems/energy_table elasticity knees
        assertEquals(1536000L, little.sweetSpotKhz)
        assertEquals(1824000L, little.cliffStartKhz)
        assertEquals(1920000L, mid.sweetSpotKhz)
        assertEquals(2208000L, mid.cliffStartKhz)
        assertEquals(2112000L, big.sweetSpotKhz)
        assertEquals(2515000L, big.cliffStartKhz)

        // BIG beats MID at overlapping capacity
        assertTrue(analysis.crossovers.any { it.biggerPolicyId == "policy7" && it.smallerPolicyId == "policy4" })
        // MID shared-rail multiplier detected
        assertTrue(analysis.sharedRailNotes.any { it.coreCount == 3 && it.cliffKhz == 2208000L })
        // Static leakage multiplier 40C (47 mW) -> 75C (88 mW)
        val leak = analysis.leakageNote!!
        assertEquals(47, leak.coolMwPerCore)
        assertEquals(88, leak.hotMwPerCore)
        // DSU summary present
        val dsu = analysis.dsu!!
        assertEquals(12, dsu.minMw)
        assertEquals(145, dsu.maxMw)
    }

    @Test
    fun compareMid19Big27VsMid22Big22SeparatesDailyAndSustainedVerdicts() {
        val model = ClusterPowerAttribution.parseEmsTables(feEnergyRaw, feStaticRaw)!!
        val analysis = EnergyCurveAnalyzer.analyze(feClusters(), model)

        val setupA = mapOf("policy0" to 1728000L, "policy4" to 1920000L, "policy7" to 2707000L)
        val setupB = mapOf("policy0" to 1728000L, "policy4" to 2208000L, "policy7" to 2208000L)

        val cmp = EnergyCurveAnalyzer.compareSetups(analysis, setupA, setupB)!!

        // Daily: Setup A wins (MID rail stays 792 mW leaner + higher single-thread burst)
        assertEquals(CompareWinner.A, cmp.dailyWinner)
        assertEquals(792, cmp.dailyWorkhorseDeltaMw)
        // Sustained: Setup B wins (BIG stays 772 mW cooler on pinned single-core hotspot)
        assertEquals(CompareWinner.B, cmp.sustainedWinner)
    }

    @Test
    fun snapdragonDevicetreeFallbackNeverFabricatesMilliwatts() {
        val metaRaw = """
            CAP|policy0|266
            DPC|policy0|00000064
            CAP|policy3|811
            DPC|policy3|0000010e
            CAP|policy7|1024
            DPC|policy7|0000024c
        """.trimIndent()
        val model = ClusterPowerAttribution.parseEmsTables(null, null, metaRaw = metaRaw)!!
        assertNotNull(model)
        assertEquals(EnergyModelSource.DEVICETREE_ONLY, model.source)
        assertFalse(model.isAvailable)
        assertTrue(model.hasAnyEnergyMetadata)
        assertEquals(100, model.dynamicPowerCoeff["policy0"])
        assertEquals(270, model.dynamicPowerCoeff["policy3"])
        assertEquals(588, model.dynamicPowerCoeff["policy7"])

        val ultraClusters = listOf(
            PerfCluster("policy0", "0 1 2", "walt", listOf("walt"), 1017600, 307200, 2016000, 2016000, 2016000, listOf(307200, 1017600, 2016000)),
            PerfCluster("policy3", "3 4 5 6", "walt", listOf("walt"), 1536000, 499200, 2707200, 2707200, 2707200, listOf(499200, 1536000, 2707200)),
            PerfCluster("policy7", "7", "walt", listOf("walt"), 1843200, 595200, 2956800, 2956800, 2956800, listOf(595200, 1843200, 2956800)),
        )
        val analysis = EnergyCurveAnalyzer.analyze(ultraClusters, model)
        assertTrue(analysis.hasAnyData)
        assertFalse(analysis.hasExactPower)
        assertEquals(3, analysis.clusters.size)
        assertEquals(266, analysis.clusters[0].maxCapacity)
        assertEquals(811, analysis.clusters[1].maxCapacity)
        assertEquals(1024, analysis.clusters[2].maxCapacity)
    }

    @Test
    fun shellSnippetPrefersRealExynosEmsPathsWithLegacyFallback() {
        val snippet = ClusterPowerAttribution.shellSnippet()
        assertTrue(snippet.contains("/sys/kernel/ems/energy_table"))
        assertTrue(snippet.contains("/sys/kernel/ems/ems_energy_table"))
        assertTrue(snippet.contains("/sys/kernel/ems/static_power_table"))
        assertTrue(snippet.contains("/sys/kernel/ems/dsu_energy_table"))
        assertTrue(snippet.contains("/sys/kernel/debug/energy_model"))
        assertTrue(snippet.contains("dynamic-power-coefficient"))
    }
}
