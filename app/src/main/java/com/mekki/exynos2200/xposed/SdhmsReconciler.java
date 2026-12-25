package com.mekki.exynos2200.xposed;

/** Tracks core and modem readiness separately, so the other controls do not wait for telephony. */
final class SdhmsReconciler {
    static final int MAX_READINESS_RETRIES = 40;
    static final long RETRY_DELAY_MS = 250L;

    enum CpSyncOutcome {
        READY,
        PENDING_TELEPHONY,
        FAILED_SYNC
    }

    interface Host {
        boolean isControllerReady();

        SdhmsHookConfig.Snapshot readDesired();

        boolean isCpCooldownQualified();

        void setCoreReady(boolean ready);

        void setModemReady(boolean ready);

        boolean syncBrightness(boolean enabled);

        boolean syncModemControl(boolean enabled);

        int readLiveDelta();

        boolean applyStartupDelta(int delta);

        void resetDeltaToZero();

        void releaseCpuSiopCaps();

        void releaseGpuSiopCaps();

        void updateChargingObserver(boolean enabled);

        CpSyncOutcome synchronizeCpGeneration();

        void publishStatus(String coreState, String modemState);

        void scheduleRetry(long delayMs);

        void cancelRetry();

        void onCoreError(Throwable error);
    }

    private final Host host;
    private int coreReadinessAttempts;
    private int cpReadinessAttempts;
    private boolean coreInitialized;
    private boolean modemInitialized;
    private boolean startupDeltaReplayed;
    private SdhmsHookConfig.Snapshot lastCoreDesired;
    private SdhmsHookConfig.Snapshot lastModemDesired;

    SdhmsReconciler(Host host) {
        this.host = host;
    }

    void resetAll() {
        host.cancelRetry();
        coreReadinessAttempts = 0;
        cpReadinessAttempts = 0;
        coreInitialized = false;
        modemInitialized = false;
        startupDeltaReplayed = false;
        lastCoreDesired = null;
        lastModemDesired = null;
        host.setCoreReady(false);
        host.setModemReady(false);
    }

    void invalidateModem() {
        cpReadinessAttempts = 0;
        modemInitialized = false;
        lastModemDesired = null;
        host.setModemReady(false);
    }

    void reconcile() {
        if (!host.isControllerReady()) {
            host.setCoreReady(false);
            host.setModemReady(false);
            if (++coreReadinessAttempts <= MAX_READINESS_RETRIES) {
                host.publishStatus("pending:controller-init", "pending:core");
                host.scheduleRetry(RETRY_DELAY_MS);
            } else {
                host.publishStatus("unavailable:controller-init", "unavailable:core");
            }
            return;
        }
        coreReadinessAttempts = 0;

        SdhmsHookConfig.Snapshot desired = host.readDesired();
        if (desired == null) {
            host.setCoreReady(false);
            host.setModemReady(false);
            host.publishStatus("pending:settings", "pending:core");
            return;
        }

        host.setCoreReady(true);
        try {
            boolean coreInitialSync = !coreInitialized;
            if (desired.brightnessChangedSince(lastCoreDesired, coreInitialSync)) {
                boolean brightness = desired.thermalEnabled && desired.brightnessLimitDisabled;
                if (!host.syncBrightness(brightness)) {
                    host.setCoreReady(false);
                    host.setModemReady(false);
                    host.publishStatus("pending:hidden-controls", "pending:core");
                    return;
                }
            }

            if (desired.thermalEnabled) {
                if (!startupDeltaReplayed) {
                    startupDeltaReplayed = true;
                    if (desired.savedDelta != 0 && host.readLiveDelta() != desired.savedDelta) {
                        host.applyStartupDelta(desired.savedDelta);
                    }
                }
            } else {
                boolean wasEnabled = lastCoreDesired != null && lastCoreDesired.thermalEnabled;
                startupDeltaReplayed = false;
                if (wasEnabled && host.readLiveDelta() != 0) {
                    host.resetDeltaToZero();
                }
            }

            if (desired.cpuCapActivatedSince(lastCoreDesired, coreInitialSync)) {
                host.releaseCpuSiopCaps();
            }
            if (desired.gpuCapActivatedSince(lastCoreDesired, coreInitialSync)) {
                host.releaseGpuSiopCaps();
            }
            if (desired.chargingChangedSince(lastCoreDesired, coreInitialSync)) {
                host.updateChargingObserver(desired.thermalEnabled && desired.chargingLimitDisabled);
            }

            coreInitialized = true;
            lastCoreDesired = desired;
        } catch (Throwable error) {
            host.setCoreReady(false);
            host.setModemReady(false);
            host.publishStatus("pending:apply-error", "pending:core");
            host.onCoreError(error);
            return;
        }

        reconcileModem(desired);
    }

    private void reconcileModem(SdhmsHookConfig.Snapshot desired) {
        if (!host.isCpCooldownQualified()) {
            boolean modemInitialSync = !modemInitialized;
            if (desired.modemChangedSince(lastModemDesired, modemInitialSync)) {
                boolean modem = desired.thermalEnabled && desired.cpThermalMitigationDisabled;
                if (!host.syncModemControl(modem)) {
                    host.setModemReady(false);
                    host.publishStatus("observing", "pending:cp-control");
                    return;
                }
            }
            modemInitialized = true;
            lastModemDesired = desired;
            host.setModemReady(true);
            host.publishStatus("observing", "ready");
            return;
        }

        CpSyncOutcome outcome = host.synchronizeCpGeneration();
        if (outcome == CpSyncOutcome.PENDING_TELEPHONY) {
            host.setModemReady(false);
            if (++cpReadinessAttempts <= MAX_READINESS_RETRIES) {
                host.publishStatus("observing", "pending:cp-telephony");
                host.scheduleRetry(RETRY_DELAY_MS);
            } else {
                host.publishStatus("observing", "unavailable:cp-telephony");
            }
            return;
        }
        if (outcome == CpSyncOutcome.FAILED_SYNC) {
            host.setModemReady(false);
            host.publishStatus("observing", "unavailable:cp-sync");
            return;
        }

        cpReadinessAttempts = 0;
        host.setModemReady(true);
        boolean modemInitialSync = !modemInitialized;
        if (desired.modemChangedSince(lastModemDesired, modemInitialSync)) {
            boolean modem = desired.thermalEnabled && desired.cpThermalMitigationDisabled;
            if (!host.syncModemControl(modem)) {
                host.setModemReady(false);
                host.publishStatus("observing", "pending:cp-control");
                return;
            }
        }
        modemInitialized = true;
        lastModemDesired = desired;
        host.publishStatus("observing", "ready");
    }
}
