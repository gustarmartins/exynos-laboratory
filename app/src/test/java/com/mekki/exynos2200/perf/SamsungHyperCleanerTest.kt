package com.mekki.exynos2200.perf

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class SamsungHyperCleanerTest {
    @Test
    fun cantorInverseRecoversTokenExactly() {
        val pid = 2410
        val tok = 17
        val sum = (pid + tok).toLong()
        val id = sum * (sum + 1) / 2 + tok
        assertEquals(tok, SamsungHyperOrphanCleaner.token(pid, id))
        assertNull(SamsungHyperOrphanCleaner.token(0, id))
    }

    @Test
    fun parsesOnlyDeadPidIndefiniteLocksAsOrphans() {
        val deadPid = 4321
        val livePid = 1000
        val deadTok = 5
        val liveTok = 9
        val deadId = (deadPid + deadTok).toLong() * (deadPid + deadTok + 1) / 2 + deadTok
        val liveId = (livePid + liveTok).toLong() * (livePid + liveTok + 1) / 2 + liveTok
        val timedId = (deadPid + 6).toLong() * (deadPid + 7) / 2 + 6

        val table = """
            REQ TIME           | PID  | ID       | TIMEOUT => RESOURCES
            ===========================================================
            12/06 10:00:01.123 | $deadPid | $deadId | N/A(0) => [CPUMaxFreq 2016000] #com.sec.android.sdhms[N/A]
            12/06 10:00:02.123 | $livePid | $liveId | N/A(0) => [GPUMaxFreq 999000] #com.sec.android.sdhms[N/A]
            12/06 10:00:03.123 | $deadPid | $timedId | 500(0) => [CPUMinFreq 1824000] #android[7]
        """.trimIndent()
        val b64 = Base64.getEncoder().encodeToString(table.toByteArray(Charsets.UTF_8))
        val capture = """
            HYPER_ACTIVE|$b64
            OWNER|$deadPid|ABSENT
            OWNER|$livePid|LIVE
        """.trimIndent()

        val result = SamsungHyperOrphanCleaner.parseCapture(capture, binderCode = 34)
        assertEquals(3, result.totalActiveLocks)
        assertEquals(1, result.deadOrphans.size)
        assertEquals(deadPid, result.deadOrphans[0].pid)
        assertEquals(deadTok, result.deadOrphans[0].token)
        assertEquals("CPUMaxFreq", result.deadOrphans[0].resource)
    }

    @Test
    fun parsesOneUiSingleDigitDayAndSoftHintOrphans() {
        val table = """
            REQ TIME           | PID    | REQID         | TIMEOUT => REQ_INFO
            -------------------------------------------------------------------
            12/7  13:38:51.864 |  4067  |      8571943  | 7999(2159309) => [GPUMaxFreq* 999000]     #android[1100]
            12/7  12:19:06.985 | 10906  |     59595914  | N/A(6943685) => [OverLimit  2400000]     #com.sec.android.sdhms[N/A]
            12/7  12:20:39.878 | 10906  |     59781673  | N/A(6851299) => [TABoost  1]     #com.sec.android.sdhms[N/A]
        """.trimIndent()
        val b64 = Base64.getEncoder().encodeToString(table.toByteArray(Charsets.UTF_8))
        val capture = """
            HYPER_ACTIVE|$b64
            OWNER|4067|LIVE
            OWNER|10906|ABSENT
        """.trimIndent()
        val result = SamsungHyperOrphanCleaner.parseCapture(capture, binderCode = 34)
        assertEquals(3, result.totalActiveLocks)
        assertEquals(2, result.deadOrphans.size)
        assertEquals("OverLimit", result.deadOrphans[0].resource)
        assertTrue(!result.deadOrphans[0].isSoftHint)
        assertEquals("TABoost", result.deadOrphans[1].resource)
        assertTrue(result.deadOrphans[1].isSoftHint)
        assertTrue(SamsungHyperOrphanCleaner.captureCommand().contains("HyPerDump"))
    }

    @Test
    fun parsesThermalProbeSnapshot() {
        val boot = "12345678-1234-1234-1234-123456789abc"
        val raw = """
            EXYNOS_THERMAL_V1
            boot|$boot
            sensor|BATTERY|battery|31200
            sensor|CPU|BIG|44500
            sensor|GPU|G3D|39800
            sensors_end|3
            status|0
            end|$boot
            EXYNOS_THERMAL_END
        """.trimIndent()
        val snap = HardwareThermalProbe.parse(raw)
        assertNotNull(snap)
        assertEquals(31200L, snap.temperature("BATTERY"))
        assertEquals(44500L, snap.temperature("CPU"))
        assertEquals(39800L, snap.temperature("GPU"))
        assertTrue(!snap.mitigationActive)
    }
}
