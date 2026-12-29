package com.mekki.exynos2200.gos

import android.util.Base64
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GosBridgeTest {

    @Test
    fun parsesGameManagerDssDumpAccurately() {
        val dump = """
            GameManager state
              mSiopMode: 1
            Package Data in SGM:
              Game:
                UserId    DSS     GameSDK     PackageName
                ----------------------------------------------------------------
                0         OFF     -1/-1/true  dev.eden.eden_emulator.relWithDebInfo
                0         0.6148  -1/-1/true  com.miHoYo.GI.samsung
                0         0.8000  -1/-1/true  sh.ppy.osulazer
              SecGameFamily:
                0         com.samsung.android.game.gametools
        """.trimIndent()

        val parsed = GosParser.parseGameManagerDss(dump)
        assertEquals(3, parsed.size)
        assertEquals(100f, parsed["dev.eden.eden_emulator.relWithDebInfo"])
        assertEquals(61.48f, parsed["com.miHoYo.GI.samsung"]!!, 0.01f)
        assertEquals(80.0f, parsed["sh.ppy.osulazer"]!!, 0.01f)
    }

    @Test
    fun parsesSnapshotAndPrioritizesDownscaledAndCappedGamesFirst() {
        val snapshot = """
            {
              "global": {
                "siop_mode": 1,
                "performance_mode": 1,
                "allow_more_heat_value": 0,
                "allow_more_heat_available": true,
                "custom_resolution_mode": 1,
                "custom_dss_value": 100.0,
                "each_mode_dss": "100.0,100.0,100.0,100.0",
                "custom_dfs_mode": 1,
                "custom_dfs_value": 120.0,
                "each_mode_dfs": "120.0,120.0,120.0,30.0",
                "ipm": true,
                "ipm_target_temp": 480,
                "device_name": "r11s",
                "feature_flags": {
                  "ipm": {"available": true, "forced": true, "inherited": false, "enabled_by_server": true, "enabled_by_user": false},
                  "resolution": {"available": true, "forced": false, "inherited": true, "enabled_by_server": true, "enabled_by_user": true}
                }
              },
              "packages": {
                "com.alpha.clean": {
                  "default_dss_value": 100.0,
                  "custom_dss_value": 100.0,
                  "custom_resolution_mode": 1,
                  "default_dfs_value": 120.0,
                  "custom_dfs_value": 120.0,
                  "custom_dfs_mode": 1,
                  "custom_siop_mode": 1,
                  "feature_flags": {
                    "resolution": {"using_pkg_value": false},
                    "dfs": {"using_pkg_value": false},
                    "siop_mode": {"using_pkg_value": false}
                  }
                },
                "com.miHoYo.GI.samsung": {
                  "default_dss_value": 61.48,
                  "custom_dss_value": 100.0,
                  "custom_resolution_mode": 1,
                  "default_dfs_value": 120.0,
                  "custom_dfs_value": 120.0,
                  "custom_dfs_mode": 1,
                  "custom_siop_mode": 1,
                  "feature_flags": {
                    "resolution": {"using_pkg_value": false},
                    "dfs": {"using_pkg_value": false},
                    "siop_mode": {"using_pkg_value": false}
                  }
                },
                "sh.ppy.osulazer": {
                  "default_dss_value": 100.0,
                  "custom_dss_value": 80.0,
                  "custom_resolution_mode": 4,
                  "default_dfs_value": 120.0,
                  "custom_dfs_value": 20.0,
                  "custom_dfs_mode": 4,
                  "custom_siop_mode": 0,
                  "feature_flags": {
                    "resolution": {"using_pkg_value": true},
                    "dfs": {"using_pkg_value": true},
                    "siop_mode": {"using_pkg_value": true}
                  }
                }
              }
            }
        """.trimIndent()

        val liveDss = mapOf(
            "com.alpha.clean" to 100f,
            "com.miHoYo.GI.samsung" to 61.48f,
            "sh.ppy.osulazer" to 80f,
        )
        val (global, games) = GosParser.parseSnapshot(
            snapshotJson = snapshot,
            liveDssByPackage = liveDss,
            autoTempRaw = 0,
            secureAllowMoreHeat = 30,
            labelResolver = {
                when (it) {
                    "com.alpha.clean" -> "Alpha Clean"
                    "com.miHoYo.GI.samsung" -> "Genshin Impact"
                    "sh.ppy.osulazer" -> "osu!lazer"
                    else -> it
                }
            },
        )

        assertNotNull(global)
        assertEquals(GosSiopMode.PERFORMANCE, global.siopMode)
        assertTrue(global.ipmForced)
        assertTrue(global.ipmEnabled)
        assertEquals(0, global.allowMoreHeatValue)
        assertEquals(30, global.effectiveAllowMoreHeatValue)
        assertTrue(global.allowMoreHeatEnabled)
        assertEquals(GosAutoTempMode.OFF, global.autoTempControl)
        assertEquals(listOf(120f, 120f, 120f, 30f), global.eachModeDfs)

        assertEquals(3, games.size)
        // Downscaled/capped games come before Alpha Clean even alphabetically.
        assertEquals("Genshin Impact", games[0].appLabel)
        assertTrue(games[0].isDownscaled)
        assertTrue(games[0].isGosForcedDownscale)
        assertFalse(games[0].isUserCustomDownscale)
        assertFalse(games[0].isFpsCapped)
        assertEquals(61.48f, games[0].effectiveDssPercent, 0.01f)

        assertEquals("osu!lazer", games[1].appLabel)
        assertTrue(games[1].isDownscaled)
        assertFalse(games[1].isGosForcedDownscale)
        assertTrue(games[1].isUserCustomDownscale)
        assertTrue(games[1].isFpsCapped)
        assertEquals(20f, games[1].effectiveFpsCap, 0.01f)
        assertEquals(GosSiopMode.BALANCED, games[1].customSiopMode)

        assertEquals("Alpha Clean", games[2].appLabel)
        assertFalse(games[2].isDownscaled)
        assertFalse(games[2].isFpsCapped)
    }

    @Test
    fun extractsBase64PayloadAndErrorsCleanly() {
        val raw = """{"siop_mode":1}"""
        val b64 = Base64.encodeToString(raw.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val stdout = "noise line\nGOS_OK:$b64\ntrailing"
        assertEquals(raw, GosParser.extractIpcPayload(stdout))
        assertEquals("bindService returned false", GosParser.extractIpcError("", "GOS_ERR:bindService returned false\n"))
    }
}
