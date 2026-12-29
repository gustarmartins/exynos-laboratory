package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import java.io.File

object PerfGovernorGuard {
    private val CFLM_WALT_SAFE_GOVERNORS = setOf("walt", "performance", "powersave")

    /**
     * Samsung Qualcomm kernels combining `cpufreq_limit` (`cflm`) and `sched_walt`
     * dereference `policy->governor_data` as `struct waltgov_policy` inside
     * `cpufreq_walt_get_adaptive_freq` without checking `policy->governor`.
     * Only `walt`, `performance`, and `powersave` are safe; switching to
     * `schedutil`/`conservative`/`ondemand` causes an immediate kernel panic.
     */
    fun isCflmWaltGuarded(
        cluster: PerfCluster,
        hardwareGuarded: Boolean = cluster.cflmWaltGuarded,
        sysModuleRoot: File = File("/sys/module"),
        cpuRoot: File = File("/sys/devices/system/cpu/cpufreq"),
    ): Boolean {
        if (hardwareGuarded) return true
        if (!File(sysModuleRoot, "cpufreq_limit").isDirectory) return false
        return File(sysModuleRoot, "sched_walt").isDirectory ||
            File(File(cpuRoot, cluster.id), "walt").isDirectory ||
            "walt" in cluster.governors
    }

    fun isGovernorAllowed(
        governor: String,
        cluster: PerfCluster,
        hardwareGuarded: Boolean = cluster.cflmWaltGuarded,
        sysModuleRoot: File = File("/sys/module"),
        cpuRoot: File = File("/sys/devices/system/cpu/cpufreq"),
    ): Boolean {
        if (!isCflmWaltGuarded(cluster, hardwareGuarded, sysModuleRoot, cpuRoot)) return true
        return governor in CFLM_WALT_SAFE_GOVERNORS
    }

    fun allowedGovernors(
        cluster: PerfCluster,
        hardwareGuarded: Boolean = cluster.cflmWaltGuarded,
        sysModuleRoot: File = File("/sys/module"),
        cpuRoot: File = File("/sys/devices/system/cpu/cpufreq"),
    ): List<String> = cluster.governors.filter {
        isGovernorAllowed(it, cluster, hardwareGuarded, sysModuleRoot, cpuRoot)
    }

    /**
     * The governor the phone runs without Tweaks, in the same order as the module's own rule. Many
     * kernels boot on "performance" and a vendor script picks the real one later.
     */
    fun stockGovernor(available: List<String>, vendor: String?, kernel: String?, firstSeen: String?): String? {
        fun String?.usable() = takeIf { it in available && it !in setOf("performance", "powersave", "userspace") }
        return vendor?.takeIf { it in available }
            ?: "walt".usable() ?: kernel.usable() ?: firstSeen.usable()
            ?: listOf("energy_step", "energy_aware", "schedutil").firstOrNull { it in available }
    }

    fun stockGpuGovernor(available: List<String>): String? =
        listOf("sgpu_governor", "msm-adreno-tz", "simple_ondemand").firstOrNull { it in available }
            ?: available.singleOrNull()

    fun blockedReason(governor: String): String =
        appString(R.string.governor_blocked, governor)

    fun exynosGovernorHint(cluster: PerfCluster, governor: String): String? {
        if (governor == "schedutil" && ("energy_step" in cluster.governors || "energy_aware" in cluster.governors)) {
            return appString(R.string.thermal_hint_cpu)
        }
        return null
    }

    fun exynosGpuMinHint(gpu: PerfGpuControl, minRaw: Long): String? {
        if (!gpu.isExynosSgpu) return null
        val khz = if (gpu.hzMultiplier <= 1L) minRaw / 1000L else minRaw
        return if (khz >= 711_000L) {
            appString(R.string.thermal_hint_gpu)
        } else null
    }
}
