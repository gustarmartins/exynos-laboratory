package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.shellQuote
import com.mekki.exynos2200.xposed.SdhmsHookContract

interface SdhmsBinderTransport {
    fun getThermalDelta(): Int
    fun getSupportedThermalDelta(): Int
    fun setThermalDelta(delta: Int): Boolean
}

object AndroidSdhmsBinderTransport : SdhmsBinderTransport {
    override fun getThermalDelta(): Int = getInt(SdhmsHookContract.TX_GET_THERMAL_DELTA)

    override fun getSupportedThermalDelta(): Int = getInt(SdhmsHookContract.TX_GET_SUPPORTED_THERMAL_DELTA)

    override fun setThermalDelta(delta: Int): Boolean = setInt(SdhmsHookContract.TX_SET_THERMAL_DELTA, delta)

    private fun getInt(transactionCode: Int): Int {
        return try {
            val binder = getSystemServiceBinder(SdhmsHookContract.SDHMS_SERVICE) ?: return SdhmsHookContract.VALUE_UNAVAILABLE
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SdhmsHookContract.SDHMS_DESCRIPTOR)
                if (!binder.transact(transactionCode, data, reply, 0)) return SdhmsHookContract.VALUE_UNAVAILABLE
                reply.readException()
                reply.readInt()
            } finally {
                reply.recycle()
                data.recycle()
            }
        } catch (_: Throwable) {
            SdhmsHookContract.VALUE_UNAVAILABLE
        }
    }

    private fun setInt(transactionCode: Int, value: Int): Boolean {
        return try {
            val binder = getSystemServiceBinder(SdhmsHookContract.SDHMS_SERVICE) ?: return false
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(SdhmsHookContract.SDHMS_DESCRIPTOR)
                data.writeInt(value)
                if (!binder.transact(transactionCode, data, reply, 0)) return false
                reply.readException()
                reply.readInt() != 0
            } finally {
                reply.recycle()
                data.recycle()
            }
        } catch (_: Throwable) {
            false
        }
    }

    @SuppressLint("PrivateApi")
    private fun getSystemServiceBinder(serviceName: String): IBinder? {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager.getMethod("getService", String::class.java).invoke(null, serviceName)
        return binder as? IBinder
    }
}

