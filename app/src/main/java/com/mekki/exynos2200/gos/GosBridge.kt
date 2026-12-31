package com.mekki.exynos2200.gos

import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import com.mekki.exynos2200.perf.ActionResult
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import org.json.JSONObject
import java.nio.charset.StandardCharsets

internal object GosParser {
    private val gameManagerDssRegex = Regex("""^\s*\d+\s+(OFF|[0-9]+(?:\.[0-9]+)?)\s+\S+\s+(\S+)\s*$""")

    /** Parses `dumpsys gamemanager` `Package Data in SGM` DSS fractions (e.g. `0.6148` -> `61.48f`). */
    fun parseGameManagerDss(dump: String): Map<String, Float> {
        val out = linkedMapOf<String, Float>()
        var inGameSection = false
        for (rawLine in dump.lineSequence()) {
            val line = rawLine.trimEnd()
            if (line.contains("Package Data in SGM")) {
                inGameSection = true
                continue
            }
            if (inGameSection && (line.startsWith("  SecGameFamily:") || line.startsWith("App Category"))) {
                break
            }
            if (!inGameSection) continue
            val m = gameManagerDssRegex.matchEntire(line) ?: continue
            val dssToken = m.groupValues[1]
            val pkg = m.groupValues[2]
            if (dssToken == "OFF") {
                out[pkg] = 100f
            } else {
                val frac = dssToken.toFloatOrNull()
                if (frac != null && frac > 0f) {
                    val pct = if (frac <= 1.05f) frac * 100f else frac
                    out[pkg] = pct.coerceIn(1f, 100f)
                }
            }
        }
        return out
    }

    fun parseCsvFloats(raw: String?): List<Float> =
        raw.orEmpty()
            .split(',')
            .mapNotNull { it.trim().removeSuffix("f").removeSuffix("F").toFloatOrNull() }

