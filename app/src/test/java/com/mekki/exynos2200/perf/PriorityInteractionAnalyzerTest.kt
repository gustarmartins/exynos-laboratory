package com.mekki.exynos2200.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class PriorityInteractionAnalyzerTest {

    // S23 FE device tree cells (big-endian u32: vfreq big mid lit emstune strict).
    private val sampleDtRaw = """
        ORDER=vfreq big mid lit emstune strict
        COL_HEX=00000006
        TABLE_HEX=002ac538002ac53800266038001bd500000000000000000000294e3800294e3800266038001bd50000000000000000000027d7380027d738002660380017700000000000000000000021b1000021b1000021b100001770000000000000000000001d4c00001d4c00001d4c00001482000000000000000000
    """.trimIndent()

    private fun sampleUiState(
        cpuPriorityEnabled: Boolean = true,
        cpuPriorityKhz: Int = 2208000,
        gpuMaxKhz: Long = 1306000L,
        gpuMinKhz: Long = 303000L,
        gpuSiopKhz: Long? = null,
    ): ExynosPerfUiState {
        val table = PriorityInteractionAnalyzer.parseUfcMaxTable(sampleDtRaw)
        val clusters = listOf(
            PerfCluster(
                id = "policy0",
                cores = "0 1 2 3",
                governor = "energy_step",
                governors = listOf("energy_step"),
                currentKhz = 1152000L,
                minKhz = 400000L,
                maxKhz = 1824000L,
                effectiveMaxKhz = 1536000L,
                requestedMaxKhz = 1824000L,
                frequenciesKhz = listOf(400000L, 1536000L, 1824000L),
            ),
            PerfCluster(
                id = "policy4",
                cores = "4 5 6",
                governor = "energy_step",
                governors = listOf("energy_step"),
                currentKhz = 1400000L,
                minKhz = 576000L,
                maxKhz = 2515000L,
                effectiveMaxKhz = 2208000L,
                requestedMaxKhz = 2515000L,
                frequenciesKhz = listOf(576000L, 2208000L, 2515000L),
            ),
            PerfCluster(
                id = "policy7",
                cores = "7",
                governor = "energy_step",
                governors = listOf("energy_step"),
                currentKhz = 1400000L,
                minKhz = 576000L,
                maxKhz = 2803000L,
                effectiveMaxKhz = 2208000L,
                requestedMaxKhz = 2803000L,
                frequenciesKhz = listOf(576000L, 2208000L, 2803000L),
            ),
        )
        val gpu = PerfGpuControl(
            kind = "sgpu",
            path = "/sys/class/devfreq/16e00000.sgpu",
            hzMultiplier = 1000L,
            governor = "sgpu_governor",
            governors = listOf("sgpu_governor"),
            current = 500000L,
            min = gpuMinKhz,
            max = gpuMaxKhz,
            requestedMin = gpuMinKhz,
            requestedMax = gpuMaxKhz,
            frequencies = listOf(303000L, 500000L, 807000L, 999000L, 1306000L),
            siopMax = gpuSiopKhz,
        )
        val priorities = mapOf(
            PriorityResource.CPU_UFC to PriorityLaneState(
                resource = PriorityResource.CPU_UFC,
                enabled = cpuPriorityEnabled,
                maxKhz = cpuPriorityKhz,
            ),
            PriorityResource.LITTLE_HEADROOM to PriorityLaneState(
                resource = PriorityResource.LITTLE_HEADROOM,
                enabled = true,
                maxKhz = 1824000,
            ),
            PriorityResource.GPU to PriorityLaneState(
                resource = PriorityResource.GPU,
                enabled = true,
                maxKhz = 999000,
            ),
        )
        return ExynosPerfUiState(
            clusters = clusters,
            gpu = gpu,
            ufcMaxTable = table,
            priorities = priorities,
        )
    }

    @Test
    fun snapdragonTableDrivesTheSameNoticeWithItsOwnClusters() {
        val table = PriorityInteractionAnalyzer.parseUfcMaxTable(
            "VTABLE=3360000 3360000 2803200 2016000\nVTABLE=2956800 2956800 2803200 2016000\n" +
                "VTABLE=2841600 2841600 2592000 1900800\nVTABLE=2476800 2476800 2188800 1607400\nVTABLE=950400 595200 499200 1900800\nVTABLE=bad",
        )
        assertEquals(5, table.size)
        assertEquals(UfcMaxRow(2841600, 1900800, 2592000, 2841600), table[2])
        fun cluster(id: String, max: Long) = PerfCluster(id, "0", "walt", listOf("walt"), max, max, max, max, max, listOf(max))
        val ui = ExynosPerfUiState(ufcMaxTable = table,
            clusters = listOf(cluster("policy0", 2_016_000), cluster("policy3", 2_803_200), cluster("policy7", 3_360_000)))
        assertTrue(PriorityInteractionAnalyzer.forCpuPriority(3_360_000, ui) == null)
        val notice = requireNotNull(PriorityInteractionAnalyzer.forCpuPriority(2_841_600, ui))
        assertTrue(notice.chipText, "1900.8" in notice.chipText && "2592" in notice.chipText && "2841.6" in notice.chipText)
        assertTrue(notice.detailText, "2956.8" in notice.detailText && "2016" in notice.detailText)

        // UI draft string round-trip must stay in kHz (not Hz) so low selectors like 950.4 MHz still warn.
        val draftKhz = requireNotNull(perfRawFrequency(perfMhz(950_400L)))
        assertEquals(950_400L, draftKhz)
        val lowNotice = requireNotNull(PriorityInteractionAnalyzer.forCpuPriority(draftKhz, ui))
        assertTrue(lowNotice.isWarning)
        assertTrue(lowNotice.chipText, "499.2" in lowNotice.chipText && "595.2" in lowNotice.chipText)
    }

    @Test
    fun parseUfcMaxTableDecodesRealExynos2200Cells() {
        val rows = PriorityInteractionAnalyzer.parseUfcMaxTable(sampleDtRaw)
        assertEquals(5, rows.size)
        assertEquals(UfcMaxRow(2803000, 1824000, 2515000, 2803000), rows[0])
        assertEquals(UfcMaxRow(2707000, 1824000, 2515000, 2707000), rows[1])
        assertEquals(UfcMaxRow(2611000, 1536000, 2515000, 2611000), rows[2])
        assertEquals(UfcMaxRow(2208000, 1536000, 2208000, 2208000), rows[3])
        assertEquals(UfcMaxRow(1920000, 1344000, 1920000, 1920000), rows[4])
    }

    @Test
    fun cpuPriorityNoticePopsInOnlyWhenRelevant() {
        val ui = sampleUiState()
        assertNull(PriorityInteractionAnalyzer.forCpuPriority(2803000L, ui))

        val notice = PriorityInteractionAnalyzer.forCpuPriority(2208000L, ui)
        assertNotNull(notice)
        assertEquals("LITTLE: 1536 | MID: 2208 | BIG: 2208 MHz", notice!!.chipText)
        assertTrue(notice.detailText.contains("2707"))
        assertEquals(1, notice.rows.count { it.highlighted })
        assertEquals("2208 MHz", notice.rows.first { it.highlighted }.cols[0])
    }

    @Test
    fun littleHeadroomNoticeShowsCrossWorkerCpuCapOnlyWhenCapped() {
        assertNull(PriorityInteractionAnalyzer.forLittleHeadroom(sampleUiState(cpuPriorityEnabled = false)))
        assertNull(PriorityInteractionAnalyzer.forLittleHeadroom(sampleUiState(cpuPriorityEnabled = true, cpuPriorityKhz = 2707000)))

        val notice = PriorityInteractionAnalyzer.forLittleHeadroom(sampleUiState(cpuPriorityEnabled = true, cpuPriorityKhz = 2208000))
        assertNotNull(notice)
        assertEquals("LITTLE: 1536 MHz | CPU Priority: 2208 MHz", notice!!.chipText)
        assertEquals(3, notice.rows.size) // 1824, 1536, 1344 tiers
        assertEquals("1536 MHz", notice.rows.first { it.highlighted }.cols[1])
    }

    @Test
    fun gpuPriorityNoticeShowsCapOrSiopInteractionOnlyWhenRelevant() {
        val cleanUi = sampleUiState(gpuMaxKhz = 999000L, gpuSiopKhz = null)
        assertNull(PriorityInteractionAnalyzer.forGpuPriority(999000L, cleanUi))

        val cappedUi = sampleUiState(gpuMaxKhz = 1306000L, gpuSiopKhz = 807000L)
        val notice = PriorityInteractionAnalyzer.forGpuPriority(999000L, cappedUi)
        assertNotNull(notice)
        assertTrue(notice!!.chipText.contains("GPU: 807 MHz"))
        assertTrue(notice.chipText.contains("SIOP: 807"))
        assertTrue(notice.rows.any { it.cols[0] == "GPU SIOP" })
    }
}
