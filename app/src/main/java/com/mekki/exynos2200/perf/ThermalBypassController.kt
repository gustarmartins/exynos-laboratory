package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import android.content.Context
import android.provider.Settings
import com.mekki.exynos2200.xposed.SdhmsHookContract
import com.mekki.exynos2200.ThermalWatch
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import com.mekki.exynos2200.root.shellQuote
import org.json.JSONObject

class ThermalBypassController(
    private val context: Context,
    private val runner: RootCommandRunner,
) {
    companion object {
        private const val PREFS_NAME = "exynos2200_thermal_bypass"
        private const val KEY_CPU_TMU = "cpu_tmu"
        private const val KEY_GPU_TMU = "gpu_tmu"
        private const val KEY_AUX_TMU = "aux_tmu"
        private const val KEY_DIRECT_LIMITS = "direct_limits"
        private const val KEY_WATCHDOG = "watchdog"
        private const val KEY_BAT_LIMIT_C = "bat_limit_c"
        private const val KEY_SOC_LIMIT_C = "soc_limit_c"
        private const val KEY_CHARGING_GUARD = "charging_guard"
        private const val KEY_CHARGE_BAT_MAX_C = "charge_bat_max_c"
        private const val KEY_WARNING_ACK = "warning_ack"

        val BATTERY_LIMIT_OPTIONS_C = listOf(45, 48, 50, 0)
        val SOC_LIMIT_OPTIONS_C = listOf(95, 100, 105, 0)
        val CHARGE_BAT_MAX_OPTIONS_C = listOf(42, 43, 45)

        private fun parseStringList(arr: org.json.JSONArray?): List<String> = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        }

        internal fun parseStatusJson(
            raw: String,
            saved: ThermalBypassState,
        ): ThermalBypassState? {
            val trimmed = raw.trim()
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            return runCatching {
                val obj = JSONObject(trimmed.substring(start, end + 1))
                if (obj.optInt("schema") !in 1..2 || obj.optString("boot").isBlank() ||
                    obj.opt("active") !is Boolean || obj.optJSONArray("disabled_zones") == null) return null
                val active = obj.getBoolean("active")
                val zones = parseStringList(obj.optJSONArray("disabled_zones"))
                val orphans = if (active) parseStringList(obj.optJSONArray("orphaned_disabled_zones")) else zones
                val stuckCdevs = parseStringList(obj.optJSONArray("stuck_cdevs"))
                val cpuTmu = if (active) obj.optBoolean("cpu_tmu", saved.cpuTmuBypass) else saved.cpuTmuBypass
                val gpuTmu = if (active) obj.optBoolean("gpu_tmu", saved.gpuTmuBypass) else saved.gpuTmuBypass
                val auxTmu = if (active) obj.optBoolean("aux_tmu", saved.auxTmuBypass) else saved.auxTmuBypass
                val directLimits = if (active) obj.optBoolean("direct_limits", saved.directLimitRelease) else saved.directLimitRelease
                val watchdogEnabled = if (active) obj.optBoolean("watchdog", saved.watchdogEnabled) else saved.watchdogEnabled
                val batLimitC = if (active) obj.optInt("bat_limit_c", saved.watchdogBatMaxC) else saved.watchdogBatMaxC
                val socLimitC = if (active) obj.optInt("soc_limit_c", saved.watchdogSocMaxC) else saved.watchdogSocMaxC
                val watchdogAlive = obj.optBoolean("watchdog_alive", false)
                val chargingGuard = if (active) obj.optBoolean("charging_guard", false) else saved.chargingLrpGuard
                val chargeBatMaxC = if (active) {
                    obj.optInt("charge_bat_max_c", saved.chargingGuardBatMaxC).coerceIn(42, 45)
                } else {
                    saved.chargingGuardBatMaxC.coerceIn(42, 45)
                }
                val chargingGuardActive = obj.optBoolean("charging_guard_active", false)
                val lrpTest = obj.optInt("lrp_test", 0)
                val staleDetected = obj.optBoolean(
                    "stale_state_detected",
                    orphans.isNotEmpty() || (lrpTest != 0 && !watchdogAlive) || (active && watchdogEnabled && !watchdogAlive),
                )
                val tripped = obj.optBoolean("tripped", false)
                val tripReason = obj.optString("trip_reason", "").trim().takeIf { tripped && it.isNotEmpty() }
                val layersCount = if (active) {
                    listOf(cpuTmu, gpuTmu, auxTmu, directLimits).count { it }
                } else 0
                // Controllers before module 1.0.25 list no layers and only know Exynos.
                val layers = obj.optJSONObject("layers")
                fun has(name: String) = layers?.optBoolean(name, false) ?: saved.supported
                saved.copy(
                    supported = layers?.let { has("cpu_tmu") || has("gpu_tmu") || has("aux_tmu") } ?: saved.supported,
                    hasCpuLayer = has("cpu_tmu"),
                    hasGpuLayer = has("gpu_tmu"),
                    hasAuxLayer = has("aux_tmu"),
                    hasDirectLimits = has("direct_limits"),
                    hasChargingGuard = has("charging_guard"),
                    active = active,
                    cpuTmuBypass = cpuTmu,
                    gpuTmuBypass = gpuTmu,
                    auxTmuBypass = auxTmu,
                    directLimitRelease = directLimits,
                    watchdogEnabled = watchdogEnabled,
                    watchdogBatMaxC = batLimitC,
                    watchdogSocMaxC = socLimitC,
                    watchdogAlive = watchdogAlive,
                    chargingLrpGuard = chargingGuard,
                    chargingGuardBatMaxC = chargeBatMaxC,
                    chargingGuardActive = chargingGuardActive,
                    lrpTestValue = lrpTest,
                    activeLayersCount = layersCount,
                    disabledZoneNames = zones,
                    orphanedDisabledZoneNames = orphans,
                    stuckCdevs = stuckCdevs,
                    staleStateDetected = staleDetected,
                    lastTripMessage = tripReason,
                    supportsHeatWarnings = obj.optBoolean("warn_only_supported", false),
                    supportsCameraCpu = obj.optBoolean("camera_cpu_supported", false),
                    liveLimitSession = obj.optString("live_limit_session").takeIf {
                        active && watchdogEnabled && watchdogAlive && it.startsWith("${obj.optString("boot")}:") &&
                            it.substringAfter(':').matches(Regex("[1-9][0-9]*:[1-9][0-9]*"))
                    },
                    warningToken = obj.optString("warning_token").takeIf { active && it.isNotBlank() },
                    heatWarning = obj.optString("warning").takeIf { active && it.isNotBlank() },
                    pauseToken = obj.optString("pause_token").takeIf { !active && it.isNotBlank() },
                )
            }.getOrNull()
        }
    }

    // Until the controller reports layers, assume only Exynos has them.
    private val qualcomm = android.os.Build.SOC_MANUFACTURER.equals("Qualcomm", ignoreCase = true) ||
        android.os.Build.SOC_MODEL.startsWith("SM8", ignoreCase = true) ||
        android.os.Build.BOARD.equals("kalama", ignoreCase = true)

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun loadPreferences(): ThermalBypassState {
        publishChargingLimit(prefs.getInt(KEY_CHARGE_BAT_MAX_C, 43).coerceIn(42, 45))
        return ThermalBypassState(
            supported = !qualcomm,
            active = false,
            cpuTmuBypass = prefs.getBoolean(KEY_CPU_TMU, true),
            gpuTmuBypass = prefs.getBoolean(KEY_GPU_TMU, true),
            auxTmuBypass = prefs.getBoolean(KEY_AUX_TMU, false),
            directLimitRelease = prefs.getBoolean(KEY_DIRECT_LIMITS, true),
            watchdogEnabled = prefs.getBoolean(KEY_WATCHDOG, true),
            watchdogBatMaxC = prefs.getInt(KEY_BAT_LIMIT_C, 48),
            watchdogSocMaxC = prefs.getInt(KEY_SOC_LIMIT_C, 100),
            chargingLrpGuard = prefs.getBoolean(KEY_CHARGING_GUARD, false),
            chargingGuardBatMaxC = prefs.getInt(KEY_CHARGE_BAT_MAX_C, 43).coerceIn(42, 45),
            acknowledgedWarning = prefs.getBoolean(KEY_WARNING_ACK, false),
        )
    }

    fun savePreferences(state: ThermalBypassState) {
        prefs.edit()
            .putBoolean(KEY_CPU_TMU, state.cpuTmuBypass)
            .putBoolean(KEY_GPU_TMU, state.gpuTmuBypass)
            .putBoolean(KEY_AUX_TMU, state.auxTmuBypass)
            .putBoolean(KEY_DIRECT_LIMITS, state.directLimitRelease)
            .putBoolean(KEY_WATCHDOG, state.watchdogEnabled)
            .putInt(KEY_BAT_LIMIT_C, state.watchdogBatMaxC)
            .putInt(KEY_SOC_LIMIT_C, state.watchdogSocMaxC)
            .putBoolean(KEY_CHARGING_GUARD, state.chargingLrpGuard)
            .putInt(KEY_CHARGE_BAT_MAX_C, state.chargingGuardBatMaxC.coerceIn(42, 45))
            .putBoolean(KEY_WARNING_ACK, state.acknowledgedWarning)
            .apply()
        publishChargingLimit(state.chargingGuardBatMaxC.coerceIn(42, 45))
    }

    // The SDHMS charging hook reads this global so both charging layers release at the same limit.
    // Needs WRITE_SECURE_SETTINGS, which SdhmsBridge grants on its first write.
    private fun publishChargingLimit(limitC: Int) {
        val resolver = context.contentResolver
        val value = limitC.toString()
        try {
            if (Settings.Global.getString(resolver, SdhmsHookContract.KEY_CHARGING_MAX_C) != value) {
                Settings.Global.putString(resolver, SdhmsHookContract.KEY_CHARGING_MAX_C, value)
            }
        } catch (_: SecurityException) {
        } catch (_: IllegalArgumentException) {
        }
    }

    fun acknowledgeWarning(): ThermalBypassState {
        prefs.edit().putBoolean(KEY_WARNING_ACK, true).apply()
        return loadPreferences().copy(acknowledgedWarning = true)
    }

    suspend fun readStatus(moduleActive: Boolean, ctlPath: String): ThermalBypassState? {
        val saved = loadPreferences()
        val cmd = controllerCommand(moduleActive, ctlPath, "status")
        var res = runner.run(ShellLane.THERMAL, cmd)
        if (!res.isSuccess || res.stdout.isBlank()) {
            res = runner.run(ShellLane.BACKGROUND, cmd)
        }
        if (!res.isSuccess) return null
        return parseStatusJson(res.stdout, saved)
    }

    suspend fun reconcile(moduleActive: Boolean, ctlPath: String): ThermalBypassState? {
        val saved = loadPreferences()
        val cmd = controllerCommand(moduleActive, ctlPath, "reconcile")
        val res = runner.run(ShellLane.THERMAL, cmd)
        if (!res.isSuccess) return null
        return parseStatusJson(res.stdout, saved)
    }

    // Shared by the tile and the app. Tracked separately from errors elsewhere in a preset.
    internal suspend fun applyPresetBypass(module: ModuleStatus, target: ThermalBypassState): ActionResult {
        val watch = ThermalWatch(context)
        if (!target.active) {
            val (result, live) = restore(module.active, module.ctlPath, preset = true)
            if (result.ok || !live.active) watch.manualOff()
            return result
        }
        val ticket = watch.beginEnable()
        val (result, live) = apply(module.active, module.ctlPath, target)
        watch.finishEnable(ticket, result.ok && live.active, live.lastTripMessage)
        return result
    }

    suspend fun apply(
        moduleActive: Boolean,
        ctlPath: String,
        config: ThermalBypassState,
        saveConfig: Boolean = true,
    ): Pair<ActionResult, ThermalBypassState> {
        if (saveConfig) savePreferences(config)
        val anyLayer = config.cpuTmuBypass || config.gpuTmuBypass || config.auxTmuBypass || config.directLimitRelease
        if (!anyLayer) {
            return restore(moduleActive, ctlPath)
        }
        val args = buildString {
            append("apply ")
            append(if (config.cpuTmuBypass) "1 " else "0 ")
            append(if (config.gpuTmuBypass) "1 " else "0 ")
            append(if (config.auxTmuBypass) "1 " else "0 ")
            append(if (config.directLimitRelease) "1 " else "0 ")
            append(if (config.watchdogEnabled) "1 " else "0 ")
            append(config.watchdogBatMaxC.coerceIn(0, 60))
            append(' ')
            append(config.watchdogSocMaxC.coerceIn(0, 115))
            append(' ')
            append(if (config.chargingLrpGuard && config.watchdogEnabled) "1 " else "0 ")
            append(config.chargingGuardBatMaxC.coerceIn(42, 45))
            append(' ')
            append(shellQuote(context.packageName))
        }
        val res = runner.run(ShellLane.THERMAL, controllerCommand(moduleActive, ctlPath, args))
        if (!res.isSuccess) {
            val err = res.stderr.ifBlank { res.stdout }.ifBlank { appString(R.string.command_exit, res.exitCode) }
            return ActionResult.error(appString(R.string.bypass_apply_error, controllerMessage(err))) to (readStatus(moduleActive, ctlPath) ?: config.copy(staleStateDetected = true))
        }
        val parsed = parseStatusJson(res.stdout, config)
            ?: return ActionResult.error(appString(R.string.bypass_readback_error)) to config.copy(staleStateDetected = true)
        if (config.watchdogEnabled && (!parsed.watchdogEnabled || !parsed.watchdogAlive)) {
            return ActionResult.error(parsed.lastTripMessage ?: appString(R.string.bypass_arm_error)) to parsed
        }
        if (!config.watchdogEnabled && (parsed.watchdogEnabled || parsed.watchdogAlive || parsed.chargingLrpGuard || parsed.chargingGuardActive)) {
            return ActionResult.error(appString(R.string.bypass_disarm_error)) to parsed
        }
        val wrongLayers = parsed.cpuTmuBypass != config.cpuTmuBypass || parsed.gpuTmuBypass != config.gpuTmuBypass ||
            parsed.auxTmuBypass != config.auxTmuBypass || parsed.directLimitRelease != config.directLimitRelease
        val wrongLimits = config.watchdogEnabled && (parsed.watchdogBatMaxC != config.watchdogBatMaxC ||
            parsed.watchdogSocMaxC != config.watchdogSocMaxC)
        val wantGuard = config.watchdogEnabled && config.chargingLrpGuard
        val wrongGuard = parsed.chargingLrpGuard != wantGuard || (!wantGuard && parsed.chargingGuardActive) ||
            (wantGuard && parsed.chargingGuardBatMaxC != config.chargingGuardBatMaxC)
        if (!parsed.active || parsed.staleStateDetected || wrongLayers || wrongLimits || wrongGuard) {
            return ActionResult.error(parsed.lastTripMessage ?: appString(R.string.bypass_mismatch)) to parsed
        }
        val summary = appString(
            if (parsed.watchdogEnabled) R.string.thermal_bypass_status_active_guarded
            else R.string.thermal_bypass_status_active_unguarded,
            parsed.activeLayersCount,
        )
        return ActionResult.success(summary) to parsed
    }

    internal suspend fun updateLimits(
        module: ModuleStatus,
        previous: ThermalBypassState,
        target: ThermalBypassState,
    ): Pair<ActionResult, ThermalBypassState> {
        val session = previous.liveLimitSession
        val changed = ActionResult.error(appString(R.string.thermal_limits_changed))
        if (!previous.active || !previous.watchdogAlive || previous.staleStateDetected ||
            target.liveLimitSession != session) return changed to previous
        if (session == null) {
            // Older controllers only support a full apply. A session-bound request must not fall back to it
            // once its watchdog has stopped.
            return apply(module.active, module.ctlPath, target, saveConfig = false)
        }
        val prior = "${previous.watchdogBatMaxC}:${previous.watchdogSocMaxC}:${previous.chargingGuardBatMaxC}"
        val args = "limits ${shellQuote(session)} $prior ${target.watchdogBatMaxC} ${target.watchdogSocMaxC} ${target.chargingGuardBatMaxC}"
        val res = runner.run(ShellLane.THERMAL, controllerCommand(module.active, module.ctlPath, args))
        val live = if (res.isSuccess) parseStatusJson(res.stdout, previous) else null
        if (live == null) {
            return changed to (readStatus(module.active, module.ctlPath) ?: previous.copy(staleStateDetected = true))
        }
        if (live.liveLimitSession != session || live.staleStateDetected ||
            live.watchdogBatMaxC != target.watchdogBatMaxC || live.watchdogSocMaxC != target.watchdogSocMaxC ||
            live.chargingLrpGuard != target.chargingLrpGuard || live.chargingGuardBatMaxC != target.chargingGuardBatMaxC) {
            return changed to live
        }
        return ActionResult.success(appString(R.string.thermal_limits_saved)) to live
    }

    internal suspend fun actOnWarning(module: ModuleStatus, token: String, pause: Boolean): ThermalBypassState? {
        val action = if (pause) "pause" else "stop"
        val command = controllerCommand(module.active, module.ctlPath, "$action ${shellQuote(token)}")
        val result = runner.run(ShellLane.THERMAL, command)
        return if (result.isSuccess) parseStatusJson(result.stdout, loadPreferences()) else null
    }

    suspend fun restore(
        moduleActive: Boolean,
        ctlPath: String,
        preset: Boolean = false,
    ): Pair<ActionResult, ThermalBypassState> {
        val saved = loadPreferences()
        val res = runner.run(
            ShellLane.THERMAL,
            controllerCommand(moduleActive, ctlPath, if (preset) "restore preset" else "restore"),
        )
        if (!res.isSuccess) {
            val err = res.stderr.ifBlank { res.stdout }.ifBlank { appString(R.string.command_exit, res.exitCode) }
            return ActionResult.error(appString(R.string.bypass_restore_error, controllerMessage(err))) to (readStatus(moduleActive, ctlPath) ?: saved.copy(staleStateDetected = true))
        }
        val parsed = parseStatusJson(res.stdout, saved)
            ?: return ActionResult.error(appString(R.string.bypass_restore_readback_error)) to saved.copy(staleStateDetected = true)
        if (parsed.active || parsed.pauseToken != null || parsed.disabledZoneNames.isNotEmpty() || parsed.staleStateDetected) {
            return ActionResult.error(appString(R.string.bypass_restore_incomplete)) to parsed
        }
        return ActionResult.success(appString(R.string.bypass_restored)) to parsed
    }

    private val moduleDigest by lazy {
        context.assets.open("tweak-exynos2200-module.zip.sha256").bufferedReader().use { it.readText().trim() }
            .also { require(it.matches(Regex("[0-9a-f]{64}"))) }
    }

    // Without the module, the same scripts are extracted from the APK into a root-owned, versioned directory.
    private fun controllerCommand(moduleActive: Boolean, ctlPath: String, args: String): String {
        if (moduleActive) return "${shellQuote(ctlPath)} thermal-bypass $args"
        val dir = "/data/adb/exynos2200_perf/direct-$moduleDigest"
        val apk = shellQuote(context.applicationInfo.sourceDir)
        return """
            (
                umask 077
                dir=${shellQuote(dir)}
                base=/data/adb/exynos2200_perf
                ctl="${'$'}dir/system/bin/exynos2200-perfctl"
                if [ ! -f "${'$'}ctl" ]; then
                    mkdir -p "${'$'}base" || exit 1
                    exec 9>>"${'$'}base/direct-install.lock" || exit 1
                    flock -x 0 <&9 || exit 1
                    if [ ! -f "${'$'}ctl" ]; then
                        tmp=${'$'}(mktemp -d "${'$'}base/.direct.XXXXXX") || exit 1
                        trap 'rm -rf "${'$'}tmp"' EXIT
                        unzip -p $apk assets/tweak-exynos2200-module.zip > "${'$'}tmp/module.zip" &&
                            [ "${'$'}(sha256sum "${'$'}tmp/module.zip" | cut -d' ' -f1)" = "$moduleDigest" ] &&
                            unzip -oq "${'$'}tmp/module.zip" 'system/bin/*' -d "${'$'}tmp" &&
                            rm "${'$'}tmp/module.zip" && mv "${'$'}tmp" "${'$'}dir" || exit 1
                        trap - EXIT
                    fi
                    exec 9>&-
                fi
                EXYNOS_PERF_CTL="${'$'}ctl" sh "${'$'}ctl" thermal-bypass $args
            )
        """.trimIndent()
    }
}
