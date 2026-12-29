package com.mekki.exynos2200

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.mekki.exynos2200.perf.DirectClocks
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.PerfBackend
import com.mekki.exynos2200.perf.PerfPresets
import com.mekki.exynos2200.perf.PendingChanges
import com.mekki.exynos2200.perf.pendingKeys
import com.mekki.exynos2200.perf.SdhmsBridge
import com.mekki.exynos2200.perf.ThermalBypassController
import com.mekki.exynos2200.root.LibsuRootRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PerformanceTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val backend by lazy { PerfBackend(LibsuRootRunner, directClocks = DirectClocks(applicationContext)) }

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val last = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_LAST_PRESET_NAME, null)
        tile.label = getString(R.string.perf_tile_label)
        tile.subtitle = last ?: getString(R.string.tile_tap_to_cycle)
        tile.state = if (last != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val action = Runnable { cycleNextPreset() }
        if (isLocked) unlockAndRun(action) else action.run()
    }

    private fun cycleNextPreset() {
        val tile = qsTile ?: return
        tile.subtitle = getString(R.string.tile_applying)
        tile.updateTile()
        scope.launch {
            if (!backend.hasRoot()) {
                tile.subtitle = getString(R.string.status_root_required)
                tile.state = Tile.STATE_INACTIVE
                tile.updateTile()
                return@launch
            }
            val sdhmsBridge = SdhmsBridge(applicationContext, LibsuRootRunner)
            val thermalBypass = ThermalBypassController(applicationContext, LibsuRootRunner)
            val snap = backend.readFullState()
            val sdhmsState = withContext(Dispatchers.IO) { sdhmsBridge.readState(snap.bootId, snap.sdhmsProcess) }
            val tbState = thermalBypass.readStatus(snap.module.active, snap.module.ctlPath)
                ?: thermalBypass.loadPreferences()
            val state = ExynosPerfUiState(
                hasRoot = true,
                bootId = snap.bootId,
                revision = snap.revision,
                priorityWorkerSession = snap.priorityWorkerSession,
                module = snap.module,
                clusters = snap.clusters,
                gpu = snap.gpu,
                priorities = snap.priorities,
                display = snap.display,
                samsung = snap.samsung,
                sdhms = sdhmsState,
                thermalBypass = tbState,
                customPresets = PerfPresets.loadCustomPresets(applicationContext),
            )
            val presets = (PerfPresets.builtInPresets(state) + state.customPresets).filter { preset ->
                preset.values["thermalBypass.active"] != "true" ||
                    (tbState.supported && tbState.acknowledgedWarning)
            }
            if (presets.isEmpty()) {
                tile.subtitle = getString(R.string.tile_no_presets)
                tile.state = Tile.STATE_INACTIVE
                tile.updateTile()
                return@launch
            }
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            val currentId = prefs.getString(KEY_LAST_PRESET_ID, null)
                ?: presets.firstOrNull { PerfPresets.matchesState(it, state) }?.id
            val nextIdx = (presets.indexOfFirst { it.id == currentId } + 1) % presets.size
            val next = presets[nextIdx]
            val keys = next.pendingKeys()
            if (keys.isNotEmpty()) PendingChanges(applicationContext).discard(*keys.toTypedArray()).await()
            val result = withContext(Dispatchers.IO) { backend.applyPreset(state, next, sdhmsBridge, thermalBypass) }
            if (result.ok) {
                prefs.edit()
                    .putString(KEY_LAST_PRESET_ID, next.id)
                    .putString(KEY_LAST_PRESET_NAME, next.name)
                    .apply()
                tile.subtitle = next.name
                tile.state = Tile.STATE_ACTIVE
            } else {
                tile.subtitle = getString(R.string.tile_failed_retry)
                tile.state = Tile.STATE_INACTIVE
            }
            tile.updateTile()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "exynos2200_qs_tile"
        private const val KEY_LAST_PRESET_ID = "last_preset_id"
        private const val KEY_LAST_PRESET_NAME = "last_preset_name"
    }
}
