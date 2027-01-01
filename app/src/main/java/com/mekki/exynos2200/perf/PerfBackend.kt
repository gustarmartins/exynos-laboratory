package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.xposed.SdhmsHookContract
import com.mekki.exynos2200.root.ShellLane
import com.mekki.exynos2200.root.shellQuote
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ActionResult(
    val ok: Boolean,
    val message: String,
    val requiresModule: Boolean = false,
    val showNotice: Boolean = false,
    val retryableConflict: Boolean = false,
    val displayReadback: DisplayRefreshState? = null,
    val revision: Long? = null,
) {
    companion object {
        fun success(message: String, showNotice: Boolean = false) = ActionResult(true, message, false, showNotice)
        fun error(message: String) = ActionResult(false, message, false, true)
        fun moduleRequired(feature: String) = ActionResult(
            ok = false,
            message = appString(R.string.module_required, feature),
            requiresModule = true,
            showNotice = true,
        )
    }
}

internal data class BackendSnapshot(
    val deviceLabel: String,
    val socLabel: String,
    val bootId: String,
    val revision: Long,
    val priorityWorkerSession: String? = null,
    val module: ModuleStatus,
    val clusters: List<PerfCluster>,
    val gpu: PerfGpuControl?,
    val ufcMaxTable: List<UfcMaxRow> = emptyList(),
    val energyModel: EmsEnergyModel? = null,
    val priorities: Map<PriorityResource, PriorityLaneState>,
    val display: DisplayRefreshState,
    val samsung: SamsungControlsState,
    val sdhmsProcess: SdhmsProcessIdentity? = null,
    val thermal: HardwareThermalSnapshot? = null,
    val error: String? = null,
    /** The controller did not answer, so nothing is known about saved clocks. */
    val clocksUnknown: Boolean = false,
)

private data class CpuTickSnapshot(val total: Long, val idle: Long)

