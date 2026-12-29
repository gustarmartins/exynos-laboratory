package com.mekki.exynos2200.perf

import android.content.Context
import com.mekki.exynos2200.AppLog
import com.mekki.exynos2200.R
import com.mekki.exynos2200.appString
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import com.mekki.exynos2200.root.shellQuote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The latest unfinished edit per control. Never stores commands or presets. */
internal class PendingChanges(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences("pending_changes_v1", Context.MODE_PRIVATE) }
    private var replay: Change? = null

    data class Change(
        val key: String,
        val boot: String,
        val module: Boolean,
        val values: List<String>,
        val id: String = "app-${UUID.randomUUID().toString().replace("-", "").take(16)}",
    ) {
        fun encode(): String = JSONObject().put("id", id).put("boot", boot).put("module", module)
            .put("values", JSONArray(values)).toString()
    }

    class Ticket(val change: Change, val saved: Deferred<Boolean>) {
        val id get() = change.id
    }

    // Runs on the model thread. Keep the transaction id even if the old process is still publishing it.
    fun resume(change: Change, enqueue: () -> Unit) {
        replay = change
        try { enqueue() } finally { replay = null }
    }

    // Queue the disk commit at the tap. Superseding an edit must not cancel or reorder its commit.
    fun stage(state: ExynosPerfUiState, key: String, vararg values: String): Ticket {
        replay?.takeIf { it.key == key }?.let { return Ticket(it, CompletableDeferred(true)) }
        val change = Change(key, state.bootId, state.module.active, values.toList())
        return Ticket(change, scope.async {
            val saved = change.boot.isNotBlank() && prefs.edit().putString(key, change.encode()).commit()
            if (!saved) AppLog.write(app, appString(R.string.pending_write_failed, key))
            saved
        })
    }

    fun finish(change: Change) = scope.async {
        // An older receipt may arrive after a newer tap on the same slider.
        if (read(change.key)?.id == change.id) prefs.edit().remove(change.key).commit() else false
    }

    fun discard(vararg keys: String) = scope.async {
        val editor = prefs.edit()
        if (keys.isEmpty()) editor.clear() else keys.forEach { editor.remove(it) }
        editor.commit()
    }

    private fun read(key: String): Change? = runCatching {
        val doc = JSONObject(prefs.getString(key, null) ?: return null)
        val args = doc.getJSONArray("values")
        val id = doc.getString("id")
        if (!id.matches(Regex("app-[0-9a-f]{16}"))) return null
        Change(key, doc.getString("boot"), doc.getBoolean("module"), List(args.length()) { args.getString(it) }, id)
    }.getOrNull()

    suspend fun all(): List<Change> = withContext(disk) { prefs.all.keys.mapNotNull(::read) }
    suspend fun current(change: Change): Boolean = withContext(disk) { read(change.key)?.id == change.id }

    // The process can die after the controller accepted a request but before the reply. Never replay those.
    suspend fun submitted(change: Change, runner: RootCommandRunner): Boolean? {
        if (!change.module || change.key == "thermal-limits") return false
        require(change.id.matches(Regex("app-[0-9a-f]{16}")))
        val dir = PerfBackend.MODULE_STATE_FILE.substringBeforeLast('/')
        val file = shellQuote("$dir/requests/${change.id}/request")
        val result = runner.run(ShellLane.CONTROL, """
            if [ -f $file ]; then echo submitted
            elif [ -x ${shellQuote(dir)} ]; then echo unsent
            else echo unknown; fi
        """.trimIndent())
        if (!result.isSuccess) return null
        return when (result.stdout.trim()) {
            "submitted" -> true
            "unsent" -> false
            else -> null
        }
    }

    private companion object {
        val disk = Dispatchers.IO.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + disk)
    }
}

internal fun PerfPreset.pendingKeys(): Set<String> = values.keys.mapNotNullTo(mutableSetOf()) { raw ->
    when (val group = raw.substringBefore('.')) {
        "cpuPriority" -> PriorityResource.CPU_UFC.controlKey
        "gpuPriority" -> PriorityResource.GPU.controlKey
        "littleHeadroom" -> PriorityResource.LITTLE_HEADROOM.controlKey
        "thermalBypass" -> "thermal-limits"
        "display" -> "display"
        "gpu" -> "gpu"
        else -> group.takeIf { it.startsWith("policy") }
    }
}

internal sealed interface PendingPlan {
    data object Done : PendingPlan
    data object Wait : PendingPlan
    data object Discard : PendingPlan
    class Send(val apply: ExynosPerfViewModel.() -> Unit) : PendingPlan
}

/**
 * Resolves edits against fresh hardware state. A lower effective cap is not a lost request if the
 * controller saved the requested ceiling.
 */
