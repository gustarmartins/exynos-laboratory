package com.mekki.exynos2200.perf

import com.mekki.exynos2200.appString
import com.mekki.exynos2200.R
import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.mekki.exynos2200.AppLog
import com.mekki.exynos2200.ThermalLoss
import com.mekki.exynos2200.ThermalWatch
import com.mekki.exynos2200.gos.GosAutoTempMode
import com.mekki.exynos2200.gos.GosBridge
import com.mekki.exynos2200.gos.GosFeatureFlag
import com.mekki.exynos2200.gos.GosSavedPrefs
import com.mekki.exynos2200.gos.GosSavedPrefsStore
import com.mekki.exynos2200.gos.GosSiopMode
import com.mekki.exynos2200.gos.mergeGosRead
import com.mekki.exynos2200.root.LibsuRootRunner
import com.mekki.exynos2200.root.RootCommandRunner
import com.mekki.exynos2200.root.ShellLane
import com.mekki.exynos2200.ui.theme.PollingInterval
import com.mekki.exynos2200.ui.theme.ThemeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class ExynosPerfViewModel(
    application: Application,
    private val runner: RootCommandRunner,
    private val sdhmsBinder: SdhmsBinderTransport = AndroidSdhmsBinderTransport,
    private val powerStream: NativePowerStream = NativePowerStream(application, runner),
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, LibsuRootRunner, AndroidSdhmsBinderTransport)

    companion object {
        /** Lets a recovery already under way publish its new worker first. */
        internal const val AUTO_RECOVER_CONFIRM_MS = 4_000L
        private const val TOPOLOGY_PREFS = "exynos_perf_topology"

        fun factory(
            application: Application,
            runner: RootCommandRunner = LibsuRootRunner,
            sdhmsBinder: SdhmsBinderTransport = AndroidSdhmsBinderTransport,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ExynosPerfViewModel::class.java)) {
                    "Unknown ViewModel class: ${modelClass.name}"
                }
                return ExynosPerfViewModel(application, runner, sdhmsBinder) as T
            }
        }

        // SKIN comes only from the Thermal HAL, polled every 5 s. Carry it between faster sysfs ticks.
        internal fun mergeThermal(
            prev: HardwareThermalSnapshot?,
            next: HardwareThermalSnapshot?,
        ): HardwareThermalSnapshot? {
            if (next == null) return prev
            if (prev == null || prev.boot != next.boot) return next
            val presentKinds = next.temperatures.mapTo(mutableSetOf()) { it.kind }
            val carried = prev.temperatures.filter { it.kind !in presentKinds }
            val mergedCdevs = if (next.halCoolingDevices.isNotEmpty() || next.thermalStatus != null) {
                next.halCoolingDevices
            } else {
                prev.halCoolingDevices
            }
            return next.copy(
                temperatures = if (carried.isEmpty()) next.temperatures else next.temperatures + carried,
                thermalStatus = next.thermalStatus ?: prev.thermalStatus,
                halCoolingDevices = mergedCdevs,
                halSkinSeverity = if (next.thermalStatus == null) next.halSkinSeverity ?: prev.halSkinSeverity else next.halSkinSeverity,
                samsungInstallDelayMs = if (next.thermalStatus == null) next.samsungInstallDelayMs ?: prev.samsungInstallDelayMs else next.samsungInstallDelayMs,
            )
        }
    }
    private val backend = PerfBackend(
        runner,
        application.getSystemService(android.hardware.display.DisplayManager::class.java),
        DirectClocks(application),
    )
    private val sdhmsBridge = SdhmsBridge(application, runner, sdhmsBinder)
    private val gosBridge = GosBridge(application, runner)
    private val gosMutex = Mutex()
    private var gosJob: Job? = null
    @Volatile private var lastObservedSdhmsProcess: SdhmsProcessIdentity? = null
    private val thermalBypass = ThermalBypassController(application, runner)
    private val pending = PendingChanges(application)
    private val thermalWatch = ThermalWatch(application)
    private val _thermalLoss = MutableStateFlow<ThermalLoss?>(null)
    internal val thermalLoss = _thermalLoss.asStateFlow()
    private var deferredLossTicket: Long? = null
    private val _state = MutableStateFlow(ExynosPerfUiState())
    val state: StateFlow<ExynosPerfUiState> = _state.asStateFlow()

    private fun loadTopologyHint(app: Application): PerfTopologyHint {
        val prefs = app.getSharedPreferences(TOPOLOGY_PREFS, Application.MODE_PRIVATE)
        return PerfTopologyHint(
            clusterCount = prefs.getInt("clusters", 3).coerceIn(1, 4),
            hasGpu = prefs.getBoolean("gpu", true),
            isSamsung = prefs.getBoolean("samsung", true),
        )
    }

    private fun saveTopologyHint(hint: PerfTopologyHint) {
        getApplication<Application>()
            .getSharedPreferences(TOPOLOGY_PREFS, Application.MODE_PRIVATE)
            .edit()
            .putInt("clusters", hint.clusterCount)
            .putBoolean("gpu", hint.hasGpu)
            .putBoolean("samsung", hint.isSamsung)
            .apply()
    }

    private data class PriorityDesiredIntent(
        val enabled: Boolean,
        val maxMhz: String,
        val generation: Long,
        val ticket: PendingChanges.Ticket,
        val started: Long,
    )

    private var monitorJob: Job? = null
    private var halThermalJob: Job? = null
    private var capsJob: Job? = null
    private var displayJob: Job? = null
    private var displayEpoch = 0L
    private var hyperScanJob: Job? = null
    private var priorityRefreshJob: Job? = null
    private var thermalBypassJob: Job? = null
    private var pendingLimitBase: ThermalBypassState? = null
    private var initialLimitEdit: ((ThermalBypassState) -> ThermalBypassState)? = null
    private var initialThermalReconcileDone = false
    private var pendingRecoveryJob: Job? = null
    // Track edited bounds separately: the UI shows optimistic values, so comparing a target
    // with the displayed clock would lose pending edits.
    private var pendingGpuMin = ""
    private var pendingGpuMax = ""
    private val pendingCpuMax = mutableMapOf<String, String>()
    private val coalesceJobs = mutableMapOf<String, Job>()
    private val controlGen = ConcurrentHashMap<String, Long>()
    private val desiredPriorityIntents = ConcurrentHashMap<PriorityResource, PriorityDesiredIntent>()
    private val priorityDrainJobs = mutableMapOf<PriorityResource, Job>()
    private val sampleSeq = AtomicLong(0L)
    private val lastWriteSeq = AtomicLong(0L)
    private val feedbackDismissJobs = mutableMapOf<String, Job>()
    private var globalBannerDismissJob: Job? = null
    private var liveEnabled = true
    private var lastHalThermalMs = 0L
    private var lastHyperScanMs = 0L
    private var hasCompletedInitialLoad = false
    @Volatile private var confirmedState: ExynosPerfUiState? = null
    private val refreshMutex = Mutex()
    private val controllerMutex = Mutex()

    // Only writes use the controller queue. A resume scan must not hold a place ahead of a tap
    // or publish data from before it.
    private suspend fun <T> withControllerWrite(block: suspend () -> T): T = controllerMutex.withLock {
        lastWriteSeq.incrementAndGet()
        try {
            block()
        } finally {
            lastWriteSeq.incrementAndGet()
        }
    }

    private val thermalBypassMutex = Mutex()

    private fun nextControlGen(controlKey: String): Long =
        controlGen.compute(controlKey) { _, prev -> (prev ?: 0L) + 1L } ?: 1L

    private suspend fun readControllerState(includeDisplay: Boolean = false): BackendSnapshot {
        val cur = confirmedState ?: _state.value
        return backend.readFullState(
            existingSamsung = cur.samsung, existingDisplay = cur.display,
            includeCaps = false, includeDisplay = includeDisplay, includeThermal = false, lane = ShellLane.CONTROL,
        )
    }

    init {
        refresh(resetShell = false)
    }

    fun refresh() {
        deferredLossTicket = null
        capsJob?.cancel()
        backend.clearCapsCache()
        refreshSdhmsQuick()
        val healGos = _state.value.gos.loadedOnce && _state.value.gos.error != null
        refresh(resetShell = true)
        if (healGos) refreshGos(force = true)
    }

    fun refreshOnResume() {
        deferredLossTicket = null
        if (!hasCompletedInitialLoad) return
        refreshSdhmsQuick()
        refreshDisplayState()
        val needFreshShell = _state.value.hasRoot != true || !_state.value.module.active
        refreshInternal(showLoading = false, resetShell = needFreshShell)
    }

    private fun refreshSdhmsQuick() {
        val cur = _state.value
        if (!cur.samsung.isSamsung) return
        viewModelScope.launch {
            val fresh = withContext(Dispatchers.IO) { sdhmsBridge.readState(cur.bootId, lastObservedSdhmsProcess) }
            if (_state.value.bootId == cur.bootId) applyFreshSdhms(fresh)
        }
    }

    private fun applyFreshSdhms(fresh: SdhmsThermalState) {
        confirmedState = confirmedState?.copy(sdhms = fresh)
        _state.update { state ->
            state.copy(
                sdhms = fresh.copy(
                    enabled = if ("sdhms-enabled" in state.busyControls) state.sdhms.enabled else fresh.enabled,
                    thermalDeltaC = if ("sdhms-delta" in state.busyControls) state.sdhms.thermalDeltaC else fresh.thermalDeltaC,
                    releaseBrightness = if ("sdhms-brightness" in state.busyControls) state.sdhms.releaseBrightness else fresh.releaseBrightness,
                    releaseModem = if ("sdhms-modem" in state.busyControls) state.sdhms.releaseModem else fresh.releaseModem,
                    keepMultiWindow = if ("sdhms-multiwindow" in state.busyControls) state.sdhms.keepMultiWindow else fresh.keepMultiWindow,
                    releaseCpuCaps = if ("sdhms-cpu-caps" in state.busyControls) state.sdhms.releaseCpuCaps else fresh.releaseCpuCaps,
                    releaseChargingCaps = if ("sdhms-charging" in state.busyControls) state.sdhms.releaseChargingCaps else fresh.releaseChargingCaps,
                    releaseGpuCaps = if ("sdhms-gpu-caps" in state.busyControls) state.sdhms.releaseGpuCaps else fresh.releaseGpuCaps,
                ),
            )
        }
    }

    private var priorityRestoreBoot: String? = null

    private var autoRecoverJob: Job? = null
    /** Workers already recovered once from this screen. */
    private val recoveredWorkers = mutableSetOf<String>()

    /** Recovers a dead worker. The second read skips one the module is replacing right now. */
    private fun recoverDeadWorker() {
        val worker = _state.value.deadPriorityWorker ?: return
        if (worker in recoveredWorkers || autoRecoverJob?.isActive == true) return
        autoRecoverJob = viewModelScope.launch {
            delay(AUTO_RECOVER_CONFIRM_MS)
            refreshPriorityStates()
            priorityRefreshJob?.join()
            if (_state.value.deadPriorityWorker == worker && worker !in recoveredWorkers) recoverPriority()
        }
    }

    /** Once per kernel boot, after a module that supports it is running (113 or newer). */
    private fun schedulePriorityRestore(snap: BackendSnapshot) {
        if (!snap.module.active || snap.bootId.isBlank() || priorityRestoreBoot == snap.bootId) return
        priorityRestoreBoot = snap.bootId
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) { backend.restorePriorityAfterReboot().ok }
            if (!restored) {
                // Busy, or an older module that an update can still replace. The next refresh asks again.
                priorityRestoreBoot = null
                return@launch
            }
            if (_state.value.bootId == snap.bootId) refreshPriorityStates()
        }
    }

    fun refreshPriorityStates() {
        val cur = _state.value
        if (!cur.module.active) return
        if (cur.bootId.isNotBlank() && !backend.hasCachedCapsFor(cur.bootId) &&
            cur.priorities.isNotEmpty() && cur.priorities.values.none { it.supported }
        ) {
            scheduleCapsFetchIfNeeded(cur.module, cur.bootId)
        }
        if (priorityRefreshJob?.isActive == true) return
        val before = lastWriteSeq.get()
        priorityRefreshJob = viewModelScope.launch {
            val result = backend.fetchPriorityStates(cur.module.ctlPath, cur.bootId, cur.gpu, cur.clusters) ?: return@launch
            if (before != lastWriteSeq.get() || cur.bootId != _state.value.bootId) return@launch
            mergePriorityReadback(result)
            recoverDeadWorker()
        }
    }

    private fun PerfBackend.PriorityReadback.isOlderThan(state: ExynosPerfUiState): Boolean =
        (revision != null && revision < state.revision) || priorities.any { (resource, lane) ->
            lane.resourceRevision < (state.priorities[resource]?.resourceRevision ?: 0L)
        }

    private fun mergePriorityReadback(read: PerfBackend.PriorityReadback, completed: String? = null) {
        val confirmed = confirmedState ?: return
        if (!confirmed.module.active || read.isOlderThan(confirmed)) return
        // Only a serialized write may advance the controller revision.
        val revision = if (completed != null) read.revision ?: confirmed.revision else confirmed.revision
        confirmedState = confirmed.copy(
            revision = revision,
            priorities = read.priorities,
            priorityWorkerSession = read.workerSession ?: confirmed.priorityWorkerSession,
        )
        _state.update { state ->
            val merged = read.priorities.mapValues { (res, lane) ->
                val prev = state.priorities[res]
                if (prev != null && (desiredPriorityIntents.containsKey(res) ||
                    (res.controlKey != completed && res.controlKey in state.busyControls))) prev else lane
            }
            state.copy(
                revision = revision,
                priorities = merged,
                priorityWorkerSession = read.workerSession ?: state.priorityWorkerSession,
            )
        }
    }

    private fun refresh(resetShell: Boolean) {
        refreshInternal(showLoading = true, resetShell = resetShell)
    }

    private fun refreshInternal(showLoading: Boolean, resetShell: Boolean) {
        if (!showLoading && !resetShell && refreshMutex.isLocked) return
        viewModelScope.launch {
            refreshMutex.withLock {
                if (showLoading) {
                    _state.update { cur ->
                        cur.copy(
                            loading = true,
                            feedback = cur.feedback.filterValues { it.requiresModule },
                            globalBanner = cur.globalBanner?.takeIf { it.requiresModule },
                        )
                    }
                }
                if (!hasCompletedInitialLoad) {
                    val app = getApplication<Application>()
                    val saved = withContext(Dispatchers.IO) {
                        val prefs = app.getSharedPreferences(TOPOLOGY_PREFS, Application.MODE_PRIVATE)
                        val savedCapsBoot = prefs.getString("caps_boot", null)
                        val savedCapsJson = prefs.getString("caps_json", null)
                        if (savedCapsJson != null && !backend.hasAnyAvailableCapability(savedCapsJson)) {
                            prefs.edit().remove("caps_boot").remove("caps_json").apply()
                        } else {
                            backend.seedCapsCache(savedCapsBoot, savedCapsJson)
                        }
                        ExynosPerfUiState(
                            display = backend.defaultDisplayState(),
                            topologyHint = loadTopologyHint(app),
                            customPresets = PerfPresets.loadCustomPresets(app),
                            lastAppliedPresetId = PerfPresets.loadLastApplied(app),
                            thermalBypass = thermalBypass.loadPreferences(),
                            gos = _state.value.gos.copy(savedPrefs = GosSavedPrefsStore.load(app)),
                        )
                    }
                    _state.update { it.copy(display = saved.display, topologyHint = saved.topologyHint,
                        customPresets = saved.customPresets, thermalBypass = saved.thermalBypass,
                        gos = it.gos.copy(savedPrefs = saved.gos.savedPrefs),
                        lastAppliedPresetId = it.lastAppliedPresetId ?: saved.lastAppliedPresetId) }
                }
                val startWrite = controllerMutex.withLock {
                    if (resetShell) {
                        powerStream.closeStream()
                        gosMutex.withLock {
                            thermalBypassMutex.withLock { backend.resetShell() }
                        }
                    }
                    lastWriteSeq.get()
                }
                val root = backend.hasRoot()
                if (startWrite != lastWriteSeq.get()) {
                    if (showLoading) _state.update { it.copy(loading = false) }
                    return@withLock
                }
                if (_state.value.hasRoot != root) {
                    AppLog.write(getApplication(), if (root) appString(R.string.log_root) else appString(R.string.log_no_root))
                }
                if (!root) {
                    hasCompletedInitialLoad = true
                    _state.update {
                        it.copy(
                            phase = HydrationPhase.NO_ROOT,
                            hasRoot = false,
                            loading = false,
                            globalBanner = ControlFeedback(
                                appString(R.string.root_access_needed),
                                isError = true,
                            ),
                        )
                    }
                    return@withLock
                }
                if (!hasCompletedInitialLoad || _state.value.hasRoot != true) backend.checkFrameworkClocks()
                val snap = backend.readFullState(
                    existingSamsung = _state.value.samsung,
                    existingDisplay = _state.value.display,
                    includeCaps = false,
                    includeDisplay = false,
                    // pollOnce reads temperatures right after the controls are published.
                    includeThermal = false,
                )
                if (startWrite != lastWriteSeq.get()) {
                    if (showLoading) _state.update { it.copy(loading = false) }
                    return@withLock
                }
                val needsDisplay = !hasCompletedInitialLoad || resetShell || snap.bootId != _state.value.bootId ||
                    snap.module != _state.value.module
                hasCompletedInitialLoad = true
                // Display reads run separately and may already be done.
                val display = if (needsDisplay) snap.display else confirmedState?.display ?: snap.display
                applySnapshot(snap.copy(display = display))
                refreshSdhmsQuick()
                if (needsDisplay) refreshDisplayState()
                scheduleCapsFetchIfNeeded(snap)
                scheduleHyperScanIfNeeded(snap)
                scheduleThermalBypassFetch(snap)
                if (snap.error == null && snap.bootId.isNotBlank() && snap.clusters.isNotEmpty()) recoverPendingChanges()
                schedulePriorityRestore(snap)
                recoverDeadWorker()
            }
            pollOnce()
        }
    }

    internal fun resumePendingChanges() {
        if (!hasCompletedInitialLoad || pendingRecoveryJob?.isActive == true || _state.value.busyControls.isNotEmpty()) return
        refreshOnResume()
    }

    private fun recoverPendingChanges() {
        if (pendingRecoveryJob?.isActive == true) return
        pendingRecoveryJob = viewModelScope.launch {
            val saved = pending.all()
            for (change in saved.sortedBy { it.key.startsWith("display") || it.key == "thermal-limits" }) {
                val key = change.key
                val control = if (key == "thermal-limits") "thermal-bypass" else key
                if (controlGen.containsKey(control)) continue
                when (key) {
                    "display", "display-power" -> displayJob?.join()
                    "gpu-priority" -> if (_state.value.gpu?.kind == "kgsl") capsJob?.join()
                    "thermal-limits" -> {
                        thermalBypassJob?.join()
                        if (!initialThermalReconcileDone) continue
                    }
                }
                val state = confirmedState ?: continue
                val plan = change.plan(state)
                if (plan == PendingPlan.Wait) continue
                val submitted = if (plan is PendingPlan.Send) pending.submitted(change, runner) ?: continue else false
                if (!pending.current(change) || controlGen.containsKey(control) ||
                    control in _state.value.busyControls || _state.value.bootId != state.bootId) continue
                val event = when {
                    submitted -> R.string.pending_check
                    plan == PendingPlan.Discard -> R.string.pending_discarded
                    plan == PendingPlan.Done -> R.string.pending_completed
                    else -> R.string.pending_resume
                }
                val message = appString(event, key.replace('-', ' '))
                AppLog.write(getApplication(), message)
                if (submitted) _state.update { it.copy(globalBanner = ControlFeedback(message, isError = true)) }
                if (!submitted && plan is PendingPlan.Send) {
                    pending.resume(change) { plan.apply.invoke(this@ExynosPerfViewModel) }
                } else pending.finish(change)
            }
        }
    }

    private fun scheduleThermalBypassFetch(snap: BackendSnapshot) {
        if (thermalBypassJob?.isActive == true) return
        thermalBypassJob = viewModelScope.launch {
            refreshThermalBypassStatus(snap.module, reconcile = !initialThermalReconcileDone)
        }
    }

    private suspend fun refreshThermalBypassStatus(module: ModuleStatus, reconcile: Boolean = false) {
        val key = "thermal-bypass"
        val generation = controlGen[key]
        thermalBypassMutex.withLock {
            if (key in _state.value.busyControls || controlGen[key] != generation) return
            val ticket = thermalWatch.generation()
            val status = withContext(Dispatchers.IO) {
                // Reconcile already returns a full status; do not scan the zones twice.
                if (reconcile) thermalBypass.reconcile(module.active, module.ctlPath)?.let { return@withContext it }
                val live = thermalBypass.readStatus(module.active, module.ctlPath) ?: return@withContext null
                if (!reconcile && live.active && live.watchdogEnabled && !live.watchdogAlive) {
                    thermalBypass.reconcile(module.active, module.ctlPath) ?: live
                } else live
            } ?: return
            if (key in _state.value.busyControls || controlGen[key] != generation) return
            withContext(Dispatchers.IO) { thermalWatch.observe(ticket, status) }
            if (key in _state.value.busyControls || controlGen[key] != generation) return
            _thermalLoss.value = thermalWatch.lossFor(ticket, status)?.takeUnless { it.ticket == deferredLossTicket }
            initialThermalReconcileDone = true
            confirmedState = confirmedState?.copy(thermalBypass = status)
            _state.update { it.copy(thermalBypass = status) }
            val deferred = initialLimitEdit
            initialLimitEdit = null
            if (deferred != null && status.pauseToken == null && status.watchdogEnabled) {
                updateThermalBypassConfig(deferred)
            }
        }
    }

    private fun scheduleHyperScanIfNeeded(snap: BackendSnapshot) {
        if (!snap.samsung.isSamsung || snap.bootId.isBlank()) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastHyperScanMs != 0L && (now - lastHyperScanMs) < 30_000L) return
        if (hyperScanJob?.isActive == true) return
        hyperScanJob = viewModelScope.launch {
            runHyperScan(showScanningIndicator = false)
        }
    }

    private fun mergeDisplay(display: DisplayRefreshState, revision: Long? = null, completed: String? = null) {
        val confirmed = confirmedState ?: return
        confirmedState = confirmed.copy(display = display, revision = revision ?: confirmed.revision)
        _state.update { cur ->
            val busy = if (completed != null) cur.busyControls - completed else cur.busyControls
            cur.copy(
                revision = revision ?: cur.revision,
                display = display.copy(
                    selected = if ("display" in busy) cur.display.selected else display.selected,
                    powerSelected = if ("display-power" in busy) cur.display.powerSelected else display.powerSelected,
                ),
            )
        }
    }

    fun refreshDisplayState() {
        val state = _state.value
        if (!state.module.active || displayJob?.isActive == true ||
            "display" in state.busyControls || "display-power" in state.busyControls) return
        val before = displayEpoch
        displayJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            _state.update { it.copy(readingDisplay = true) }
            try {
                var observed = backend.fetchModuleDisplay(state.module.ctlPath, state.bootId)
                if (observed?.availableModes.isNullOrEmpty() && before == displayEpoch) {
                    delay(250)
                    observed = backend.fetchModuleDisplay(state.module.ctlPath, state.bootId)
                }
                val display = observed?.takeIf { it.availableModes.isNotEmpty() } ?: return@launch
                val current = _state.value
                if (current.module != state.module || current.bootId != state.bootId || before != displayEpoch) return@launch
                mergeDisplay(display)
                if (state.display.capHash == null) {
                    AppLog.write(getApplication(), appString(R.string.log_display_read, SystemClock.elapsedRealtime() - started))
                }
            } finally {
                _state.update { it.copy(readingDisplay = false) }
            }
        }
    }

    private fun scheduleCapsFetchIfNeeded(snap: BackendSnapshot) {
        scheduleCapsFetchIfNeeded(snap.module, snap.bootId)
    }

    private fun scheduleCapsFetchIfNeeded(module: ModuleStatus, bootId: String) {
        if (!module.active || bootId.isBlank() || backend.hasCachedCapsFor(bootId)) return
        if (capsJob?.isActive == true) return
        capsJob = viewModelScope.launch {
            val raw = backend.fetchModuleCapabilities(module.ctlPath, bootId) ?: return@launch
            val prefs = getApplication<Application>().getSharedPreferences(TOPOLOGY_PREFS, Application.MODE_PRIVATE)
            if (backend.hasAnyAvailableCapability(raw)) {
                prefs.edit()
                    .putString("caps_boot", bootId)
                    .putString("caps_json", raw)
                    .apply()
            } else {
                prefs.edit().remove("caps_boot").remove("caps_json").apply()
            }
            _state.update { cur ->
                if (cur.bootId != bootId || cur.priorities.isEmpty()) cur else {
                    val updated = backend.applyCapabilities(cur.priorities, raw, cur.gpu, cur.clusters)
                    confirmedState = confirmedState?.let { cs ->
                        if (cs.bootId == bootId) cs.copy(priorities = backend.applyCapabilities(cs.priorities, raw, cs.gpu, cs.clusters)) else cs
                    }
                    cur.copy(priorities = updated)
                }
            }
        }
    }

    private fun applySnapshot(
        snap: BackendSnapshot,
        releaseBusyKeys: Set<String> = emptySet(),
        controlFeedback: Pair<String, ControlFeedback?>? = null,
        logEntry: String? = null,
        clearErrorBannerOnSuccess: Boolean = false,
    ) {
        val hint = PerfTopologyHint(
            clusterCount = snap.clusters.size.coerceIn(1, 4),
            hasGpu = snap.gpu != null,
            isSamsung = snap.samsung.isSamsung,
        )
        if (snap.clusters.isNotEmpty()) saveTopologyHint(hint)
        _state.update { cur ->
            val effectiveBusy = cur.busyControls - releaseBusyKeys
            val clearModuleFeedback = snap.module.active
            val baseFeedback = if (clearModuleFeedback) {
                cur.feedback.filterValues { !it.requiresModule }
            } else cur.feedback
            val cleanedFeedback = if (controlFeedback != null) {
                val (fbKey, fbVal) = controlFeedback
                if (fbVal != null) baseFeedback + (fbKey to fbVal) else baseFeedback - fbKey
            } else baseFeedback
            val actionFb = controlFeedback?.second
            val nextBanner = when {
                actionFb?.requiresModule == true -> actionFb
                snap.error != null -> ControlFeedback(snap.error, isError = true)
                cur.hasRoot != true -> null
                clearModuleFeedback && cur.globalBanner?.requiresModule == true -> null
                clearErrorBannerOnSuccess && cur.globalBanner?.isError == true -> null
                cur.globalBanner?.isError == true && cur.globalBanner !in cur.feedback.values -> null
                else -> cur.globalBanner
            }
            val preserveExistingHardware = snap.clusters.isEmpty() && cur.clusters.isNotEmpty()
            val mergedThermal = mergeThermal(cur.thermal, snap.thermal)
            val mergedClusters = if (preserveExistingHardware) cur.clusters else snap.clusters.map { s ->
                val prev = cur.clusters.firstOrNull { it.id == s.id }
                val isPending = s.id in cur.pendingSyncControls || s.id in effectiveBusy
                if (prev == null) s else s.copy(
                    governor = if (isPending) prev.governor else s.governor,
                    effectiveMaxKhz = if (isPending) prev.effectiveMaxKhz else s.effectiveMaxKhz,
                    requestedMaxKhz = if (isPending || snap.clocksUnknown) prev.requestedMaxKhz else s.requestedMaxKhz,
                    stockMax = if (isPending || snap.clocksUnknown) prev.stockMax else s.stockMax,
                    idleMaxKhz = if (isPending || snap.clocksUnknown) prev.idleMaxKhz else s.idleMaxKhz,
                    stockGovernor = s.stockGovernor ?: prev.stockGovernor,
                    bootEnabled = if ("boot-${s.id}" in effectiveBusy) prev.bootEnabled else s.bootEnabled,
                )
            }
            val mergedClusterTargets = buildMap {
                for (c in mergedClusters) {
                    val prevTarget = cur.clusterTargets[c.id]
                    val isPending = c.id in cur.pendingSyncControls
                    if (isPending && prevTarget != null) {
                        put(c.id, prevTarget)
                    } else {
                        val anchoredMax = when {
                            c.requestedMaxKhz != null && c.requestedMaxKhz > 0L -> c.requestedMaxKhz
                            prevTarget?.maxKhz != null -> prevTarget.maxKhz
                            else -> c.effectiveMaxKhz
                        }
                        put(
                            c.id,
                            ClusterTargetMemory(
                                governor = c.governor,
                                maxKhz = anchoredMax,
                                pendingSync = false,
                            ),
                        )
                    }
                }
            }
            val mergedGpu = if (preserveExistingHardware) cur.gpu else snap.gpu?.let { s ->
                val prev = cur.gpu
                val isPending = "gpu" in cur.pendingSyncControls || "gpu" in effectiveBusy
                if (prev == null) s else s.copy(
                    governor = if (isPending) prev.governor else s.governor,
                    min = if (isPending) prev.min else s.min,
                    max = if (isPending) prev.max else s.max,
                    requestedMin = if (isPending || snap.clocksUnknown) prev.requestedMin else s.requestedMin,
                    requestedMax = if (isPending || snap.clocksUnknown) prev.requestedMax else s.requestedMax,
                    stockMin = if (isPending || snap.clocksUnknown) prev.stockMin else s.stockMin,
                    stockMax = if (isPending || snap.clocksUnknown) prev.stockMax else s.stockMax,
                    idleMin = if (isPending || snap.clocksUnknown) prev.idleMin else s.idleMin,
                    idleMax = if (isPending || snap.clocksUnknown) prev.idleMax else s.idleMax,
                    stockGovernor = s.stockGovernor ?: prev.stockGovernor,
                    bootEnabled = if ("boot-gpu" in effectiveBusy) prev.bootEnabled else s.bootEnabled,
                )
            }
            val mergedGpuTarget = mergedGpu?.let { g ->
                val prevTarget = cur.gpuTarget
                if ("gpu" in cur.pendingSyncControls && prevTarget != null) {
                    prevTarget
                } else {
                    GpuTargetMemory(
                        governor = g.governor,
                        min = g.requestedMin ?: prevTarget?.min ?: g.min,
                        max = g.requestedMax ?: prevTarget?.max ?: g.max,
                        pendingSync = false,
                    )
                }
            }
            val mergedSample = cur.sample?.let { smp ->
                val updatedMaxMap = smp.clusterMaxKhz.toMutableMap()
                val updatedLimiters = smp.clusterLimiters.toMutableMap()
                for (c in mergedClusters) {
                    if (c.id !in cur.pendingSyncControls) {
                        updatedMaxMap[c.id] = c.effectiveMaxKhz
                        if (c.activeLimiter != null) updatedLimiters[c.id] = c.activeLimiter
                        else updatedLimiters.remove(c.id)
                    }
                }
                smp.copy(
                    clusterMaxKhz = updatedMaxMap,
                    clusterLimiters = updatedLimiters,
                    gpuMin = if ("gpu" in cur.pendingSyncControls) smp.gpuMin else (mergedGpu?.min ?: smp.gpuMin),
                    gpuMax = if ("gpu" in cur.pendingSyncControls) smp.gpuMax else (mergedGpu?.max ?: smp.gpuMax),
                    gpuEffectiveMax = if ("gpu" in cur.pendingSyncControls) smp.gpuEffectiveMax else (mergedGpu?.effectiveMax ?: smp.gpuEffectiveMax),
                    gpuSiopMax = mergedGpu?.siopMax ?: smp.gpuSiopMax,
                    gpuPmQosMax = mergedGpu?.pmQosMax ?: smp.gpuPmQosMax,
                    gpuLimiter = if ("gpu" in cur.pendingSyncControls) smp.gpuLimiter else mergedGpu?.activeLimiter,
                )
            }
            val mergedPriorities = snap.priorities.mapValues { (res, s) ->
                val prev = cur.priorities[res]
                if (prev != null && (res.controlKey in effectiveBusy || desiredPriorityIntents.containsKey(res))) {
                    s.copy(enabled = prev.enabled, maxKhz = prev.maxKhz, summary = prev.summary)
                } else s
            }
            val observedDisplay = if (snap.bootId == cur.bootId && snap.module.active &&
                snap.display.capHash == null && cur.display.capHash != null) {
                confirmedState?.display?.takeIf { it.capHash != null } ?: cur.display
            } else snap.display
            val mergedDisplay = observedDisplay.copy(
                selected = if ("display" in effectiveBusy) cur.display.selected else observedDisplay.selected,
                powerSelected = if ("display-power" in effectiveBusy) cur.display.powerSelected else observedDisplay.powerSelected,
            )
            val mergedSamsung = snap.samsung.copy(
                lowHeatMode = if ("samsung-profile" in effectiveBusy) cur.samsung.lowHeatMode else snap.samsung.lowHeatMode,
                enhancedProcessing = if ("samsung-processing" in effectiveBusy) cur.samsung.enhancedProcessing else snap.samsung.enhancedProcessing,
                cpuResponsiveness = if ("samsung-processing" in effectiveBusy) cur.samsung.cpuResponsiveness else snap.samsung.cpuResponsiveness,
            )
            if (snap.sdhmsProcess != null) lastObservedSdhmsProcess = snap.sdhmsProcess
            val freshSdhms = if (snap.samsung.isSamsung && cur.bootId == snap.bootId) {
                confirmedState?.sdhms ?: cur.sdhms
            } else SdhmsThermalState()
            val next = cur.copy(
                phase = HydrationPhase.READY,
                topologyHint = if (snap.clusters.isNotEmpty()) hint else cur.topologyHint,
                hasRoot = true,
                loading = false,
                deviceLabel = snap.deviceLabel,
                socLabel = snap.socLabel,
                bootId = snap.bootId,
                revision = snap.revision,
                priorityWorkerSession = snap.priorityWorkerSession,
                module = if (preserveExistingHardware && cur.module.active && !snap.module.active) cur.module else snap.module,
                clusters = mergedClusters,
                gpu = mergedGpu,
                ufcMaxTable = if (snap.ufcMaxTable.isNotEmpty()) snap.ufcMaxTable else cur.ufcMaxTable,
                energyModel = snap.energyModel ?: cur.energyModel,
                clusterTargets = mergedClusterTargets,
                gpuTarget = mergedGpuTarget,
                sample = mergedSample,
                priorities = mergedPriorities,
                display = mergedDisplay,
                samsung = mergedSamsung,
                sdhms = if (cur.bootId == snap.bootId && snap.samsung.isSamsung) cur.sdhms else freshSdhms,
                thermal = mergedThermal,
                busyControls = effectiveBusy,
                feedback = cleanedFeedback,
                globalBanner = nextBanner,
                recentLog = if (logEntry != null) (cur.recentLog + logEntry).takeLast(12) else cur.recentLog,
            )
            val allPresets = PerfPresets.builtInPresets(next) + next.customPresets
            val matched = allPresets.firstOrNull { PerfPresets.matchesState(it, next) }?.id
            val resolved = next.copy(activePresetId = matched)
            confirmedState = resolved.copy(
                clusters = snap.clusters,
                gpu = snap.gpu,
                priorities = snap.priorities,
                display = observedDisplay,
                samsung = snap.samsung,
                sdhms = freshSdhms,
            )
            resolved
        }
    }

    fun setLiveMonitoring(enabled: Boolean) {
        liveEnabled = enabled
        if (enabled) startMonitoring() else stopMonitoring()
    }

    fun setPollingInterval(interval: PollingInterval) {
        ThemeController.setPollingInterval(getApplication(), interval)
        if (monitorJob?.isActive == true) {
            stopMonitoring()
            startMonitoring()
        }
    }

    fun startMonitoring() {
        if (!liveEnabled || monitorJob?.isActive == true) return
        monitorJob = viewModelScope.launch {
            _state.update { it.copy(monitoring = true) }
            try {
                while (isActive) {
                    if (_state.value.hasRoot == true) pollOnce()
                    delay(ThemeController.pollingInterval.millis)
                }
            } finally {
                _state.update { it.copy(monitoring = false) }
            }
        }
    }

    fun stopMonitoring() {
        monitorJob?.cancel()
        monitorJob = null
        viewModelScope.launch { powerStream.closeStream() }
        _state.update { it.copy(monitoring = false) }
    }

    override fun onCleared() {
        powerStream.shutdown()
        super.onCleared()
    }

    private suspend fun pollOnce() {
        val now = android.os.SystemClock.elapsedRealtime()
        val readHal = lastHalThermalMs == 0L || (now - lastHalThermalMs) >= 5_000L
        if (readHal && halThermalJob?.isActive != true) {
            halThermalJob = viewModelScope.launch {
                val halThermal = backend.readHalThermalOnly()
                if (halThermal != null) {
                    lastHalThermalMs = android.os.SystemClock.elapsedRealtime()
                    _state.update { cur ->
                        val merged = mergeThermal(cur.thermal, halThermal)
                        cur.copy(
                            thermal = merged,
                            thermalError = if (merged == null) appString(R.string.sensors_unavailable) else null,
                        )
                    }
                }
                val bootId = _state.value.bootId
                if (_state.value.samsung.isSamsung) {
                    val fresh = withContext(Dispatchers.IO) { sdhmsBridge.readState(bootId, lastObservedSdhmsProcess) }
                    applyFreshSdhms(fresh)
                }
                val curSnapshot = _state.value
                if ((curSnapshot.thermalBypass.active || curSnapshot.thermalBypass.pauseToken != null || curSnapshot.thermalBypass.disabledZoneNames.isNotEmpty()) &&
                    "thermal-bypass" !in curSnapshot.busyControls
                ) {
                    refreshThermalBypassStatus(curSnapshot.module)
                }
            }
        }
        val seq = sampleSeq.incrementAndGet()
        val writeBefore = lastWriteSeq.get()
        val snap = _state.value
        val rawPower = if (SharedPowerTelemetry.isServiceActive.value) {
            val shared = SharedPowerTelemetry.latestFresh()?.takeIf {
                it.battery != null || it.rails != null
            }
            if (shared != null) {
                powerStream.closeStream()
                shared
            } else {
                powerStream.sample(sections = PowerProbeSection.ALL)?.also { fresh ->
                    SharedPowerTelemetry.publish(fresh, fromService = false)
                }
            }
        } else {
            powerStream.sample(sections = PowerProbeSection.ALL)?.also { fresh ->
                SharedPowerTelemetry.publish(fresh, fromService = false)
            }
        }
        val usableNative = rawPower?.takeIf { snap.bootId.isBlank() || it.bootId == snap.bootId }
        val (sample, thermal) = backend.readTelemetrySample(
            gpu = snap.gpu,
            clusters = snap.clusters,
            clusterTargets = snap.clusterTargets,
            gpuTarget = snap.gpuTarget,
            includeHalThermal = false,
            nativeSnapshot = usableNative,
        )
        _state.update { cur ->
            val mergedThermal = mergeThermal(cur.thermal, thermal)
            val staleForWrites = lastWriteSeq.get() != writeBefore
            val baseSample = if (sample == null || staleForWrites) {
                cur.sample
            } else if (cur.pendingSyncControls.isEmpty()) {
                sample
            } else {
                val prev = cur.sample
                val keptClusterMax = sample.clusterMaxKhz.toMutableMap()
                val keptLimiters = sample.clusterLimiters.toMutableMap()
                for (id in cur.pendingSyncControls) {
                    prev?.clusterMaxKhz?.get(id)?.let { keptClusterMax[id] = it }
                    val prevLim = prev?.clusterLimiters?.get(id)
                    if (prevLim != null) keptLimiters[id] = prevLim else keptLimiters.remove(id)
                }
                val gpuPending = "gpu" in cur.pendingSyncControls
                sample.copy(
                    clusterMaxKhz = keptClusterMax,
                    clusterLimiters = keptLimiters,
                    gpuMin = if (gpuPending) (prev?.gpuMin ?: sample.gpuMin) else sample.gpuMin,
                    gpuMax = if (gpuPending) (prev?.gpuMax ?: sample.gpuMax) else sample.gpuMax,
                    gpuEffectiveMax = if (gpuPending) (prev?.gpuEffectiveMax ?: sample.gpuEffectiveMax) else sample.gpuEffectiveMax,
                    gpuLimiter = if (gpuPending) prev?.gpuLimiter else sample.gpuLimiter,
                )
            }
            val attributedPower = backend.attributePower(
                raw = rawPower?.takeIf { cur.bootId.isBlank() || it.bootId == cur.bootId },
                sample = baseSample,
                thermal = mergedThermal,
                clusters = cur.clusters,
            )
            val mergedSample = when {
                baseSample != null && attributedPower != null -> baseSample.copy(power = attributedPower)
                baseSample != null -> baseSample
                attributedPower != null -> PerfTelemetrySample(power = attributedPower)
                else -> null
            }
            val updatedClusters = if (mergedSample == null) cur.clusters else cur.clusters.map { c ->
                if (c.id in cur.pendingSyncControls) c else {
                    c.copy(
                        currentKhz = mergedSample.clusterCurrentKhz[c.id] ?: c.currentKhz,
                        effectiveMaxKhz = mergedSample.clusterMaxKhz[c.id] ?: c.effectiveMaxKhz,
                        activeLimiter = mergedSample.clusterLimiters[c.id],
                    )
                }
            }
            val updatedGpu = if (mergedSample == null || cur.gpu == null || "gpu" in cur.pendingSyncControls) {
                cur.gpu
            } else {
                cur.gpu.copy(
                    current = mergedSample.gpuCurrent ?: cur.gpu.current,
                    busyPercent = mergedSample.gpuBusyPercent ?: cur.gpu.busyPercent,
                    effectiveMax = mergedSample.gpuEffectiveMax ?: cur.gpu.effectiveMax,
                    siopMax = mergedSample.gpuSiopMax ?: cur.gpu.siopMax,
                    pmQosMax = mergedSample.gpuPmQosMax ?: cur.gpu.pmQosMax,
                    activeLimiter = mergedSample.gpuLimiter,
                )
            }
            cur.copy(
                clusters = updatedClusters,
                gpu = updatedGpu,
                sample = mergedSample,
                thermal = mergedThermal,
                thermalError = if (mergedThermal == null) appString(R.string.sensors_unavailable) else null,
            )
        }
        if (seq < 0L) return
    }

    private fun applyClockSync(sync: PerfBackend.ClockSyncSnapshot, completedKey: String) {
        _state.update { cur ->
            val updatedClusters = sync.clusters.map { fresh ->
                val prev = cur.clusters.firstOrNull { it.id == fresh.id }
                val otherPending = fresh.id != completedKey && fresh.id in cur.pendingSyncControls
                if (otherPending && prev != null) prev else fresh
            }
            val updatedGpu = sync.gpu?.let { fresh ->
                val otherPending = completedKey != "gpu" && "gpu" in cur.pendingSyncControls
                if (otherPending && cur.gpu != null) cur.gpu else fresh
            } ?: cur.gpu
            val updatedTargets = cur.clusterTargets.toMutableMap()
            if (completedKey.startsWith("policy")) {
                updatedTargets[completedKey]?.let {
                    updatedTargets[completedKey] = it.copy(pendingSync = false)
                }
            }
            val updatedGpuTarget = if (completedKey == "gpu") {
                cur.gpuTarget?.copy(pendingSync = false)
            } else cur.gpuTarget
            val updatedSample = cur.sample?.let { smp ->
                val maxMap = smp.clusterMaxKhz.toMutableMap()
                val limMap = smp.clusterLimiters.toMutableMap()
                for (c in updatedClusters) {
                    if (c.id == completedKey || c.id !in cur.pendingSyncControls) {
                        maxMap[c.id] = c.effectiveMaxKhz
                        if (c.activeLimiter != null) limMap[c.id] = c.activeLimiter else limMap.remove(c.id)
                    }
                }
                smp.copy(
                    clusterMaxKhz = maxMap,
                    clusterLimiters = limMap,
                    gpuMin = if (completedKey == "gpu" || "gpu" !in cur.pendingSyncControls) (updatedGpu?.min ?: smp.gpuMin) else smp.gpuMin,
                    gpuMax = if (completedKey == "gpu" || "gpu" !in cur.pendingSyncControls) (updatedGpu?.max ?: smp.gpuMax) else smp.gpuMax,
                    gpuEffectiveMax = if (completedKey == "gpu" || "gpu" !in cur.pendingSyncControls) (updatedGpu?.effectiveMax ?: smp.gpuEffectiveMax) else smp.gpuEffectiveMax,
                    gpuSiopMax = updatedGpu?.siopMax ?: smp.gpuSiopMax,
                    gpuPmQosMax = updatedGpu?.pmQosMax ?: smp.gpuPmQosMax,
                    gpuLimiter = if (completedKey == "gpu" || "gpu" !in cur.pendingSyncControls) updatedGpu?.activeLimiter else smp.gpuLimiter,
                    tmuActiveCdevs = sync.tmuActiveCdevs,
                )
            }
            val next = cur.copy(
                revision = sync.revision ?: cur.revision,
                clusters = updatedClusters,
                gpu = updatedGpu,
                clusterTargets = updatedTargets,
                gpuTarget = updatedGpuTarget,
                sample = updatedSample,
            )
            confirmedState = confirmedState?.copy(
                revision = sync.revision ?: confirmedState?.revision ?: next.revision,
                clusters = sync.clusters,
                gpu = sync.gpu ?: confirmedState?.gpu,
            )
            next
        }
    }

    fun applyCpuPolicy(cluster: PerfCluster, governor: String, maxMhz: String) {
        val controlKey = cluster.id
        val started = SystemClock.elapsedRealtime()
        if (maxMhz.isNotBlank()) pendingCpuMax[controlKey] = maxMhz
        val finalMax = pendingCpuMax[controlKey].orEmpty()
        val release = finalMax == STOCK_CLOCK
        val rawMax = if (release) null else perfRawFrequency(finalMax)
        val ticket = pending.stage(_state.value, controlKey, governor, finalMax)
        val requested = when {
            finalMax.isBlank() -> appString(R.string.value_keep)
            release -> finalMax
            else -> appString(R.string.freq_mhz_value, finalMax)
        }
        AppLog.write(getApplication(), appString(R.string.log_cpu_request, controlKey, requested, governor))
        val gen = nextControlGen(controlKey)
        coalesceJobs.remove(controlKey)?.cancel()
        feedbackDismissJobs.remove(controlKey)?.cancel()

        val debounceMs = if (maxMhz.isNotBlank() && governor == cluster.governor) 110L else 0L
        _state.update { cur ->
            val targetMax = if (release) cluster.maxKhz
            else rawMax ?: cur.clusterTargets[controlKey]?.maxKhz ?: cluster.requestedMaxKhz ?: cluster.effectiveMaxKhz
            val nextTargets = cur.clusterTargets + (
                controlKey to ClusterTargetMemory(
                    governor = governor,
                    maxKhz = targetMax,
                    pendingSync = true,
                )
            )
            val nextSample = cur.sample?.let { smp ->
                if (rawMax != null) smp.copy(clusterMaxKhz = smp.clusterMaxKhz + (controlKey to rawMax)) else smp
            }
            cur.copy(
                clusters = cur.clusters.map { c ->
                    if (c.id == controlKey) {
                        c.copy(
                            governor = governor,
                            effectiveMaxKhz = rawMax ?: c.effectiveMaxKhz,
                            requestedMaxKhz = if (release) c.maxKhz else rawMax ?: c.requestedMaxKhz,
                            stockMax = release || (rawMax == null && c.stockMax),
                            idleMaxKhz = c.idleMaxKhz.takeIf { finalMax.isBlank() },
                        )
                    } else c
                },
                clusterTargets = nextTargets,
                sample = nextSample,
                pendingSyncControls = cur.pendingSyncControls + controlKey,
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            if (debounceMs > 0L) delay(debounceMs)
            ticket.saved.await()
            if (controlGen[controlKey] != gen) return@launch
            withControllerWrite {
                if (controlGen[controlKey] != gen) return@withControllerWrite
                coalesceJobs.remove(controlKey)
                val confirmed = confirmedState ?: _state.value
                val latest = confirmed.clusters.firstOrNull { it.id == controlKey } ?: cluster
                val dispatched = SystemClock.elapsedRealtime()
                var result = backend.applyCpuPolicy(confirmed, latest, governor, finalMax, ticket.id)
                if (result.retryableConflict && controlGen[controlKey] == gen) {
                    val fresh = readControllerState()
                    applySnapshot(fresh)
                    if (controlGen[controlKey] != gen) return@withControllerWrite
                    val refreshed = confirmedState ?: _state.value
                    val refreshedCluster = refreshed.clusters.firstOrNull { it.id == controlKey } ?: cluster
                    result = backend.applyCpuPolicy(refreshed, refreshedCluster, governor, finalMax, ticket.id)
                }
                val sync = backend.readClockSyncState(
                    confirmed.module.active, _state.value.clusterTargets, _state.value.gpuTarget, confirmed.bootId,
                )
                val snap = if (sync?.clusters?.none { it.id == controlKey } != false) readControllerState() else null
                if (controlGen[controlKey] != gen) {
                    if (snap != null) applySnapshot(snap) else if (sync != null) applyClockSync(sync, "")
                    return@withControllerWrite
                }
                pendingCpuMax.remove(controlKey)
                if (result.ok && confirmed.module.active) {
                    val saved = (snap?.clusters ?: sync?.clusters)?.firstOrNull { it.id == controlKey }
                    if (saved == null || !saved.saved || saved.governor != governor || (release && !saved.stockMax) ||
                        (rawMax != null && (saved.stockMax || saved.requestedMaxKhz != rawMax))) {
                        result = ActionResult.error(appString(R.string.cpu_save_mismatch, cluster.displayTitle))
                    }
                }
                pending.finish(ticket.change)
                logControlResult(controlKey, result, started, dispatched)
                val fb = if (!result.ok || result.requiresModule || result.showNotice) {
                    ControlFeedback(result.message, isError = !result.ok, requiresModule = result.requiresModule)
                } else null
                _state.update { cur ->
                    val nextFeedback = if (fb != null) cur.feedback + (controlKey to fb) else cur.feedback - controlKey
                    val nextTargets = if (!result.ok) cur.clusterTargets - controlKey else cur.clusterTargets
                    cur.copy(
                        clusterTargets = nextTargets,
                        pendingSyncControls = cur.pendingSyncControls - controlKey,
                        busyControls = cur.busyControls - controlKey,
                        feedback = nextFeedback,
                        globalBanner = when {
                            result.requiresModule -> fb
                            cur.globalBanner?.isError == true && result.ok -> null
                            else -> cur.globalBanner
                        },
                        recentLog = (cur.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                    )
                }
                if (fb != null) {
                    scheduleFeedbackAutoDismiss(controlKey, fb)
                    if (!result.ok) scheduleGlobalBannerAutoDismiss(fb)
                }
                if (snap != null) applySnapshot(snap) else if (sync != null) applyClockSync(sync, controlKey)
            }
        }
        coalesceJobs[controlKey] = job
        job.start()
    }

    fun applyGpuPolicy(gpu: PerfGpuControl, governor: String, minMhz: String, maxMhz: String) {
        val controlKey = "gpu"
        val started = SystemClock.elapsedRealtime()
        val rawMin = perfRawFrequency(minMhz, gpu.hzMultiplier)
        val rawMax = perfRawFrequency(maxMhz, gpu.hzMultiplier)
        val gen = (controlGen[controlKey] ?: 0L) + 1L
        controlGen[controlKey] = gen
        coalesceJobs.remove(controlKey)?.cancel()
        feedbackDismissJobs.remove(controlKey)?.cancel()

        val debounceMs = if ((minMhz.isNotBlank() || maxMhz.isNotBlank()) && governor == gpu.governor) 110L else 0L
        if (minMhz.isNotBlank()) pendingGpuMin = minMhz
        if (maxMhz.isNotBlank()) pendingGpuMax = maxMhz
        val finalMinArg = pendingGpuMin
        val finalMaxArg = pendingGpuMax
        val ticket = pending.stage(_state.value, controlKey, governor, finalMinArg, finalMaxArg)
        AppLog.write(getApplication(), appString(R.string.log_gpu_requested, finalMinArg.ifBlank { appString(R.string.value_keep) }, finalMaxArg.ifBlank { appString(R.string.value_keep) }))
        _state.update { cur ->
            val prevTarget = cur.gpuTarget
            val stockMin = if (finalMinArg == STOCK_CLOCK) gpu.frequencies.minOrNull() else null
            val stockMax = if (finalMaxArg == STOCK_CLOCK) gpu.frequencies.maxOrNull() else null
            val nextTarget = GpuTargetMemory(
                governor = governor,
                min = rawMin ?: stockMin ?: prevTarget?.min ?: cur.gpu?.requestedMin ?: gpu.min,
                max = rawMax ?: stockMax ?: prevTarget?.max ?: cur.gpu?.requestedMax ?: gpu.max,
                pendingSync = true,
            )
            val nextSample = cur.sample?.let { smp ->
                smp.copy(
                    gpuMin = rawMin ?: smp.gpuMin,
                    gpuMax = rawMax ?: smp.gpuMax,
                )
            }
            cur.copy(
                gpu = cur.gpu?.copy(
                    governor = governor,
                    min = rawMin ?: cur.gpu.min,
                    max = rawMax ?: cur.gpu.max,
                    requestedMin = rawMin ?: stockMin ?: cur.gpu.requestedMin,
                    requestedMax = rawMax ?: stockMax ?: cur.gpu.requestedMax,
                    stockMin = finalMinArg == STOCK_CLOCK || (finalMinArg.isBlank() && cur.gpu.stockMin),
                    stockMax = finalMaxArg == STOCK_CLOCK || (finalMaxArg.isBlank() && cur.gpu.stockMax),
                    idleMin = cur.gpu.idleMin.takeIf { finalMinArg.isBlank() },
                    idleMax = cur.gpu.idleMax.takeIf { finalMaxArg.isBlank() },
                ),
                gpuTarget = nextTarget,
                sample = nextSample,
                pendingSyncControls = cur.pendingSyncControls + controlKey,
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            if (debounceMs > 0L) delay(debounceMs)
            ticket.saved.await()
            if (controlGen[controlKey] != gen) return@launch
            withControllerWrite {
                if (controlGen[controlKey] != gen) return@withControllerWrite
                // Once dispatched, the shell can still write after its caller is cancelled.
                coalesceJobs.remove(controlKey)
                val confirmed = confirmedState ?: _state.value
                val latest = confirmed.gpu ?: gpu
                val dispatched = SystemClock.elapsedRealtime()
                var result = backend.applyGpuPolicy(confirmed, latest, governor, finalMinArg, finalMaxArg, ticket.id)
                if (result.retryableConflict && controlGen[controlKey] == gen) {
                    val fresh = readControllerState()
                    applySnapshot(fresh)
                    if (controlGen[controlKey] != gen) return@withControllerWrite
                    val refreshed = confirmedState ?: _state.value
                    val refreshedGpu = refreshed.gpu ?: gpu
                    result = backend.applyGpuPolicy(refreshed, refreshedGpu, governor, finalMinArg, finalMaxArg, ticket.id)
                }
                val sync = backend.readClockSyncState(
                    moduleActive = _state.value.module.active,
                    clusterTargets = _state.value.clusterTargets,
                    gpuTarget = _state.value.gpuTarget,
                    bootId = confirmed.bootId,
                )
                if (controlGen[controlKey] != gen) {
                    if (sync != null) applyClockSync(sync, "")
                    return@withControllerWrite
                }
                pendingGpuMin = ""
                pendingGpuMax = ""
                if (result.ok && confirmed.module.active) {
                    val saved = sync?.gpu
                    val wantedMin = perfRawFrequency(finalMinArg, gpu.hzMultiplier)
                    val wantedMax = perfRawFrequency(finalMaxArg, gpu.hzMultiplier)
                    if (saved == null || (finalMinArg == STOCK_CLOCK && !saved.stockMin) ||
                        (finalMaxArg == STOCK_CLOCK && !saved.stockMax) ||
                        (wantedMin != null && (saved.stockMin || saved.requestedMin != wantedMin)) ||
                        (wantedMax != null && (saved.stockMax || saved.requestedMax != wantedMax))) {
                        result = ActionResult.error(appString(R.string.gpu_save_mismatch))
                    }
                }
                pending.finish(ticket.change)
                logControlResult(controlKey, result, started, dispatched)
                val fb = if (!result.ok || result.requiresModule || result.showNotice) {
                    ControlFeedback(result.message, isError = !result.ok, requiresModule = result.requiresModule)
                } else null
                _state.update { cur ->
                    val nextFeedback = if (fb != null) cur.feedback + (controlKey to fb) else cur.feedback - controlKey
                    cur.copy(
                        gpuTarget = if (!result.ok) null else cur.gpuTarget,
                        pendingSyncControls = cur.pendingSyncControls - controlKey,
                        busyControls = cur.busyControls - controlKey,
                        feedback = nextFeedback,
                        globalBanner = when {
                            result.requiresModule -> fb
                            cur.globalBanner?.isError == true && result.ok -> null
                            else -> cur.globalBanner
                        },
                        recentLog = (cur.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                    )
                }
                if (fb != null) {
                    scheduleFeedbackAutoDismiss(controlKey, fb)
                    if (!result.ok) scheduleGlobalBannerAutoDismiss(fb)
                }
                if (sync?.gpu != null) {
                    applyClockSync(sync, controlKey)
                } else {
                    val snap = readControllerState()
                    applySnapshot(snap)
                }
            }
        }
        coalesceJobs[controlKey] = job
        job.start()
    }

    fun applyBootPolicy(policyId: String, enabled: Boolean) {
        runControlAction(
            controlKey = "boot-$policyId",
            optimistic = { cur ->
                if (!cur.module.active) cur else cur.copy(
                    clusters = cur.clusters.map { if (it.id == policyId) it.copy(bootEnabled = enabled) else it },
                )
            },
        ) { confirmed ->
            backend.applyBootPolicy(confirmed, policyId, enabled)
        }
    }

    fun applyBootGpu(enabled: Boolean) {
        runControlAction(
            controlKey = "boot-gpu",
            optimistic = { cur ->
                if (!cur.module.active) cur else cur.copy(gpu = cur.gpu?.copy(bootEnabled = enabled))
            },
        ) { confirmed ->
            backend.applyBootGpu(confirmed, enabled)
        }
    }

    fun applyPriorityLane(resource: PriorityResource, enabled: Boolean, maxMhz: String) {
        val controlKey = resource.controlKey
        val started = SystemClock.elapsedRealtime()
        val ticket = pending.stage(_state.value, controlKey, enabled.toString(), maxMhz)
        val requested = if (!enabled) appString(R.string.value_off) else if (maxMhz.isBlank()) appString(R.string.value_on) else appString(R.string.freq_mhz_value, maxMhz)
        AppLog.write(getApplication(), appString(R.string.log_priority_request, resource.label, requested))
        val rawKhz = perfRawFrequency(maxMhz)?.toInt()
        val gen = nextControlGen(controlKey)
        desiredPriorityIntents[resource] = PriorityDesiredIntent(enabled, maxMhz, gen, ticket, started)
        feedbackDismissJobs.remove(controlKey)?.cancel()

        _state.update { cur ->
            val updatedPriorities = if (!cur.module.active) cur.priorities else {
                val existing = cur.priorities[resource] ?: PriorityLaneState(resource = resource)
                val targetKhz = if (enabled) (rawKhz ?: existing.maxKhz) else existing.maxKhz
                val nextLane = existing.copy(
                    enabled = enabled,
                    verifiedActive = enabled && existing.verifiedActive && targetKhz == existing.maxKhz,
                    maxKhz = targetKhz,
                    summary = if (enabled) {
                        if (targetKhz != null && resource != PriorityResource.LITTLE_HEADROOM) {
                            appString(R.string.priority_status_turning_on_mhz, perfMhz(targetKhz.toLong()))
                        } else appString(R.string.priority_status_turning_on)
                    } else appString(R.string.priority_status_turning_off),
                )
                cur.priorities + (resource to nextLane)
            }
            cur.copy(
                priorities = updatedPriorities,
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }

        if (priorityDrainJobs[resource]?.isActive != true) {
            priorityDrainJobs[resource] = viewModelScope.launch {
                drainPriorityLane(resource)
            }
        }
    }

    private suspend fun drainPriorityLane(resource: PriorityResource) {
        val controlKey = resource.controlKey
        try {
            // Collapse quick OFF/ON flips into the last one before touching the worker.
            delay(120L)
            var needsFreshRevision = false
            while (true) {
                if (desiredPriorityIntents[resource] == null) break
                var shouldContinue = false
                withControllerWrite {
                    if (desiredPriorityIntents[resource] == null) return@withControllerWrite
                    if (needsFreshRevision) {
                        val preSnap = readControllerState()
                        applySnapshot(preSnap)
                        needsFreshRevision = false
                    }
                    val latestIntent = desiredPriorityIntents[resource] ?: return@withControllerWrite
                    val dispatchedGen = latestIntent.generation
                    val superseded = { desiredPriorityIntents[resource]?.generation != dispatchedGen }
                    latestIntent.ticket.saved.await()
                    if (superseded()) {
                        shouldContinue = true
                        return@withControllerWrite
                    }
                    val dispatched = SystemClock.elapsedRealtime()
                    var result = backend.applyPriorityLane(
                        state = confirmedState ?: _state.value,
                        resource = resource,
                        enabled = latestIntent.enabled,
                        maxMhz = latestIntent.maxMhz,
                        shouldAbort = superseded,
                        requestId = latestIntent.ticket.id,
                    )
                    if (result.retryableConflict && !superseded()) {
                        val fresh = readControllerState()
                        applySnapshot(fresh)
                        if (!superseded()) {
                            result = backend.applyPriorityLane(
                                state = confirmedState ?: _state.value,
                                resource = resource,
                                enabled = latestIntent.enabled,
                                maxMhz = latestIntent.maxMhz,
                                shouldAbort = superseded,
                                requestId = latestIntent.ticket.id,
                            )
                        }
                    }
                    if (superseded()) {
                        needsFreshRevision = true
                        shouldContinue = true
                        return@withControllerWrite
                    }
                    val current = confirmedState ?: _state.value
                    // Read the worker on the control shell. Waiting for a background scan here blocks every later slider.
                    val read = if (current.module.active) backend.fetchPriorityStates(
                        current.module.ctlPath, current.bootId, current.gpu, current.clusters, ShellLane.CONTROL,
                    ) else null
                    val fullRefresh = read?.revision == null || read.isOlderThan(current) ||
                        read.revision > current.revision + 1
                    val snap = if (fullRefresh) readControllerState() else null
                    if (superseded()) {
                        if (snap != null) applySnapshot(snap) else mergePriorityReadback(requireNotNull(read), controlKey)
                        needsFreshRevision = false
                        shouldContinue = true
                        return@withControllerWrite
                    }
                    val lane = (snap?.priorities ?: read?.priorities)?.get(resource)
                    val expected = perfRawFrequency(latestIntent.maxMhz)?.toInt()
                    if (result.ok && (lane == null || !lane.hasReadback || lane.enabled != latestIntent.enabled ||
                            (lane.enabled && expected != null && expected != lane.maxKhz))) {
                        result = ActionResult.error(appString(R.string.priority_save_mismatch, resource.label))
                    }
                    pending.finish(latestIntent.ticket.change)
                    logControlResult(controlKey, result, latestIntent.started, dispatched)
                    val fb = if (!result.ok || result.requiresModule || result.showNotice) {
                        ControlFeedback(result.message, isError = !result.ok, requiresModule = result.requiresModule)
                    } else null
                    desiredPriorityIntents.remove(resource, latestIntent)
                    if (snap != null) {
                        applySnapshot(
                            snap = snap,
                            releaseBusyKeys = setOf(controlKey),
                            controlFeedback = controlKey to fb,
                            logEntry = "[$controlKey] ${result.message}",
                            clearErrorBannerOnSuccess = result.ok,
                        )
                    } else {
                        mergePriorityReadback(requireNotNull(read), controlKey)
                        _state.update { state ->
                            state.copy(
                                busyControls = state.busyControls - controlKey,
                                feedback = if (fb != null) state.feedback + (controlKey to fb) else state.feedback - controlKey,
                                recentLog = (state.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                            )
                        }
                    }
                    if (fb != null) {
                        scheduleFeedbackAutoDismiss(controlKey, fb)
                        if (!result.ok) scheduleGlobalBannerAutoDismiss(fb)
                    }
                }
                if (!shouldContinue && desiredPriorityIntents[resource] == null) break
            }
        } finally {
            priorityDrainJobs.remove(resource)
            if (desiredPriorityIntents[resource] != null) {
                desiredPriorityIntents.remove(resource)
                _state.update { it.copy(busyControls = it.busyControls - controlKey) }
            }
        }
    }

    fun recoverPriority() {
        val controlKey = "priority-recovery"
        if (controlKey in _state.value.busyControls) return
        _state.value.deadPriorityWorker?.let(recoveredWorkers::add)
        _state.update { it.copy(priorityRecoveryStage = appString(R.string.priority_recovery_stage_submitting)) }
        // Only the submission joins the queue. The receipt can take a minute under load.
        runControlAction(controlKey, useControllerMutex = false, serializeReadback = true) { _ ->
            val submitted = withControllerWrite { backend.submitPriorityRecovery(confirmedState ?: _state.value) }
            val txId = submitted.txId ?: return@runControlAction submitted.result
            val ctlPath = (confirmedState ?: _state.value).module.ctlPath
            backend.awaitRecoveryReceipt(ctlPath, txId) { stage, message ->
                val text = priorityRecoveryStageText(stage) ?: message ?: return@awaitRecoveryReceipt
                _state.update { if (controlKey in it.busyControls) it.copy(priorityRecoveryStage = text) else it }
            }
        }
    }

    private fun priorityRecoveryStageText(stage: String?): String? = when (stage) {
        "verifying" -> appString(R.string.priority_recovery_stage_verifying)
        "verifying-busy" -> appString(R.string.priority_recovery_stage_verifying_busy)
        "retiring" -> appString(R.string.priority_recovery_stage_retiring)
        "confirming" -> appString(R.string.priority_recovery_stage_confirming)
        else -> null
    }

    fun applyDisplayRate(modeId: Int?) {
        val cur = _state.value
        val tappedMode = cur.display.availableModes.singleOrNull { it.id == modeId }
        val selection = modeId?.toString() ?: "system"
        if (cur.display.selected == selection && ("display" in cur.busyControls ||
            (cur.display.capHash != null && (modeId == null || cur.display.activeModeId == modeId)))) return
        val ticket = if (cur.module.active && (modeId == null || tappedMode != null)) {
            pending.stage(cur, "display", selection, tappedMode?.width.toString(), tappedMode?.height.toString(),
                tappedMode?.rateHz.toString())
        } else null
        runControlAction(
            controlKey = "display",
            ticket = ticket,
            optimistic = { cur ->
                if (!cur.module.active) cur else {
                    cur.copy(display = cur.display.copy(selected = modeId?.toString() ?: "system"))
                }
            },
        ) { confirmed ->
            backend.applyDisplayRate(confirmed, modeId, tappedMode, ticket?.id)
        }
    }

    fun applyDisplayPower(choice: String) {
        val cur = _state.value
        if (cur.display.powerSelected == choice && (cur.display.powerHash != null || "display-power" in cur.busyControls)) return
        val ticket = if (cur.module.active) pending.stage(cur, "display-power", choice) else null
        runControlAction(
            controlKey = "display-power",
            ticket = ticket,
            optimistic = { cur ->
                if (!cur.module.active) cur else cur.copy(display = cur.display.copy(powerSelected = choice))
            },
        ) { confirmed ->
            backend.applyDisplayPower(confirmed, choice, ticket?.id)
        }
    }

    fun applySamsungLightProfile(enabled: Boolean) {
        runControlAction(
            controlKey = "samsung-profile",
            useControllerMutex = false,
            reconcileFullState = false,
            optimistic = { cur ->
                cur.copy(samsung = cur.samsung.copy(lowHeatMode = if (enabled) 1 else 0))
            },
        ) {
            backend.applySamsungLightProfile(enabled)
        }
    }

    fun applySamsungProcessing(level: SamsungProcessingLevel) {
        runControlAction(
            controlKey = "samsung-processing",
            useControllerMutex = false,
            reconcileFullState = false,
            optimistic = { cur ->
                cur.copy(
                    samsung = cur.samsung.copy(
                        enhancedProcessing = level.enhancedProcessing,
                        cpuResponsiveness = level.cpuResponsiveness,
                    ),
                )
            },
        ) {
            backend.applySamsungProcessing(level)
        }
    }

    fun setProcessingSupport(enabled: Boolean) {
        runControlAction(
            controlKey = "samsung-support",
            useControllerMutex = false,
            optimistic = { cur ->
                cur.copy(samsung = cur.samsung.copy(processingSupportRequested = enabled))
            },
        ) { confirmed ->
            backend.applyProcessingSupport(enabled, confirmed.bootId)
        }
    }

    fun setSdhmsEnabled(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-enabled",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(enabled = enabled)) },
        ) {
            sdhmsBridge.setEnabled(enabled)
        }
    }

    fun setSdhmsThermalDelta(deltaC: Int) {
        val clamped = com.mekki.exynos2200.xposed.SdhmsHookContract.clampDelta(deltaC)
        runSdhmsAction(
            controlKey = "sdhms-delta",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(thermalDeltaC = clamped)) },
        ) { confirmed ->
            sdhmsBridge.setThermalDelta(
                deltaC = clamped,
                enabled = confirmed.sdhms.enabled,
                hookActive = confirmed.sdhms.hookActive,
            )
        }
    }

    fun setSdhmsBrightnessRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-brightness",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(releaseBrightness = enabled)) },
        ) {
            sdhmsBridge.setBrightnessRelease(enabled)
        }
    }

    fun setSdhmsModemRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-modem",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(releaseModem = enabled)) },
        ) { confirmed ->
            sdhmsBridge.setModemRelease(
                enabled = enabled,
                hookActive = confirmed.sdhms.hookActive,
                modemReady = confirmed.sdhms.modemReady,
            )
        }
    }

    fun setSdhmsMultiWindowRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-multiwindow",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(keepMultiWindow = enabled)) },
        ) {
            sdhmsBridge.setMultiWindowRelease(enabled)
        }
    }

    fun setSdhmsCpuCapRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-cpu-caps",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(releaseCpuCaps = enabled)) },
        ) {
            sdhmsBridge.setCpuCapRelease(enabled)
        }
    }

    fun setSdhmsGpuCapRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-gpu-caps",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(releaseGpuCaps = enabled)) },
        ) {
            sdhmsBridge.setGpuCapRelease(enabled)
        }
    }

    fun setSdhmsChargingRelease(enabled: Boolean) {
        runSdhmsAction(
            controlKey = "sdhms-charging",
            optimistic = { cur -> cur.copy(sdhms = cur.sdhms.copy(releaseChargingCaps = enabled)) },
        ) {
            sdhmsBridge.setChargingRelease(enabled)
        }
    }

    fun acknowledgeThermalBypassWarning() {
        val acked = thermalBypass.acknowledgeWarning()
        confirmedState = confirmedState?.let { it.copy(thermalBypass = it.thermalBypass.copy(acknowledgedWarning = true)) }
        _state.update { cur ->
            cur.copy(thermalBypass = cur.thermalBypass.copy(acknowledgedWarning = acked.acknowledgedWarning))
        }
    }

    fun setThermalBypassEnabled(enabled: Boolean) {
        initialLimitEdit = null
        if (!enabled) {
            restoreThermalBypass()
            return
        }
        val target = _state.value.thermalBypass.let { tb ->
            val anySelected = tb.cpuTmuBypass || tb.gpuTmuBypass || tb.auxTmuBypass || tb.directLimitRelease
            if (anySelected) tb.copy(active = true, lastTripMessage = null)
            else tb.copy(active = true, cpuTmuBypass = true, gpuTmuBypass = true, directLimitRelease = true, lastTripMessage = null)
        }
        thermalBypass.savePreferences(target)
        applyThermalBypassState(target, thermalWatch.beginEnable())
    }

    fun updateThermalBypassConfig(transform: (ThermalBypassState) -> ThermalBypassState) {
        fun edit(state: ThermalBypassState): ThermalBypassState {
            val next = transform(state)
            return if (next.watchdogEnabled) next else next.copy(chargingLrpGuard = false)
        }
        val current = _state.value.thermalBypass
        val next = edit(current)
        // Tapping Off again must not cancel a pause, clear a warning or restart a worker.
        if (next == current) return
        val limitsOnly = current.copy(
            watchdogBatMaxC = next.watchdogBatMaxC,
            watchdogSocMaxC = next.watchdogSocMaxC,
            chargingGuardBatMaxC = next.chargingGuardBatMaxC,
        ) == next
        if ("thermal-bypass" in _state.value.busyControls && !(limitsOnly && pendingLimitBase != null)) return
        // An edit to one layer must not save a temporary watchdog override.
        thermalBypass.savePreferences(edit(thermalBypass.loadPreferences()))
        if (limitsOnly && !current.active && !initialThermalReconcileDone && thermalBypassJob?.isActive == true) {
            // A cold screen starts from preferences. Merge taps into the first live session instead of
            // reading that placeholder as off.
            val earlier = initialLimitEdit
            initialLimitEdit = { live -> edit(earlier?.invoke(live) ?: live) }
            _state.update { it.copy(thermalBypass = next) }
            return
        }
        if (next.pauseToken != null) {
            // A newer edit supersedes the snapshot scheduled for resume.
            restoreThermalBypass()
            return
        }
        if (!next.active) {
            // A status read already in flight may hold the previous switch values.
            if ("thermal-bypass" !in _state.value.busyControls) nextControlGen("thermal-bypass")
            _state.update { cur -> cur.copy(thermalBypass = next) }
            return
        }
        val anyLayer = next.cpuTmuBypass || next.gpuTmuBypass || next.auxTmuBypass || next.directLimitRelease
        if (!anyLayer) {
            restoreThermalBypass()
            return
        }
        if (limitsOnly) {
            if (pendingLimitBase == null) pendingLimitBase = current
            applyThermalBypassState(next, limitEdit = true)
        } else {
            applyThermalBypassState(next)
        }
    }

    internal fun deferThermalRecovery(loss: ThermalLoss) {
        if (_thermalLoss.compareAndSet(loss, null)) deferredLossTicket = loss.ticket
    }

    internal fun keepThermalBypassOff(loss: ThermalLoss) {
        thermalWatch.keepOff(loss)
        _thermalLoss.compareAndSet(loss, null)
    }

    internal fun recoverThermalBypass(loss: ThermalLoss, withoutWatchdog: Boolean) {
        if (!_thermalLoss.compareAndSet(loss, null)) return
        viewModelScope.launch {
            thermalBypassMutex.withLock {
                val cur = _state.value
                if ("thermal-bypass" in cur.busyControls || thermalWatch.generation() != loss.ticket) return@withLock
                val status = withContext(Dispatchers.IO) {
                    thermalBypass.readStatus(cur.module.active, cur.module.ctlPath)
                }
                if (thermalWatch.generation() != loss.ticket || "thermal-bypass" in _state.value.busyControls) return@withLock
                if (status == null) {
                    val feedback = ControlFeedback(appString(R.string.bypass_recheck), isError = true)
                    _state.update { it.copy(globalBanner = feedback) }
                    AppLog.write(getApplication(), appString(R.string.log_read_recovery))
                    return@withLock
                }
                thermalWatch.observe(loss.ticket, status)
                val current = thermalWatch.lossFor(loss.ticket, status)
                if (current != loss || (withoutWatchdog && !loss.watchdogTrip)) {
                    _thermalLoss.value = current
                    return@withLock
                }
                val ticket = thermalWatch.beginRecovery(loss) ?: return@withLock
                val target = if (withoutWatchdog) status.copy(watchdogEnabled = false, chargingLrpGuard = false) else status
                AppLog.write(getApplication(), if (withoutWatchdog) appString(R.string.log_recover_unguarded)
                    else appString(R.string.log_recover_saved))
                applyThermalBypassState(target.copy(active = true, lastTripMessage = null), ticket, recovering = true)
            }
        }
    }

    fun restoreThermalBypass() {
        initialLimitEdit = null
        pendingLimitBase = null
        pending.discard("thermal-limits")
        AppLog.write(getApplication(), appString(R.string.log_restore_thermal))
        _thermalLoss.value = null
        thermalWatch.manualOff()
        val controlKey = "thermal-bypass"
        val gen = nextControlGen(controlKey)
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            cur.copy(
                thermalBypass = cur.thermalBypass.copy(active = false, watchdogAlive = false, lastTripMessage = null),
                busyControls = cur.busyControls - "thermal-limits" + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }
        viewModelScope.launch {
            thermalBypassMutex.withLock {
                if (controlGen[controlKey] != gen) return@withLock
                val cur = _state.value
                val (result, updated) = withContext(Dispatchers.IO) {
                    thermalBypass.restore(cur.module.active, cur.module.ctlPath)
                }
                if (controlGen[controlKey] != gen) return@withLock
                logControlResult(controlKey, result)
                val fb = ControlFeedback(result.message, isError = !result.ok)
                confirmedState = confirmedState?.copy(thermalBypass = updated)
                _state.update { state ->
                    if (controlGen[controlKey] != gen) state else state.copy(
                        thermalBypass = updated,
                        busyControls = state.busyControls - controlKey,
                        feedback = state.feedback + (controlKey to fb),
                        recentLog = (state.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                    )
                }
                scheduleFeedbackAutoDismiss(controlKey, fb)
            }
        }
    }

    private fun applyThermalBypassState(
        target: ThermalBypassState,
        enableTicket: Long = thermalWatch.generation(),
        recovering: Boolean = false,
        limitEdit: Boolean = false,
    ) {
        val started = SystemClock.elapsedRealtime()
        _thermalLoss.value = null
        val controlKey = "thermal-bypass"
        val ticket = if (limitEdit && target.liveLimitSession != null) {
            pending.stage(_state.value, "thermal-limits", target.liveLimitSession, target.watchdogBatMaxC.toString(),
                target.watchdogSocMaxC.toString(), target.chargingGuardBatMaxC.toString())
        } else null
        val gen = nextControlGen(controlKey)
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            cur.copy(
                thermalBypass = target,
                busyControls = if (limitEdit) cur.busyControls + controlKey + "thermal-limits" else cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }
        viewModelScope.launch {
            if (limitEdit) delay(120L)
            ticket?.saved?.await()
            thermalBypassMutex.withLock {
                if (controlGen[controlKey] != gen) return@withLock
                val cur = _state.value
                val base = if (limitEdit) requireNotNull(pendingLimitBase) else null
                val dispatched = SystemClock.elapsedRealtime()
                val (result, updated) = withContext(Dispatchers.IO) {
                    if (base != null) {
                        thermalBypass.updateLimits(cur.module, base, target)
                    } else {
                        thermalBypass.apply(cur.module.active, cur.module.ctlPath, target, saveConfig = false)
                    }
                }
                // A second edit may have queued during the first write. Its readback is the new baseline.
                if (limitEdit && pendingLimitBase != null) pendingLimitBase = updated
                if (ticket != null) pending.finish(ticket.change)
                if (controlGen[controlKey] != gen) return@withLock
                if (limitEdit) {
                    withContext(Dispatchers.IO) { thermalWatch.observe(enableTicket, updated) }
                    if (controlGen[controlKey] != gen) return@withLock
                    _thermalLoss.value = thermalWatch.lossFor(enableTicket, updated)
                } else thermalWatch.finishEnable(enableTicket, result.ok && updated.active, updated.lastTripMessage)
                pendingLimitBase = null
                if (recovering && !result.ok) {
                    AppLog.write(getApplication(), updated.lastTripMessage ?: result.message.substringBefore('\n'))
                    // The controller can return its optimistic config when a read fails.
                    viewModelScope.launch { refreshThermalBypassStatus(cur.module) }
                }
                logControlResult(controlKey, result, started, dispatched)
                val fb = ControlFeedback(result.message, isError = !result.ok)
                confirmedState = confirmedState?.copy(thermalBypass = updated)
                _state.update { state ->
                    if (controlGen[controlKey] != gen) state else state.copy(
                        thermalBypass = updated,
                        busyControls = state.busyControls - controlKey - "thermal-limits",
                        feedback = state.feedback + (controlKey to fb),
                        recentLog = (state.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                    )
                }
                scheduleFeedbackAutoDismiss(controlKey, fb)
            }
        }
    }

    private fun runSdhmsAction(
        controlKey: String,
        optimistic: (ExynosPerfUiState) -> ExynosPerfUiState,
        block: suspend (ExynosPerfUiState) -> ActionResult,
    ) {
        val gen = nextControlGen(controlKey)
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            optimistic(cur).copy(
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }
        viewModelScope.launch {
            if (controlGen[controlKey] != gen) return@launch
            val confirmed = confirmedState ?: _state.value
            val result = withContext(Dispatchers.IO) { block(confirmed) }
            if (controlGen[controlKey] != gen) return@launch
            logControlResult(controlKey, result)
            val fb = if (!result.ok || result.showNotice) {
                ControlFeedback(result.message, isError = !result.ok)
            } else null
            val freshSdhms = withContext(Dispatchers.IO) { sdhmsBridge.readState(_state.value.bootId, lastObservedSdhmsProcess) }
            if (controlGen[controlKey] != gen) return@launch
            confirmedState = confirmedState?.copy(sdhms = freshSdhms)
            _state.update { cur ->
                if (controlGen[controlKey] != gen) cur else {
                    val nextFeedback = if (fb != null) cur.feedback + (controlKey to fb) else cur.feedback - controlKey
                    val nextBusy = cur.busyControls - controlKey
                    cur.copy(
                        sdhms = freshSdhms.copy(
                            enabled = if ("sdhms-enabled" in nextBusy) cur.sdhms.enabled else freshSdhms.enabled,
                            thermalDeltaC = if ("sdhms-delta" in nextBusy) cur.sdhms.thermalDeltaC else freshSdhms.thermalDeltaC,
                            releaseBrightness = if ("sdhms-brightness" in nextBusy) cur.sdhms.releaseBrightness else freshSdhms.releaseBrightness,
                            releaseModem = if ("sdhms-modem" in nextBusy) cur.sdhms.releaseModem else freshSdhms.releaseModem,
                            keepMultiWindow = if ("sdhms-multiwindow" in nextBusy) cur.sdhms.keepMultiWindow else freshSdhms.keepMultiWindow,
                            releaseCpuCaps = if ("sdhms-cpu-caps" in nextBusy) cur.sdhms.releaseCpuCaps else freshSdhms.releaseCpuCaps,
                            releaseChargingCaps = if ("sdhms-charging" in nextBusy) cur.sdhms.releaseChargingCaps else freshSdhms.releaseChargingCaps,
                            releaseGpuCaps = if ("sdhms-gpu-caps" in nextBusy) cur.sdhms.releaseGpuCaps else freshSdhms.releaseGpuCaps,
                        ),
                        busyControls = nextBusy,
                        feedback = nextFeedback,
                        recentLog = (cur.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                    )
                }
            }
            if (fb != null) scheduleFeedbackAutoDismiss(controlKey, fb)
        }
    }

    private fun supersedePending(preset: PerfPreset? = null) {
        val keys = preset?.pendingKeys() ?: buildSet {
            addAll(_state.value.clusters.map { it.id })
            addAll(PriorityResource.entries.map { it.controlKey })
            addAll(listOf("gpu", "display", "display-power", "thermal-limits"))
        }
        if (keys.isEmpty()) return
        if (preset == null) pending.discard() else pending.discard(*keys.toTypedArray())
        val release = keys.toMutableSet()
        for (key in keys) {
            if (key == "thermal-limits") {
                initialLimitEdit = null
                if (pendingLimitBase != null) {
                    pendingLimitBase = null
                    nextControlGen("thermal-bypass")
                    release.add("thermal-bypass")
                }
                continue
            }
            nextControlGen(key)
            coalesceJobs.remove(key)?.cancel()
            pendingCpuMax.remove(key)
            if (key == "gpu") { pendingGpuMin = ""; pendingGpuMax = "" }
            PriorityResource.entries.firstOrNull { it.controlKey == key }?.let(desiredPriorityIntents::remove)
        }
        _state.update { it.copy(busyControls = it.busyControls - release, pendingSyncControls = it.pendingSyncControls - release) }
    }

    private val presetStop = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Controls changed by hand while a preset runs; the preset leaves them alone. */
    private val presetOwnerEdits: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private var presetResultJob: Job? = null

    fun applyPreset(source: PerfPreset) {
        val preset = PerfPresets.withProcessingSupport(source, _state.value)
        supersedePending(preset)
        val targetTbActive = preset.values["thermalBypass.active"]?.toBooleanStrictOrNull()
        if (targetTbActive != null) _thermalLoss.value = null
        presetStop.set(false)
        presetOwnerEdits.clear()
        presetResultJob?.cancel()
        runControlAction(
            controlKey = "preset",
            optimistic = { cur ->
                cur.copy(
                    clusterTargets = emptyMap(),
                    gpuTarget = null,
                    presetRun = PresetRunState(preset.id, preset.name),
                    presetResult = null,
                )
            },
        ) { confirmed ->
            val hooks = PresetApplyHooks(
                onStep = { stepId, index, total ->
                    _state.update { cur ->
                        val run = cur.presetRun ?: return@update cur
                        cur.copy(presetRun = run.copy(stepId = stepId, index = index, total = total))
                    }
                },
                shouldStop = { presetStop.get() },
                ownerTouched = { key -> key in presetOwnerEdits },
            )
            val outcome = withContext(Dispatchers.IO) {
                backend.applyPresetSteps(confirmed, preset, sdhmsBridge, thermalBypass, hooks)
            }
            if (preset.values.keys.any { it.startsWith("thermalBypass.") }) {
                val tbStatus = withContext(Dispatchers.IO) {
                    thermalBypass.readStatus(confirmed.module.active, confirmed.module.ctlPath)
                }
                if (tbStatus != null) {
                    confirmedState = confirmedState?.copy(thermalBypass = tbStatus)
                    _state.update { it.copy(thermalBypass = tbStatus) }
                }
            }
            // That step restarted Device Health, so the known process is gone.
            if (PerfPresets.PROCESSING_SUPPORT in outcome.applied) lastObservedSdhmsProcess = null
            if (preset.values.keys.any { it.startsWith("sdhms.") || it == PerfPresets.PROCESSING_SUPPORT }) {
                val freshSdhms = withContext(Dispatchers.IO) {
                    sdhmsBridge.readState(confirmed.bootId, lastObservedSdhmsProcess)
                }
                applyFreshSdhms(freshSdhms)
            }
            finishPreset(preset, outcome)
            // The preset line shows the outcome; this only feeds the log.
            outcome.toActionResult().let { ActionResult.success(it.message) }
        }
    }

    private fun finishPreset(preset: PerfPreset, outcome: PresetOutcome) {
        presetOwnerEdits.clear()
        // A partial apply does not make this the active preset.
        val remember = !preset.picked && outcome.refused == null &&
            (outcome.applied.isNotEmpty() || outcome.failed.isEmpty())
        if (remember) PerfPresets.saveLastApplied(getApplication(), preset.id)
        val shown = if (preset.picked) outcome.copy(picked = preset) else outcome
        _state.update { cur ->
            cur.copy(
                presetRun = null,
                presetResult = shown,
                lastAppliedPresetId = if (remember) preset.id else cur.lastAppliedPresetId,
            )
        }
        presetResultJob?.cancel()
        val clean = outcome.refused == null && outcome.failed.isEmpty()
        if (clean) {
            presetResultJob = viewModelScope.launch {
                delay(4_000L)
                _state.update { if (it.presetResult == shown) it.copy(presetResult = null) else it }
            }
        }
    }

    /** Stops before the next step. Finished steps stay applied. */
    fun stopPreset() {
        if (_state.value.presetRun == null) return
        presetStop.set(true)
        _state.update { cur -> cur.presetRun?.let { cur.copy(presetRun = it.copy(stopping = true)) } ?: cur }
    }

    fun dismissPresetResult() {
        presetResultJob?.cancel()
        _state.update { it.copy(presetResult = null) }
    }

    fun saveCustomPreset(name: String, summary: String, values: Map<String, String>, editingId: String? = null) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || values.isEmpty()) return
        val id = editingId ?: "custom:${System.currentTimeMillis()}"
        val preset = PerfPreset(
            id,
            cleanName,
            summary.ifBlank { getApplication<Application>().getString(com.mekki.exynos2200.R.string.preset_custom_default_summary) },
            values,
            builtIn = false,
        )
        val existing = _state.value.customPresets
        val at = existing.indexOfFirst { it.id == id }
        val updated = if (at >= 0) existing.toMutableList().apply { set(at, preset) } else existing + preset
        PerfPresets.saveCustomPresets(getApplication(), updated)
        _state.update {
            it.copy(
                customPresets = updated,
                recentLog = (it.recentLog + appString(R.string.log_preset_saved, cleanName)).takeLast(12),
            )
        }
    }

    fun deleteCustomPreset(id: String) {
        val updated = _state.value.customPresets.filterNot { it.id == id }
        PerfPresets.saveCustomPresets(getApplication(), updated)
        _state.update { it.copy(customPresets = updated) }
    }

    /** Restores a deleted custom preset at its old position when possible. */
    fun restoreCustomPreset(preset: PerfPreset, index: Int) {
        val current = _state.value.customPresets.filterNot { it.id == preset.id }
        val updated = current.toMutableList().apply { add(index.coerceIn(0, size), preset) }
        PerfPresets.saveCustomPresets(getApplication(), updated)
        _state.update { it.copy(customPresets = updated) }
    }

    fun scanHyperOrphans() {
        hyperScanJob?.cancel()
        hyperScanJob = viewModelScope.launch {
            runHyperScan(showScanningIndicator = true)
        }
    }

    private suspend fun runHyperScan(showScanningIndicator: Boolean) {
        if (showScanningIndicator) {
            _state.update { it.copy(samsung = it.samsung.copy(hyperScanning = true)) }
        }
        val bootId = _state.value.bootId
        val result = withContext(Dispatchers.IO) { SamsungHyperOrphanCleaner.scan(runner, bootId) }
        if (bootId != _state.value.bootId) return
        lastHyperScanMs = android.os.SystemClock.elapsedRealtime()
        val summary = result.error ?: if (result.deadOrphans.isEmpty()) {
            appString(R.string.hyper_scan_clean, result.totalActiveLocks)
        } else {
            appString(R.string.hyper_scan_stale, result.deadOrphans.size, result.totalActiveLocks)
        }
        _state.update { cur ->
            cur.copy(
                samsung = cur.samsung.copy(
                    hyperScanning = false,
                    hyperOrphans = result.deadOrphans,
                    hyperTotalActive = result.totalActiveLocks,
                    hyperBinderCode = result.binderCode,
                    hyperLastSummary = summary,
                ),
                recentLog = if (showScanningIndicator || result.deadOrphans.isNotEmpty()) {
                    (cur.recentLog + summary).takeLast(12)
                } else cur.recentLog,
            )
        }
    }

    fun releaseHyperOrphans() {
        val orphans = _state.value.samsung.hyperOrphans
        viewModelScope.launch {
            _state.update { it.copy(samsung = it.samsung.copy(hyperReleasing = true)) }
            val bootId = _state.value.bootId
            val (msg, rescan) = withContext(Dispatchers.IO) {
                val (_, message) = SamsungHyperOrphanCleaner.releaseOrphans(runner, orphans, bootId)
                message to SamsungHyperOrphanCleaner.scan(runner, bootId)
            }
            _state.update { cur ->
                cur.copy(
                    samsung = cur.samsung.copy(
                        hyperReleasing = false,
                        hyperOrphans = rescan.deadOrphans,
                        hyperTotalActive = rescan.totalActiveLocks,
                        hyperLastSummary = msg,
                    ),
                    recentLog = (cur.recentLog + msg).takeLast(12),
                )
            }
        }
    }

    fun restoreStockDefaults(resetSamsungSettings: Boolean) {
        supersedePending()
        _thermalLoss.value = null
        runControlAction(
            controlKey = "restore-defaults",
            optimistic = { cur -> cur.copy(clusterTargets = emptyMap(), gpuTarget = null) },
        ) { confirmed ->
            val module = confirmed.module
            val thermalResult = thermalBypassMutex.withLock {
                // A notification can pause bypass while the app shows stock, so cancel the root timer too.
                val live = thermalBypass.readStatus(module.active, module.ctlPath)
                    ?: return@withLock ActionResult.error(appString(R.string.bypass_before_restore))
                if (live.active || live.pauseToken != null || live.staleStateDetected || live.disabledZoneNames.isNotEmpty()) {
                    val (result, restored) = thermalBypass.restore(module.active, module.ctlPath)
                    confirmedState = confirmedState?.copy(thermalBypass = restored)
                    _state.update { it.copy(thermalBypass = restored) }
                    if (!result.ok) return@withLock result
                }
                thermalWatch.manualOff()
                null
            }
            if (thermalResult != null) return@runControlAction thermalResult
            backend.restoreStockDefaults(confirmed, resetSamsungSettings)
        }
    }

    fun exportModuleZip() {
        viewModelScope.launch {
            _state.update { it.copy(moduleExportStatus = appString(R.string.module_exporting)) }
            val result = ModuleInstaller.exportToDownloads(getApplication(), runner)
            AppLog.write(getApplication(), if (result.ok) appString(R.string.log_module_export) else appString(R.string.log_module_export_error))
            _state.update { cur ->
                cur.copy(
                    moduleExportStatus = result.message,
                    recentLog = (cur.recentLog + result.message).takeLast(12),
                )
            }
        }
    }

    fun installModuleViaRootManager() = runModuleAction(appString(R.string.module_staging)) {
        val (ok, message) = ModuleInstaller.installWithRootManager(getApplication(), runner)
        ActionResult(ok, message)
    }

    fun activateModule() = runModuleAction(appString(R.string.module_activating)) {
        thermalBypassMutex.withLock {
            ModuleInstaller.activate(getApplication(), runner, backend)
        }
    }

    private fun runModuleAction(progress: String, operation: suspend () -> ActionResult) {
        val key = "module-install"
        if (key in _state.value.busyControls) return
        _state.update { it.copy(moduleExportStatus = progress, busyControls = it.busyControls + key) }
        viewModelScope.launch {
            val result = try {
                withControllerWrite { operation() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ActionResult.error(failure.message ?: appString(R.string.module_action_failed))
            }
            AppLog.write(getApplication(), result.message)
            _state.update { cur ->
                cur.copy(
                    moduleExportStatus = result.message,
                    busyControls = cur.busyControls - key,
                    recentLog = (cur.recentLog + result.message).takeLast(12),
                )
            }
            refresh()
        }
    }

    fun restartDevice() {
        viewModelScope.launch {
            AppLog.write(getApplication(), appString(R.string.log_reboot)).join()
            val res = runner.run("svc power reboot || reboot")
            if (!res.isSuccess) {
                AppLog.write(getApplication(), appString(R.string.log_reboot_failed))
                _state.update { it.copy(moduleExportStatus = appString(R.string.reboot_error, res.stderr.ifBlank { appString(R.string.command_exit, res.exitCode) })) }
            }
        }
    }

    fun dismissGlobalBanner() {
        globalBannerDismissJob?.cancel()
        globalBannerDismissJob = null
        _state.update { it.copy(globalBanner = null) }
    }

    fun dismissFeedback(controlKey: String) {
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            val removed = cur.feedback[controlKey]
            cur.copy(
                feedback = cur.feedback - controlKey,
                globalBanner = if (removed != null && cur.globalBanner == removed) null else cur.globalBanner,
            )
        }
    }

    private fun logControlResult(key: String, result: ActionResult, started: Long? = null, dispatched: Long? = null) {
        val label = key.replace('-', ' ').replace('_', ' ')
        val outcome = when {
            result.requiresModule -> appString(R.string.log_needs_module)
            result.ok -> appString(R.string.value_applied)
            else -> appString(R.string.value_failed)
        }
        val message = if (started != null && dispatched != null) {
            appString(R.string.log_control_timing, label, outcome, SystemClock.elapsedRealtime() - started, dispatched - started)
        } else appString(R.string.log_control_result, label, outcome)
        val reason = if (result.ok || result.requiresModule) "" else " ${result.message}"
        AppLog.write(getApplication(), message + reason)
    }

    private fun scheduleFeedbackAutoDismiss(controlKey: String, feedback: ControlFeedback) {
        if (feedback.requiresModule) return
        // A slider can finish after leaving this tab. Keep its failure until dismissed or retried.
        if (feedback.isError && (controlKey == "gpu" || controlKey == "priority-recovery" ||
                PriorityResource.entries.any { it.controlKey == controlKey })) return
        feedbackDismissJobs.remove(controlKey)?.cancel()
        feedbackDismissJobs[controlKey] = viewModelScope.launch {
            delay(6_000L)
            _state.update { cur ->
                if (cur.feedback[controlKey] == feedback) {
                    cur.copy(
                        feedback = cur.feedback - controlKey,
                        globalBanner = if (cur.globalBanner == feedback) null else cur.globalBanner,
                    )
                } else cur
            }
        }
    }

    private fun scheduleGlobalBannerAutoDismiss(feedback: ControlFeedback) {
        if (feedback.requiresModule) return
        globalBannerDismissJob?.cancel()
        globalBannerDismissJob = viewModelScope.launch {
            delay(6_000L)
            _state.update { cur ->
                if (cur.globalBanner == feedback) cur.copy(globalBanner = null) else cur
            }
        }
    }

    private fun runControlAction(
        controlKey: String,
        ticket: PendingChanges.Ticket? = null,
        useControllerMutex: Boolean = true,
        /** Queue the final read behind writes even when [block] runs outside the queue. */
        serializeReadback: Boolean = useControllerMutex,
        reconcileFullState: Boolean = true,
        optimistic: (ExynosPerfUiState) -> ExynosPerfUiState = { it },
        block: suspend (ExynosPerfUiState) -> ActionResult,
    ) {
        val started = SystemClock.elapsedRealtime()
        if (controlKey != "preset" && _state.value.presetRun != null) presetOwnerEdits += controlKey
        val gen = nextControlGen(controlKey)
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            optimistic(cur).copy(
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }
        viewModelScope.launch {
            if (ticket != null) {
                ticket.saved.await()
                if (confirmedState?.display?.capHash == null) displayJob?.join()
            }
            suspend fun execute() {
                if (controlGen[controlKey] != gen) return
                val needDisplay = controlKey in setOf("display", "display-power", "restore-defaults", "preset")
                val dispatched = SystemClock.elapsedRealtime()
                if (needDisplay) displayEpoch++
                var result = block(confirmedState ?: _state.value)
                if (useControllerMutex && result.retryableConflict && controlGen[controlKey] == gen) {
                    val fresh = readControllerState(needDisplay)
                    applySnapshot(fresh)
                    if (controlGen[controlKey] != gen) return
                    result = block(confirmedState ?: _state.value)
                }
                val readback = result.displayReadback
                if (readback != null) {
                    mergeDisplay(readback, result.revision, controlKey.takeIf { controlGen[it] == gen })
                }
                if (controlGen[controlKey] != gen) return
                if (ticket != null) pending.finish(ticket.change)
                logControlResult(controlKey, result, started, dispatched)
                val fb = if (!result.ok || result.requiresModule || result.showNotice) {
                    ControlFeedback(result.message, isError = !result.ok, requiresModule = result.requiresModule)
                } else null
                if (readback == null && (reconcileFullState || !result.ok)) {
                    val snap = if (!useControllerMutex && serializeReadback) {
                        withControllerWrite { readControllerState(needDisplay) }
                    } else readControllerState(needDisplay)
                    if (controlGen[controlKey] != gen) {
                        applySnapshot(snap)
                        return
                    }
                    applySnapshot(
                        snap = snap,
                        releaseBusyKeys = setOf(controlKey),
                        controlFeedback = controlKey to fb,
                        logEntry = "[$controlKey] ${result.message}",
                        clearErrorBannerOnSuccess = result.ok,
                    )
                } else {
                    _state.update { cur ->
                        if (controlGen[controlKey] != gen) cur else {
                            val nextFeedback = if (fb != null) cur.feedback + (controlKey to fb) else cur.feedback - controlKey
                            cur.copy(
                                busyControls = cur.busyControls - controlKey,
                                feedback = nextFeedback,
                                globalBanner = when {
                                    result.requiresModule -> fb
                                    cur.globalBanner?.isError == true && result.ok -> null
                                    else -> cur.globalBanner
                                },
                                recentLog = (cur.recentLog + "[$controlKey] ${result.message}").takeLast(12),
                            )
                        }
                    }
                }
                if (fb != null) {
                    scheduleFeedbackAutoDismiss(controlKey, fb)
                    if (!result.ok) scheduleGlobalBannerAutoDismiss(fb)
                }
            }
            try {
                if (useControllerMutex) withControllerWrite { execute() } else execute()
            } finally {
                if (controlKey == "priority-recovery") {
                    _state.update { cur ->
                        if (controlKey in cur.busyControls && controlGen[controlKey] == gen) cur
                        else cur.copy(priorityRecoveryStage = null)
                    }
                }
            }
        }
    }

    fun refreshGos(force: Boolean = false) {
        val current = _state.value
        if (!current.isRootReady || !current.samsung.isSamsung) return
        if (!force && (current.gos.loadedOnce || current.gos.loading)) return
        if (gosJob?.isActive == true && !force) return
        if (current.busyControls.any { it.startsWith("gos") } && !force) return
        gosJob?.cancel()
        gosJob = viewModelScope.launch {
            gosMutex.withLock {
                _state.update { it.copy(gos = it.gos.copy(loading = true, error = null)) }
                try {
                    val next = withContext(Dispatchers.IO) { gosBridge.readState() }
                    _state.update { cur -> cur.copy(gos = mergeGosRead(cur.gos, next)) }
                } finally {
                    _state.update { cur ->
                        if (cur.gos.loading) cur.copy(gos = cur.gos.copy(loading = false)) else cur
                    }
                }
            }
        }
    }

    private fun updateSavedGosPrefs(transform: (GosSavedPrefs) -> GosSavedPrefs): GosSavedPrefs {
        val updated = transform(_state.value.gos.savedPrefs)
        GosSavedPrefsStore.save(getApplication(), updated)
        _state.update { cur -> cur.copy(gos = cur.gos.copy(savedPrefs = updated)) }
        return updated
    }

    private fun runGosMutation(
        controlKey: String = "gos",
        onSuccessSave: ((GosSavedPrefs) -> GosSavedPrefs)? = null,
        block: suspend () -> ActionResult,
    ) {
        val current = _state.value
        if (!current.isRootReady || !current.samsung.isSamsung) return
        feedbackDismissJobs.remove(controlKey)?.cancel()
        _state.update { cur ->
            cur.copy(
                busyControls = cur.busyControls + controlKey,
                feedback = cur.feedback - controlKey,
            )
        }
        viewModelScope.launch {
            try {
                gosMutex.withLock {
                    val res = withContext(Dispatchers.IO) { block() }
                    if (res.ok && onSuccessSave != null) {
                        val updated = updateSavedGosPrefs(onSuccessSave)
                        if (updated.applyOnBoot) {
                            withContext(Dispatchers.IO) { gosBridge.syncBootReplayFile(updated) }
                        }
                    }
                    val fresh = withContext(Dispatchers.IO) { gosBridge.readState() }
                    val successText = res.message.trim().takeIf { it.isNotEmpty() && !it.startsWith("{") }
                        ?: appString(R.string.gos_updated)
                    val fb = if (!res.ok) {
                        ControlFeedback(res.message, isError = true)
                    } else {
                        ControlFeedback(successText, isError = false)
                    }
                    _state.update { cur ->
                        cur.copy(
                            gos = mergeGosRead(cur.gos, fresh),
                            busyControls = cur.busyControls - controlKey,
                            feedback = cur.feedback + (controlKey to fb),
                            recentLog = (cur.recentLog + "[$controlKey] ${if (res.ok) successText else res.message}").takeLast(12),
                        )
                    }
                    scheduleFeedbackAutoDismiss(controlKey, fb)
                }
            } finally {
                _state.update { cur ->
                    if (controlKey in cur.busyControls) cur.copy(busyControls = cur.busyControls - controlKey) else cur
                }
            }
        }
    }

    fun applyGosGlobalMode(mode: GosSiopMode) = runGosMutation(
        controlKey = "gos-mode",
        onSuccessSave = { it.copy(siopMode = mode) },
    ) {
        gosBridge.setGlobalSiopMode(mode)
    }

    fun applyGosAllowMoreHeat(enabled: Boolean) = runGosMutation(
        controlKey = "gos-heat",
        onSuccessSave = { it.copy(allowMoreHeat = enabled) },
    ) {
        gosBridge.setAllowMoreHeat(enabled)
    }

    fun applyGosAutoTempControl(mode: GosAutoTempMode) = runGosMutation(
        controlKey = "gos-autotemp",
        onSuccessSave = { it.copy(autoTempControl = mode) },
    ) {
        gosBridge.setAutoTempControl(mode)
    }

    fun applyGosGameResolution(packageName: String, dssPercent: Float?) = runGosMutation("gos-game:$packageName") {
        gosBridge.setGameResolution(packageName, dssPercent)
    }

    fun applyGosGameFpsCap(packageName: String, fps: Float?) = runGosMutation("gos-game:$packageName") {
        gosBridge.setGameFpsCap(packageName, fps)
    }

    fun applyGosGameMode(packageName: String, mode: GosSiopMode?) = runGosMutation("gos-game:$packageName") {
        gosBridge.setGameSiopMode(packageName, mode)
    }

    fun applyGosGameFrameBooster(packageName: String, enabled: Boolean) = runGosMutation("gos-game:$packageName") {
        gosBridge.setGameFrameBooster(packageName, enabled)
    }

    fun applyGosPowerPreset(withFrameBooster: Boolean) = runGosMutation(
        controlKey = "gos-preset",
        onSuccessSave = { it.withPowerPreset(withFrameBooster) },
    ) {
        gosBridge.applyPowerPreset(withFrameBooster)
    }

    fun toggleGosFeatureFlag(flag: GosFeatureFlag) = runGosMutation(
        controlKey = "gos-flag:${flag.name}",
        onSuccessSave = { it.withToggledFlag(flag) },
    ) {
        gosBridge.toggleGlobalFeatureFlag(flag)
    }

    fun reapplySavedGosPrefs() {
        val saved = _state.value.gos.savedPrefs
        if (!saved.hasAny) return
        runGosMutation("gos-reapply-saved") {
            gosBridge.applySavedPrefs(saved)
        }
    }

    fun setGosApplyOnBoot(enabled: Boolean) {
        val updated = updateSavedGosPrefs { it.copy(applyOnBoot = enabled) }
        runGosMutation("gos-boot-replay") {
            gosBridge.syncBootReplayFile(updated)
        }
    }

    fun clearSavedGosPrefs() {
        GosSavedPrefsStore.clear(getApplication())
        val cleared = GosSavedPrefs()
        _state.update { cur -> cur.copy(gos = cur.gos.copy(savedPrefs = cleared)) }
        runGosMutation("gos-clear-saved") {
            gosBridge.syncBootReplayFile(cleared)
            ActionResult.success(appString(R.string.gos_saved_cleared))
        }
    }

    fun unlockAllDownscaledGosGames() = runGosMutation("gos-unlock-all") {
        val targets = _state.value.gos.games.filter { it.isGosForcedDownscale }
        if (targets.isEmpty()) return@runGosMutation ActionResult.success("No GOS-downscaled games.")
        var failed = 0
        var lastErr = ""
        for (game in targets) {
            val r = gosBridge.setGameResolution(game.packageName, 100f)
            if (!r.ok) {
                failed++
                lastErr = r.message
            }
        }
        if (failed == 0) ActionResult.success("Unlocked 100% native resolution for ${targets.size} game(s).")
        else ActionResult.error("$failed of ${targets.size} failed: $lastErr")
    }
}
