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

/** Clock cards must show every word on small screens and with large fonts. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ClockCardFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    internal object Throttled : RootCommandRunner {
        override suspend fun hasRoot() = true
        override suspend fun run(command: String): CommandResult = when {
            "===SYSFS===" in command -> CommandResult(0, """
                ===MOD===
                INST=1
                EN=1
                VER=v1.0.31
                CODE=124
                ===COMMON===
                BOOT=boot-1
                MANUF=samsung
                VENDOR_GOV=energy_aware
                ===SYSFS===
                POLICY|policy0|0 1 2 3|energy_step|energy_step energy_aware|400000 1536000 1824000|1344000|400000|1536000|1824000||0
                POLICY|policy4|4 5 6|energy_aware|energy_step energy_aware|576000 2208000 2400000 2515000|2400000|576000|2400000|2515000||0
                POLICY|policy7|7|energy_aware|energy_step energy_aware|576000 2611000 2707000 2803000|1440000|576000|2707000|2803000||0
                GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 903000 1306000|404000|303000|903000|40
                LIMITS
                ===MANAGED_V1===
                REVISION=5
                CPU_policy0_GOVERNOR=energy_step
                CPU_policy0_MAX=1824000
                BASE_policy0_BOOT=boot-0
                CPU_policy4_GOVERNOR=energy_aware
                CPU_policy4_MAX=2515000
                BASE_policy4_BOOT=boot-1
                GPU_GOVERNOR=sgpu_governor
                GPU_MIN=0
                GPU_MAX=1306000
                BASE_GPU_BOOT=boot-1
                ===PRIO===
                STATES={"schema":1}
            """.trimIndent().replace("LIMITS", LIMITS), "")
            "CLU|" in command -> CommandResult(0, "CLU|policy0|1344000|1536000\nCLU|policy4|2400000|2400000\nCLU|policy7|1440000|2707000\nGPU_CUR=404000\nGPU_MIN=303000\nGPU_MAX=903000\n$LIMITS", "")
            else -> CommandResult(0, "", "")
        }
        // Samsung's heat control asks for the maximum minus 1 kHz; the other two have the longest names.
        private const val LIMITS = "FQOS|policy7|1: 2802999: Active(thermal_freq_qos_init:391)\n" +
            "FQOS|policy4|1: 2514999: Active(__sec_pm_cpufreq_register:295)\nFQOS|policy0|1: 1536000: Active(ufc_init_freq_qos:1452)\nGPU_PMQOS=903000"
    }

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun check() {
        var font by mutableFloatStateOf(1f)
        val vm = ExynosPerfViewModel(RuntimeEnvironment.getApplication(), Throttled)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                ExynosTheme { ExynosPerfScreen(vm) }
            }
        }
        compose.waitUntil(5_000) { vm.state.value.clusters.isNotEmpty() }
        for (scale in listOf(1f, 1.3f, 2f)) {
            font = scale
            compose.waitForIdle()
            var texts = 0
            for (tag in listOf("policy-policy0", "policy-policy4", "policy-policy7", "policy-gpu", "overview-status")) {
                val card = compose.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode()
                for (node in card.all()) {
                    val results = mutableListOf<TextLayoutResult>()
                    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
                    val layout = results.singleOrNull() ?: continue
                    val text = layout.layoutInput.text.text
                    texts++
                    val last = layout.lineCount - 1
                    assertTrue((0..last).none(layout::isLineEllipsized) && layout.getLineEnd(last) == text.length,
                        "font $scale: \"$text\" is cut off in $tag")
                    assertTrue(node.boundsInRoot.left >= card.boundsInRoot.left && node.boundsInRoot.right <= card.boundsInRoot.right + 1,
                        "font $scale: \"$text\" leaves $tag")
                    assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f, "font $scale: \"$text\" is clipped in $tag")
                }
            }
            assertTrue(texts >= 20, "only $texts texts checked")
        }
        fun line(id: String) = compose.onNodeWithTag("live-cap-$id")
        line("policy7").assertTextContains("throttled to 2707 by Kernel TMU", substring = true)
        line("policy4").assertTextContains("throttled to 2400 by", substring = true)
        line("policy7").assertTextContains("Now 1440 MHz", substring = true)
        line("gpu").assertTextContains("Now 404 MHz", substring = true)
    }

    @Test @Config(qualifiers = "w320dp-h3000dp-xhdpi") fun smallPhone() = check()
    @Test @Config(qualifiers = "w360dp-h3000dp-420dpi") fun commonPhone() = check()
    @Test @Config(qualifiers = "w480dp-h3000dp-420dpi") fun denseDisplay() = check()
}