class SdhmsBridge(
    private val context: Context,
    private val runner: RootCommandRunner,
    private val binder: SdhmsBinderTransport = AndroidSdhmsBinderTransport,
) {
    internal data class ParsedHookStatus(
        val bootId: String,
        val pid: Int,
        val profileLabel: String?,
        val cpCooldownQualified: Boolean,
        val state: String,
        val modemState: String,
        val startTicks: Long? = null,
    )

    companion object {
        internal fun parseHookStatus(raw: String?): ParsedHookStatus? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split('|')
            if (parts.size < 5) return null
            val boot = parts[0].trim()
            val pid = parts[1].trim().toIntOrNull() ?: return null
            if (boot.isEmpty() || pid <= 0) return null
            val profile = parts[2].trim().takeIf { it.isNotEmpty() && it != "unknown" }
            val cpQualified = parts[3].trim() == "1"
            val coreState = parts[4].trim()
            if (coreState.isEmpty()) return null
            val modemState = if (parts.size >= 6) {
                parts[5].trim().ifEmpty { "pending:core" }
            } else {
                // Legacy 5-field receipt: only "observing" meant both core and modem were ready.
                if (coreState == "observing") "ready" else coreState
            }
            val startTicks = if (parts.size >= 7) {
                parts[6].trim().toLongOrNull()?.takeIf { it > 0L }
            } else null
            return ParsedHookStatus(boot, pid, profile, cpQualified, coreState, modemState, startTicks)
        }

        internal fun matchesProcessIdentity(
            parsed: ParsedHookStatus,
            currentBootId: String,
            liveProcess: SdhmsProcessIdentity?,
        ): Boolean {
            if (currentBootId.isNotBlank() && parsed.bootId != currentBootId) return false
            if (liveProcess != null) {
                if (parsed.pid != liveProcess.pid) return false
                if (parsed.startTicks != null && liveProcess.startTicks != null && parsed.startTicks != liveProcess.startTicks) {
                    return false
                }
            }
            return true
        }

        internal fun parseCpSummary(
            raw: String?,
            currentBootId: String,
            liveProcess: SdhmsProcessIdentity? = null,
        ): String? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split(':')
            if (parts.size < 9) return null
            if (currentBootId.isNotBlank() && parts[0] != currentBootId) return null
            if (liveProcess != null) {
                val cpPid = parts[1].toIntOrNull() ?: return null
                if (cpPid != liveProcess.pid) return null
                val cpStart = parts[2].toLongOrNull()
                if (cpStart != null && liveProcess.startTicks != null && cpStart != liveProcess.startTicks) {
                    return null
                }
            }
            val desired = parts[4]
            val sent = parts[5]
            val disabled = parts[6] == "1"
            val coherent = parts[8] == "1"
            return appString(R.string.sdhms_cp_summary, desired, sent, if (disabled) appString(R.string.value_mitigation_off) else appString(R.string.value_stock), if (coherent) appString(R.string.value_coherent) else appString(R.string.value_pending))
        }
    }

    fun readState(
        currentBootId: String,
        liveProcess: SdhmsProcessIdentity? = null,
    ): SdhmsThermalState {
        val resolver = context.contentResolver
        val enabled = readIntGlobal(resolver, SdhmsHookContract.KEY_ENABLED, 0) == 1
        val savedDelta = SdhmsHookContract.clampDelta(
            readIntGlobal(resolver, SdhmsHookContract.KEY_LAST_DELTA, 0),
        )
        val releaseBrightness = readIntGlobal(resolver, SdhmsHookContract.KEY_RELEASE_BRIGHTNESS, 0) == 1
        val releaseModem = readIntGlobal(resolver, SdhmsHookContract.KEY_RELEASE_MODEM, 0) == 1
        val keepMultiWindow = readIntGlobal(resolver, SdhmsHookContract.KEY_RELEASE_MULTIWINDOW, 0) == 1
        val releaseCpuSiopCaps = readIntGlobal(resolver, SdhmsHookContract.KEY_CPU_CAP_RELEASE, 0) == 1
        val releaseGpuSiopCaps = readIntGlobal(resolver, SdhmsHookContract.KEY_GPU_CAP_RELEASE, 0) == 1
        val releaseCharging = readIntGlobal(resolver, SdhmsHookContract.KEY_RELEASE_CHARGING, 0) == 1

        val parsed = parseHookStatus(Settings.Global.getString(resolver, SdhmsHookContract.KEY_HOOK_STATUS))
        val sameBoot = parsed != null && (currentBootId.isBlank() || parsed.bootId == currentBootId)
        val pidMismatch = sameBoot && liveProcess != null && !matchesProcessIdentity(parsed, currentBootId, liveProcess)
        val activeParsed = if (sameBoot && !pidMismatch) parsed else null

        val hookState = when {
            activeParsed != null -> activeParsed.state
            pidMismatch -> "stale:pid-mismatch"
            else -> "inactive"
        }
        val hookActive = activeParsed != null && hookState == "observing"
        val modemState = when {
            activeParsed != null -> activeParsed.modemState
            pidMismatch -> "stale:pid-mismatch"
            else -> "inactive"
        }
        val modemReady = hookActive && modemState == "ready"

        val liveDeltaRaw = binder.getThermalDelta()
        val liveDelta = liveDeltaRaw.takeIf { it in SdhmsHookContract.THERMAL_DELTA_MIN..SdhmsHookContract.THERMAL_DELTA_MAX }
        val displayDelta = if (enabled && hookActive && liveDelta != null) liveDelta else savedDelta
        // Without the CP repair the hook never publishes masks, so any receipt is stale.
        val cpSummary = if (activeParsed != null && !activeParsed.cpCooldownQualified) {
            appString(R.string.sdhms_cp_gated)
        } else {
            parseCpSummary(
                Settings.Global.getString(resolver, SdhmsHookContract.KEY_CP_STATE),
                currentBootId,
                liveProcess,
            )
        }

        return SdhmsThermalState(
            hookActive = hookActive,
            hookState = hookState,
            modemReady = modemReady,
            modemState = modemState,
            hookPid = activeParsed?.pid,
            liveProcessPid = liveProcess?.pid,
            profileLabel = activeParsed?.profileLabel,
            cpCooldownQualified = activeParsed?.cpCooldownQualified == true,
            cpStateSummary = cpSummary,
            enabled = enabled,
            thermalDeltaC = displayDelta,
            savedDeltaC = savedDelta,
            liveDeltaC = liveDelta,
            releaseBrightness = releaseBrightness,
            releaseModem = releaseModem,
            keepMultiWindow = keepMultiWindow,
            releaseCpuCaps = releaseCpuSiopCaps,
            releaseGpuCaps = releaseGpuSiopCaps,
            releaseChargingCaps = releaseCharging,
            featureLimits = readFeatureLimits(),
        )
    }

    private fun readFeatureLimits(): List<String>? {
        val intent = runCatching {
            context.registerReceiver(null, android.content.IntentFilter("com.samsung.intent.action.SIOP_LEVEL_CHANGED"))
        }.getOrNull() ?: return null
        val fields = mapOf(
            "job_restriction" to appString(R.string.sdhms_limit_jobs),
            "camera_start_disable" to appString(R.string.sdhms_limit_camera),
            "dual_camera_disable" to appString(R.string.sdhms_limit_dual),
            "otg_flash_led_disable" to appString(R.string.sdhms_limit_otg),
            "app_cast_disable" to appString(R.string.sdhms_limit_cast),
            "smart_bonding_disable" to appString(R.string.sdhms_limit_network),
            "camera_ar_disable" to appString(R.string.sdhms_limit_ar),
        )
        if (fields.keys.none(intent::hasExtra)) return null
        return fields.filterKeys { intent.getBooleanExtra(it, false) }.values.toList()
    }

    suspend fun setEnabled(enabled: Boolean): ActionResult {
        val ok = putGlobal(SdhmsHookContract.KEY_ENABLED, if (enabled) "1" else "0")
        return if (ok) {
            ActionResult.success(if (enabled) appString(R.string.sdhms_hook_enabled) else appString(R.string.sdhms_hook_disabled))
        } else {
            ActionResult.error(appString(R.string.sdhms_save_failed))
        }
    }

    suspend fun setThermalDelta(deltaC: Int, enabled: Boolean, hookActive: Boolean): ActionResult {
        val clamped = SdhmsHookContract.clampDelta(deltaC)
        if (!putGlobal(SdhmsHookContract.KEY_LAST_DELTA, clamped.toString())) {
            return ActionResult.error(appString(R.string.sdhms_threshold_failed))
        }
        if (!enabled) {
            return ActionResult.success(appString(R.string.sdhms_threshold_saved, formatDelta(clamped)))
        }
        if (!hookActive) {
            return ActionResult.error(appString(R.string.sdhms_hook_required, formatDelta(clamped)))
        }
        val wrote = binder.setThermalDelta(clamped)
        if (!wrote) {
            return ActionResult.error(appString(R.string.sdhms_threshold_rejected, formatDelta(clamped)))
        }
        return ActionResult.success(appString(R.string.sdhms_threshold_set, formatDelta(clamped)))
    }

    suspend fun setBrightnessRelease(enabled: Boolean): ActionResult =
        writeReleaseSwitch(SdhmsHookContract.KEY_RELEASE_BRIGHTNESS, enabled, appString(R.string.sdhms_release_brightness))

    suspend fun setModemRelease(
        enabled: Boolean,
        hookActive: Boolean = false,
        modemReady: Boolean = true,
    ): ActionResult {
        val ok = putGlobal(SdhmsHookContract.KEY_RELEASE_MODEM, if (enabled) "1" else "0")
        if (!ok) {
            return ActionResult.error(appString(R.string.sdhms_modem_failed))
        }
        return if (hookActive && !modemReady) {
            ActionResult.success(
                appString(R.string.sdhms_modem_saved, if (enabled) appString(R.string.value_enabled) else appString(R.string.value_disabled)),
                showNotice = true,
            )
        } else {
            ActionResult.success(appString(R.string.sdhms_modem_set, if (enabled) appString(R.string.value_enabled) else appString(R.string.value_disabled)))
        }
    }

    suspend fun setMultiWindowRelease(enabled: Boolean): ActionResult =
        writeReleaseSwitch(SdhmsHookContract.KEY_RELEASE_MULTIWINDOW, enabled, appString(R.string.sdhms_release_multiwindow))

    suspend fun setCpuCapRelease(enabled: Boolean): ActionResult =
        writeReleaseSwitch(SdhmsHookContract.KEY_CPU_CAP_RELEASE, enabled, appString(R.string.sdhms_release_cpu))

    suspend fun setGpuCapRelease(enabled: Boolean): ActionResult =
        writeReleaseSwitch(SdhmsHookContract.KEY_GPU_CAP_RELEASE, enabled, appString(R.string.sdhms_release_gpu))

    suspend fun setChargingRelease(enabled: Boolean): ActionResult =
        writeReleaseSwitch(SdhmsHookContract.KEY_RELEASE_CHARGING, enabled, appString(R.string.sdhms_release_charging))

    private suspend fun writeReleaseSwitch(key: String, enabled: Boolean, label: String): ActionResult {
        val ok = putGlobal(key, if (enabled) "1" else "0")
        return if (ok) {
            ActionResult.success(appString(R.string.sdhms_switch_result, label, if (enabled) appString(R.string.value_enabled) else appString(R.string.value_disabled)))
        } else {
            ActionResult.error(appString(R.string.sdhms_switch_failed, label))
        }
    }

    private suspend fun putGlobal(key: String, value: String): Boolean {
        val resolver = context.contentResolver
        try {
            if (Settings.Global.putString(resolver, key, value)
                && Settings.Global.getString(resolver, key) == value
            ) {
                return true
            }
        } catch (_: SecurityException) {
        }
        val pkg = shellQuote(context.packageName)
        val perm = shellQuote(Manifest.permission.WRITE_SECURE_SETTINGS)
        val cmd = "(pm grant $pkg $perm >/dev/null 2>&1 || true) && settings --user 0 put global ${shellQuote(key)} ${shellQuote(value)}"
        val res = runner.run(cmd)
        if (!res.isSuccess) return false
        return Settings.Global.getString(resolver, key) == value
    }

    private fun readIntGlobal(resolver: android.content.ContentResolver, key: String, fallback: Int): Int =
        Settings.Global.getString(resolver, key)?.trim()?.toIntOrNull()
            ?: Settings.Global.getInt(resolver, key, fallback)

    private fun formatDelta(delta: Int): String = if (delta > 0) "+${delta}°C" else "${delta}°C"
}
