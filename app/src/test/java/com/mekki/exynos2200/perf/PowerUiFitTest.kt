package com.mekki.exynos2200.perf

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.ui.screens.ExynosPerfScreen
import com.mekki.exynos2200.ui.theme.ExynosTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Power strip, SoC rails, and per-cluster/GPU wattage must render cleanly without clipping. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PowerUiFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class PoweredRunner : RootCommandRunner {
        private var tick = 0
        override suspend fun hasRoot() = true
        override suspend fun run(command: String): CommandResult = when {
            "===SYSFS===" in command -> CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                VER=v1.0.30
                CODE=123
                ===COMMON===
                BOOT=$BOOT
                MANUF=samsung
                VENDOR_GOV=energy_aware
                ===EMS_ENERGY===
                [Energy Table: cpu4]
                cap= 163 dyn-power=88
                cap= 546 dyn-power=614
                cap= 715 dyn-power=1319
                [Energy Table: cpu7]
                cap= 210 dyn-power=127
                cap= 841 dyn-power=1162
                cap=1024 dyn-power=2009
                ===SYSFS===
                POLICY|policy0|0 1 2 3|energy_step|energy_step energy_aware|400000 1536000 1824000|1344000|400000|1728000|1824000||0
                POLICY|policy4|4 5 6|energy_aware|energy_step energy_aware|576000 2208000 2515000|2208000|576000|2400000|2515000||0
                POLICY|policy7|7|energy_aware|energy_step energy_aware|576000 2400000 2803000|1440000|576000|2707000|2803000||0
                GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 903000 1306000|500000|303000|999000|40
                ===STAT===
                STAT|cpu|100|0|50|800|0|0|0
                STAT|cpu4|10|0|5|100|0|0|0
                STAT|cpu5|10|0|5|100|0|0|0
                STAT|cpu6|10|0|5|100|0|0|0
                STAT|cpu7|10|0|5|100|0|0|0
                ===MANAGED_V1===
                REVISION=5
                CPU_policy0_GOVERNOR=energy_step
                CPU_policy0_MAX=1824000
                BASE_policy0_BOOT=$BOOT
                ===PRIO===
                STATES={"schema":1}
                """.trimIndent(),
                "",
            )
            "exynos2200-power-probe" in command -> CommandResult(
                0,
                """
                EXYNOS_POWER_V1
                boot|$BOOT
                meta|stream|11800
                BATT|samsung=1|level=42|temp_dc=385|status=Charging|plugged=AC|speed=Super Fast|kind=live|volt_uv=4180000|curr_ua=5120000|power_uw=21401600|siop=70|ttf_s=3703
                RAIL|little|502415|hw|vdd_cpucl0_lit
                RAIL|mid_prime|1420000|hw|vdd_cpucl1_big_mid
                RAIL|gpu|620000|hw|vdd_g3d
                RAIL|mem|347802|hw|vdd_mem
                RAIL|mif_sram|166808|hw|vdd_mif_sram
                RAIL|soc|3052025|hw|pmic_sum
                REG|vdd_cpucl1_big_mid_uv|843750
                end|$BOOT
                EXYNOS_POWER_END
                """.trimIndent(),
                "",
            )
            "CLU|" in command -> {
                tick++
                val busy = tick * 80
                CommandResult(
                    0,
                    """
                    STAT|cpu|${100 + busy}|0|${50 + busy / 2}|${800 + tick * 20}|0|0|0
                    STAT|cpu4|${10 + busy}|0|5|${100 + tick * 10}|0|0|0
                    STAT|cpu5|${10 + busy}|0|5|${100 + tick * 10}|0|0|0
                    STAT|cpu6|${10 + busy}|0|5|${100 + tick * 10}|0|0|0
                    STAT|cpu7|${10 + busy / 4}|0|5|${100 + tick * 40}|0|0|0
                    ONLINE|4|1
                    ONLINE|5|1
                    ONLINE|6|1
                    ONLINE|7|1
                    CLU|policy0|1344000|1728000
                    CLU|policy4|2208000|2400000
                    CLU|policy7|1440000|2707000
                    GPU_CUR=500000
                    GPU_MIN=303000
                    GPU_MAX=999000
                    ---THERMAL---
                    EXYNOS_THERMAL_V1
                    boot|$BOOT
                    sensor|BATTERY|battery|38500
                    sensor|CPU|BIG|55000
                    sensor|CPU|MID|57000
                    sensor|GPU|G3D|51000
                    sensors_end|4
                    end|$BOOT
                    EXYNOS_THERMAL_END
                    """.trimIndent(),
                    "",
                )
            }
            else -> CommandResult(0, "", "")
        }
    }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun check() {
        var font by mutableFloatStateOf(1f)
        val runner = PoweredRunner()
        val vm = ExynosPerfViewModel(
            RuntimeEnvironment.getApplication(),
            runner,
            powerStream = NativePowerStream({ null }, runner),
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                ExynosTheme { ExynosPerfScreen(vm) }
            }
        }
        compose.waitUntil(5_000) {
            val p = vm.state.value.sample?.power
            p?.battery != null && p.clusterPower.containsKey("policy4") && p.gpuPower != null
        }

        for (scale in listOf(1f, 1.3f, 2f)) {
            font = scale
            compose.waitForIdle()
            var texts = 0
            for (tag in listOf("overview-power", "policy-policy0", "policy-policy4", "policy-policy7", "policy-gpu")) {
                val card = compose.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode()
                for (node in card.all()) {
                    val results = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                    val layout = results.singleOrNull() ?: continue
                    val text = layout.layoutInput.text.text
                    texts++
                    val last = layout.lineCount - 1
                    assertTrue(
                        (0..last).none(layout::isLineEllipsized) && layout.getLineEnd(last) == text.length,
                        "font $scale: \"$text\" is cut off in $tag",
                    )
                    assertTrue(
                        node.boundsInRoot.left >= card.boundsInRoot.left && node.boundsInRoot.right <= card.boundsInRoot.right + 1,
                        "font $scale: \"$text\" leaves $tag",
                    )
                    assertEquals(
                        node.size.width.toFloat(),
                        node.boundsInRoot.width,
                        1f,
                        "font $scale: \"$text\" is clipped in $tag",
                    )
                }
            }
            assertTrue(texts >= 24, "only $texts texts checked")
        }

        compose.onNodeWithTag("overview-battery-watts").assertTextContains("Super Fast +21.4W", substring = true)
        compose.onNodeWithTag("live-cap-policy0").assertTextContains("0.50 W", substring = true)
        compose.onNodeWithTag("live-cap-policy4").assertTextContains("~", substring = true)
        compose.onNodeWithTag("live-cap-policy7").assertTextContains("~", substring = true)
        compose.onNodeWithTag("live-cap-gpu").assertTextContains("0.62 W", substring = true)
    }

    @Test @Config(qualifiers = "w320dp-h3000dp-xhdpi") fun smallPhone() = check()
    @Test @Config(qualifiers = "w360dp-h3000dp-420dpi") fun commonPhone() = check()
    @Test @Config(qualifiers = "w480dp-h3000dp-420dpi") fun denseDisplay() = check()

    companion object {
        private const val BOOT = "11111111-2222-3333-4444-555555555555"
    }
}
