package com.mekki.exynos2200.perf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SamsungComboTest {
    @Test
    fun everyProfileAndSpeedPairHasItsOwnLine() {
        for (works in listOf(false, true)) for (exynos in listOf(false, true)) {
            val lines = listOf(false, true).flatMap { light ->
                SamsungProcessingLevel.entries.map { level -> SamsungCombo.hint(light, level, works, exynos) }
            }
            assertTrue(lines.all { !it.isNullOrBlank() })
            assertEquals(6, lines.toSet().size)
        }
        listOf(SamsungProcessingLevel.HIGH, SamsungProcessingLevel.MAXIMUM).forEach { level ->
            assertTrue(SamsungCombo.hint(false, level, works = false, exynosModes = true)!!.contains("ignores"))
            assertFalse(SamsungCombo.hint(false, level, works = true, exynosModes = true)!!.contains("ignores"))
        }
        assertNull(SamsungCombo.hint(null, SamsungProcessingLevel.HIGH, works = true, exynosModes = true))
        assertNull(SamsungCombo.hint(true, null, works = true, exynosModes = true))
    }
}