internal fun PendingChanges.Change.plan(state: ExynosPerfUiState): PendingPlan {
    if (state.bootId.isBlank() || state.hasRoot != true) return PendingPlan.Wait
    if (state.bootId != boot) return PendingPlan.Discard
    if (module && !state.module.active) return PendingPlan.Wait
    if (module != state.module.active) return PendingPlan.Discard
    val cluster = state.clusters.firstOrNull { it.id == key }
    val resource = PriorityResource.entries.firstOrNull { it.controlKey == key }
    val args = values
    when {
        cluster != null && args.size == 2 -> {
            val (gov, max) = args
            val raw = perfRawFrequency(max)
            val release = max == STOCK_CLOCK
            if (gov !in cluster.governors || (max.isNotEmpty() && !release && raw !in cluster.frequenciesKhz)) return PendingPlan.Discard
            val saved = cluster.requestedMaxKhz ?: cluster.effectiveMaxKhz.takeUnless { module }
            val maxDone = if (release) cluster.stockMax else raw == null || (raw == saved && !cluster.stockMax)
            if ((!module || cluster.saved) && gov == cluster.governor && maxDone) return PendingPlan.Done
            return PendingPlan.Send { applyCpuPolicy(cluster, gov, max) }
        }
        key == "gpu" && args.size == 3 -> {
            val gpu = state.gpu ?: return PendingPlan.Wait
            val (gov, min, max) = args
            val lower = perfRawFrequency(min, gpu.hzMultiplier)
            val upper = perfRawFrequency(max, gpu.hzMultiplier)
            val releaseMin = min == STOCK_CLOCK
            val releaseMax = max == STOCK_CLOCK
            if (gov !in gpu.governors || (min.isNotEmpty() && !releaseMin && lower !in gpu.frequencies) ||
                (max.isNotEmpty() && !releaseMax && upper !in gpu.frequencies)) return PendingPlan.Discard
            val minDone = if (releaseMin) gpu.stockMin
            else lower == null || (!gpu.stockMin && lower == (if (module) gpu.requestedMin else gpu.min))
            val maxDone = if (releaseMax) gpu.stockMax
            else upper == null || (!gpu.stockMax && upper == (if (module) gpu.requestedMax else gpu.max))
            if ((!module || gpu.saved) && gov == gpu.governor && minDone && maxDone) return PendingPlan.Done
            return PendingPlan.Send { applyGpuPolicy(gpu, gov, min, max) }
        }
        resource != null && module && args.size == 2 -> {
            val enabled = args[0].toBooleanStrictOrNull() ?: return PendingPlan.Discard
            val lane = state.priorities[resource]?.takeIf { it.hasReadback } ?: return PendingPlan.Wait
            if (enabled && !lane.supported) return PendingPlan.Wait
            val raw = perfRawFrequency(args[1])?.toInt()
            if (enabled && resource != PriorityResource.LITTLE_HEADROOM &&
                (raw == null || raw !in lane.ceilingsKhz)) return PendingPlan.Discard
            if (enabled == lane.enabled && (!enabled || resource == PriorityResource.LITTLE_HEADROOM || lane.maxKhz == raw)) {
                return PendingPlan.Done
            }
            return PendingPlan.Send { applyPriorityLane(resource, enabled, args[1]) }
        }
        key == "display" && module && args.size == 4 -> {
            if (state.display.capHash == null) return PendingPlan.Wait
            val id = if (args[0] == "system") null else state.display.availableModes.singleOrNull {
                it.width == args[1].toIntOrNull() && it.height == args[2].toIntOrNull() &&
                    kotlin.math.abs(it.rateHz - (args[3].toFloatOrNull() ?: return PendingPlan.Discard)) < 0.01f
            }?.id ?: return PendingPlan.Discard
            if (state.display.selected == (id?.toString() ?: "system")) return PendingPlan.Done
            return PendingPlan.Send { applyDisplayRate(id) }
        }
        key == "display-power" && module && args.size == 1 -> {
            if (!state.display.powerSupported || state.display.powerHash == null) return PendingPlan.Wait
            if (args[0] !in setOf("system", "allow", "limit")) return PendingPlan.Discard
            if (state.display.powerSelected == args[0]) return PendingPlan.Done
            return PendingPlan.Send { applyDisplayPower(args[0]) }
        }
        key == "thermal-limits" && args.size == 4 -> {
            val tb = state.thermalBypass
            if (!tb.active || !tb.watchdogAlive || tb.liveLimitSession != args[0]) return PendingPlan.Discard
            val bat = args[1].toIntOrNull()?.takeIf { it in ThermalBypassController.BATTERY_LIMIT_OPTIONS_C }
                ?: return PendingPlan.Discard
            val soc = args[2].toIntOrNull()?.takeIf { it in ThermalBypassController.SOC_LIMIT_OPTIONS_C }
                ?: return PendingPlan.Discard
            val guard = args[3].toIntOrNull()?.takeIf { it in ThermalBypassController.CHARGE_BAT_MAX_OPTIONS_C }
                ?: return PendingPlan.Discard
            if (tb.watchdogBatMaxC == bat && tb.watchdogSocMaxC == soc && tb.chargingGuardBatMaxC == guard) return PendingPlan.Done
            return PendingPlan.Send {
                updateThermalBypassConfig {
                    it.copy(watchdogBatMaxC = bat, watchdogSocMaxC = soc, chargingGuardBatMaxC = guard)
                }
            }
        }
        else -> return PendingPlan.Discard
    }
}
