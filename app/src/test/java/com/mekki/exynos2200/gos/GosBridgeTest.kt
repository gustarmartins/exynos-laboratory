package com.mekki.exynos2200.gos

import android.util.Base64
import com.mekki.exynos2200.root.CommandResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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
    fun parsesSnapshotAndKeepsStableAlphabeticalOrderWhenGamesAreModified() {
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
        // Stable alphabetical order by display label so modifying a game never jumps it out of view.
        assertEquals("Alpha Clean", games[0].appLabel)
        assertFalse(games[0].isDownscaled)
        assertFalse(games[0].isFpsCapped)

        assertEquals("Genshin Impact", games[1].appLabel)
        assertTrue(games[1].isDownscaled)
        assertTrue(games[1].isGosForcedDownscale)
        assertFalse(games[1].isUserCustomDownscale)
        assertFalse(games[1].isFpsCapped)
        assertEquals(61.48f, games[1].effectiveDssPercent, 0.01f)

        assertEquals("osu!lazer", games[2].appLabel)
        assertTrue(games[2].isDownscaled)
        assertFalse(games[2].isGosForcedDownscale)
        assertTrue(games[2].isUserCustomDownscale)
        assertTrue(games[2].isFpsCapped)
        assertEquals(20f, games[2].effectiveFpsCap, 0.01f)
        assertEquals(GosSiopMode.BALANCED, games[2].customSiopMode)
    }

    @Test
    fun extractsBase64PayloadAndErrorsCleanly() {
        val raw = """{"siop_mode":1}"""
        val b64 = Base64.encodeToString(raw.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val stdout = "noise line\nGOS_OK:$b64\ntrailing"
        assertEquals(raw, GosParser.extractIpcPayload(stdout))
        assertEquals("bindService returned false", GosParser.extractIpcError("", "GOS_ERR:bindService returned false\n"))
    }

    @Test
    fun allowMoreHeatWritesSecureSettingBeforeGosSyncAndToggleReportsHumanLabel() = runBlocking {
        val executed = mutableListOf<String>()
        val okReply = Base64.encodeToString("""{"successful":true}""".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val fakeRunner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                executed += command
                return CommandResult(0, "GOS_OK:$okReply\n", "")
            }
            override suspend fun run(lane: ShellLane, command: String): CommandResult = run(command)
        }
        val bridge = GosBridge(RuntimeEnvironment.getApplication(), fakeRunner)

        val heatRes = bridge.setAllowMoreHeat(true)
        assertTrue(heatRes.ok)
        assertTrue(heatRes.message.contains("+3°C"))
        val heatCmd = executed.last()
        val secureIdx = heatCmd.indexOf("settings put secure allow_more_heat_value 30")
        val syncIdx = heatCmd.indexOf("MainIntentService --ei type 9")
        assertTrue(secureIdx in 0 until syncIdx, "Secure setting must be written before GOS sync/reload")
        assertTrue(heatCmd.contains("GameIntentService --ei type 1"), "Should reload foreground game live")

        val toggleRes = bridge.toggleGlobalFeatureFlag(
            GosFeatureFlag(
                name = "ipm",
                available = true,
                forced = true,
                inherited = false,
                enabledByServer = true,
                enabledByUser = false,
            ),
        )
        assertTrue(toggleRes.ok)
        assertEquals("ipm → OFF", toggleRes.message)
    }

    @Test
    fun uncappedFpsDisablesDfsLimiterAndPowerPresetsWriteExpectedFlags() = runBlocking {
        val payloads = mutableListOf<String>()
        val okReply = Base64.encodeToString("""{"successful":true}""".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val fakeRunner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                // Capture decoded JSON payload argument passed to GosIpcHelper write
                val regex = Regex("""write "[^"]+" '[^']+' '([^']+)'""")
                regex.find(command)?.groupValues?.get(1)?.let { b64 ->
                    payloads += String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8)
                }
                return CommandResult(0, "GOS_OK:$okReply\n", "")
            }
            override suspend fun run(lane: ShellLane, command: String): CommandResult = run(command)
        }
        val bridge = GosBridge(RuntimeEnvironment.getApplication(), fakeRunner)

        // Uncapped (null or 120) must disable DFS limiter so Game Booster doesn't clamp to 60 FPS
        val uncapped = bridge.setGameFpsCap("com.supercell.brawlstars", null)
        assertTrue(uncapped.ok)
        assertTrue(payloads.last().contains("\"custom_dfs_mode\":1"))
        assertTrue(payloads.last().contains("\"using_pkg_value\":false"))

        val cap60 = bridge.setGameFpsCap("com.supercell.brawlstars", 60f)
        assertTrue(cap60.ok)
        assertTrue(payloads.last().contains("\"custom_dfs_mode\":4"))
        assertTrue(payloads.last().contains("\"custom_dfs_value\":60"))
        assertTrue(payloads.last().contains("\"using_pkg_value\":true"))

        // Misconfigured DFS 120 detection
        val stale = GosGamePolicy(
            packageName = "com.supercell.brawlstars",
            customDfs = 120f,
            dfsMode = 4,
            dfsUsingPkgValue = true,
        )
        assertTrue(stale.isMisconfiguredDfs120)
        assertEquals(60f, stale.effectiveFpsCap, 0.01f)

        // Max Performance preset disables ipm & auto_control while enabling boosts
        val maxPerf = bridge.applyPowerPreset(withFrameBooster = false)
        assertTrue(maxPerf.ok)
        val pMax = payloads.last()
        assertTrue(pMax.contains("\"siop_mode\":1"))
        assertTrue(pMax.contains("\"allow_more_heat_value\":30"))
        assertTrue(pMax.contains("\"ipm\":{\"enabled_by_user\":false,\"override_forced\":true}"))
        assertTrue(pMax.contains("\"tsp\":{\"enabled_by_user\":true"))
        assertTrue(pMax.contains("\"launch_boost\":{\"enabled_by_user\":true"))

        // Max + Frame Booster keeps ipm + gfi ON
        val maxGfi = bridge.applyPowerPreset(withFrameBooster = true)
        assertTrue(maxGfi.ok)
        val pGfi = payloads.last()
        assertTrue(pGfi.contains("\"ipm\":{\"enabled_by_user\":true"))
        assertTrue(pGfi.contains("\"gfi\":{\"enabled_by_user\":true"))

        // Per-game Frame Booster writes Samsung retime policy
        val fb = bridge.setGameFrameBooster("com.miHoYo.GI.samsung", true)
        assertTrue(fb.ok)
        assertTrue(payloads.last().contains("\"mode\\\":\\\"retime\\\"") || payloads.last().contains("\"mode\":\"retime\""))
    }

    @Test
    fun mergeGosReadPreservesExistingStateOnTransientError() {
        val priorGlobal = GosGlobalState(siopMode = GosSiopMode.PERFORMANCE, allowMoreHeatValue = 30)
        val priorGames = listOf(GosGamePolicy(packageName = "com.supercell.brawlstars", appLabel = "Brawl Stars"))
        val saved = GosSavedPrefs(siopMode = GosSiopMode.PERFORMANCE, allowMoreHeat = true, applyOnBoot = true)
        val previous = GosUiState(
            supported = true,
            installed = true,
            enabled = true,
            versionName = "4.3.00.38",
            loadedOnce = true,
            global = priorGlobal,
            games = priorGames,
            savedPrefs = saved,
        )
        val transientFailure = GosUiState(
            supported = true,
            installed = true,
            enabled = true,
            versionName = "4.3.00.38",
            loadedOnce = true,
            global = null,
            games = emptyList(),
            error = "GOS IPC returned no data.",
        )

        val merged = mergeGosRead(previous, transientFailure)
        assertEquals(priorGlobal, merged.global)
        assertEquals(priorGames, merged.games)
        assertEquals("GOS IPC returned no data.", merged.error)
        assertEquals(saved, merged.savedPrefs)
        assertFalse(merged.loading)
    }

    @Test
    fun savedPrefsRoundTripAndBatchReapplyAndSyncBootReplay() = runBlocking {
        val saved = GosSavedPrefs()
            .withPowerPreset(withFrameBooster = false)
            .withToggledFlag(
                GosFeatureFlag(
                    name = "gfi",
                    available = true,
                    inherited = false,
                    forced = false,
                    enabledByServer = false,
                    enabledByUser = false,
                ),
            )
            .copy(applyOnBoot = true)

        val decoded = GosSavedPrefs.fromJson(saved.toJson())
        assertEquals(saved, decoded)
        assertEquals(GosSiopMode.PERFORMANCE, decoded.siopMode)
        assertEquals(true, decoded.allowMoreHeat)
        assertEquals(GosAutoTempMode.OFF, decoded.autoTempControl)
        assertEquals(true, decoded.featureFlags["gfi"]?.enabledByUser)
        assertTrue(decoded.applyOnBoot)
        assertTrue(decoded.overrideCount >= 20)

        val commands = mutableListOf<String>()
        val okReply = Base64.encodeToString("""{"successful":true}""".toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val fakeRunner = object : RootCommandRunner {
            override suspend fun hasRoot() = true
            override suspend fun run(command: String): CommandResult {
                commands += command
                return CommandResult(0, "GOS_OK:$okReply\n", "")
            }
            override suspend fun run(lane: ShellLane, command: String): CommandResult = run(command)
        }
        val bridge = GosBridge(RuntimeEnvironment.getApplication(), fakeRunner)

        val reapplied = bridge.applySavedPrefs(decoded)
        assertTrue(reapplied.ok)
        assertTrue(commands.last().contains("set_global_data"))
        assertTrue(commands.last().contains("settings put secure allow_more_heat_value 30"))
        assertTrue(commands.last().contains("settings put secure game_auto_temperature_control 0"))

        val bootOn = bridge.syncBootReplayFile(decoded)
        assertTrue(bootOn.ok)
        assertTrue(commands.last().contains("/data/adb/exynos2200_perf/gos-boot-replay.conf"))
        assertTrue(commands.last().contains("ENABLED=1"))

        val bootOff = bridge.syncBootReplayFile(decoded.copy(applyOnBoot = false))
        assertTrue(bootOff.ok)
        assertTrue(commands.last().contains("rm -f /data/adb/exynos2200_perf/gos-boot-replay.conf"))
    }
}