class PerfBackend(
    private val runner: RootCommandRunner,
    private val displays: DisplayManager? = null,
    private val directClocks: DirectClocks? = null,
) {
    companion object {
        const val MODULE_DIR = "/data/adb/modules/exynos2200_perf"
        const val MODULE_UPDATE_DIR = "/data/adb/modules_update/exynos2200_perf"
        const val MODULE_CTL = "$MODULE_DIR/system/bin/exynos2200-perfctl"
        /** The installed module has no priority-restore command. */
        private const val RESTORE_UNSUPPORTED = 3
        /** First module that can remove a KGSL maximum on its own. */
        private const val KGSL_RELEASE_MODULE = 122
        const val MODULE_STATE_FILE = "/data/adb/exynos2200_perf/managed.v1"
    }

    private var prevCpuTicks: Map<String, CpuTickSnapshot> = emptyMap()
    @Volatile private var bootGovernors: BootGovernors? = null
    @Volatile private var emsEnergyModel: EmsEnergyModel? = null
    @Volatile private var cachedCapsBootId: String? = null
    @Volatile private var cachedCapsJson: String? = null

    fun hasAnyAvailableCapability(capsJson: String?): Boolean {
        if (capsJson.isNullOrBlank()) return false
        val root = runCatching { JSONObject(capsJson) }.getOrNull() ?: return false
        val resources = root.optJSONObject("resources") ?: root
        val keys = resources.keys()
        while (keys.hasNext()) {
            val entry = resources.optJSONObject(keys.next()) ?: continue
            val available = if (entry.has("available")) {
                entry.optBoolean("available", false)
            } else {
                entry.optBoolean("supported", false)
            }
            if (available) return true
        }
        return false
    }

    fun clearCapsCache() {
        cachedCapsBootId = null
        cachedCapsJson = null
    }

    fun seedCapsCache(bootId: String?, capsJson: String?) {
        if (!bootId.isNullOrBlank() && hasAnyAvailableCapability(capsJson)) {
            cachedCapsBootId = bootId
            cachedCapsJson = capsJson
        }
    }

    fun hasCachedCapsFor(bootId: String): Boolean =
        bootId.isNotBlank() && cachedCapsBootId == bootId && !cachedCapsJson.isNullOrBlank()

    suspend fun fetchModuleCapabilities(ctlPath: String, bootId: String): String? {
        if (bootId.isBlank()) return null
        val res = runner.run(ShellLane.BACKGROUND, "${shellQuote(ctlPath)} managed frequency-capabilities-all 2>/dev/null | tr '\\n' ' '")
        val trimmed = res.stdout.trim()
        if (!res.isSuccess || trimmed.isEmpty()) return null
        runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        if (hasAnyAvailableCapability(trimmed)) {
            cachedCapsBootId = bootId
            cachedCapsJson = trimmed
        } else if (cachedCapsBootId == bootId) {
            clearCapsCache()
        }
        return trimmed
    }

    suspend fun fetchModuleDisplay(ctlPath: String, bootId: String? = null): DisplayRefreshState? {
        val res = runner.run(ShellLane.DISPLAY_READ, "${shellQuote(ctlPath)} managed display-state </dev/null")
        val trimmed = res.stdout.trim()
        if (!res.isSuccess || trimmed.isEmpty()) return null
        return parseModuleDisplay("DISP=$trimmed", bootId)
    }

    internal fun defaultDisplayState(): DisplayRefreshState {
        val display = displays?.getDisplay(Display.DEFAULT_DISPLAY) ?: return DisplayRefreshState()
        val active = display.mode
        val modes = display.supportedModes.filter {
            it.physicalWidth == active.physicalWidth && it.physicalHeight == active.physicalHeight
        }.map { DisplayModeOption(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        return DisplayRefreshState(
            activeModeId = active.modeId, width = active.physicalWidth, height = active.physicalHeight,
            activeRateHz = active.refreshRate, availableModes = modes,
        )
    }

    internal data class PriorityReadback(
        val priorities: Map<PriorityResource, PriorityLaneState>,
        val workerSession: String?,
        val revision: Long?,
    )

    internal suspend fun fetchPriorityStates(
        ctlPath: String,
        bootId: String,
        gpu: PerfGpuControl?,
        clusters: List<PerfCluster>,
        lane: ShellLane = ShellLane.BACKGROUND,
    ): PriorityReadback? {
        val res = runner.run(lane, "${shellQuote(ctlPath)} managed frequency-states 2>/dev/null")
        val trimmed = res.stdout.trim().removePrefix("STATES=")
        if (!res.isSuccess || trimmed.isEmpty()) return null
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val gpuState = json.optJSONObject("gpu") ?: return null
        if (gpuState.optString("boot").let { it.isNotEmpty() && it != bootId }) return null
        val effectiveCapsRaw = if (cachedCapsBootId == bootId) cachedCapsJson else null
        val (priorities, session) = parseModulePriorities("STATES=$trimmed", effectiveCapsRaw, gpu, clusters)
        if (priorities.values.any { !it.hasReadback }) return null
        return PriorityReadback(priorities, session, gpuState.optLong("revision", -1).takeIf { it >= 0 })
    }

    suspend fun readHalThermalOnly(): HardwareThermalSnapshot? {
        val res = runner.run(ShellLane.BACKGROUND, HardwareThermalProbe.command(includeHal = true))
        if (!res.isSuccess && res.stdout.isBlank()) return null
        return HardwareThermalProbe.parse(res.stdout)
    }

    internal data class ClockSyncSnapshot(
        val revision: Long?,
        val clusters: List<PerfCluster>,
        val gpu: PerfGpuControl?,
        val tmuActiveCdevs: List<String>,
    )

    internal suspend fun readClockSyncState(
        moduleActive: Boolean,
        clusterTargets: Map<String, ClusterTargetMemory> = emptyMap(),
        gpuTarget: GpuTargetMemory? = null,
        bootId: String = "",
    ): ClockSyncSnapshot? {
        val managedRead = if (moduleActive) {
            """
            if [ -r ${shellQuote(MODULE_STATE_FILE)} ]; then
                printf '%s\n' '===MANAGED_V1==='
                cat ${shellQuote(MODULE_STATE_FILE)} 2>/dev/null
            fi
            """.trimIndent()
        } else ""
        val cmd = """
            printf '%s\n' '===SYSFS==='
            ${sysfsHardwareScript()}
            $managedRead
        """.trimIndent()
        val res = runner.run(ShellLane.CONTROL, cmd)
        if (!res.isSuccess && res.stdout.isBlank()) return null
        val sections = splitMarkedSections(res.stdout)
        val sysfsRaw = sections["SYSFS"].orEmpty()
        val (liveClusters, liveGpu) = parseSysfsHardware(sysfsRaw)
        if (liveClusters.isEmpty() && liveGpu == null) return null
        val signals = ThrottleAttribution.parseSignals(sysfsRaw).forGpu(liveGpu)
        val kv = sections["MANAGED_V1"]?.let(::parseKv).orEmpty()
        val rev = kv["REVISION"]?.toLongOrNull()
        val clusters = liveClusters.map { it.withManaged(kv, bootId).withLimiter(signals, clusterTargets[it.id]?.maxKhz) }
        val gpu = liveGpu?.withManaged(kv, bootId)?.withLimiter(signals, gpuTarget?.max)
        return ClockSyncSnapshot(
            revision = rev,
            clusters = clusters,
            gpu = gpu,
            tmuActiveCdevs = ThrottleAttribution.activeCpuGpuTmuCdevs(signals),
        )
    }

    /** Boot-time governors of this kernel; the vendor script's choice wins. */
    private data class BootGovernors(val vendor: String?, val kernel: String?)

    /** Clocks saved before a full restart are not in force, unless they were applied again. */
    private fun Map<String, String>.appliedOn(bootId: String, target: String): Boolean {
        val applied = this["BASE_${target}_BOOT"]
        return applied.isNullOrBlank() || bootId.isBlank() || applied == bootId
    }

    private fun PerfCluster.withManaged(kv: Map<String, String>, bootId: String): PerfCluster {
        val governor = kv["CPU_${id}_GOVERNOR"]?.takeIf { it.isNotBlank() }
        return withBoot(
            SavedPolicy(
                governor = governor,
                maxKhz = kv["CPU_${id}_MAX"]?.toLongOrNull(),
                inForce = governor != null && kv.appliedOn(bootId, id),
                firstGovernor = kv["BASE_${id}_GOVERNOR"].takeIf { bootId.isNotBlank() && kv["BASE_${id}_BOOT"] == bootId },
                atBoot = kv["BOOT_$id"] == "1",
            ),
            bootId,
        )
    }

    private fun PerfCluster.withBoot(saved: SavedPolicy, bootId: String): PerfCluster = withSaved(
        saved, directClocks?.limits(bootId)?.get(id), bootGovernors?.vendor, bootGovernors?.kernel,
    )

    private fun PerfGpuControl.withManaged(kv: Map<String, String>, bootId: String): PerfGpuControl {
        val governor = kv["GPU_GOVERNOR"]?.takeIf { it.isNotBlank() }
        return withSaved(
            governor = governor,
            min = kv["GPU_MIN"]?.toLongOrNull(),
            max = kv["GPU_MAX"]?.toLongOrNull(),
            inForce = governor != null && kv.appliedOn(bootId, "GPU"),
            atBoot = kv["BOOT_GPU"] == "1",
            direct = directClocks?.limits(bootId).orEmpty(),
        )
    }

    private fun PerfCluster.withLimiter(signals: ThrottleSignals, targetKhz: Long? = null): PerfCluster = copy(
        activeLimiter = ThrottleAttribution.classifyClusterLimiter(
            policyId = id,
            hwMaxKhz = maxKhz,
            userTargetMaxKhz = targetKhz ?: requestedMaxKhz,
            effectiveMaxKhz = effectiveMaxKhz,
            signals = signals,
        ),
    )

    private fun PerfGpuControl.withLimiter(signals: ThrottleSignals, target: Long? = null): PerfGpuControl {
        val (effective, limiter) = ThrottleAttribution.classifyGpuLimiter(
            gpu = this,
            userTargetMax = target ?: requestedMax,
            liveMax = max,
            signals = signals,
        )
        return copy(
            effectiveMax = effective,
            siopMax = signals.gpuSiopMax,
            pmQosMax = signals.gpuPmQosMax,
            activeLimiter = limiter,
        )
    }

    // Samsung's KGSL table uses whole MHz selectors while devfreq reports Hz (124,800,000 Hz is
    // selector 124). Require a unique match. Exynos keeps its native kHz.
    private fun PerfGpuControl?.priorityKhz(selector: Int): Int? {
        if (this?.kind != "kgsl" || hzMultiplier != 1L) return selector
        val hz = frequencies.singleOrNull { it / 1000L == selector.toLong() }
            ?: frequencies.singleOrNull { it / 1_000_000L == selector.toLong() }
            ?: return null
        return (hz / 1000L).toInt()
    }

    private fun PriorityLaneState.withSelectors(gpu: PerfGpuControl?, advertised: Boolean): PriorityLaneState {
        if (resource != PriorityResource.GPU || gpu?.kind != "kgsl" || gpu.hzMultiplier != 1L) return this
        val mapping = ceilingsKhz.mapNotNull { raw -> gpu.priorityKhz(raw)?.let { it to raw } }.toMap()
        val valid = advertised && supported && mapping.isNotEmpty() && mapping.size == ceilingsKhz.size
        return copy(
            selectorByKhz = if (valid) mapping else emptyMap(),
            ceilingsKhz = mapping.keys.sorted(), supported = valid,
            summary = when {
                enabled -> summary
                valid -> appString(R.string.thermal_bypass_limit_off)
                else -> appString(R.string.priority_unsupported)
            },
        )
    }

    private fun ThrottleSignals.forGpu(gpu: PerfGpuControl?): ThrottleSignals =
        if (gpu?.kind == "kgsl") copy(gpuDevfreqMax = null, gpuSiopMax = null, gpuPmQosMax = null) else this

    internal fun applyCapabilities(
        priorities: Map<PriorityResource, PriorityLaneState>,
        capsJsonRaw: String,
        gpu: PerfGpuControl?,
        clusters: List<PerfCluster>,
    ): Map<PriorityResource, PriorityLaneState> {
        val capsJson = runCatching { JSONObject(capsJsonRaw) }.getOrNull() ?: return priorities
        val capsResources = capsJson.optJSONObject("resources") ?: capsJson
        val fallbackGpu = gpu?.frequencies?.map { if (gpu.hzMultiplier <= 1L) (it / 1000L).toInt() else it.toInt() }.orEmpty()
        val fallbackCpu = clusters.lastOrNull()?.frequenciesKhz?.map { it.toInt() }.orEmpty()
        return priorities.mapValues { (res, lane) ->
            val key = res.wireName
            val capEntry = capsResources.optJSONObject(key)
            val supported = when {
                capEntry == null -> lane.supported
                capEntry.has("available") -> capEntry.optBoolean("available", true)
                else -> capEntry.optBoolean("supported", true)
            }
            val ceilings = capEntry?.optJSONArray("ceilings_khz")?.let { arr ->
                buildList { for (i in 0 until arr.length()) add(arr.optInt(i)) }.filter { it > 0 }.distinct().sorted()
            } ?: when (res) {
                PriorityResource.GPU -> lane.ceilingsKhz.ifEmpty { fallbackGpu }
                PriorityResource.CPU_UFC -> lane.ceilingsKhz.ifEmpty { fallbackCpu }
                PriorityResource.LITTLE_HEADROOM -> emptyList()
            }
            val unsupportedSummary = appString(R.string.priority_unsupported)
            val summary = when {
                !supported && !lane.enabled && !lane.verifiedActive -> unsupportedSummary
                supported && !lane.enabled && !lane.verifiedActive && lane.summary == unsupportedSummary ->
                    appString(R.string.thermal_bypass_limit_off)
                else -> lane.summary
            }
            lane.copy(ceilingsKhz = ceilings, supported = supported, summary = summary)
                .withSelectors(gpu, capEntry?.optJSONArray("ceilings_khz") != null)
        }
    }

    suspend fun hasRoot(): Boolean = runner.hasRoot()

    suspend fun resetShell() = runner.resetShell()

    // Root boot or the priority worker usually gets here first. This covers boots where neither could.
    internal suspend fun checkFrameworkClocks(device: String = Build.DEVICE) {
        if (device != "r11s") return
        runner.run(ShellLane.BACKGROUND, """
            if [ -x ${shellQuote(MODULE_CTL)} ] &&
               [ ! -e ${shellQuote("$MODULE_DIR/disable")} ] &&
               [ ! -e ${shellQuote("$MODULE_DIR/remove")} ] &&
               grep -q 'framework-check)' ${shellQuote("$MODULE_DIR/system/bin/exynos2200-managed.sh")}; then
                ${shellQuote(MODULE_CTL)} managed framework-check </dev/null
            fi
        """.trimIndent())
    }

    /**
     * Restarts priority lanes that module 113 marked at boot, for boots where the module step ran
     * before Samsung's service or root was ready. Never includes thermal bypass.
     */
    internal suspend fun restorePriorityAfterReboot(device: String = Build.DEVICE): ActionResult {
        if (device != "r11s") return ActionResult.error(appString(R.string.priority_recovery_failed))
        return restoreEarlierBootLanes(ShellLane.BACKGROUND)
    }

    private suspend fun restoreEarlierBootLanes(lane: ShellLane): ActionResult {
        val result = runner.run(lane, """
            if [ -x ${shellQuote(MODULE_CTL)} ] &&
               [ ! -e ${shellQuote("$MODULE_DIR/disable")} ] &&
               [ ! -e ${shellQuote("$MODULE_DIR/remove")} ] &&
               grep -q 'priority-restore)' ${shellQuote("$MODULE_DIR/system/bin/exynos2200-managed.sh")}; then
                ${shellQuote(MODULE_CTL)} managed priority-restore </dev/null
            else
                (exit $RESTORE_UNSUPPORTED)
            fi
        """.trimIndent())
        return when {
            result.isSuccess -> ActionResult.success(appString(R.string.priority_restored), showNotice = true)
            result.exitCode == RESTORE_UNSUPPORTED -> ActionResult.error(appString(R.string.priority_restore_needs_update))
            result.exitCode == 75 -> ActionResult.error(appString(R.string.priority_restore_waiting))
            else -> ActionResult.error(appString(R.string.priority_recovery_failed))
        }
    }

    /** [worker] is the session both checks refer to. */
    internal data class PriorityProbe(val dead: Boolean, val unrestored: Boolean, val worker: String)

    /**
     * Lock-free, so the monitor can poll it. Null when the module cannot be read.
     * Android's awk rejects a bare comparison inside print; desktop awk accepts it.
     */
    internal suspend fun probePriority(): PriorityProbe? {
        val dir = MODULE_STATE_FILE.substringBeforeLast('/')
        val result = runner.run(ShellLane.BACKGROUND, """
            (
                [ -x ${shellQuote(MODULE_CTL)} ] && [ ! -e ${shellQuote("$MODULE_DIR/disable")} ] &&
                    [ ! -e ${shellQuote("$MODULE_DIR/remove")} ] && [ -r ${shellQuote(MODULE_STATE_FILE)} ] || exit 1
                boot=${'$'}(cat /proc/sys/kernel/random/boot_id) || exit 1
                set -- ${'$'}(awk -F= -v b="${'$'}boot" '
                    { v[${'$'}1] = ${'$'}2 }
                    END {
                        n = split("GPU_PRIORITY CPU_PRIORITY LITTLE_HEADROOM", lane, " ")
                        split("GPU CPU LITTLE", mark, " ")
                        for (i = 1; i <= n; i++) {
                            on = v[lane[i] "_ENABLED"]; saved = v[lane[i] "_BOOT"]
                            if (on == 1 && saved == b) live = 1
                            if (on == 1 && saved != "" && saved != b) old = 1
                            if (on != 1 && v["RESTORE_BOOT_" mark[i]] == b) old = 1
                        }
                        w = "none"
                        if (v["FREQUENCY_WORKER_BOOT"] == b && v["FREQUENCY_WORKER_SESSION"] != "") w = v["FREQUENCY_WORKER_SESSION"]
                        print (live + 0), (old + 0), w
                    }' ${shellQuote(MODULE_STATE_FILE)})
                [ "${'$'}#" = 3 ] || exit 1
                case "${'$'}3" in *[!0-9a-f-]*) [ "${'$'}3" = none ] || exit 1 ;; esac
                alive=0
                owner=${shellQuote("$dir/frequency-sessions")}/${'$'}3/owner.v1
                pid=${'$'}(sed -n 's/^pid=//p' "${'$'}owner" 2>/dev/null)
                birth=${'$'}(sed -n 's/^birth=//p' "${'$'}owner" 2>/dev/null)
                [ -n "${'$'}birth" ] && [ "${'$'}(sed 's/.*) //' "/proc/${'$'}pid/stat" 2>/dev/null | cut -d' ' -f20)" = "${'$'}birth" ] && alive=1
                printf 'LIVE=%s
OLD=%s
WORKER=%s
ALIVE=%s
OWNER=%s
' "${'$'}1" "${'$'}2" "${'$'}3" "${'$'}alive" "${'$'}{birth:+1}"
            )
        """.trimIndent())
        if (!result.isSuccess) return null
        val kv = parseKv(result.stdout)
        val worker = kv["WORKER"]?.takeIf { it.isNotBlank() } ?: return null
        return PriorityProbe(
            dead = kv["LIVE"] == "1" && kv["OWNER"] == "1" && kv["ALIVE"] == "0",
            unrestored = kv["OLD"] == "1",
            worker = worker,
        )
    }

    private fun moduleProbeScript(): String = """
        inst=0; en=0; pend=0; ver=''; code=''
        if [ -x ${shellQuote(MODULE_CTL)} ]; then
            inst=1
            if [ ! -e ${shellQuote("$MODULE_DIR/disable")} ] && [ ! -e ${shellQuote("$MODULE_DIR/remove")} ]; then
                en=1
            fi
            if [ -r ${shellQuote("$MODULE_DIR/module.prop")} ]; then
                ver=${'$'}(awk -F= '${'$'}1=="version"{print ${'$'}2; exit}' ${shellQuote("$MODULE_DIR/module.prop")} 2>/dev/null)
                code=${'$'}(awk -F= '${'$'}1=="versionCode"{print ${'$'}2; exit}' ${shellQuote("$MODULE_DIR/module.prop")} 2>/dev/null)
            fi
        fi
        if [ -d ${shellQuote(MODULE_UPDATE_DIR)} ]; then
            pend=1
            # Managers may copy module.prop before they switch any executable.
            # Compare the full runtime when a staged copy is present.
            active_dir=${shellQuote(MODULE_DIR)}
            staged_dir=${shellQuote(MODULE_UPDATE_DIR)}
            if [ "${'$'}en" = 1 ] && cmp -s "${'$'}active_dir/module.prop" "${'$'}staged_dir/module.prop"; then
                live_hash=$(cd "${'$'}active_dir" && sha256sum system/bin/* system/framework/* 2>/dev/null)
                staged_hash=$(cd "${'$'}staged_dir" && sha256sum system/bin/* system/framework/* 2>/dev/null)
                if [ -n "${'$'}live_hash" ] && [ "${'$'}live_hash" = "${'$'}staged_hash" ] &&
                   ! grep -q "^target=$(cat /proc/sys/kernel/random/boot_id):" /data/adb/exynos2200_perf/live-pending.v1 2>/dev/null; then
                    pend=0
                fi
            fi
            if [ -z "${'$'}ver" ] && [ -r ${shellQuote("$MODULE_UPDATE_DIR/module.prop")} ]; then
                ver=${'$'}(awk -F= '${'$'}1=="version"{print ${'$'}2; exit}' ${shellQuote("$MODULE_UPDATE_DIR/module.prop")} 2>/dev/null)
            fi
        fi
        printf 'INST=%s\nEN=%s\nPEND=%s\nVER=%s\nCODE=%s\n' "${'$'}inst" "${'$'}en" "${'$'}pend" "${'$'}ver" "${'$'}code"
    """.trimIndent()

    private fun sysfsHardwareScript(): String = """
        cflm=0
        [ -d /sys/module/cpufreq_limit ] && [ -d /sys/module/sched_walt ] && cflm=1
        printf 'CFLM_WALT=%s\n' "${'$'}cflm"
        for p in /sys/devices/system/cpu/cpufreq/policy*; do
            [ -d "${'$'}p" ] || continue
            id=${'$'}{p##*/}
            cores=''; gov=''; govs=''; freqs=''; cur=''; minf=''; maxf=''; cmax=''; rmax=''
            IFS= read -r cores < "${'$'}p/affected_cpus" 2>/dev/null || true
            IFS= read -r gov < "${'$'}p/scaling_governor" 2>/dev/null || true
            IFS= read -r govs < "${'$'}p/scaling_available_governors" 2>/dev/null || true
            IFS= read -r freqs < "${'$'}p/scaling_available_frequencies" 2>/dev/null || true
            # Samsung WALT lists the stock top steps separately on Adreno devices.
            if [ "${'$'}cflm" = 1 ] && [ -d /sys/class/kgsl/kgsl-3d0 ] && [ -r "${'$'}p/scaling_boost_frequencies" ]; then
                boost=''
                IFS= read -r boost < "${'$'}p/scaling_boost_frequencies" 2>/dev/null || true
                freqs="${'$'}freqs ${'$'}boost"
            fi
            IFS= read -r cur < "${'$'}p/scaling_cur_freq" 2>/dev/null || true
            IFS= read -r minf < "${'$'}p/scaling_min_freq" 2>/dev/null || true
            IFS= read -r maxf < "${'$'}p/scaling_max_freq" 2>/dev/null || true
            IFS= read -r cmax < "${'$'}p/cpuinfo_max_freq" 2>/dev/null || true
            IFS= read -r rmax < "${'$'}p/scaling_requested_max_freq" 2>/dev/null || true
            waltdir=0; [ -d "${'$'}p/walt" ] && [ -d /sys/module/cpufreq_limit ] && waltdir=1
            printf 'POLICY|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n' \
                "${'$'}id" "${'$'}cores" "${'$'}gov" "${'$'}govs" "${'$'}freqs" \
                "${'$'}{cur:-0}" "${'$'}{minf:-0}" "${'$'}{maxf:-0}" "${'$'}{cmax:-0}" "${'$'}{rmax:-}" "${'$'}waltdir"
        done
        gpu_path=''; gpu_kind=''; gpu_mult=1000
        for candidate in /sys/class/devfreq/16e00000.sgpu /sys/class/devfreq/*sgpu* /sys/class/kgsl/kgsl-3d0/devfreq /sys/class/devfreq/*gpu*; do
            [ -d "${'$'}candidate" ] && [ -r "${'$'}candidate/available_frequencies" ] || continue
            gpu_path=${'$'}candidate
            case "${'$'}candidate" in
                *sgpu*) gpu_kind=sgpu; gpu_mult=1000 ;;
                *kgsl*) gpu_kind=kgsl; gpu_mult=1 ;;
                *) gpu_kind=devfreq; gpu_mult=1 ;;
            esac
            break
        done
        if [ -n "${'$'}gpu_path" ]; then
            ggov=''; ggovs=''; gfreqs=''; gcur=''; gmin=''; gmax=''; gbusy=''
            IFS= read -r ggov < "${'$'}gpu_path/governor" 2>/dev/null || true
            IFS= read -r ggovs < "${'$'}gpu_path/available_governors" 2>/dev/null || true
            IFS= read -r gfreqs < "${'$'}gpu_path/available_frequencies" 2>/dev/null || true
            IFS= read -r gcur < "${'$'}gpu_path/cur_freq" 2>/dev/null || true
            IFS= read -r gmin < "${'$'}gpu_path/min_freq" 2>/dev/null || true
            IFS= read -r gmax < "${'$'}gpu_path/max_freq" 2>/dev/null || true
            if [ "${'$'}gpu_kind" = sgpu ]; then
                if [ -z "${'$'}gcur" ] || [ "${'$'}gcur" = 0 ]; then
                    IFS= read -r gcur < /sys/kernel/gpu/gpu_clock 2>/dev/null || true
                fi
                _kmax=''
                IFS= read -r _kmax < /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true
                [ -n "${'$'}_kmax" ] && gmax=${'$'}_kmax
            fi
            if [ -r /sys/kernel/gpu/gpu_busy ]; then IFS= read -r gbusy < /sys/kernel/gpu/gpu_busy 2>/dev/null || true
            elif [ -r /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage ]; then IFS= read -r gbusy < /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null || true
            fi
            set -- ${'$'}gfreqs
            first_f=${'$'}{1:-}
            if [ -n "${'$'}first_f" ] && [ "${'$'}first_f" -gt 10000000 ] 2>/dev/null; then gpu_mult=1; fi
            printf 'GPU|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n' \
                "${'$'}gpu_kind" "${'$'}gpu_path" "${'$'}gpu_mult" "${'$'}ggov" "${'$'}ggovs" "${'$'}gfreqs" \
                "${'$'}{gcur:-0}" "${'$'}{gmin:-0}" "${'$'}{gmax:-0}" "${'$'}gbusy"
        elif [ -r /sys/kernel/gpu/gpu_freq_table ]; then
            ggov=''; ggovs=''; gfreqs=''; gcur=''; gmin=''; gmax=''; gbusy=''
            IFS= read -r ggov < /sys/kernel/gpu/gpu_governor 2>/dev/null || true
            IFS= read -r ggovs < /sys/kernel/gpu/gpu_available_governor 2>/dev/null || true
            IFS= read -r gfreqs < /sys/kernel/gpu/gpu_freq_table 2>/dev/null || true
            IFS= read -r gcur < /sys/kernel/gpu/gpu_clock 2>/dev/null || true
            IFS= read -r gmin < /sys/kernel/gpu/gpu_min_clock 2>/dev/null || true
            IFS= read -r gmax < /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true
            IFS= read -r gbusy < /sys/kernel/gpu/gpu_busy 2>/dev/null || true
            printf 'GPU|sgpu|/sys/kernel/gpu|1000|%s|%s|%s|%s|%s|%s|%s\n' \
                "${'$'}ggov" "${'$'}ggovs" "${'$'}gfreqs" "${'$'}{gcur:-0}" "${'$'}{gmin:-0}" "${'$'}{gmax:-0}" "${'$'}gbusy"
        fi
        ${ThrottleAttribution.shellSnippet()}
    """.trimIndent()

    internal suspend fun probeModuleStatus(): ModuleStatus {
        return readModuleStatusOrNull() ?: ModuleStatus()
    }

    internal suspend fun readModuleStatusOrNull(): ModuleStatus? {
        val res = runner.run(moduleProbeScript())
        if (!res.isSuccess || !res.stdout.lineSequence().any { it == "INST=1" || it == "INST=0" } ||
            !res.stdout.lineSequence().any { it == "EN=1" || it == "EN=0" }) return null
        return parseModuleStatus(res.stdout)
    }

    private fun parseModuleStatus(raw: String): ModuleStatus {
        val kv = parseKv(raw)
        return ModuleStatus(
            installed = kv["INST"] == "1",
            enabled = kv["EN"] == "1",
            pendingReboot = kv["PEND"] == "1",
            version = kv["VER"]?.takeIf { it.isNotBlank() },
            versionCode = kv["CODE"]?.trim()?.toIntOrNull(),
            ctlPath = MODULE_CTL,
        )
    }

    internal suspend fun readFullState(
        existingSamsung: SamsungControlsState = SamsungControlsState(),
        existingDisplay: DisplayRefreshState? = null,
        includeCaps: Boolean = false,
        includeDisplay: Boolean = true,
        includeThermal: Boolean = true,
        lane: ShellLane = ShellLane.BACKGROUND,
    ): BackendSnapshot {
        val ctl = shellQuote(MODULE_CTL)
        val capsCmd = if (includeCaps) {
            "printf 'CAPS='; $ctl managed frequency-capabilities-all 2>/dev/null | tr '\\n' ' '; printf '\\n'"
        } else ""
        val dispCmd = if (includeDisplay) {
            "printf 'DISP='; $ctl managed display-state 2>/dev/null | tr '\\n' ' '; printf '\\n'"
        } else ""
        val thermalCmd = if (includeThermal) "( ${HardwareThermalProbe.command(includeHal = false)} ) 2>/dev/null || true" else ""
        val governorCmd = if (bootGovernors != null) "" else """
            printf 'VENDOR_GOV=%s\n' "${'$'}(cat /vendor/etc/init/init.s5e*.rc /vendor/etc/init/init.exynos*.rc /vendor/etc/init/hw/init.s5e*.rc /vendor/etc/init/hw/init.exynos*.rc 2>/dev/null |
                awk '${'$'}1=="write" && ${'$'}2 ~ /\/cpufreq\/policy0\/scaling_governor${'$'}/ {g=${'$'}3} END {print g}')"
            printf 'KERNEL_GOV=%s\n' "${'$'}(cat /sys/module/cpufreq/parameters/default_governor 2>/dev/null)"
        """.trimIndent()
        val emsCmd = if (emsEnergyModel != null) "" else ClusterPowerAttribution.shellSnippet()
        val cmd = """
            printf '%s\n' '===MOD==='
            ${moduleProbeScript()}
            printf '%s\n' '===COMMON==='
            printf 'BOOT=%s\n' "${'$'}(cat /proc/sys/kernel/random/boot_id 2>/dev/null)"
            printf 'MODEL=%s\n' "${'$'}(getprop ro.product.model 2>/dev/null)"
            manuf=${'$'}(getprop ro.product.manufacturer 2>/dev/null)
            printf 'MANUF=%s\n' "${'$'}manuf"
            printf 'CHIP=%s\n' "${'$'}(getprop ro.hardware.chipname 2>/dev/null)"
            printf 'PLAT=%s\n' "${'$'}(getprop ro.board.platform 2>/dev/null)"
            case "${'$'}manuf" in
                [Ss][Aa][Mm][Ss][Uu][Nn][Gg])
                    settings --user 0 list global 2>/dev/null | awk -F= '
                        ${'$'}1=="sem_low_heat_mode" { print "LOW_HEAT=" ${'$'}2 }
                        ${'$'}1=="enhanced_processing" { print "ENH_PROC=" ${'$'}2 }
                        ${'$'}1=="sem_enhanced_cpu_responsiveness" { print "CPU_RESP=" ${'$'}2 }
                        ${'$'}1=="${SdhmsHookContract.KEY_PROCESSING_SUPPORT}" { print "PROC_WANT=" ${'$'}2 }
                        ${'$'}1=="${SdhmsHookContract.KEY_PROCESSING_APPLIED}" { print "PROC_PID=" ${'$'}2 }
                    '
                    printf 'PROC_FW=%s\n' "${'$'}(grep -ciE '<${SdhmsHookContract.FEATURE_PROCESSING}>[[:space:]]*true' /system/etc/floating_feature.xml 2>/dev/null)"
                    printf 'EMS_MODE=%s\n' "${'$'}(sed -n '1s/ mode *:.*//p' /sys/devices/platform/ems/emstune/cur_set 2>/dev/null)"
                    _spid=${'$'}(pidof com.sec.android.sdhms 2>/dev/null | awk '{print ${'$'}1}')
                    if [ -n "${'$'}_spid" ] && [ -r "/proc/${'$'}_spid/stat" ]; then
                        _sstart=${'$'}(awk -F') ' '{split(${'$'}2,a," "); print a[20]}' "/proc/${'$'}_spid/stat" 2>/dev/null)
                        printf 'SDHMS_PROC=%s:%s\n' "${'$'}_spid" "${'$'}_sstart"
                    fi
                    ;;
            esac
            if [ "${'$'}inst" != 1 ] || [ "${'$'}en" != 1 ]; then
                printf 'ACT_MODE=%s\n' "${'$'}(timeout 2 cmd display get-active-mode 0 2>/dev/null | tr '\n' ' ')"
            fi
            $governorCmd
            $emsCmd
            printf '%s\n' '===SYSFS==='
            ${sysfsHardwareScript()}
            if [ -r /proc/device-tree/exynos-ufcc/ufc/max-limit/table ]; then
                printf '%s\n' '===UFC_TABLE==='
                printf 'ORDER=%s\n' "${'$'}(cat /proc/device-tree/exynos-ufcc/ufc/table-info/table-order 2>/dev/null | tr '\0\n' '  ')"
                printf 'COL_HEX=%s\n' "${'$'}(od -An -tx1 /proc/device-tree/exynos-ufcc/ufc/table-col 2>/dev/null | tr -d ' \n')"
                printf 'TABLE_HEX=%s\n' "${'$'}(od -An -tx1 /proc/device-tree/exynos-ufcc/ufc/max-limit/table 2>/dev/null | tr -d ' \n')"
            elif [ -r /sys/devices/system/cpu/cpufreq_limit/vtable ]; then
                printf '%s\n' '===UFC_TABLE==='
                awk -F'|' '/prime +gold +silver/ { ok=1 } ok && ${'$'}1+0>0 { split(${'$'}2,m," "); print "VTABLE=" ${'$'}1+0 " " m[1] " " m[2] " " m[3] }' \
                    /sys/devices/system/cpu/cpufreq_limit/vtable 2>/dev/null
            fi
            printf '%s\n' '===STAT==='
            awk '/^cpu[0-9]* / { print "STAT|" ${'$'}1 "|" ${'$'}2 "|" ${'$'}3 "|" ${'$'}4 "|" ${'$'}5 "|" ${'$'}6 "|" ${'$'}7 "|" ${'$'}8 }' /proc/stat 2>/dev/null
            printf '%s\n' '===THERMAL==='
            $thermalCmd
            if [ "${'$'}inst" = 1 ] && [ "${'$'}en" = 1 ]; then
                if [ -r ${shellQuote(MODULE_STATE_FILE)} ]; then
                    printf '%s\n' '===MANAGED_V1==='
                    cat ${shellQuote(MODULE_STATE_FILE)} 2>/dev/null
                else
                    printf '%s\n' '===CLOCK_OBSERVE==='
                    _co_out=${'$'}($ctl managed clock-observe 2>/dev/null)
                    _co_rc=${'$'}?
                    if [ "${'$'}_co_rc" != 0 ] || [ -z "${'$'}_co_out" ]; then
                        sleep 0.2
                        _co_out=${'$'}($ctl managed clock-observe 2>/dev/null)
                        _co_rc=${'$'}?
                        if [ "${'$'}_co_rc" != 0 ] || [ -z "${'$'}_co_out" ]; then
                            _co_out=${'$'}($ctl managed observe 2>/dev/null)
                            _co_rc=${'$'}?
                        fi
                    fi
                    printf 'CLOCK_OBSERVE_RC=%s\n' "${'$'}_co_rc"
                    printf '%s\n' "${'$'}_co_out"
                fi
                printf '%s\n' '===PRIO==='
                printf 'STATES='; $ctl managed frequency-states 2>/dev/null | tr '\n' ' '; printf '\n'
                $capsCmd
                $dispCmd
            fi
        """.trimIndent()

        var res = runner.run(lane, cmd)
        var sections = splitMarkedSections(res.stdout)
        if (lane != ShellLane.CONTROL && (res.stdout.isBlank() || sections["SYSFS"].isNullOrBlank())) {
            val retry = runner.run(ShellLane.CONTROL, cmd)
            if (retry.stdout.isNotBlank()) {
                res = retry
                sections = splitMarkedSections(retry.stdout)
            }
        }
        val module = parseModuleStatus(sections["MOD"].orEmpty())
        val common = parseKv(sections["COMMON"].orEmpty())
        val bootId = common["BOOT"].orEmpty()
        val model = common["MODEL"]?.takeIf { it.isNotBlank() } ?: Build.MODEL
        val manuf = common["MANUF"]?.takeIf { it.isNotBlank() } ?: Build.MANUFACTURER
        val soc = common["CHIP"]?.takeIf { it.isNotBlank() }
            ?: common["PLAT"]?.takeIf { it.isNotBlank() }
            ?: Build.SOC_MODEL
        val isSamsung = manuf.equals("samsung", ignoreCase = true)
        val sdhmsProcess = parseSdhmsProcess(common["SDHMS_PROC"])
        val samsungState = existingSamsung.copy(
            isSamsung = isSamsung,
            lowHeatMode = common["LOW_HEAT"]?.toIntOrNull(),
            enhancedProcessing = common["ENH_PROC"]?.toIntOrNull(),
            cpuResponsiveness = common["CPU_RESP"]?.toIntOrNull(),
            processingInFirmware = (common["PROC_FW"]?.toIntOrNull() ?: 0) > 0,
            processingSupportRequested = common["PROC_WANT"] == "1",
            processingSupportApplied = sdhmsProcess != null && common["PROC_WANT"] == "1" &&
                common["PROC_PID"]?.toIntOrNull() == sdhmsProcess.pid,
            activeMode = common["EMS_MODE"]?.trim()?.takeIf { it.isNotEmpty() },
        )
        val fallbackDisplay = if (common["ACT_MODE"].isNullOrBlank()) {
            existingDisplay?.takeIf { it.availableModes.isNotEmpty() } ?: defaultDisplayState()
        } else {
            parseActiveDisplayLine(common["ACT_MODE"].orEmpty())
        }
        val sysfsRaw = sections["SYSFS"].orEmpty()
        val ufcMaxTable = PriorityInteractionAnalyzer.parseUfcMaxTable(sections["UFC_TABLE"].orEmpty())
        val (rawClusters, rawGpu) = parseSysfsHardware(sysfsRaw)
        val throttleSignals = ThrottleAttribution.parseSignals(sysfsRaw).forGpu(rawGpu)
        if (rawClusters.isNotEmpty() && common.containsKey("VENDOR_GOV")) {
            bootGovernors = BootGovernors(common["VENDOR_GOV"]?.trim(), common["KERNEL_GOV"]?.trim())
        }
        if (emsEnergyModel == null && (
                sections.containsKey("EMS_ENERGY") ||
                    sections.containsKey("EMS_STATIC") ||
                    sections.containsKey("EMS_DSU") ||
                    sections.containsKey("DEBUGFS_EM") ||
                    sections.containsKey("CPU_EM_META")
                )
        ) {
            emsEnergyModel = ClusterPowerAttribution.parseEmsTables(
                energyRaw = sections["EMS_ENERGY"],
                staticRaw = sections["EMS_STATIC"],
                dsuRaw = sections["EMS_DSU"],
                debugfsRaw = sections["DEBUGFS_EM"],
                metaRaw = sections["CPU_EM_META"],
            )
        }
        val liveClusters = rawClusters.map { it.withLimiter(throttleSignals) }
        val liveGpu = rawGpu?.withLimiter(throttleSignals)

        val initialTicks = parseCpuTicks(sections["STAT"].orEmpty())
        if (initialTicks.isNotEmpty() && prevCpuTicks.isEmpty()) {
            prevCpuTicks = initialTicks
        }
        val thermal = sections["THERMAL"]?.let { HardwareThermalProbe.parse(it) }

        if (module.active) {
            val moduleSnapshot = parseModuleState(
                module = module,
                deviceLabel = model,
                socLabel = soc,
                bootId = bootId,
                samsung = samsungState,
                fallbackDisplay = fallbackDisplay,
                liveClusters = liveClusters,
                liveGpu = liveGpu,
                ufcMaxTable = ufcMaxTable,
                managedV1Raw = sections["MANAGED_V1"],
                clockObserveRaw = sections["CLOCK_OBSERVE"].orEmpty(),
                prioRaw = sections["PRIO"].orEmpty(),
                thermal = thermal,
            )
            // Classify again: a limit from Tweaks itself is not throttling.
            if (moduleSnapshot != null) return moduleSnapshot.copy(
                clusters = moduleSnapshot.clusters.map { it.withLimiter(throttleSignals) },
                gpu = moduleSnapshot.gpu?.withLimiter(throttleSignals),
                energyModel = emsEnergyModel,
                sdhmsProcess = sdhmsProcess,
            )
            return buildDirectRootSnapshot(
                module = module,
                deviceLabel = model,
                socLabel = soc,
                bootId = bootId,
                samsung = samsungState,
                fallbackDisplay = fallbackDisplay,
                clusters = liveClusters,
                gpu = liveGpu,
                ufcMaxTable = ufcMaxTable,
                thermal = thermal,
                controllerBusy = true,
            ).copy(energyModel = emsEnergyModel, sdhmsProcess = sdhmsProcess, clocksUnknown = true)
        }

        val readError = if (liveClusters.isEmpty()) {
            val detail = res.stderr.trim().ifBlank { appString(R.string.command_exit, res.exitCode) }
            appString(R.string.read_hardware_failed, detail)
        } else null

        return buildDirectRootSnapshot(
            module = module,
            deviceLabel = model,
            socLabel = soc,
            bootId = bootId,
            samsung = samsungState,
            fallbackDisplay = fallbackDisplay,
            clusters = liveClusters.map { it.withBoot(SavedPolicy(), bootId).withLimiter(throttleSignals) },
            gpu = liveGpu?.withManaged(emptyMap(), bootId)?.withLimiter(throttleSignals),
            ufcMaxTable = ufcMaxTable,
            thermal = thermal,
            readError = readError,
        ).copy(energyModel = emsEnergyModel, sdhmsProcess = sdhmsProcess)
    }

    private fun splitMarkedSections(raw: String): Map<String, String> {
        val out = mutableMapOf<String, StringBuilder>()
        var current: String? = null
        for (line in raw.lines()) {
            if (line.startsWith("===") && line.endsWith("===") && line.length > 6) {
                val key = line.substring(3, line.length - 3)
                current = key
                out.getOrPut(key) { StringBuilder() }
            } else if (current != null) {
                val sb = out[current]!!
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        return out.mapValues { it.value.toString() }
    }

    private fun parseCpuTicks(raw: String): Map<String, CpuTickSnapshot> = buildMap {
        for (line in raw.lines()) {
            if (!line.startsWith("STAT|")) continue
            val f = line.split('|')
            if (f.size < 9) continue
            val nums = (2..8).mapNotNull { f[it].toLongOrNull() }
            if (nums.size == 7) {
                put(f[1], CpuTickSnapshot(total = nums.sum(), idle = nums[3] + nums[4]))
            }
        }
    }

    private fun parseModuleState(
        module: ModuleStatus,
        deviceLabel: String,
        socLabel: String,
        bootId: String,
        samsung: SamsungControlsState,
        fallbackDisplay: DisplayRefreshState,
        liveClusters: List<PerfCluster>,
        liveGpu: PerfGpuControl?,
        ufcMaxTable: List<UfcMaxRow> = emptyList(),
        managedV1Raw: String?,
        clockObserveRaw: String,
        prioRaw: String,
        thermal: HardwareThermalSnapshot?,
    ): BackendSnapshot? {
        val rev: Long
        val observedBoot: String
        val clusters: List<PerfCluster>
        val gpu: PerfGpuControl?
        val fallbackWorkerSession: String?

        if (!managedV1Raw.isNullOrBlank()) {
            val kv = parseKv(managedV1Raw)
            val statesSection = extractSection(prioRaw, "STATES")
            if (statesSection.isNullOrBlank()) return null
            rev = kv["REVISION"]?.toLongOrNull() ?: 0L
            observedBoot = bootId
            fallbackWorkerSession = kv["FREQUENCY_WORKER_SESSION"]?.takeIf { it.isNotBlank() }
            clusters = liveClusters.map { it.withManaged(kv, bootId) }
            gpu = liveGpu?.withManaged(kv, bootId)
        } else {
            val observeLines = clockObserveRaw.lines()
            val rcLine = observeLines.firstOrNull { it.startsWith("CLOCK_OBSERVE_RC=") }
            val rc = rcLine?.removePrefix("CLOCK_OBSERVE_RC=")?.trim()?.toIntOrNull() ?: 0
            if (rc != 0) return null
            val jsonPayload = observeLines.filterNot { it.startsWith("CLOCK_OBSERVE_RC=") }.joinToString("\n").trim()
            val rootJson = runCatching { JSONObject(jsonPayload) }.getOrNull() ?: return null
            rev = rootJson.optLong("revision", 0L)
            observedBoot = rootJson.optString("boot", bootId).ifBlank { bootId }
            val hw = rootJson.optJSONObject("hardware") ?: return null
            val anyCflm = hw.optBoolean("cflm_walt_guard", false)
            clusters = mergeModuleClusters(liveClusters, hw.optJSONArray("policies"), anyCflm, observedBoot)
            gpu = mergeModuleGpu(liveGpu, hw, observedBoot)
            fallbackWorkerSession = null
        }

        val inlineCaps = extractSection(prioRaw, "CAPS")
        if (!inlineCaps.isNullOrBlank() && observedBoot.isNotBlank() && hasAnyAvailableCapability(inlineCaps)) {
            cachedCapsBootId = observedBoot
            cachedCapsJson = inlineCaps
        }
        val effectiveCapsRaw = inlineCaps ?: if (cachedCapsBootId == observedBoot) cachedCapsJson else null
        val (prioMap, workerSession) = parseModulePriorities(prioRaw, effectiveCapsRaw, gpu, clusters)
        val displayState = parseModuleDisplay(prioRaw)?.takeIf { it.availableModes.isNotEmpty() }
            ?: displayHint(fallbackDisplay, managedV1Raw)

        return BackendSnapshot(
            deviceLabel = deviceLabel,
            socLabel = socLabel,
            bootId = observedBoot,
            revision = rev,
            priorityWorkerSession = workerSession ?: fallbackWorkerSession,
            module = module,
            clusters = clusters,
            gpu = gpu,
            ufcMaxTable = ufcMaxTable,
            priorities = prioMap,
            display = displayState,
            samsung = samsung,
            thermal = thermal,
        )
    }

    private fun parseSysfsHardware(raw: String): Pair<List<PerfCluster>, PerfGpuControl?> {
        val lines = raw.lines()
        val globalCflm = lines.any { it.trim() == "CFLM_WALT=1" }
        val clusters = lines.filter { it.startsWith("POLICY|") }.mapNotNull { row ->
            val p = row.split('|')
            if (p.size < 12) return@mapNotNull null
            val id = p[1]
            val cores = p[2].trim()
            val gov = p[3].trim()
            val govs = p[4].trim().split(Regex("\\s+")).filter { it.isNotBlank() }
            val freqs = p[5].trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.filter { it > 0L }.distinct().sorted()
            val cur = p[6].toLongOrNull() ?: 0L
            val minf = p[7].toLongOrNull() ?: 0L
            val maxf = p[8].toLongOrNull() ?: 0L
            val cmax = p[9].toLongOrNull() ?: maxf
            val rmax = p[10].toLongOrNull()
            val waltGuard = globalCflm || p[11] == "1"
            PerfCluster(
                id = id,
                cores = cores,
                governor = gov,
                governors = govs,
                currentKhz = cur,
                minKhz = minf,
                maxKhz = cmax,
                effectiveMaxKhz = maxf,
                requestedMaxKhz = rmax,
                frequenciesKhz = freqs,
                saved = false,
                bootEnabled = false,
                cflmWaltGuarded = waltGuard,
                releaseMaxKhz = if (rmax != null && cmax > 0L) cmax else NO_CPU_LIMIT_KHZ,
            )
        }.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }

        val gpu = lines.firstOrNull { it.startsWith("GPU|") }?.let { row ->
            val p = row.split('|')
            if (p.size < 11) null else {
                val mult = p[3].toLongOrNull() ?: 1000L
                val freqs = p[6].trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.filter { it > 0L }.distinct().sorted()
                val busy = p[10].trim().removeSuffix("%").trim().toDoubleOrNull()
                PerfGpuControl(
                    kind = p[1],
                    path = p[2],
                    hzMultiplier = mult,
                    governor = p[4].trim(),
                    governors = p[5].trim().split(Regex("\\s+")).filter { it.isNotBlank() },
                    current = p[7].toLongOrNull() ?: 0L,
                    min = p[8].toLongOrNull() ?: 0L,
                    max = p[9].toLongOrNull() ?: 0L,
                    busyPercent = busy,
                    frequencies = freqs,
                    saved = false,
                    bootEnabled = false,
                )
            }
        }
        return clusters to gpu
    }

    private fun buildDirectRootSnapshot(
        module: ModuleStatus,
        deviceLabel: String,
        socLabel: String,
        bootId: String,
        samsung: SamsungControlsState,
        fallbackDisplay: DisplayRefreshState,
        clusters: List<PerfCluster>,
        gpu: PerfGpuControl?,
        ufcMaxTable: List<UfcMaxRow> = emptyList(),
        thermal: HardwareThermalSnapshot?,
        controllerBusy: Boolean = false,
        readError: String? = null,
    ): BackendSnapshot {
        val previewGpuCeilings = gpu?.frequencies?.map { if (gpu.hzMultiplier <= 1L) (it / 1000L).toInt() else it.toInt() }.orEmpty()
        val previewCpuCeilings = clusters.lastOrNull()?.frequenciesKhz?.map { it.toInt() }.orEmpty()
        val laneSummary = when {
            controllerBusy -> appString(R.string.controller_busy)
            module.pendingReboot -> appString(R.string.module_staged_settings)
            else -> appString(R.string.priority_module_needed)
        }
        val priorities = mapOf(
            PriorityResource.GPU to PriorityLaneState(
                resource = PriorityResource.GPU,
                ceilingsKhz = previewGpuCeilings,
                summary = laneSummary,
            ),
            PriorityResource.CPU_UFC to PriorityLaneState(
                resource = PriorityResource.CPU_UFC,
                ceilingsKhz = previewCpuCeilings,
                summary = laneSummary,
            ),
            PriorityResource.LITTLE_HEADROOM to PriorityLaneState(
                resource = PriorityResource.LITTLE_HEADROOM,
                summary = laneSummary,
            ),
        )

        return BackendSnapshot(
            deviceLabel = deviceLabel,
            socLabel = socLabel,
            bootId = bootId,
            revision = 0L,
            module = module,
            clusters = clusters,
            gpu = gpu,
            ufcMaxTable = ufcMaxTable,
            priorities = priorities,
            display = fallbackDisplay,
            samsung = samsung,
            thermal = thermal,
            error = readError ?: if (controllerBusy) appString(R.string.controller_busy_refresh) else null,
        )
    }

    internal suspend fun readTelemetrySample(
        gpu: PerfGpuControl?,
        includeHalThermal: Boolean = true,
        clusters: List<PerfCluster> = emptyList(),
        clusterTargets: Map<String, ClusterTargetMemory> = emptyMap(),
        gpuTarget: GpuTargetMemory? = null,
        nativeSnapshot: PowerTelemetrySnapshot? = null,
    ): Pair<PerfTelemetrySample?, HardwareThermalSnapshot?> {
        val hasNativeDisplay = nativeSnapshot?.display != null
        val hasNativeCpuUsage = nativeSnapshot?.cpuTotalBusyPercent != null
        val hasNativeThermals = !includeHalThermal && nativeSnapshot?.thermalZones?.isNotEmpty() == true
        val gpuCmd = if (gpu != null) {
            val p = shellQuote(gpu.path)
            if (gpu.kind == "kgsl") {
                // Samsung's gpu_clock nodes use another unit on Snapdragon.
                """
                _gc=''; _gmn=''; _gmx=''; _gb=''
                IFS= read -r _gc < $p/cur_freq 2>/dev/null || true
                IFS= read -r _gmn < $p/min_freq 2>/dev/null || true
                IFS= read -r _gmx < $p/max_freq 2>/dev/null || true
                IFS= read -r _gb < /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null || true
                printf 'GPU_CUR=%s\nGPU_MIN=%s\nGPU_MAX=%s\nGPU_BUSY=%s\n' "${'$'}_gc" "${'$'}_gmn" "${'$'}_gmx" "${'$'}_gb"
                """.trimIndent()
            } else if (gpu.path == "/sys/kernel/gpu") {
                """
                _gc=''; _gmn=''; _gmx=''; _gb=''
                IFS= read -r _gc < /sys/kernel/gpu/gpu_clock 2>/dev/null || true
                IFS= read -r _gmn < /sys/kernel/gpu/gpu_min_clock 2>/dev/null || true
                IFS= read -r _gmx < /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true
                IFS= read -r _gb < /sys/kernel/gpu/gpu_busy 2>/dev/null || true
                printf 'GPU_CUR=%s\nGPU_MIN=%s\nGPU_MAX=%s\nGPU_BUSY=%s\n' "${'$'}_gc" "${'$'}_gmn" "${'$'}_gmx" "${'$'}_gb"
                """.trimIndent()
            } else {
                """
                _gc=''; _gmn=''; _gmx=''; _gb=''
                IFS= read -r _gc < $p/cur_freq 2>/dev/null || true
                IFS= read -r _gmn < $p/min_freq 2>/dev/null || true
                IFS= read -r _gmx < $p/max_freq 2>/dev/null || true
                if [ "${'$'}_gc" = '' ] || [ "${'$'}_gc" = 0 ]; then
                    IFS= read -r _gc < /sys/kernel/gpu/gpu_clock 2>/dev/null || true
                fi
                if [ -r /sys/kernel/gpu/gpu_max_clock ]; then
                    IFS= read -r _gmx < /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true
                fi
                if [ -r /sys/kernel/gpu/gpu_busy ]; then
                    IFS= read -r _gb < /sys/kernel/gpu/gpu_busy 2>/dev/null || true
                elif [ -r /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage ]; then
                    IFS= read -r _gb < /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null || true
                fi
                printf 'GPU_CUR=%s\nGPU_MIN=%s\nGPU_MAX=%s\nGPU_BUSY=%s\n' "${'$'}_gc" "${'$'}_gmn" "${'$'}_gmx" "${'$'}_gb"
                """.trimIndent()
            }
        } else ""

        val statCmd = if (hasNativeCpuUsage) "" else {
            """awk '/^cpu[0-9]* / { print "STAT|" ${'$'}1 "|" ${'$'}2 "|" ${'$'}3 "|" ${'$'}4 "|" ${'$'}5 "|" ${'$'}6 "|" ${'$'}7 "|" ${'$'}8 }' /proc/stat 2>/dev/null"""
        }
        val panelCmd = if (hasNativeDisplay) "" else {
            """
            if [ -r /sys/class/lcd/panel/vrr ]; then
                read -r panel_hz panel_flags < /sys/class/lcd/panel/vrr && printf 'PANEL_HZ=%s\n' "${'$'}panel_hz"
            fi
            """.trimIndent()
        }
        val thermalCmd = if (hasNativeThermals) "" else {
            """
            printf '%s\n' '---THERMAL---'
            ${HardwareThermalProbe.command(includeHal = includeHalThermal)}
            """.trimIndent()
        }

        val cmd = """
            $statCmd
            for c in /sys/devices/system/cpu/cpu[0-9]*; do
                idx=${'$'}{c##*cpu}
                _on=1
                if [ -r "${'$'}c/online" ]; then
                    IFS= read -r _on < "${'$'}c/online" 2>/dev/null || _on=1
                fi
                printf 'ONLINE|%s|%s\n' "${'$'}idx" "${'$'}_on"
            done
            for p in /sys/devices/system/cpu/cpufreq/policy*; do
                [ -d "${'$'}p" ] || continue
                id=${'$'}{p##*/}
                _cur=''; _max=''
                IFS= read -r _cur < "${'$'}p/scaling_cur_freq" 2>/dev/null || true
                IFS= read -r _max < "${'$'}p/scaling_max_freq" 2>/dev/null || true
                printf 'CLU|%s|%s|%s\n' "${'$'}id" "${'$'}_cur" "${'$'}_max"
            done
            $panelCmd
            $gpuCmd
            if [ -r /sys/kernel/gpu/gpu_min_clock ]; then
                IFS= read -r _samsung_floor < /sys/kernel/gpu/gpu_min_clock && printf 'GPU_SAMSUNG_MIN=%s\n' "${'$'}_samsung_floor"
                for _df in /sys/class/devfreq/*sgpu*/min_freq; do
                    [ -r "${'$'}_df" ] && IFS= read -r _floor < "${'$'}_df" && printf 'GPU_DEVFREQ_MIN=%s\n' "${'$'}_floor"
                    break
                done
            fi
            ${ThrottleAttribution.shellSnippet()}
            ${ChargingTelemetryParser.shellSnippet()}
            $thermalCmd
        """.trimIndent()
        val lane = if (includeHalThermal) ShellLane.BACKGROUND else ShellLane.TELEMETRY
        val res = runner.run(lane, cmd)
        if (!res.isSuccess && res.stdout.isBlank()) return null to null
        val parts = res.stdout.split("---THERMAL---", limit = 2)
        val telemetryRaw = parts[0]
        val thermal = if (hasNativeThermals && nativeSnapshot != null) {
            HardwareThermalSnapshot(
                boot = nativeSnapshot.bootId,
                temperatures = buildList {
                    nativeSnapshot.battery?.tempDeciC?.let { dc ->
                        add(HardwareTemperature("BATTERY", "battery", dc.toLong() * 100L))
                    }
                    nativeSnapshot.thermalZones.forEach { z ->
                        add(HardwareTemperature(z.kind.name, z.name, z.tempMilliC.toLong()))
                    }
                },
                thermalStatus = null,
            )
        } else {
            parts.getOrNull(1)?.let { HardwareThermalProbe.parse(it) }
        }

        val curTicks = mutableMapOf<String, CpuTickSnapshot>()
        val coreOnline = mutableMapOf<Int, Boolean>()
        val clusterCur = mutableMapOf<String, Long>()
        val clusterMax = mutableMapOf<String, Long>()
        var gpuCur: Long? = null
        var panelRateHz: Int? = null
        var samsungGpuMin: Long? = null
        var devfreqGpuMin: Long? = null
        var gpuMin: Long? = null
        var gpuMax: Long? = null
        var gpuBusy: Double? = null

        for (line in telemetryRaw.lines()) {
            when {
                line.startsWith("STAT|") -> {
                    val f = line.split('|')
                    if (f.size >= 9) {
                        val name = f[1]
                        val nums = (2..8).mapNotNull { f[it].toLongOrNull() }
                        if (nums.size == 7) {
                            val total = nums.sum()
                            val idle = nums[3] + nums[4]
                            curTicks[name] = CpuTickSnapshot(total, idle)
                        }
                    }
                }
                line.startsWith("ONLINE|") -> {
                    val f = line.split('|')
                    val idx = f.getOrNull(1)?.toIntOrNull()
                    if (idx != null) coreOnline[idx] = f.getOrNull(2)?.trim() != "0"
                }
                line.startsWith("CLU|") -> {
                    val f = line.split('|')
                    if (f.size >= 4) {
                        f[2].toLongOrNull()?.let { clusterCur[f[1]] = it }
                        f[3].toLongOrNull()?.let { clusterMax[f[1]] = it }
                    }
                }
                line.startsWith("GPU_CUR=") -> gpuCur = line.removePrefix("GPU_CUR=").trim().toLongOrNull()
                line.startsWith("PANEL_HZ=") -> panelRateHz = line.substringAfter('=').toIntOrNull()?.takeIf { it in 1..1000 }
                line.startsWith("GPU_SAMSUNG_MIN=") -> samsungGpuMin = line.substringAfter('=').toLongOrNull()
                line.startsWith("GPU_DEVFREQ_MIN=") -> devfreqGpuMin = line.substringAfter('=').toLongOrNull()
                line.startsWith("GPU_MIN=") -> gpuMin = line.removePrefix("GPU_MIN=").trim().toLongOrNull()
                line.startsWith("GPU_MAX=") -> gpuMax = line.removePrefix("GPU_MAX=").trim().toLongOrNull()
                line.startsWith("GPU_BUSY=") -> {
                    gpuBusy = line.removePrefix("GPU_BUSY=").trim().removeSuffix("%").trim().toDoubleOrNull()
                }
            }
        }

        val signals = ThrottleAttribution.parseSignals(telemetryRaw).forGpu(gpu)
        val clusterLimiters = buildMap {
            for (c in clusters) {
                val targetMax = clusterTargets[c.id]?.maxKhz ?: c.requestedMaxKhz
                val effMax = clusterMax[c.id] ?: c.effectiveMaxKhz
                val lim = ThrottleAttribution.classifyClusterLimiter(
                    policyId = c.id,
                    hwMaxKhz = c.maxKhz,
                    userTargetMaxKhz = targetMax,
                    effectiveMaxKhz = effMax,
                    signals = signals,
                )
                if (lim != null) put(c.id, lim)
            }
        }
        val gpuAttr = gpu?.let { g ->
            ThrottleAttribution.classifyGpuLimiter(
                gpu = g,
                userTargetMax = gpuTarget?.max ?: g.requestedMax,
                liveMax = gpuMax ?: g.max,
                signals = signals,
            )
        }

        val cpuPct: Double?
        val coreUsage: Map<Int, Double>
        if (hasNativeCpuUsage && nativeSnapshot != null) {
            cpuPct = nativeSnapshot.cpuTotalBusyPercent?.toDouble()
            coreUsage = nativeSnapshot.coreBusyPercent.mapValues { (_, v) -> v.toDouble() }
        } else {
            val prev = prevCpuTicks
            prevCpuTicks = curTicks
            fun pct(name: String): Double? {
                val a = prev[name] ?: return null
                val b = curTicks[name] ?: return null
                val dt = b.total - a.total
                val di = b.idle - a.idle
                if (dt <= 0L) return null
                return (((dt - di).toDouble() / dt.toDouble()) * 100.0).coerceIn(0.0, 100.0)
            }
            cpuPct = pct("cpu")
            coreUsage = buildMap {
                curTicks.keys.filter { it.startsWith("cpu") && it.length > 3 }.forEach { k ->
                    val idx = k.removePrefix("cpu").toIntOrNull() ?: return@forEach
                    pct(k)?.let { put(idx, it) }
                }
            }
        }
        val effectivePanelRateHz = if (hasNativeDisplay) {
            nativeSnapshot?.display?.let { d -> if (d.panelActive == false) null else d.panelRateHz }
        } else {
            panelRateHz
        }

        val sample = PerfTelemetrySample(
            cpuUsagePercent = cpuPct,
            coreUsage = coreUsage,
            coreOnline = coreOnline,
            clusterCurrentKhz = clusterCur,
            clusterMaxKhz = clusterMax,
            clusterLimiters = clusterLimiters,
            gpuCurrent = gpuCur,
            gpuBusyPercent = gpuBusy,
            gpuMin = gpuMin,
            panelRateHz = effectivePanelRateHz,
            samsungGpuMin = samsungGpuMin,
            devfreqGpuMin = devfreqGpuMin,
            gpuMax = gpuMax,
            gpuEffectiveMax = gpuAttr?.first,
            gpuSiopMax = signals.gpuSiopMax,
            gpuPmQosMax = signals.gpuPmQosMax,
            gpuLimiter = gpuAttr?.second,
            tmuActiveCdevs = ThrottleAttribution.activeCpuGpuTmuCdevs(signals),
            chargingTelemetry = ChargingTelemetryParser.parse(telemetryRaw),
        )
        return sample to thermal
    }

    internal fun attributePower(
        raw: PowerTelemetrySnapshot?,
        sample: PerfTelemetrySample?,
        thermal: HardwareThermalSnapshot?,
        clusters: List<PerfCluster>,
    ): PowerTelemetrySnapshot? {
        if (raw == null) return null
        return ClusterPowerAttribution.attribute(
            snapshot = raw,
            clusters = clusters,
            clusterCurrentKhz = sample?.clusterCurrentKhz.orEmpty(),
            coreUsage = sample?.coreUsage.orEmpty(),
            coreOnline = sample?.coreOnline.orEmpty(),
            thermal = thermal,
            ems = emsEnergyModel,
        )
    }

    suspend fun applyCpuPolicy(
        state: ExynosPerfUiState,
        cluster: PerfCluster,
        governor: String,
        maxMhz: String,
        requestId: String? = null,
    ): ActionResult {
        if (governor !in cluster.governors) {
            return ActionResult.error(appString(R.string.cpu_governor_missing, governor, cluster.id))
        }
        if (!PerfGovernorGuard.isGovernorAllowed(governor, cluster)) {
            return ActionResult.error(PerfGovernorGuard.blockedReason(governor))
        }
        val release = maxMhz == STOCK_CLOCK
        val maxArg = if (release) cluster.releaseMaxKhz.toString() else perfFrequencyArgument(maxMhz)
            ?: return ActionResult.error(appString(R.string.cpu_frequency_invalid, cluster.id))

        if (state.module.active) {
            val priorMax = (cluster.requestedMaxKhz ?: cluster.effectiveMaxKhz).takeIf { it > 0L }?.toString() ?: "keep"
            return runModuleRequest(
                state,
                "policy ${cluster.id} $governor $maxArg ${cluster.governor} $priorMax",
                appString(R.string.cpu_updated, cluster.displayTitle),
                requestId = requestId,
            )
        }

        val p = "/sys/devices/system/cpu/cpufreq/${cluster.id}"
        val writeGov = if (governor != cluster.governor) {
            "chmod 644 $p/scaling_governor 2>/dev/null; printf '%s' ${shellQuote(governor)} > $p/scaling_governor || exit 1"
        } else ""
        val writeMax = if (maxArg != "keep") {
            "chmod 644 $p/scaling_max_freq 2>/dev/null; printf '%s' ${shellQuote(maxArg)} > $p/scaling_max_freq || exit 1"
        } else ""
        val cmd = """
            $writeGov
            $writeMax
            sleep 0.03
            _g=''; _m=''
            IFS= read -r _g < $p/scaling_governor 2>/dev/null || true
            IFS= read -r _m < $p/scaling_max_freq 2>/dev/null || true
            printf 'GOV=%s\nMAX=%s\n' "${'$'}_g" "${'$'}_m"
        """.trimIndent()
        val res = runner.run(ShellLane.CONTROL, cmd)
        if (!res.isSuccess) {
            return ActionResult.error(appString(R.string.cpu_write_failed, cluster.id, res.stderr.ifBlank { appString(R.string.sysfs_failed) }))
        }
        val kv = parseKv(res.stdout)
        val actualGov = kv["GOV"].orEmpty()
        val actualMax = kv["MAX"]?.toLongOrNull()
        if (actualGov != governor) {
            return ActionResult.error(appString(R.string.cpu_governor_mismatch, cluster.id, actualGov, governor))
        }
        if (maxArg != "keep" && (actualMax == null || actualMax <= 0)) {
            return ActionResult.error(appString(R.string.cpu_readback_missing, cluster.id))
        }
        if (maxArg != "keep") directClocks?.record(state.bootId, mapOf(cluster.id to maxArg.toLong().takeUnless { release }))
        return if (!release && maxArg != "keep" && actualMax != null && actualMax.toString() != maxArg) {
            ActionResult.success(
                appString(R.string.cpu_effective_cap, cluster.displayTitle, perfMhz(maxArg.toLong()), perfMhz(actualMax)),
                showNotice = true,
            )
        } else {
            ActionResult.success(appString(R.string.cpu_direct, cluster.displayTitle, governor, actualMax?.let { appString(R.string.freq_mhz_value, perfMhz(it)) } ?: appString(R.string.action_ok)))
        }
    }

    suspend fun applyGpuPolicy(
        state: ExynosPerfUiState,
        gpu: PerfGpuControl,
        governor: String,
        minMhz: String,
        maxMhz: String,
        requestId: String? = null,
    ): ActionResult {
        if (governor !in gpu.governors) {
            return ActionResult.error(appString(R.string.gpu_governor_missing, governor))
        }
        // devfreq reads 0 as "no limit" for either bound.
        val releaseMin = minMhz == STOCK_CLOCK
        val releaseMax = maxMhz == STOCK_CLOCK
        val minArg = if (releaseMin) "0" else perfFrequencyArgument(minMhz, gpu.hzMultiplier)
            ?: return ActionResult.error(appString(R.string.gpu_min_invalid))
        val maxArg = if (releaseMax) "0" else perfFrequencyArgument(maxMhz, gpu.hzMultiplier)
            ?: return ActionResult.error(appString(R.string.gpu_max_invalid))
        val minVal = minArg.toLongOrNull().takeUnless { releaseMin }
        val maxVal = maxArg.toLongOrNull().takeUnless { releaseMax }
        if (minVal != null && maxVal != null && minVal > maxVal) {
            return ActionResult.error(appString(R.string.gpu_range_invalid))
        }

        if (state.module.active) {
            if (releaseMax && !gpu.isExynosSgpu && (state.module.versionCode ?: 0) < KGSL_RELEASE_MODULE) {
                return ActionResult.error(appString(R.string.gpu_stock_needs_update))
            }
            val priorMin = gpu.min.takeIf { it > 0L }?.toString() ?: "0"
            val priorMax = gpu.max.takeIf { it > 0L }?.toString() ?: "0"
            return runModuleRequest(
                state,
                "gpu-policy ${gpu.kind} $governor $minArg $maxArg ${gpu.governor} $priorMin $priorMax",
                appString(R.string.gpu_clocks_updated),
                requestId = requestId,
            )
        }

        val p = shellQuote(gpu.path)
        val isKernelGpu = gpu.path == "/sys/kernel/gpu"
        val govFile = if (isKernelGpu) "$p/gpu_governor" else "$p/governor"
        val minFile = if (isKernelGpu) "$p/gpu_min_clock" else "$p/min_freq"
        val maxFile = if (isKernelGpu) "$p/gpu_max_clock" else "$p/max_freq"
        // Samsung's own nodes take a clock, not 0.
        val nodeMin = if (releaseMin) (gpu.frequencies.minOrNull() ?: 0L).toString() else minArg
        val nodeMax = if (releaseMax) (gpu.frequencies.maxOrNull() ?: 0L).toString() else maxArg
        val fileMin = if (isKernelGpu) nodeMin else minArg
        val fileMax = if (isKernelGpu) nodeMax else maxArg
        val raiseFirst = releaseMax || (maxVal != null && maxVal > gpu.max)
        val step1 = if (raiseFirst) {
            "printf '%s' ${shellQuote(fileMax)} > $maxFile || exit 1"
        } else if (minArg != "keep") {
            "printf '%s' ${shellQuote(fileMin)} > $minFile || exit 1"
        } else ""
        val step2 = if (raiseFirst) {
            if (minArg != "keep") "printf '%s' ${shellQuote(fileMin)} > $minFile || exit 1" else ""
        } else {
            if (maxArg != "keep") "printf '%s' ${shellQuote(fileMax)} > $maxFile || exit 1" else ""
        }
        val kGpuSync = if (gpu.isExynosSgpu && !isKernelGpu) {
            val kStep1 = if (raiseFirst) {
                "[ -w /sys/kernel/gpu/gpu_max_clock ] && printf '%s' ${shellQuote(maxArg)} > /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true"
            } else if (minArg != "keep") {
                "[ -w /sys/kernel/gpu/gpu_min_clock ] && printf '%s' ${shellQuote(minArg)} > /sys/kernel/gpu/gpu_min_clock 2>/dev/null || true"
            } else ""
            val kStep2 = if (raiseFirst) {
                if (minArg != "keep") "[ -w /sys/kernel/gpu/gpu_min_clock ] && printf '%s' ${shellQuote(minArg)} > /sys/kernel/gpu/gpu_min_clock 2>/dev/null || true" else ""
            } else {
                if (maxArg != "keep") "[ -w /sys/kernel/gpu/gpu_max_clock ] && printf '%s' ${shellQuote(maxArg)} > /sys/kernel/gpu/gpu_max_clock 2>/dev/null || true" else ""
            }
            "$kStep1\n$kStep2"
        } else ""
        val writeGov = if (governor != gpu.governor) {
            "printf '%s' ${shellQuote(governor)} > $govFile || exit 1"
        } else ""
        val cmd = """
            $writeGov
            $step1
            $step2
            $kGpuSync
            sleep 0.03
            _g=''; _mn=''; _mx=''
            IFS= read -r _g < $govFile 2>/dev/null || true
            IFS= read -r _mn < $minFile 2>/dev/null || true
            IFS= read -r _mx < $maxFile 2>/dev/null || true
            printf 'GOV=%s\nMIN=%s\nMAX=%s\n' "${'$'}_g" "${'$'}_mn" "${'$'}_mx"
        """.trimIndent()
        val res = runner.run(ShellLane.CONTROL, cmd)
        if (!res.isSuccess) {
            return ActionResult.error(appString(R.string.gpu_write_failed, res.stderr.ifBlank { appString(R.string.sysfs_failed) }))
        }
        val kv = parseKv(res.stdout)
        val rMin = kv["MIN"]?.toLongOrNull()
        val rMax = kv["MAX"]?.toLongOrNull()
        if (kv["GOV"] != governor || rMin == null || rMax == null) {
            return ActionResult.error(appString(R.string.gpu_direct_unconfirmed))
        }
        directClocks?.record(state.bootId, buildMap {
            if (minArg != "keep") put(DirectClocks.GPU_MIN, minVal)
            if (maxArg != "keep") put(DirectClocks.GPU_MAX, maxVal)
        })
        val rangeText = appString(R.string.gpu_clock_range, perfMhz(rMin, gpu.hzMultiplier), perfMhz(rMax, gpu.hzMultiplier))
        if ((minVal != null && minVal != rMin) || (maxVal != null && maxVal != rMax)) {
            return ActionResult.success(appString(R.string.gpu_effective_range, rangeText), showNotice = true)
        }
        return ActionResult.success(appString(R.string.gpu_direct, kv["GOV"] ?: governor, rangeText))
    }

    suspend fun applyBootPolicy(state: ExynosPerfUiState, policyId: String, enabled: Boolean): ActionResult {
        if (!state.module.active) return ActionResult.moduleRequired(appString(R.string.boot_cpu_feature))
        return runModuleRequest(
            state,
            "boot-policy $policyId ${if (enabled) 1 else 0}",
            if (enabled) appString(R.string.boot_cpu_enabled, policyId) else appString(R.string.boot_cpu_disabled, policyId),
        )
    }

    suspend fun applyBootGpu(state: ExynosPerfUiState, enabled: Boolean): ActionResult {
        if (!state.module.active) return ActionResult.moduleRequired(appString(R.string.boot_gpu_feature))
        return runModuleRequest(
            state,
            "boot-gpu ${if (enabled) 1 else 0}",
            if (enabled) appString(R.string.boot_gpu_enabled) else appString(R.string.boot_gpu_disabled),
        )
    }

    suspend fun applyPriorityLane(
        state: ExynosPerfUiState,
        resource: PriorityResource,
        enabled: Boolean,
        maxMhz: String,
        shouldAbort: () -> Boolean = { false },
        requestId: String? = null,
    ): ActionResult {
        if (!state.module.active) return ActionResult.moduleRequired(resource.label)
        val lane = state.priorities[resource]
        if (enabled && lane?.supported == false) return ActionResult.error(appString(R.string.priority_unsupported))
        val priorResRev = lane?.resourceRevision ?: 0L
        val khzArg = when {
            !enabled -> "0"
            resource == PriorityResource.LITTLE_HEADROOM -> {
                val littleMax = state.clusters.firstOrNull { it.id == "policy0" }?.frequenciesKhz?.maxOrNull() ?: 1824000L
                littleMax.toString()
            }
            else -> {
                val raw = perfRawFrequency(maxMhz)
                    ?: return ActionResult.error(appString(R.string.priority_frequency_invalid, resource.label))
                raw.toString()
            }
        }
        val selector = if (enabled && resource == PriorityResource.GPU && state.gpu?.kind == "kgsl" &&
            state.gpu.hzMultiplier == 1L) {
            khzArg.toIntOrNull()?.let { lane?.selectorByKhz?.get(it) }?.toString()
                ?: return ActionResult.error(appString(R.string.priority_unsupported))
        } else khzArg
        val detailed = runModuleRequestDetailed(
            state = state,
            opArgs = "frequency-priority ${resource.wireName} ${if (enabled) 1 else 0} $selector $priorResRev",
            successFallback = appString(R.string.priority_request_result, resource.label, if (enabled) appString(R.string.value_enabled) else appString(R.string.value_turned_off)),
            bootFence = true,
            lane = ShellLane.CONTROL,
            requestId = requestId,
        )
        if (!detailed.result.ok || detailed.resultCode != "PENDING") return detailed.result
        if (shouldAbort()) return ActionResult.success(appString(R.string.request_superseded))
        return awaitPrioritySettlement(
            state = state,
            targetResource = resource,
            expectEnabled = enabled,
            expectedKhz = khzArg.toIntOrNull(),
            transaction = detailed.txId,
            fallbackSuccess = appString(R.string.priority_request_result, resource.label, if (enabled) appString(R.string.value_active) else appString(R.string.value_turned_off)),
            shouldAbort = shouldAbort,
        )
    }

    /** Receipt polling budget; tests shorten it. */
    internal data class RecoveryPolling(
        val initialIntervalMs: Long = 300L,
        val maxIntervalMs: Long = 1_000L,
        val deadlineMs: Long = 95_000L,
        /** exit 1: the transaction is missing or invalid, so stop polling. */
        val maxMissingReplies: Int = 3,
        /** Busy, timed out or unreadable while recovery runs. */
        val maxTransientFailures: Int = 15,
    )
    internal var recoveryPolling = RecoveryPolling()

    /** [txId] is set only when the controller accepted the recovery. */
    data class RecoverySubmission(val result: ActionResult, val txId: String?)

    suspend fun recoverPriority(state: ExynosPerfUiState): ActionResult {
        val submitted = submitPriorityRecovery(state)
        val txId = submitted.txId ?: return submitted.result
        return awaitRecoveryReceipt(state.module.ctlPath, txId)
    }

    // Runs on CONTROL so a tap never queues behind background scans.
    suspend fun submitPriorityRecovery(state: ExynosPerfUiState): RecoverySubmission {
        if (!state.module.active) return RecoverySubmission(ActionResult.moduleRequired(appString(R.string.priority_recovery_feature)), null)
        // The module refuses to recover a worker from an earlier boot. Those lanes are restored instead.
        val stopped = state.priorities.values.filter { it.stopped }
        if (stopped.isNotEmpty() && stopped.none { it.sessionCurrentBoot }) {
            return RecoverySubmission(restoreEarlierBootLanes(ShellLane.CONTROL), null)
        }
        var current = state
        if (current.priorityWorkerSession == null && current.priorities.values.none { it.workerSession != null }) {
            val read = fetchPriorityStates(state.module.ctlPath, state.bootId, state.gpu, state.clusters, ShellLane.CONTROL)
            if (read != null) current = current.withPriorityReadback(read)
        }
        val first = submitRecoveryOnce(current)
        if (first.txId != null || first.result.ok || first.result.requiresModule) return first
        // Automatic recovery may already have replaced the worker, which makes this request stale, not failed.
        val read = fetchPriorityStates(state.module.ctlPath, state.bootId, state.gpu, state.clusters, ShellLane.CONTROL)
            ?: return first
        if (read.priorities.values.none { it.stopped })
            return RecoverySubmission(ActionResult.success(appString(R.string.priority_recovery_already_running), showNotice = true), null)
        val refreshed = current.withPriorityReadback(read)
        val sameRequest = refreshed.priorityWorkerSession == current.priorityWorkerSession &&
            refreshed.revision == current.revision
        return if (sameRequest) first else submitRecoveryOnce(refreshed)
    }

    private fun ExynosPerfUiState.withPriorityReadback(read: PriorityReadback) = copy(
        priorities = read.priorities,
        priorityWorkerSession = read.workerSession ?: priorityWorkerSession,
        revision = read.revision ?: revision,
    )

    private suspend fun submitRecoveryOnce(state: ExynosPerfUiState): RecoverySubmission {
        val workerSession = state.priorityWorkerSession
            ?: state.priorities.values.firstNotNullOfOrNull { it.workerSession }
            ?: return RecoverySubmission(ActionResult.error(appString(R.string.priority_no_session)), null)
        val detailed = runModuleRequestDetailed(
            state = state,
            opArgs = "frequency-recover $workerSession",
            successFallback = appString(R.string.priority_recovered),
            bootFence = true,
            lane = ShellLane.CONTROL,
        )
        if (!detailed.result.ok || detailed.resultCode == "APPLIED") return RecoverySubmission(detailed.result, null)
        return RecoverySubmission(detailed.result, detailed.txId)
    }

    // The module verifies every enabled lane before issuing APPLIED. A missing snapshot is not proof.
    // The result read is lock-free, so it can poll on CONTROL.
    internal suspend fun awaitRecoveryReceipt(
        ctlPath: String,
        txId: String,
        onProgress: (stage: String?, message: String?) -> Unit = { _, _ -> },
    ): ActionResult {
        val command = "${shellQuote(ctlPath)} managed frequency-recovery-result ${shellQuote(txId)}"
        val polling = recoveryPolling
        val started = System.nanoTime()
        var missing = 0
        var transient = 0
        var interval = polling.initialIntervalMs
        var lastStage: String? = null
        while (System.nanoTime() - started < polling.deadlineMs * 1_000_000L) {
            delay(interval)
            interval = (interval * 5 / 3).coerceAtMost(polling.maxIntervalMs)
            val poll = runner.run(ShellLane.CONTROL, command)
            if (poll.exitCode == 1) {
                if (++missing >= polling.maxMissingReplies) return ActionResult.error(appString(R.string.priority_recovery_unconfirmed))
                continue
            }
            val receipt = if (poll.isSuccess) runCatching { JSONObject(poll.stdout) }.getOrNull() else null
            if (receipt == null || receipt.optString("id") != txId || receipt.optString("result").isBlank()) {
                if (++transient >= polling.maxTransientFailures) return ActionResult.error(appString(R.string.priority_recovery_unconfirmed))
                continue
            }
            missing = 0
            transient = 0
            val message = receipt.optString("message").takeIf { it.isNotBlank() }?.let(::controllerMessage)
            when (receipt.optString("result")) {
                "PENDING" -> {
                    val stage = receipt.optString("stage").takeIf { it.isNotBlank() }
                    if (stage != null && stage != lastStage) {
                        lastStage = stage
                        onProgress(stage, message)
                    }
                }
                "APPLIED" -> return ActionResult.success(message ?: appString(R.string.priority_recovered), showNotice = true)
                else -> return ActionResult.error(message ?: appString(R.string.priority_recovery_failed))
            }
        }
        return ActionResult.error(appString(R.string.priority_recovery_timeout))
    }

    private suspend fun awaitPrioritySettlement(
        state: ExynosPerfUiState,
        targetResource: PriorityResource,
        expectEnabled: Boolean,
        expectedKhz: Int?,
        transaction: String,
        fallbackSuccess: String,
        shouldAbort: () -> Boolean,
    ): ActionResult {
        val command = "printf 'STATES='; ${shellQuote(state.module.ctlPath)} managed frequency-states"
        val started = System.nanoTime()
        while (System.nanoTime() - started < 8_000_000_000L) {
            delay(150L)
            if (shouldAbort()) return ActionResult.success(appString(R.string.request_superseded))
            val poll = runner.run(ShellLane.CONTROL, command)
            if (shouldAbort()) return ActionResult.success(appString(R.string.request_superseded))
            if (!poll.isSuccess) continue
            val observed = extractSection(poll.stdout, "STATES")?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }?.optJSONObject(targetResource.wireName) ?: continue
            if (observed.has("operation") && observed.optString("operation") != transaction) continue
            val lane = parseModulePriorities(poll.stdout, null, state.gpu, state.clusters).first[targetResource]
                ?: continue
            if (!lane.hasReadback) continue
            if (!expectEnabled && !lane.enabled && !lane.verifiedActive) return ActionResult.success(fallbackSuccess)
            if (expectEnabled && lane.enabled && lane.maxKhz == expectedKhz && lane.verifiedActive && !lane.workerStopped)
                return ActionResult.success(fallbackSuccess)
            if (expectEnabled && lane.workerStopped && !lane.failureReason.isNullOrBlank())
                return ActionResult.error(appString(R.string.control_error_detail, targetResource.label, lane.failureReason))
        }
        return ActionResult.error(appString(R.string.priority_not_confirmed, targetResource.label))
    }

    suspend fun applyDisplayRate(
        state: ExynosPerfUiState,
        modeId: Int?,
        tappedMode: DisplayModeOption? = state.display.availableModes.singleOrNull { it.id == modeId },
        requestId: String? = null,
    ): ActionResult {
        if (!state.module.active) return ActionResult.moduleRequired(appString(R.string.display_lock_feature))
        var requestState = state
        var controller = state.display
        if (controller.capHash == null || controller.priorHash == null) {
            val observed = fetchModuleDisplay(state.module.ctlPath, state.bootId)
            if (observed?.capHash != null && observed.priorHash != null) {
                controller = observed
            } else {
                // The mode probe failed; verify the boot and revision instead.
                val retry = runner.run(ShellLane.CONTROL, """
                    (
                        printf 'BOOT=%s\n' "${'$'}(cat /proc/sys/kernel/random/boot_id)"
                        if [ -e ${shellQuote(MODULE_STATE_FILE)} ]; then
                            sed -n '/^REVISION=/p' ${shellQuote(MODULE_STATE_FILE)} || exit 1
                        else printf 'REVISION=0\n'; fi
                        printf 'DISP='
                        sh ${shellQuote(state.module.ctlPath)} managed display-state </dev/null
                    )
                """.trimIndent())
                if (!retry.isSuccess) return ActionResult.error(appString(R.string.display_read_failed))
                val metadata = parseKv(retry.stdout)
                if (state.bootId.isBlank() || metadata["BOOT"] != state.bootId) {
                    return ActionResult.error(appString(R.string.display_changed))
                }
                val revision = metadata["REVISION"]?.toLongOrNull()
                    ?: return ActionResult.error(appString(R.string.display_revision_missing))
                controller = parseModuleDisplay(retry.stdout)
                    ?: return ActionResult.error(appString(R.string.display_read_failed))
                requestState = state.copy(revision = revision)
            }
        }
        val capHash = controller.capHash ?: return ActionResult.error(appString(R.string.display_read_failed))
        val priorHash = controller.priorHash ?: return ActionResult.error(appString(R.string.display_baseline_missing))
        val choice = if (modeId == null) "system" else {
            val target = tappedMode
                ?: return ActionResult.error(appString(R.string.display_modes_changed))
            // Android can expose app-specific mode ids. Resolve the rate against the physical modes.
            val matching = controller.availableModes.filter {
                it.width == target.width && it.height == target.height && kotlin.math.abs(it.rateHz - target.rateHz) < 0.01f
            }
            val mode = matching.singleOrNull { it.id == target.id } ?: matching.singleOrNull()
                ?: return ActionResult.error(appString(R.string.display_rate_unavailable))
            mode.id.toString()
        }
        return writeDisplay(
            requestState.copy(display = controller),
            "display-mode $choice $capHash $priorHash",
            if (modeId == null) appString(R.string.display_returned_to_system) else appString(R.string.display_mode_updated),
            requestId,
        )
    }

    suspend fun applyDisplayPower(state: ExynosPerfUiState, choice: String, requestId: String? = null): ActionResult {
        if (!state.module.active) return ActionResult.moduleRequired(appString(R.string.display_power_feature))
        val display = state.display.takeIf { it.capHash != null && it.powerHash != null }
            ?: fetchModuleDisplay(state.module.ctlPath, state.bootId)
            ?: return ActionResult.error(appString(R.string.display_caps_missing))
        val capHash = display.capHash ?: return ActionResult.error(appString(R.string.display_caps_missing))
        val powerHash = display.powerHash?.takeIf { display.powerSupported && choice in setOf("system", "allow", "limit") }
            ?: return ActionResult.error(appString(R.string.display_power_missing))
        return writeDisplay(
            state.copy(display = display),
            "display-power $choice $capHash $powerHash",
            appString(R.string.display_power_applied, choice),
            requestId,
        )
    }

    private suspend fun writeDisplay(
        state: ExynosPerfUiState, operation: String, success: String, requestId: String?,
    ): ActionResult {
        val receipt = runModuleRequestDetailed(state, operation, success, requestId = requestId)
        val result = receipt.result
        if (!result.ok || receipt.resultCode != "APPLIED" || receipt.revision != state.revision + 1) return result
        // The controller read the display after the write, under its lock. Reuse only that observation.
        val file = "${MODULE_STATE_FILE.substringBeforeLast('/')}/requests/${receipt.txId}/after.state"
        val read = runner.run(ShellLane.CONTROL, "cat ${shellQuote(file)}")
        if (!read.isSuccess) return result
        val after = parseModuleDisplay("DISP=${read.stdout.trim()}", state.bootId)
            ?.takeIf { it.priorHash != null && it.activeModeId != null } ?: return result
        if ((after.width != null && state.display.width != null && after.width != state.display.width) ||
            (after.height != null && state.display.height != null && after.height != state.display.height)) return result
        val power = operation.startsWith("display-power ")
        if (power && (!after.powerSupported || after.powerHash == null)) return result
        val selection = if (power) after.powerSelected else after.selected
        val expected = operation.substringAfter(' ').substringBefore(' ')
        val verified = if (selection == expected) result else ActionResult.error(appString(R.string.display_save_mismatch))
        return verified.copy(
            displayReadback = after.copy(capHash = state.display.capHash, availableModes = state.display.availableModes),
            revision = receipt.revision,
        )
    }

    suspend fun applySamsungLightProfile(enabled: Boolean): ActionResult {
        val want = if (enabled) "1" else "0"
        val res = runner.run(
            """
            settings --user 0 put global sem_low_heat_mode $want || exit 1
            printf 'VAL=%s\n' "${'$'}(settings --user 0 get global sem_low_heat_mode 2>/dev/null)"
            """.trimIndent(),
        )
        if (!res.isSuccess) return ActionResult.error(appString(R.string.profile_failed))
        val actual = parseKv(res.stdout)["VAL"]
        return if (actual == want) {
            ActionResult.success(appString(R.string.profile_set, if (enabled) appString(R.string.samsung_profile_light) else appString(R.string.samsung_profile_standard)))
        } else {
            ActionResult.error(appString(R.string.profile_mismatch, actual))
        }
    }

    /**
     * SDHMS reads the feature once at start, so this restarts it. HyPer keeps requests of the dead
     * process (a leftover screen-off mode would win), so release those here.
     */
    suspend fun applyProcessingSupport(enabled: Boolean, bootId: String): ActionResult {
        val want = if (enabled) 1 else 0
        val res = runner.run(
            ShellLane.CONTROL,
            """
            old=${'$'}(pidof com.sec.android.sdhms | awk '{print ${'$'}1}')
            [ -n "${'$'}old" ] || { echo ERR=no-sdhms; exit 1; }
            settings --user 0 put global ${SdhmsHookContract.KEY_PROCESSING_SUPPORT} $want || exit 1
            kill -TERM "${'$'}old" || exit 1
            i=0; new=
            while [ "${'$'}i" -lt 60 ]; do
                new=${'$'}(pidof com.sec.android.sdhms | awk '{print ${'$'}1}')
                [ -n "${'$'}new" ] && [ "${'$'}new" != "${'$'}old" ] && break
                new=; sleep 0.2; i=${'$'}((i + 1))
            done
            i=0
            while [ $want = 1 ] && [ -n "${'$'}new" ] && [ "${'$'}i" -lt 40 ]; do
                [ "${'$'}(settings --user 0 get global ${SdhmsHookContract.KEY_PROCESSING_APPLIED})" = "${'$'}new" ] && break
                sleep 0.2; i=${'$'}((i + 1))
            done
            printf 'OLD=%s\nNEW=%s\nAPPLIED=%s\n' "${'$'}old" "${'$'}new" \
                "${'$'}(settings --user 0 get global ${SdhmsHookContract.KEY_PROCESSING_APPLIED})"
            """.trimIndent(),
        )
        val kv = parseKv(res.stdout)
        val old = kv["OLD"]?.toIntOrNull()
        val new = kv["NEW"]?.toIntOrNull()
        if (old != null) {
            val stale = SamsungHyperOrphanCleaner.scan(runner, bootId).deadOrphans.filter { it.pid == old }
            if (stale.isNotEmpty()) SamsungHyperOrphanCleaner.releaseOrphans(runner, stale, bootId)
        }
        if (!res.isSuccess || new == null) return ActionResult.error(appString(R.string.processing_support_failed))
        if (!enabled) return ActionResult.success(appString(R.string.processing_support_off))
        if (kv["APPLIED"]?.toIntOrNull() == new) return ActionResult.success(appString(R.string.processing_support_on))
        runner.run("settings --user 0 put global ${SdhmsHookContract.KEY_PROCESSING_SUPPORT} 0")
        return ActionResult.error(appString(R.string.processing_support_no_hook))
    }

    suspend fun applySamsungProcessing(level: SamsungProcessingLevel): ActionResult {
        val res = runner.run(
            """
            settings --user 0 put global enhanced_processing ${level.enhancedProcessing} || exit 1
            settings --user 0 put global sem_enhanced_cpu_responsiveness ${level.cpuResponsiveness} || exit 1
            printf 'ENH=%s\nRESP=%s\n' \
                "${'$'}(settings --user 0 get global enhanced_processing 2>/dev/null)" \
                "${'$'}(settings --user 0 get global sem_enhanced_cpu_responsiveness 2>/dev/null)"
            """.trimIndent(),
        )
        if (!res.isSuccess) return ActionResult.error(appString(R.string.processing_failed))
        val kv = parseKv(res.stdout)
        return if (kv["ENH"] == level.enhancedProcessing.toString() && kv["RESP"] == level.cpuResponsiveness.toString()) {
            ActionResult.success(appString(R.string.processing_set, level.label))
        } else {
            ActionResult.error(appString(R.string.processing_mismatch, kv["ENH"], kv["RESP"]))
        }
    }

    suspend fun applyPreset(
        state: ExynosPerfUiState,
        preset: PerfPreset,
        sdhmsBridge: SdhmsBridge? = null,
        thermalBypass: ThermalBypassController? = null,
    ): ActionResult = applyPresetSteps(
        state, PerfPresets.withProcessingSupport(preset, state), sdhmsBridge, thermalBypass,
    ).toActionResult()

    /**
     * Applies [preset] in order. A step runs only when its control differs; [hooks] report progress,
     * stop between steps and skip controls changed by hand meanwhile.
     */
    suspend fun applyPresetSteps(
        state: ExynosPerfUiState,
        preset: PerfPreset,
        sdhmsBridge: SdhmsBridge? = null,
        thermalBypass: ThermalBypassController? = null,
        hooks: PresetApplyHooks = PresetApplyHooks(),
    ): PresetOutcome {
        val name = preset.name
        if (preset.values["thermalBypass.active"] == "true") {
            if (!state.thermalBypass.supported) {
                return PresetOutcome(preset.id, name, refused = appString(R.string.bypass_unsupported), refusedThermal = true)
            }
            if (!state.thermalBypass.acknowledgedWarning || thermalBypass == null) {
                return PresetOutcome(preset.id, name, refused = appString(R.string.preset_ack_required), refusedThermal = true)
            }
        }
        for (cluster in state.clusters) {
            val gov = preset.values["${cluster.id}.governor"] ?: continue
            if (!PerfGovernorGuard.isGovernorAllowed(gov, cluster)) {
                return PresetOutcome(preset.id, name, refused = PerfGovernorGuard.blockedReason(gov))
            }
        }

        var currentState = state
        var skippedModuleLanes = 0
        val steps = mutableListOf<PresetStep>()

        // Priority first: it opens the UFCC ceilings before the sysfs CPU ceilings are written, and
        // changing GPU priority resets gpu_min_clock.
        val laneSpecs = listOf(
            Triple("cpuPriority", PriorityResource.CPU_UFC, preset.values["cpuPriority.maximum"].orEmpty()),
            Triple("littleHeadroom", PriorityResource.LITTLE_HEADROOM, ""),
            Triple("gpuPriority", PriorityResource.GPU, preset.values["gpuPriority.maximum"].orEmpty()),
        )
        for ((prefix, resource, maxMhz) in laneSpecs) {
            val enabledStr = preset.values["$prefix.enabled"] ?: continue
            val enabled = enabledStr.toBooleanStrictOrNull() ?: continue
            if (!state.module.active) {
                if (enabled) skippedModuleLanes++
                continue
            }
            val curLane = state.priorities[resource]
            val targetKhz = if (!enabled) null else if (resource == PriorityResource.LITTLE_HEADROOM) {
                state.clusters.firstOrNull { it.id == "policy0" }?.frequenciesKhz?.maxOrNull()?.toInt() ?: 1824000
            } else {
                perfRawFrequency(maxMhz)?.toInt()
            }
            val alreadyMatches = curLane != null && curLane.enabled == enabled && (
                (!enabled && !curLane.verifiedActive) ||
                    (enabled && curLane.verifiedActive && (resource == PriorityResource.LITTLE_HEADROOM || curLane.maxKhz == targetKhz))
                )
            if (alreadyMatches) continue
            steps += PresetStep(prefix) {
                val r = applyPriorityLane(currentState, resource, enabled, maxMhz)
                if (r.ok) {
                    val nextRev = currentState.revision + 1
                    val updatedPriorities = currentState.priorities.toMutableMap()
                    val existing = updatedPriorities[resource] ?: PriorityLaneState(resource = resource)
                    updatedPriorities[resource] = existing.copy(enabled = enabled, verifiedActive = enabled, maxKhz = targetKhz ?: existing.maxKhz, resourceRevision = nextRev)
                    currentState = currentState.copy(revision = nextRev, priorities = updatedPriorities)
                }
                r
            }
        }

        for (cluster in state.clusters) {
            val gov = preset.values["${cluster.id}.governor"]
            val max = preset.values["${cluster.id}.max"]
            if (gov == null && max == null) continue
            val targetGov = gov ?: cluster.governor
            val targetMaxKhz = max?.let { perfRawFrequency(it) }
            val desiredMaxKhz = cluster.requestedMaxKhz ?: cluster.effectiveMaxKhz
            val liveMatches = targetMaxKhz == null || cluster.effectiveMaxKhz == targetMaxKhz
            val maxMatches = when (max) {
                null -> true
                STOCK_CLOCK -> cluster.stockMax
                else -> !cluster.stockMax && (targetMaxKhz == null || (desiredMaxKhz == targetMaxKhz && liveMatches))
            }
            if (state.module.active && (cluster.saved || max == STOCK_CLOCK) && cluster.governor == targetGov && maxMatches) {
                continue
            }
            steps += PresetStep(cluster.id) {
                val live = currentState.clusters.firstOrNull { it.id == cluster.id } ?: cluster
                val r = applyCpuPolicy(currentState, live, targetGov, max.orEmpty())
                if (r.ok && currentState.module.active) currentState = currentState.copy(revision = currentState.revision + 1)
                r
            }
        }

        val gpu = state.gpu
        if (gpu != null && preset.values.keys.any { it.startsWith("gpu.") }) {
            val gov = preset.values["gpu.governor"] ?: gpu.governor
            val min = preset.values["gpu.min"].orEmpty()
            val max = preset.values["gpu.max"].orEmpty()
            val targetMin = perfRawFrequency(min, gpu.hzMultiplier)
            val targetMax = perfRawFrequency(max, gpu.hzMultiplier)
            val gpuMatches = state.module.active && gpu.saved && gpu.governor == gov &&
                (if (min == STOCK_CLOCK) gpu.stockMin
                else targetMin == null || (!gpu.stockMin && (gpu.requestedMin ?: gpu.min) == targetMin && gpu.min == targetMin)) &&
                (if (max == STOCK_CLOCK) gpu.stockMax
                else targetMax == null || (!gpu.stockMax && (gpu.requestedMax ?: gpu.max) == targetMax && gpu.max == targetMax))
            if (!gpuMatches) {
                steps += PresetStep("gpu") {
                    var liveGpu = currentState.gpu ?: gpu
                    var r = applyGpuPolicy(currentState, liveGpu, gov, min, max)
                    if (r.retryableConflict && currentState.module.active) {
                        val sync = readClockSyncState(moduleActive = true, bootId = currentState.bootId)
                        if (sync != null) {
                            currentState = currentState.copy(
                                revision = sync.revision ?: currentState.revision,
                                clusters = sync.clusters.ifEmpty { currentState.clusters },
                                gpu = sync.gpu ?: currentState.gpu,
                            )
                            liveGpu = currentState.gpu ?: liveGpu
                            r = applyGpuPolicy(currentState, liveGpu, gov, min, max)
                        }
                    }
                    if (r.ok && currentState.module.active) currentState = currentState.copy(revision = currentState.revision + 1)
                    r
                }
            }
        }

        preset.values["display.refreshRate"]?.let { targetRate ->
            if (state.module.active && state.display.availableModes.isNotEmpty() && state.display.selected != targetRate) {
                val hz = if (targetRate == "system") null else targetRate.toIntOrNull()
                if (targetRate == "system" || hz != null) {
                    steps += PresetStep("display") {
                        val r = applyDisplayRate(currentState, hz)
                        if (r.ok) currentState = currentState.copy(revision = currentState.revision + 1)
                        r
                    }
                }
            }
        }

        if (state.samsung.isSamsung) {
            preset.values["samsung.lightProfile"]?.toBooleanStrictOrNull()?.let { targetLight ->
                if (state.samsung.lightProfileEnabled != targetLight) {
                    steps += PresetStep("samsung.lightProfile") { applySamsungLightProfile(targetLight) }
                }
            }
            preset.values["samsung.processing"]?.let { levelName ->
                val targetLevel = runCatching { SamsungProcessingLevel.valueOf(levelName) }.getOrNull()
                if (targetLevel != null && state.samsung.processingLevel != targetLevel) {
                    steps += PresetStep("samsung.processing") { applySamsungProcessing(targetLevel) }
                }
            }
        }

        if (sdhmsBridge != null && preset.values.keys.any { it.startsWith("sdhms.") }) {
            val cur = state.sdhms
            val targetEnabled = preset.values["sdhms.enabled"]?.toBooleanStrictOrNull() ?: cur.enabled
            if (preset.values.containsKey("sdhms.enabled") && targetEnabled != cur.enabled) {
                steps += PresetStep("sdhms.enabled") { sdhmsBridge.setEnabled(targetEnabled) }
            }
            preset.values["sdhms.thermalDeltaC"]?.toIntOrNull()?.let { targetDelta ->
                if (targetDelta != cur.thermalDeltaC || (targetEnabled && cur.liveDeltaC != targetDelta)) {
                    // Do not fail when the LSPosed hook is inactive.
                    val applyLive = targetEnabled && cur.hookActive
                    steps += PresetStep("sdhms.thermalDeltaC") { sdhmsBridge.setThermalDelta(targetDelta, applyLive, cur.hookActive) }
                }
            }
            fun switch(key: String, current: Boolean, set: suspend (Boolean) -> ActionResult) {
                preset.values[key]?.toBooleanStrictOrNull()?.let { v ->
                    if (v != current) steps += PresetStep(key) { set(v) }
                }
            }
            switch("sdhms.releaseBrightness", cur.releaseBrightness) { sdhmsBridge.setBrightnessRelease(it) }
            switch("sdhms.releaseModem", cur.releaseModem) { sdhmsBridge.setModemRelease(it, cur.hookActive, cur.modemReady) }
            switch("sdhms.keepMultiWindow", cur.keepMultiWindow) { sdhmsBridge.setMultiWindowRelease(it) }
            switch("sdhms.releaseCpuCaps", cur.releaseCpuCaps) { sdhmsBridge.setCpuCapRelease(it) }
            switch("sdhms.releaseGpuCaps", cur.releaseGpuCaps) { sdhmsBridge.setGpuCapRelease(it) }
            switch("sdhms.releaseChargingCaps", cur.releaseChargingCaps) { sdhmsBridge.setChargingRelease(it) }
        }

        // Last Samsung step: it restarts Device Health, which then starts with every value above.
        if (preset.values[PerfPresets.PROCESSING_SUPPORT] == "true" && !state.samsung.processingWorks) {
            steps += PresetStep(PerfPresets.PROCESSING_SUPPORT) { applyProcessingSupport(true, currentState.bootId) }
        }

        var saveBypassPreferences: ThermalBypassState? = null
        if (state.thermalBypass.supported && thermalBypass != null && preset.values.keys.any { it.startsWith("thermalBypass.") }) {
            val cur = state.thermalBypass
            val targetActive = preset.values["thermalBypass.active"]?.toBooleanStrictOrNull() ?: cur.active
            val merged = cur.copy(
                active = targetActive,
                cpuTmuBypass = preset.values["thermalBypass.cpuTmu"]?.toBooleanStrictOrNull() ?: cur.cpuTmuBypass,
                gpuTmuBypass = preset.values["thermalBypass.gpuTmu"]?.toBooleanStrictOrNull() ?: cur.gpuTmuBypass,
                auxTmuBypass = preset.values["thermalBypass.auxTmu"]?.toBooleanStrictOrNull() ?: cur.auxTmuBypass,
                directLimitRelease = preset.values["thermalBypass.directLimits"]?.toBooleanStrictOrNull() ?: cur.directLimitRelease,
                watchdogEnabled = preset.values["thermalBypass.watchdog"]?.toBooleanStrictOrNull() ?: cur.watchdogEnabled,
                watchdogBatMaxC = preset.values["thermalBypass.batLimitC"]?.toIntOrNull() ?: cur.watchdogBatMaxC,
                watchdogSocMaxC = preset.values["thermalBypass.socLimitC"]?.toIntOrNull() ?: cur.watchdogSocMaxC,
                chargingLrpGuard = preset.values["thermalBypass.chargingGuard"]?.toBooleanStrictOrNull() ?: cur.chargingLrpGuard,
                chargingGuardBatMaxC = (preset.values["thermalBypass.chargingMaxC"]?.toIntOrNull() ?: cur.chargingGuardBatMaxC).coerceIn(42, 45),
                lastTripMessage = null,
            )
            val normalized = if (!merged.watchdogEnabled && merged.chargingLrpGuard) {
                merged.copy(chargingLrpGuard = false)
            } else merged
            if (!targetActive) {
                if (preset.values.keys.any { it.startsWith("thermalBypass.") && it != "thermalBypass.active" }) {
                    saveBypassPreferences = normalized
                }
                if (cur.active || cur.pauseToken != null || cur.disabledZoneNames.isNotEmpty()) {
                    steps += PresetStep(PresetSteps.THERMAL) { thermalBypass.applyPresetBypass(currentState.module, normalized) }
                }
            } else {
                val anyLayer = normalized.cpuTmuBypass || normalized.gpuTmuBypass || normalized.auxTmuBypass || normalized.directLimitRelease
                val effectiveTarget = if (anyLayer) normalized else normalized.copy(
                    cpuTmuBypass = true,
                    gpuTmuBypass = true,
                    directLimitRelease = true,
                )
                val alreadyMatches = cur.active &&
                    cur.cpuTmuBypass == effectiveTarget.cpuTmuBypass &&
                    cur.gpuTmuBypass == effectiveTarget.gpuTmuBypass &&
                    cur.auxTmuBypass == effectiveTarget.auxTmuBypass &&
                    cur.directLimitRelease == effectiveTarget.directLimitRelease &&
                    cur.watchdogEnabled == effectiveTarget.watchdogEnabled &&
                    cur.watchdogBatMaxC == effectiveTarget.watchdogBatMaxC &&
                    cur.watchdogSocMaxC == effectiveTarget.watchdogSocMaxC &&
                    cur.chargingLrpGuard == effectiveTarget.chargingLrpGuard &&
                    cur.chargingGuardBatMaxC == effectiveTarget.chargingGuardBatMaxC &&
                    !cur.staleStateDetected
                if (!alreadyMatches) {
                    steps += PresetStep(PresetSteps.THERMAL) { thermalBypass.applyPresetBypass(currentState.module, effectiveTarget) }
                }
            }
        }

        val outcome = runPresetSteps(preset.id, name, steps, hooks, skippedModuleLanes)
        val bypassPrefs = saveBypassPreferences
        if (bypassPrefs != null && thermalBypass != null && outcome.stopped.isEmpty() &&
            !hooks.ownerTouched(PresetSteps.controlKey(PresetSteps.THERMAL))
        ) {
            thermalBypass.savePreferences(bypassPrefs)
        }
        return outcome
    }

    suspend fun restoreStockDefaults(state: ExynosPerfUiState, resetSamsungSettings: Boolean): ActionResult {
        var currentState = state
        val errors = mutableListOf<String>()

        if (currentState.module.active) {
            for (resource in PriorityResource.entries) {
                if (currentState.priorities[resource]?.enabled == true) {
                    val r = applyPriorityLane(currentState, resource, false, "")
                    if (r.ok) currentState = currentState.copy(revision = currentState.revision + 1)
                    else errors += r.message
                }
            }
            if (currentState.display.selected != "system") {
                val r = applyDisplayRate(currentState, null)
                if (r.ok) currentState = currentState.copy(revision = currentState.revision + 1)
                else errors += r.message
            }
        }

        for (cluster in currentState.clusters) {
            val defaultGov = when {
                PerfGovernorGuard.isCflmWaltGuarded(cluster) -> "walt"
                cluster.stockGovernor != null -> cluster.stockGovernor
                "energy_aware" in cluster.governors -> "energy_aware"
                "schedutil" in cluster.governors -> "schedutil"
                else -> PerfGovernorGuard.allowedGovernors(cluster).firstOrNull() ?: cluster.governor
            }
            val r = applyCpuPolicy(currentState, cluster, defaultGov, STOCK_CLOCK)
            if (r.ok && currentState.module.active) currentState = currentState.copy(revision = currentState.revision + 1)
            else if (!r.ok) errors += appString(R.string.control_error_detail, cluster.id, r.message)
        }

        currentState.gpu?.let { gpu ->
            val defaultGov = PerfGovernorGuard.stockGpuGovernor(gpu.governors) ?: gpu.governor
            // An older module cannot remove a KGSL maximum, so use the full range there.
            val oldKgsl = currentState.module.active && !gpu.isExynosSgpu &&
                (currentState.module.versionCode ?: 0) < KGSL_RELEASE_MODULE
            val maxMhz = gpu.frequencies.maxOrNull()?.takeIf { oldKgsl }?.let { perfMhz(it, gpu.hzMultiplier) } ?: STOCK_CLOCK
            val r = applyGpuPolicy(currentState, gpu, defaultGov, STOCK_CLOCK, maxMhz)
            if (!r.ok) errors += appString(R.string.step_gpu, r.message)
        }

        if (resetSamsungSettings && currentState.samsung.isSamsung) {
            val r1 = applySamsungLightProfile(false)
            val r2 = applySamsungProcessing(SamsungProcessingLevel.OPTIMIZED)
            if (!r1.ok) errors += r1.message
            if (!r2.ok) errors += r2.message
            if (currentState.samsung.processingSupportRequested) {
                val r3 = applyProcessingSupport(false, currentState.bootId)
                if (!r3.ok) errors += r3.message
            }
        }

        return if (errors.isEmpty()) {
            ActionResult.success(appString(R.string.stock_restored))
        } else {
            ActionResult.error(appString(R.string.restore_warnings, errors.joinToString("; ")))
        }
    }

    private data class ModuleRequestOutcome(
        val txId: String,
        val resultCode: String,
        val result: ActionResult,
        val revision: Long?,
    )

    private suspend fun runModuleRequest(
        state: ExynosPerfUiState,
        opArgs: String,
        successFallback: String,
        bootFence: Boolean = false,
        lane: ShellLane = ShellLane.CONTROL,
        requestId: String? = null,
    ): ActionResult = runModuleRequestDetailed(state, opArgs, successFallback, bootFence, lane, requestId).result

    private suspend fun runModuleRequestDetailed(
        state: ExynosPerfUiState,
        opArgs: String,
        successFallback: String,
        bootFence: Boolean = false,
        lane: ShellLane = ShellLane.CONTROL,
        requestId: String? = null,
    ): ModuleRequestOutcome {
        val txId = requestId ?: "app-${UUID.randomUUID().toString().replace("-", "").take(16)}"
        require(txId.matches(Regex("app-[a-f0-9]{16}")))
        val fencedArgs = if (bootFence && state.bootId.isNotBlank()) "at-boot ${state.bootId} $opArgs" else opArgs
        val cmd = "${shellQuote(state.module.ctlPath)} managed request $txId ${state.revision} app $fencedArgs"
        val res = runner.run(lane, cmd)
        val out = res.stdout.trim()
        val json = runCatching { JSONObject(out) }.getOrNull()
        val resultCode = json?.optString("result").orEmpty()
        val msg = json?.optString("message")?.takeIf { it.isNotBlank() }
        val action = if (res.isSuccess && opArgs.startsWith("frequency-recover ") && json?.optString("id") != txId) {
            ActionResult.error(appString(R.string.recovery_receipt_unconfirmed))
        } else if (res.isSuccess && resultCode.isEmpty()) {
            ActionResult.error(appString(R.string.controller_empty))
        } else if (res.isSuccess && resultCode in setOf("APPLIED", "ACCEPTED", "PENDING")) {
            ActionResult.success(msg?.let(::controllerMessage) ?: successFallback)
        } else {
            val err = msg ?: res.stderr.lines().lastOrNull { it.isNotBlank() } ?: out.ifBlank { appString(R.string.controller_exit, res.exitCode) }
            val conflict = listOf("state changed", "changed prior value", "controller is busy", "exit 2")
                .any { err.contains(it, ignoreCase = true) }
            ActionResult.error(controllerMessage(err)).copy(retryableConflict = conflict)
        }
        val revision = json?.optLong("revision", -1)?.takeIf { it >= 0 && json.optString("id") == txId }
        return ModuleRequestOutcome(txId = txId, resultCode = resultCode, result = action, revision = revision)
    }

    private fun mergeModuleClusters(
        liveClusters: List<PerfCluster>,
        arr: JSONArray?,
        anyCflm: Boolean,
        bootId: String,
    ): List<PerfCluster> {
        val metaById = buildMap {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isNotBlank()) put(id, o)
                }
            }
        }
        if (liveClusters.isNotEmpty()) {
            return liveClusters.map { cluster ->
                val meta = metaById[cluster.id]
                val desired = meta?.optJSONObject("desired")
                val saved = meta?.optBoolean("saved", false) == true
                cluster.withBoot(
                    SavedPolicy(
                        governor = desired?.optString("governor")?.takeIf { saved },
                        maxKhz = desired?.optString("max")?.toLongOrNull(),
                        inForce = saved && meta.appliedThisBoot("restore"),
                        firstGovernor = meta?.optJSONObject("restore")?.optString("governor"),
                        atBoot = (meta?.optInt("boot", 0) ?: 0) == 1 || meta?.optBoolean("boot", false) == true,
                    ),
                    bootId,
                ).copy(
                    saved = saved,
                    cflmWaltGuarded = cluster.cflmWaltGuarded || anyCflm || meta?.optBoolean("cflm_walt_guard", false) == true,
                )
            }
        }
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val govs = o.optString("governors").split(Regex("\\s+")).filter { it.isNotBlank() }
                val freqs = o.optString("frequencies").split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.filter { it > 0L }.distinct().sorted()
                add(
                    PerfCluster(
                        id = o.optString("id"),
                        cores = o.optString("cores"),
                        governor = o.optString("governor"),
                        governors = govs,
                        currentKhz = o.optLong("current", 0L),
                        minKhz = o.optLong("min", 0L),
                        maxKhz = o.optLong("hardware_max", o.optLong("max", 0L)),
                        effectiveMaxKhz = o.optLong("max", 0L),
                        requestedMaxKhz = o.optString("requested_max").toLongOrNull(),
                        frequenciesKhz = freqs,
                        saved = o.optBoolean("saved", false),
                        bootEnabled = (o.optInt("boot", 0) == 1) || o.optBoolean("boot", false),
                        cflmWaltGuarded = anyCflm || o.optBoolean("cflm_walt_guard", false),
                    ),
                )
            }
        }.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: Int.MAX_VALUE }
    }

    /** The controller reports "restore" as null until a clock is applied in the current boot. */
    private fun JSONObject?.appliedThisBoot(key: String): Boolean = this != null && (!has(key) || !isNull(key))

    private fun mergeModuleGpu(liveGpu: PerfGpuControl?, hw: JSONObject, bootId: String): PerfGpuControl? {
        val bootGpu = hw.optInt("boot_gpu", 0) == 1 || hw.optBoolean("boot_gpu", false)
        val gpuSaved = hw.optBoolean("gpu_saved", false)
        val o = hw.optJSONObject("gpu")
        val desiredGpu = hw.optJSONObject("gpu_desired") ?: o?.optJSONObject("desired")
        val reqMin = desiredGpu?.optString("min")?.toLongOrNull() ?: o?.optString("requested_min")?.toLongOrNull()
        val reqMax = desiredGpu?.optString("max")?.toLongOrNull() ?: o?.optString("requested_max")?.toLongOrNull()
        if (liveGpu != null) {
            return liveGpu.withSaved(
                governor = desiredGpu?.optString("governor") ?: liveGpu.governor.takeIf { gpuSaved },
                min = reqMin,
                max = reqMax,
                inForce = gpuSaved && hw.appliedThisBoot("gpu_restore"),
                atBoot = bootGpu,
                direct = directClocks?.limits(bootId).orEmpty(),
            ).copy(saved = gpuSaved)
        }
        if (o == null) return null
        if (!o.optBoolean("available", true)) return null
        val freqs = o.optString("frequencies").split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.filter { it > 0L }.distinct().sorted()
        return PerfGpuControl(
            kind = o.optString("kind", "devfreq"),
            path = o.optString("path", ""),
            hzMultiplier = o.optLong("hz_multiplier", 1000L),
            governor = o.optString("governor"),
            governors = o.optString("governors").split(Regex("\\s+")).filter { it.isNotBlank() },
            current = o.optLong("current", 0L),
            min = o.optLong("min", 0L),
            max = o.optLong("max", 0L),
            frequencies = freqs,
            saved = gpuSaved || o.optBoolean("saved", false),
            bootEnabled = bootGpu || o.optBoolean("boot", false),
        )
    }

    private fun extractSection(raw: String, tag: String): String? {
        val marker = "$tag="
        val lines = raw.lines()
        val startIdx = lines.indexOfFirst { it.startsWith(marker) }
        if (startIdx < 0) return null
        val sb = StringBuilder(lines[startIdx].removePrefix(marker))
        for (i in (startIdx + 1) until lines.size) {
            val line = lines[i]
            if (line.startsWith("STATES=") || line.startsWith("CAPS=") || line.startsWith("DISP=") || line.startsWith("REC=")) break
            sb.append(' ').append(line)
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun parseModulePriorities(
        raw: String,
        capsOverride: String?,
        gpu: PerfGpuControl?,
        clusters: List<PerfCluster>,
    ): Pair<Map<PriorityResource, PriorityLaneState>, String?> {
        val statesJson = extractSection(raw, "STATES")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val capsJson = (capsOverride ?: extractSection(raw, "CAPS"))?.let { runCatching { JSONObject(it) }.getOrNull() }
        val capsResources = capsJson?.optJSONObject("resources") ?: capsJson

        fun ceilingsFor(key: String, fallback: List<Int>): List<Int> {
            val c = capsResources?.optJSONObject(key)?.optJSONArray("ceilings_khz") ?: return fallback
            return buildList {
                for (i in 0 until c.length()) add(c.optInt(i))
            }.filter { it > 0 }.distinct().sorted()
        }

        val fallbackGpu = gpu?.frequencies?.map { if (gpu.hzMultiplier <= 1L) (it / 1000L).toInt() else it.toInt() }.orEmpty()
        val fallbackCpu = clusters.lastOrNull()?.frequenciesKhz?.map { it.toInt() }.orEmpty()
        val recoveryObj = statesJson?.optJSONObject("recovery")
        val recoverySession = recoveryObj?.optString("worker_session")?.takeIf { it.isNotBlank() }
        val recoveryAvailable = recoveryObj?.optBoolean("available", false) == true
        val recoveryNeededGlobal = recoveryObj?.optBoolean("needed", false) == true

        val map = PriorityResource.entries.associateWith { res ->
            val key = when (res) {
                PriorityResource.GPU -> "gpu"
                PriorityResource.CPU_UFC -> "cpu_ufc"
                PriorityResource.LITTLE_HEADROOM -> "little_headroom"
            }
            val obj = statesJson?.optJSONObject(key)
            val desiredOn = obj?.optBoolean("desired_enabled", false) ?: false
            val observedStatus = obj?.optString("observed_status").orEmpty().ifBlank { "UNKNOWN" }
            val maxKhz = obj?.optInt("max_khz", 0)?.takeIf { it > 0 }?.let {
                if (res == PriorityResource.GPU) gpu.priorityKhz(it) else it
            }
            val workerPhase = obj?.optString("worker_phase").orEmpty().ifBlank { "UNKNOWN" }
            val workerAlive = obj?.optBoolean("worker_alive", true) != false
            val sessionCurrentBoot = obj?.optBoolean("session_current_boot", true) != false
            val workerStopped = desiredOn && (workerPhase == "STOPPED" || !workerAlive || !sessionCurrentBoot)
            val failureReason = obj?.optString("failure_message")?.takeIf { it.isNotBlank() }
                ?: obj?.optJSONObject("receipt")?.optString("message")?.takeIf {
                    it.isNotBlank() && obj.optJSONObject("receipt")?.optString("result") in setOf("REJECTED", "FAILED", "UNCERTAIN")
                }
            // Session files keep observed_status="ACTIVE" after a zygote restart kills the worker.
            val observedRevision = obj?.optLong("observed_revision", -1L) ?: -1L
            val currentObservation = observedRevision < 0 || observedRevision == obj?.optLong("resource_revision", -1L)
            val verifiedActive = currentObservation && !workerStopped &&
                (obj?.optBoolean("verified_active", false) == true || observedStatus == "ACTIVE")
            val laneSession = obj?.optString("worker_session")?.takeIf { it.isNotBlank() }
            val needsRec = desiredOn && (
                recoveryNeededGlobal ||
                    (workerStopped && (recoveryAvailable || laneSession != null)) ||
                    observedStatus in setOf("CONFLICT", "UNCERTAIN", "FAILED")
                )
            val resRev = obj?.optLong("resource_revision", 0L) ?: 0L
            val capEntry = capsResources?.optJSONObject(key)
            val supported = when {
                capEntry == null -> gpu?.kind != "kgsl"
                capEntry.has("available") -> capEntry.optBoolean("available", true)
                else -> capEntry.optBoolean("supported", true)
            }
            val summary = when {
                workerStopped -> failureReason?.let { appString(R.string.priority_stop_detail, controllerMessage(it)) } ?: appString(R.string.priority_stopped_recover)
                verifiedActive -> if (maxKhz != null && res != PriorityResource.LITTLE_HEADROOM) {
                    appString(R.string.priority_status_active_mhz, perfMhz(maxKhz.toLong()))
                } else appString(R.string.priority_status_active)
                desiredOn && observedStatus == "OBSERVATION_PENDING" -> appString(R.string.priority_observing)
                desiredOn && workerPhase == "STARTING" -> appString(R.string.priority_status_starting)
                desiredOn && observedStatus in setOf("CONFLICT", "UNCERTAIN", "FAILED") ->
                    failureReason?.let { appString(R.string.priority_recovery_detail, controllerMessage(it)) } ?: appString(R.string.priority_recovery_status, observedStatus)
                desiredOn -> appString(R.string.priority_starting_readback)
                !supported -> appString(R.string.priority_unsupported)
                else -> appString(R.string.thermal_bypass_limit_off)
            }
            PriorityLaneState(
                resource = res,
                enabled = desiredOn,
                verifiedActive = verifiedActive,
                maxKhz = maxKhz,
                ceilingsKhz = when (res) {
                    PriorityResource.GPU -> ceilingsFor("gpu", fallbackGpu)
                    PriorityResource.CPU_UFC -> ceilingsFor("cpu_ufc", fallbackCpu)
                    PriorityResource.LITTLE_HEADROOM -> emptyList()
                },
                summary = summary,
                workerStopped = workerStopped,
                needsRecovery = needsRec,
                hasReadback = obj?.opt("desired_enabled") is Boolean ||
                    (obj?.optString("owner_kind") == "none" && obj.has("desired_enabled") &&
                        obj.isNull("desired_enabled") && obj.isNull("session") && !workerAlive),
                supported = supported,
                resourceRevision = resRev,
                workerSession = laneSession,
                observedStatus = observedStatus,
                workerPhase = workerPhase,
                failureReason = failureReason?.let(::controllerMessage),
                sessionCurrentBoot = sessionCurrentBoot,
            ).withSelectors(gpu, capEntry?.optJSONArray("ceilings_khz") != null)
        }
        val workerSession = recoverySession ?: map.values.firstNotNullOfOrNull { it.workerSession }
        return map to workerSession
    }

    // Show saved choices while the display probe runs. Never derive a capability or prior-value
    // hash from a saved preference.
    private fun displayHint(display: DisplayRefreshState, managed: String?): DisplayRefreshState {
        if (display.capHash != null || managed.isNullOrBlank()) return display
        val saved = parseKv(managed)
        val power = saved["DISPLAY_POWER_SELECTED"]?.takeIf {
            it in setOf("system", "allow", "limit") && !saved["DISPLAY_POWER_ID"].isNullOrBlank()
        }
        val request = saved["DISPLAY_LAST"]?.split('|')
        val mode = if (saved["DISPLAY_OWNED"] == "1" && request?.size == 3) {
            val hz = request[2].toFloatOrNull() ?: 0f
            display.availableModes.singleOrNull {
                it.width == request[0].toIntOrNull() && it.height == request[1].toIntOrNull() &&
                    kotlin.math.abs(it.rateHz - hz) < 0.01f
            }
        } else null
        return display.copy(
            selected = mode?.id?.toString() ?: display.selected,
            powerSelected = power ?: display.powerSelected,
            savedPowerChoice = power != null,
        )
    }

    private fun parseModuleDisplay(raw: String, bootId: String? = null): DisplayRefreshState? {
        val dispLine = extractSection(raw, "DISP") ?: return null
        val obj = runCatching { JSONObject(dispLine) }.getOrNull() ?: return null
        if (!bootId.isNullOrBlank() && obj.optString("boot") != bootId) return null
        val active = obj.optJSONObject("active")
        val modesArr = obj.optJSONObject("physical")?.optJSONArray("modes") ?: obj.optJSONArray("modes")
        val modes = buildList {
            if (modesArr != null) {
                for (i in 0 until modesArr.length()) {
                    val m = modesArr.optJSONObject(i) ?: continue
                    add(
                        DisplayModeOption(
                            id = m.optInt("id"),
                            width = m.optInt("width"),
                            height = m.optInt("height"),
                            rateHz = m.optDouble("rate_hz", 0.0).toFloat(),
                        ),
                    )
                }
            }
        }
        val power = obj.optJSONObject("power")
        val capHash = obj.optString("capability_hash").ifBlank { obj.optString("cap_hash") }.takeIf { it.isNotBlank() }
        val width = active?.optInt("width")?.takeIf { it > 0 }
        val height = active?.optInt("height")?.takeIf { it > 0 }
        val available = if (width == null || height == null) modes else modes.filter {
            it.width == width && it.height == height
        }
        return DisplayRefreshState(
            activeModeId = active?.optInt("id"),
            panelRateHz = obj.optInt("panel_rate_hz", 0).takeIf { it in 1..1000 },
            width = width,
            height = height,
            activeRateHz = active?.optDouble("rate_hz", 0.0)?.toFloat()?.takeIf { it > 0f },
            selected = obj.optString("selected", "system"),
            availableModes = available,
            capHash = capHash,
            priorHash = obj.optString("prior_hash").takeIf { it.isNotBlank() },
            powerSupported = power?.optBoolean("available", false) == true,
            powerSelected = power?.optString("selected", "system") ?: "system",
            powerHash = power?.optString("hash")?.takeIf { it.isNotBlank() },
        )
    }

    private fun parseActiveDisplayLine(raw: String): DisplayRefreshState {
        val m = Regex("Mode ID:\\s*(\\d+),\\s*Resolution:\\s*(\\d+)x(\\d+),\\s*Refresh Rate:\\s*([0-9.]+)\\s*Hz").find(raw)
            ?: return defaultDisplayState()
        val id = m.groupValues[1].toIntOrNull()
        val w = m.groupValues[2].toIntOrNull()
        val h = m.groupValues[3].toIntOrNull()
        val rate = m.groupValues[4].toFloatOrNull()
        return defaultDisplayState().copy(
            activeModeId = id,
            width = w,
            height = h,
            activeRateHz = rate,
        )
    }

    private fun parseSdhmsProcess(raw: String?): SdhmsProcessIdentity? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split(':')
        val pid = parts.getOrNull(0)?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val start = parts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        return SdhmsProcessIdentity(pid = pid, startTicks = start)
    }

    private fun parseKv(raw: String): Map<String, String> = buildMap {
        raw.lines().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) put(line.substring(0, idx).trim(), line.substring(idx + 1).trim())
        }
    }
}