    fun parseGlobal(
        json: JSONObject,
        autoTempRaw: Int? = null,
        secureAllowMoreHeat: Int? = null,
    ): GosGlobalState {
        val flagsObj = json.optJSONObject("feature_flags")
        val flags = linkedMapOf<String, GosFeatureFlag>()
        if (flagsObj != null) {
            val keys = flagsObj.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                val f = flagsObj.optJSONObject(name) ?: continue
                flags[name] = GosFeatureFlag(
                    name = name,
                    available = f.optBoolean("available", false),
                    forced = f.optBoolean("forced", false),
                    inherited = f.optBoolean("inherited", false),
                    enabledByServer = f.optBoolean("enabled_by_server", false),
                    enabledByUser = f.optBoolean("enabled_by_user", false),
                )
            }
        }
        val ipmFlag = flags["ipm"]
        val targetTemp = if (json.has("ipm_target_temp")) json.optInt("ipm_target_temp", -1).takeIf { it > 0 } else null
        return GosGlobalState(
            siopMode = GosSiopMode.fromWire(if (json.has("siop_mode")) json.optInt("siop_mode", 1) else null),
            performanceMode = json.optInt("performance_mode", 1),
            allowMoreHeatValue = json.optInt("allow_more_heat_value", 0),
            secureAllowMoreHeatValue = secureAllowMoreHeat,
            allowMoreHeatAvailable = json.optBoolean("allow_more_heat_available", false),
            customResolutionMode = json.optInt("custom_resolution_mode", 1),
            customDss = json.optDouble("custom_dss_value", 100.0).toFloat(),
            eachModeDss = parseCsvFloats(json.optString("each_mode_dss", "")),
            customDfsMode = json.optInt("custom_dfs_mode", 1),
            customDfs = json.optDouble("custom_dfs_value", 120.0).toFloat(),
            eachModeDfs = parseCsvFloats(json.optString("each_mode_dfs", "")),
            ipmEnabled = json.optBoolean("ipm", ipmFlag?.effectiveEnabled ?: false),
            ipmForced = ipmFlag?.forced ?: false,
            ipmTargetTempDeciC = targetTemp,
            autoTempControl = GosAutoTempMode.fromWire(autoTempRaw),
            deviceName = json.optString("device_name", ""),
            featureFlags = flags,
        )
    }

    fun parseGame(
        packageName: String,
        json: JSONObject,
        appLabel: String = packageName,
        liveDssPercent: Float? = null,
    ): GosGamePolicy {
        val flags = json.optJSONObject("feature_flags")
        val resFlag = flags?.optJSONObject("resolution")
        val dfsFlag = flags?.optJSONObject("dfs")
        val siopFlag = flags?.optJSONObject("siop_mode")
        val gfiFlag = flags?.optJSONObject("gfi")
        val gfiUsingPkg = gfiFlag?.optBoolean("using_pkg_value", false) ?: false
        val gfiUserOn = gfiFlag?.optBoolean("enabled_by_user", false) ?: false
        val gfiPolicyOn = json.optBoolean("gfi_policy_enabled", false)
        return GosGamePolicy(
            packageName = packageName,
            appLabel = appLabel,
            defaultDss = json.optDouble("default_dss_value", 100.0).toFloat(),
            customDss = json.optDouble("custom_dss_value", 100.0).toFloat(),
            liveGameManagerDss = liveDssPercent,
            resolutionMode = json.optInt("custom_resolution_mode", 1),
            resolutionUsingPkgValue = resFlag?.optBoolean("using_pkg_value", false) ?: false,
            defaultDfs = json.optDouble("default_dfs_value", 120.0).toFloat(),
            customDfs = json.optDouble("custom_dfs_value", 120.0).toFloat(),
            dfsMode = json.optInt("custom_dfs_mode", 1),
            dfsUsingPkgValue = dfsFlag?.optBoolean("using_pkg_value", false) ?: false,
            customSiopMode = GosSiopMode.fromWire(
                if (json.has("custom_siop_mode")) json.optInt("custom_siop_mode", 1) else null,
            ),
            siopUsingPkgValue = siopFlag?.optBoolean("using_pkg_value", false) ?: false,
            packagePerformanceMode = json.optInt("performance_mode", 1),
            gfiUsingPkgValue = gfiUsingPkg,
            gfiEnabled = (gfiUsingPkg && gfiUserOn) || gfiPolicyOn,
            allowMoreHeatValue = json.optInt("allow_more_heat_value", 0),
            cpuMaxLevel = json.optInt("cpu_max_level", 4).coerceIn(1, 4),
            gpuMaxLevel = json.optInt("gpu_max_level", 4).coerceIn(1, 4),
            eachModeTargetShortSide = json.optString("each_mode_target_short_side", ""),
        )
    }

    fun parseSnapshot(
        snapshotJson: String,
        liveDssByPackage: Map<String, Float> = emptyMap(),
        autoTempRaw: Int? = null,
        secureAllowMoreHeat: Int? = null,
        labelResolver: (String) -> String = { it },
    ): Pair<GosGlobalState?, List<GosGamePolicy>> {
        val root = JSONObject(snapshotJson)
        val global = root.optJSONObject("global")?.let {
            parseGlobal(it, autoTempRaw = autoTempRaw, secureAllowMoreHeat = secureAllowMoreHeat)
        }
        val pkgsObj = root.optJSONObject("packages")
        val games = mutableListOf<GosGamePolicy>()
        if (pkgsObj != null) {
            val keys = pkgsObj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val obj = pkgsObj.optJSONObject(pkg) ?: continue
                games += parseGame(
                    packageName = pkg,
                    json = obj,
                    appLabel = labelResolver(pkg),
                    liveDssPercent = liveDssByPackage[pkg],
                )
            }
        }
        games.sortWith(
            compareBy<GosGamePolicy> { it.appLabel.lowercase() }
                .thenBy { it.packageName.lowercase() },
        )
        return global to games
    }

    fun extractIpcPayload(stdout: String): String? {
        val line = stdout.lineSequence().firstOrNull { it.startsWith("GOS_OK:") } ?: return null
        val b64 = line.removePrefix("GOS_OK:").trim()
        if (b64.isEmpty()) return ""
        return runCatching {
            String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun extractIpcError(stdout: String, stderr: String): String? {
        val combined = "$stderr\n$stdout"
        return combined.lineSequence()
            .firstOrNull { it.startsWith("GOS_ERR:") }
            ?.removePrefix("GOS_ERR:")
            ?.trim()
    }
}

class GosBridge(
    private val context: Context,
    private val runner: RootCommandRunner,
) {
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private val gosDbPath = "/data/data/com.samsung.android.game.gos/databases/gos-db.db"

    private fun appProcessCmd(helperArgs: String): String {
        val apkPath = shellQuote(context.applicationInfo.sourceDir)
        return "unset LD_LIBRARY_PATH LD_PRELOAD; CLASSPATH=$apkPath /system/bin/app_process /system/bin ${GosIpcHelper::class.java.name} $helperArgs 2>&1"
    }

    private fun snapshotDbCommand(): String = """
        DB=$gosDbPath
        if [ ! -f "${'$'}DB" ]; then
            echo "GOS_ERR:GOS database not found"
        else
            TMP="/data/local/tmp/.exynos_gos_ro_${'$'}${'$'}"
            rm -rf "${'$'}TMP" && mkdir -p "${'$'}TMP"
            cp "${'$'}DB"* "${'$'}TMP/" 2>/dev/null || cp "${'$'}DB" "${'$'}TMP/gos-db.db"
            ${appProcessCmd("snapshot \"${'$'}TMP/gos-db.db\"")}
            rm -rf "${'$'}TMP"
        fi
    """.trimIndent()

    private val sgmPackageAwk =
        "awk '/Package Data in SGM/{f=1} /SecGameFamily:|App Category/{if(f) exit} f{print}'"

    private fun writeDbAndSyncCommand(
        command: String,
        payloadB64: String,
        preSyncCmd: String? = null,
        reloadPkg: String? = null,
        reloadForegroundGame: Boolean = false,
    ): String {
        val reloadSnippet = when {
            reloadPkg != null -> """
                FG_PKG=${'$'}(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity | sed -n 's/.* u[0-9][0-9]* \([^\/ ]*\)\/.*/\1/p')
                if [ "${'$'}FG_PKG" = ${shellQuote(reloadPkg)} ]; then
                    am startservice -n com.samsung.android.game.gos/.service.GameIntentService --ei type 1 --es pkgName "${'$'}FG_PKG" >/dev/null 2>&1 || true
                    sleep 0.15
                    am startservice -n com.samsung.android.game.gos/.service.GameIntentService --ei type 0 --es pkgName "${'$'}FG_PKG" >/dev/null 2>&1 || true
                fi
            """.trimIndent()
            reloadForegroundGame -> """
                FG_PKG=${'$'}(dumpsys activity activities 2>/dev/null | grep -m1 topResumedActivity | sed -n 's/.* u[0-9][0-9]* \([^\/ ]*\)\/.*/\1/p')
                if [ -n "${'$'}FG_PKG" ] && dumpsys gamemanager 2>/dev/null | $sgmPackageAwk | grep -Fq " ${'$'}FG_PKG"; then
                    am startservice -n com.samsung.android.game.gos/.service.GameIntentService --ei type 1 --es pkgName "${'$'}FG_PKG" >/dev/null 2>&1 || true
                    sleep 0.15
                    am startservice -n com.samsung.android.game.gos/.service.GameIntentService --ei type 0 --es pkgName "${'$'}FG_PKG" >/dev/null 2>&1 || true
                fi
            """.trimIndent()
            else -> ""
        }
        return """
        DB=$gosDbPath
        if [ ! -f "${'$'}DB" ]; then
            echo "GOS_ERR:GOS database not found"
        else
            OWNER=${'$'}(stat -c '%u:%g' "${'$'}DB" 2>/dev/null || true)
            ${appProcessCmd("write \"${'$'}DB\" ${shellQuote(command)} ${shellQuote(payloadB64)}")}
            if [ -n "${'$'}OWNER" ]; then
                chown "${'$'}OWNER" "${'$'}DB"* 2>/dev/null || true
            fi
            ${preSyncCmd.orEmpty()}
            am startservice -n com.samsung.android.game.gos/.service.MainIntentService --ei type 9 >/dev/null 2>&1 || true
            $reloadSnippet
            sleep 0.45
        fi
        """.trimIndent()
    }

    private fun resolveAppLabel(packageName: String): String = runCatching {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() } ?: packageName
    }.getOrDefault(packageName)

    private fun readGosPackageMeta(): Triple<Boolean, Boolean, String?> = runCatching {
        val pm = context.packageManager
        val pkgInfo = pm.getPackageInfo("com.samsung.android.game.gos", 0)
        val enabled = pkgInfo.applicationInfo?.enabled ?: true
        Triple(true, enabled, pkgInfo.versionName)
    }.getOrElse {
        if (it is PackageManager.NameNotFoundException) Triple(false, false, null)
        else Triple(false, false, null)
    }

    suspend fun readState(): GosUiState {
        val (installed, enabled, versionName) = readGosPackageMeta()
        if (!installed) {
            return GosUiState(supported = false, installed = false, enabled = false, loadedOnce = true)
        }
        if (!enabled) {
            return GosUiState(
                supported = true,
                installed = true,
                enabled = false,
                versionName = versionName,
                loadedOnce = true,
                error = "Game Optimizing Service is disabled on this device.",
            )
        }
        val cmd = buildString {
            appendLine("echo '===IPC==='")
            appendLine(snapshotDbCommand())
            appendLine("echo '===AUTOTEMP==='")
            appendLine("settings get secure game_auto_temperature_control 2>/dev/null || true")
            appendLine("echo '===MOREHEAT==='")
            appendLine("settings get secure allow_more_heat_value 2>/dev/null || true")
            appendLine("echo '===SGM==='")
            appendLine("dumpsys gamemanager 2>/dev/null | $sgmPackageAwk || true")
        }
        var res = runner.run(ShellLane.CONTROL, cmd)
        var out = res.stdout
        var ipcSection = out.substringAfter("===IPC===", out).substringBefore("===AUTOTEMP===")
        var payload = GosParser.extractIpcPayload(ipcSection)
        if (payload.isNullOrBlank()) {
            // Retry once after a brief pause in case GOS was mid-WAL checkpoint or shell restarted.
            kotlinx.coroutines.delay(350L)
            res = runner.run(ShellLane.CONTROL, cmd)
            out = res.stdout
            ipcSection = out.substringAfter("===IPC===", out).substringBefore("===AUTOTEMP===")
            payload = GosParser.extractIpcPayload(ipcSection)
        }
        val autoTempSection = out.substringAfter("===AUTOTEMP===", "").substringBefore("===MOREHEAT===").trim()
        val moreHeatSection = out.substringAfter("===MOREHEAT===", "").substringBefore("===SGM===").trim()
        val sgmSection = out.substringAfter("===SGM===", "")

        val autoTempRaw = autoTempSection.lineSequence().firstOrNull()?.trim()?.toIntOrNull()
        val secureAllowMoreHeat = moreHeatSection.lineSequence().firstOrNull()?.trim()?.toIntOrNull()
        val liveDss = GosParser.parseGameManagerDss(sgmSection)
        if (payload.isNullOrBlank()) {
            val err = GosParser.extractIpcError(ipcSection, res.stderr)
                ?: res.stderr.trim().ifEmpty { "GOS IPC returned no data." }
            return GosUiState(
                supported = true,
                installed = true,
                enabled = true,
                versionName = versionName,
                loadedOnce = true,
                error = err,
            )
        }
        return runCatching {
            val (global, games) = GosParser.parseSnapshot(
                snapshotJson = payload,
                liveDssByPackage = liveDss,
                autoTempRaw = autoTempRaw,
                secureAllowMoreHeat = secureAllowMoreHeat,
                labelResolver = ::resolveAppLabel,
            )
            GosUiState(
                supported = true,
                installed = true,
                enabled = true,
                versionName = versionName,
                loadedOnce = true,
                global = global,
                games = games,
                error = null,
            )
        }.getOrElse { e ->
            GosUiState(
                supported = true,
                installed = true,
                enabled = true,
                versionName = versionName,
                loadedOnce = true,
                error = "Failed to parse GOS state: ${e.message}",
            )
        }
    }

    private suspend fun callGos(
        command: String,
        payload: JSONObject,
        preSyncCmd: String? = null,
        reloadPkg: String? = null,
        reloadForegroundGame: Boolean = false,
        successMessage: String? = null,
    ): ActionResult {
        val b64 = Base64.encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val res = runner.run(
            ShellLane.CONTROL,
            writeDbAndSyncCommand(
                command = command,
                payloadB64 = b64,
                preSyncCmd = preSyncCmd,
                reloadPkg = reloadPkg,
                reloadForegroundGame = reloadForegroundGame,
            ),
        )
        val reply = GosParser.extractIpcPayload(res.stdout)
        if (reply == null) {
            val err = GosParser.extractIpcError(res.stdout, res.stderr)
                ?: res.stderr.trim().ifEmpty { "GOS command $command failed." }
            return ActionResult.error(err)
        }
        val json = runCatching { JSONObject(reply) }.getOrNull()
        if (json != null && json.has("successful") && !json.optBoolean("successful", true)) {
            val comment = json.optString("comment", "").ifBlank { "GOS rejected $command." }
            return ActionResult.error(comment)
        }
        return ActionResult.success(successMessage ?: reply)
    }

    suspend fun setGlobalSiopMode(mode: GosSiopMode): ActionResult {
        val payload = JSONObject().put("siop_mode", mode.wireValue)
        return callGos("set_global_data", payload, reloadForegroundGame = true)
    }

    suspend fun setAllowMoreHeat(enabled: Boolean): ActionResult {
        val value = if (enabled) 30 else 0
        val payload = JSONObject()
            .put("allow_more_heat_value", value)
            .put(
                "feature_flags",
                JSONObject().put(
                    "allow_more_heat",
                    JSONObject().put("enabled_by_user", enabled),
                ),
            )
        return callGos(
            command = "set_global_data",
            payload = payload,
            preSyncCmd = "settings put secure allow_more_heat_value $value 2>/dev/null || true",
            reloadForegroundGame = true,
            successMessage = if (enabled) "Alternate thermal headroom (+3°C) enabled." else "Alternate thermal headroom turned off.",
        )
    }

    suspend fun setAutoTempControl(mode: GosAutoTempMode): ActionResult {
        val res = runner.run(
            ShellLane.CONTROL,
            "settings put secure game_auto_temperature_control ${mode.wireValue} && settings get secure game_auto_temperature_control",
        )
        val readback = res.stdout.trim().toIntOrNull()
        return if (res.isSuccess && readback == mode.wireValue) {
            ActionResult.success("Updated Game Auto Temperature Control.")
        } else {
            ActionResult.error(res.stderr.trim().ifEmpty { "Failed to update game_auto_temperature_control." })
        }
    }

    suspend fun setGameResolution(packageName: String, dssPercent: Float?): ActionResult {
        val resFlag = JSONObject()
            .put("enabled_by_user", true)
            .put("using_pkg_value", dssPercent != null)
        val payload = JSONObject()
            .put("package_name", packageName)
            .put("feature_flags", JSONObject().put("resolution", resFlag))
        if (dssPercent != null) {
            payload.put("custom_dss_value", dssPercent.coerceIn(1f, 100f).toDouble())
            payload.put("custom_resolution_mode", 4)
        } else {
            payload.put("custom_resolution_mode", 1)
        }
        return callGos("set_package_data", payload)
    }

    suspend fun setGameFpsCap(packageName: String, fps: Float?): ActionResult {
        // Samsung DFS (custom_dfs_mode=4) is strictly a downward limiter (20..60 FPS in Game Booster).
        // For uncapped / native 120 Hz, DFS must be OFF (custom_dfs_mode=1, using_pkg_value=false).
        val capActive = fps != null && fps < 119.5f
        val dfsFlag = JSONObject()
            .put("enabled_by_user", true)
            .put("using_pkg_value", capActive)
        val payload = JSONObject()
            .put("package_name", packageName)
            .put("feature_flags", JSONObject().put("dfs", dfsFlag))
        if (capActive) {
            payload.put("custom_dfs_value", fps!!.coerceIn(20f, 60f).toDouble())
            payload.put("custom_dfs_mode", 4)
        } else {
            payload.put("custom_dfs_value", 120.0)
            payload.put("custom_dfs_mode", 1)
        }
        return callGos(
            command = "set_package_data",
            payload = payload,
            reloadPkg = packageName,
            successMessage = if (capActive) "FPS cap set to ${fps!!.toInt()} FPS." else "DFS cap disabled (uncapped native refresh).",
        )
    }

    suspend fun setGameSiopMode(packageName: String, mode: GosSiopMode?): ActionResult {
        val siopFlag = JSONObject()
            .put("enabled_by_user", true)
            .put("using_pkg_value", mode != null)
        val payload = JSONObject()
            .put("package_name", packageName)
            .put("feature_flags", JSONObject().put("siop_mode", siopFlag))
        if (mode != null) {
            payload.put("custom_siop_mode", mode.wireValue)
        } else {
            payload.put("sync_global_performance_mode", true)
        }
        return callGos("set_package_data", payload, reloadPkg = packageName)
    }

    suspend fun setGameFrameBooster(packageName: String, enabled: Boolean): ActionResult {
        val gfiFlag = JSONObject()
            .put("enabled_by_user", enabled)
            .put("using_pkg_value", enabled)
        val gfiPolicyJson = if (enabled) {
            """{"enabled":true,"mode":"retime","smart_delay":true,"target_dfs":60,"game_fps_limit":60,"dfs_offset":{"enabled":true,"value":10,"smoothness":0.8,"minimum":15,"maximum":60},"gfps_offset":{"enabled":false}}"""
        } else {
            """{"enabled":false}"""
        }
        val payload = JSONObject()
            .put("package_name", packageName)
            .put("gfi_policy", gfiPolicyJson)
            .put("feature_flags", JSONObject().put("gfi", gfiFlag))
        return callGos(
            command = "set_package_data",
            payload = payload,
            reloadPkg = packageName,
            successMessage = if (enabled) "Frame booster (GFI retime) enabled — restart game to apply." else "Frame booster disabled.",
        )
    }

    suspend fun applyPowerPreset(withFrameBooster: Boolean): ActionResult {
        fun flag(on: Boolean, overrideForced: Boolean = false) = JSONObject()
            .put("enabled_by_user", on)
            .put("override_forced", overrideForced)

        val flags = JSONObject()
            .put("ipm", flag(on = withFrameBooster, overrideForced = !withFrameBooster))
            .put("gfi", flag(on = withFrameBooster))
            .put("auto_control", flag(on = false, overrideForced = true))
            .put("allow_more_heat", flag(on = true))
            .put("launch_boost", flag(on = true))
            .put("resume_boost", flag(on = true))
            .put("tsp", flag(on = true))
            .put("boost_touch", flag(on = true))
            .put("vrr", flag(on = true))
            .put("iff", flag(on = true))
            .put("external_sdk", flag(on = true))
            .put("clear_bg_process", flag(on = true))
            .put("gallery_cmh_stop", flag(on = true))
            .put("md_switch_wifi", flag(on = true))
            .put("resolution", flag(on = true))
            .put("dfs", flag(on = true))
            .put("siop_mode", flag(on = true))

        val payload = JSONObject()
            .put("siop_mode", GosSiopMode.PERFORMANCE.wireValue)
            .put("allow_more_heat_value", 30)
            .put("feature_flags", flags)

        val preSync = """
            settings put secure allow_more_heat_value 30 2>/dev/null || true
            settings put secure game_auto_temperature_control 0 2>/dev/null || true
        """.trimIndent()

        val msg = if (withFrameBooster) {
            "Applied Max + Frame Booster (Performance, +3°C, TSP/Launch/IFF boosts, SPA + GFI ON)."
        } else {
            "Applied Max Performance (Performance, +3°C, Auto Temp OFF, SPA/IPM OFF, TSP/Launch/IFF boosts ON)."
        }
        return callGos(
            command = "set_global_data",
            payload = payload,
            preSyncCmd = preSync,
            reloadForegroundGame = true,
            successMessage = msg,
        )
    }

    suspend fun toggleGlobalFeatureFlag(flag: GosFeatureFlag): ActionResult {
        if (!flag.available) {
            return ActionResult.error("${flag.name} is not available on this device.")
        }
        val nextEnabled = !flag.effectiveEnabled
        val entry = JSONObject()
            .put("enabled_by_user", nextEnabled)
            .put("override_forced", flag.forced)
        val payload = JSONObject().put(
            "feature_flags",
            JSONObject().put(flag.name, entry),
        )
        return callGos(
            command = "set_global_data",
            payload = payload,
            reloadForegroundGame = true,
            successMessage = "${flag.name} → ${if (nextEnabled) "ON" else "OFF"}",
        )
    }

    suspend fun applySavedPrefs(prefs: GosSavedPrefs): ActionResult {
        if (!prefs.hasAny) {
            return ActionResult.error("No saved GOS preferences to reapply.")
        }
        val payload = prefs.toSetGlobalPayload()
        val preSyncLines = buildList {
            prefs.allowMoreHeat?.let { on ->
                add("settings put secure allow_more_heat_value ${if (on) 30 else 0} 2>/dev/null || true")
            }
            prefs.autoTempControl?.let { mode ->
                add("settings put secure game_auto_temperature_control ${mode.wireValue} 2>/dev/null || true")
            }
        }
        if (payload.length() == 0) {
            val mode = prefs.autoTempControl ?: return ActionResult.error("No saved GOS preferences to reapply.")
            return setAutoTempControl(mode)
        }
        return callGos(
            command = "set_global_data",
            payload = payload,
            preSyncCmd = preSyncLines.joinToString("\n").ifBlank { null },
            reloadForegroundGame = true,
            successMessage = "Reapplied ${prefs.overrideCount} saved GOS preference(s).",
        )
    }

    suspend fun syncBootReplayFile(prefs: GosSavedPrefs): ActionResult {
        val replayPath = "/data/adb/exynos2200_perf/gos-boot-replay.conf"
        if (!prefs.applyOnBoot || !prefs.hasAny) {
            val res = runner.run(ShellLane.CONTROL, "rm -f $replayPath")
            return if (res.isSuccess) ActionResult.success("GOS boot replay disabled.")
            else ActionResult.error(res.stderr.trim().ifEmpty { "Failed to clear GOS boot replay." })
        }
        val payload = prefs.toSetGlobalPayload()
        val b64 = if (payload.length() > 0) {
            Base64.encodeToString(payload.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        } else ""
        val apkPath = context.applicationInfo.sourceDir
        val allowMoreHeat = prefs.allowMoreHeat?.let { if (it) "30" else "0" }.orEmpty()
        val autoTemp = prefs.autoTempControl?.wireValue?.toString().orEmpty()
        val cmd = """
            DIR=/data/adb/exynos2200_perf
            mkdir -p "${'$'}DIR" && chmod 700 "${'$'}DIR"
            TMP="${'$'}DIR/.gos-boot-replay.tmp.${'$'}${'$'}"
            {
                printf 'ENABLED=1\n'
                printf 'APK_PATH=%s\n' ${shellQuote(apkPath)}
                printf 'PAYLOAD_B64=%s\n' ${shellQuote(b64)}
                printf 'ALLOW_MORE_HEAT=%s\n' ${shellQuote(allowMoreHeat)}
                printf 'AUTO_TEMP=%s\n' ${shellQuote(autoTemp)}
            } > "${'$'}TMP" && chmod 600 "${'$'}TMP" && mv -f "${'$'}TMP" $replayPath
        """.trimIndent()
        val res = runner.run(ShellLane.CONTROL, cmd)
        return if (res.isSuccess) ActionResult.success("Saved GOS preferences will reapply on boot.")
        else ActionResult.error(res.stderr.trim().ifEmpty { "Failed to save GOS boot replay." })
    }
}
