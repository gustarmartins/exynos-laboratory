package com.mekki.exynos2200.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.mekki.exynos2200.overlay.LiveChipSize
import com.mekki.exynos2200.overlay.OverlayConfig
import com.mekki.exynos2200.overlay.OverlayDiagSnapshot
import com.mekki.exynos2200.overlay.OverlayLayoutStyle
import com.mekki.exynos2200.overlay.OverlayMetric
import com.mekki.exynos2200.overlay.OverlayMetricsFormatter
import com.mekki.exynos2200.overlay.OverlayNotificationStyle
import com.mekki.exynos2200.perf.ExynosPerfViewModel
import com.mekki.exynos2200.perf.NativePowerStream
import com.mekki.exynos2200.perf.SdhmsBinderTransport
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.ui.screens.ExynosPerfScreen
import com.mekki.exynos2200.ui.screens.OverlayPermissionState
import com.mekki.exynos2200.ui.screens.OverlaySettingsContent
import com.mekki.exynos2200.ui.theme.ExynosTheme
import com.mekki.exynos2200.ui.theme.ThemeMode
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDisplayManager
import java.io.File
import java.io.FileOutputStream

/**
 * Opt-in README preview screenshot generator.
 * Run with: `./gradlew :app:testDebugUnitTest --tests '*ReadmeScreenshotGeneratorTest' -DgenerateReadmeScreenshots=true`
 * Automatically skipped during normal unit test runs.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-night-420dpi")
class ReadmeScreenshotGeneratorTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private class ShowcaseRunner(private val displayModesJson: String) : RootCommandRunner {
        private var tick = 0
        override suspend fun hasRoot() = true
        override suspend fun run(command: String): CommandResult = when {
            "===SYSFS===" in command -> CommandResult(
                0,
                """
                ===MOD===
                INST=1
                EN=1
                PEND=0
                VER=v1.0.29
                CODE=122
                ===COMMON===
                BOOT=$BOOT
                MODEL=SM-S711B
                MANUF=samsung
                CHIP=s5e9925
                PLAT=s5e9925
                VENDOR_GOV=energy_aware
                SDHMS_PROC=3120:98412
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
                CFLM_WALT=0
                POLICY|policy0|0 1 2 3|energy_step|energy_step energy_aware|400000 1536000 1728000 1824000|1536000|400000|1728000|1824000||0
                POLICY|policy4|4 5 6|energy_step|energy_step energy_aware|576000 2016000 2208000 2515000|2016000|576000|2208000|2515000||0
                POLICY|policy7|7|energy_step|energy_step energy_aware|576000 2304000 2496000 2803000|2304000|576000|2496000|2803000||0
                GPU|sgpu|/sys/class/devfreq/16e00000.sgpu|1000|sgpu_governor|sgpu_governor|303000 555000 903000 1306000|555000|303000|999000|28
                ===STAT===
                STAT|cpu|100|0|50|800|0|0|0
                STAT|cpu4|10|0|5|100|0|0|0
                STAT|cpu5|10|0|5|100|0|0|0
                STAT|cpu6|10|0|5|100|0|0|0
                STAT|cpu7|10|0|5|100|0|0|0
                ===MANAGED_V1===
                REVISION=12
                CPU_policy0_GOVERNOR=energy_step
                CPU_policy0_MAX=1728000
                CPU_policy4_GOVERNOR=energy_step
                CPU_policy4_MAX=2208000
                CPU_policy7_GOVERNOR=energy_step
                CPU_policy7_MAX=2496000
                BASE_policy0_BOOT=$BOOT
                ===PRIO===
                STATES={"schema":1,"gpu":{"desired_enabled":true,"max_khz":999000,"resource_revision":12,"worker_session":"ws-fe","worker_phase":"RUNNING","worker_alive":true,"session_current_boot":true,"observed_status":"ACTIVE"},"cpu_ufc":{"desired_enabled":true,"max_khz":2496000,"resource_revision":12,"worker_session":"ws-fe","worker_phase":"RUNNING","worker_alive":true,"session_current_boot":true,"observed_status":"ACTIVE"},"little_headroom":{"desired_enabled":false,"resource_revision":12,"worker_session":"ws-fe","worker_phase":"RUNNING","worker_alive":true,"session_current_boot":true,"observed_status":"OFF"},"recovery":{"available":false,"worker_session":"ws-fe"}}
                CAPS={"schema":1,"boot":"$BOOT","resources":{"gpu":{"available":true,"ceilings_khz":[555000,903000,999000,1306000]},"cpu_ufc":{"available":true,"ceilings_khz":[2016000,2304000,2496000,2803000]},"little_headroom":{"available":true,"ceilings_khz":[1536000,1728000,1824000]}}}
                DISP=$displayModesJson
                """.trimIndent(),
                "",
            )
            "exynos2200-power-probe" in command -> CommandResult(
                0,
                """
                EXYNOS_POWER_V1
                boot|$BOOT
                meta|stream|10400
                BATT|samsung=1|level=84|temp_dc=342|status=Discharging|speed=Disch|kind=live|volt_uv=4060000|curr_ua=-1035000|power_uw=-4202100|siop=100
                RAIL|little|480000|hw|vdd_cpucl0_lit
                RAIL|mid_prime|1120000|hw|vdd_cpucl1_big_mid
                RAIL|gpu|310000|hw|vdd_g3d
                RAIL|mem|290000|hw|vdd_mem
                RAIL|mif_sram|140000|hw|vdd_mif_sram
                RAIL|soc|2340000|hw|pmic_sum
                REG|vdd_cpucl1_big_mid_uv|780000
                end|$BOOT
                EXYNOS_POWER_END
                """.trimIndent(),
                "",
            )
            "printf 'DISP='" in command -> CommandResult(0, "BOOT=$BOOT\nREVISION=12\nDISP=$displayModesJson", "")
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
                    STAT|cpu7|${10 + busy / 3}|0|5|${100 + tick * 35}|0|0|0
                    ONLINE|4|1
                    ONLINE|5|1
                    ONLINE|6|1
                    ONLINE|7|1
                    CLU|policy0|1536000|1728000
                    CLU|policy4|2016000|2208000
                    CLU|policy7|2304000|2496000
                    GPU_CUR=555000
                    GPU_MIN=303000
                    GPU_MAX=999000
                    ---THERMAL---
                    EXYNOS_THERMAL_V1
                    boot|$BOOT
                    sensor|BATTERY|battery|34200
                    sensor|CPU|BIG|44200
                    sensor|CPU|MID|41800
                    sensor|GPU|G3D|39500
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

    private fun captureWindow(name: String) {
        compose.waitForIdle()
        var bitmap: Bitmap? = null
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val w = view.width.coerceAtLeast(1)
            val h = view.height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            view.draw(canvas)
            bitmap = bmp
        }
        val outDir = File(
            System.getenv("README_SCREENSHOTS_DIR")
                ?: System.getProperty("readmeScreenshotsDir")
                ?: "../docs/screenshots",
        )
        outDir.mkdirs()
        val file = File(outDir, name)
        FileOutputStream(file).use { out ->
            requireNotNull(bitmap).compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    fun generateMainDashboardScreenshots() {
        assumeTrue(
            System.getenv("GENERATE_README_SCREENSHOTS") == "true" ||
                System.getProperty("generateReadmeScreenshots") == "true",
        )

        val app = RuntimeEnvironment.getApplication()
        val displays = app.getSystemService(android.hardware.display.DisplayManager::class.java)
        val active = displays.getDisplay(Display.DEFAULT_DISPLAY).mode
        fun mode(id: Int, hz: Float) = ShadowDisplayManager.ModeBuilder.modeBuilder(id)
            .setWidth(active.physicalWidth).setHeight(active.physicalHeight).setRefreshRate(hz).build()
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, mode(active.modeId, 60f), mode(17, 120f))

        val displayJson =
            """{"capability_hash":"cap","prior_hash":"prior","physical":{"modes":[{"id":1,"width":${active.physicalWidth},"height":${active.physicalHeight},"rate_hz":120.0}]}}"""
        val runner = ShowcaseRunner(displayJson)
        val sdhmsBinder = object : SdhmsBinderTransport {
            override fun getThermalDelta() = 2
            override fun getSupportedThermalDelta() = 4
            override fun setThermalDelta(delta: Int) = true
        }
        val vm = ExynosPerfViewModel(
            app,
            runner,
            sdhmsBinder = sdhmsBinder,
            powerStream = NativePowerStream({ null }, runner),
        )

        compose.setContent {
            ExynosTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                ExynosPerfScreen(vm)
            }
        }
        val deadline = System.currentTimeMillis() + 8_000L
        while (System.currentTimeMillis() < deadline) {
            compose.waitForIdle()
            val p = vm.state.value.sample?.power
            if (p?.battery != null && p.clusterPower.containsKey("policy4") && p.gpuPower != null) break
            Thread.sleep(60)
        }
        captureWindow("01-clocks-power.png")

        // Switch to HyPer Priority tab
        compose.onNodeWithText("Priority", substring = true).performClick()
        Thread.sleep(100)
        captureWindow("02-hyper-priority.png")

        // Switch to System / SDHMS tab
        compose.onNodeWithText("System", substring = true).performClick()
        Thread.sleep(100)
        captureWindow("03-system-sdhms.png")
    }

    @Test
    fun generateOverlaySettingsScreenshot() {
        assumeTrue(
            System.getenv("GENERATE_README_SCREENSHOTS") == "true" ||
                System.getProperty("generateReadmeScreenshots") == "true",
        )

        val sample = OverlayMetricsFormatter.samplePreviewSnapshot()
        val showcaseConfig = OverlayConfig(
            overlayEnabled = true,
            notificationStyle = OverlayNotificationStyle.LIVE_CHIP_PROMOTED,
            layoutStyle = OverlayLayoutStyle.COMPACT_PILL,
            enabledOverlayMetrics = setOf(
                OverlayMetric.BATTERY_POWER,
                OverlayMetric.SOC_TOTAL_POWER,
                OverlayMetric.CLUSTER_MID_POWER,
                OverlayMetric.TEMPS_CPU_GPU,
            ),
            enabledChipMetrics = setOf(
                OverlayMetric.BATTERY_POWER,
                OverlayMetric.SOC_TOTAL_POWER,
                OverlayMetric.CPU_FREQS,
                OverlayMetric.TEMPS_CPU_GPU,
            ),
            liveChipSize = LiveChipSize.EXTENDED_MARQUEE,
        )
        val granted = OverlayPermissionState(
            canDrawOverlays = true,
            hasNotificationPermission = true,
            canPostPromotedNotifications = true,
        )
        val diag = OverlayDiagSnapshot(
            totalTicks = 1842L,
            stallEvents = 0L,
            streamTimeouts = 0L,
            streamRestarts = 0L,
            lastProbeMs = 11L,
            maxProbeMs = 24L,
            currentBackoffMultiplier = 1,
        )

        compose.setContent {
            ExynosTheme(themeMode = ThemeMode.DARK, dynamicColor = false) {
                OverlaySettingsContent(
                    config = showcaseConfig,
                    liveSnapshot = sample,
                    diagnostics = diag,
                    permissions = granted,
                    onBack = {},
                    onToggleOverlay = {},
                    onSelectNotificationStyle = {},
                    onUpdateConfig = {},
                    onRequestOverlayPermission = {},
                    onRequestNotificationPermission = {},
                    onRequestPromotedPermission = {},
                    onNudgePosition = { _, _ -> },
                    onResetPosition = {},
                )
            }
        }
        captureWindow("04-overlay-live-chip.png")
    }

    companion object {
        private const val BOOT = "11111111-2222-3333-4444-555555555555"
    }
}
