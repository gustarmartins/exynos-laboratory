package com.mekki.exynos2200.worker;

import android.os.SystemClock;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

final class BatteryClockController implements AutoCloseable {
    private final BatteryClockRuntime runtime;
    private final Path error;
    private final Runnable wake;
    private final AtomicBoolean signalled = new AtomicBoolean(true), forced = new AtomicBoolean(true);
    private volatile boolean running, closed, keepAlive;
    private final BatteryClockLockWait lockWait = new BatteryClockLockWait();
    private Thread effect;
    private BatteryClockSignals signals;
    private final BatterySaverStateReader saverReader = new BatterySaverStateReader();
    private String lastSample;
    private volatile String failedRule;

    BatteryClockController(Path root, Path controller, Path workerRoot, String boot, Runnable wake) throws Exception {
        runtime = new BatteryClockRuntime(root, controller, boot);
        error = workerRoot.resolve("battery-error.v1"); this.wake = wake;
    }
    void signal(boolean configurationOrManual) {
        if (closed) return;
        if (configurationOrManual) forced.set(true);
        signalled.set(true); wake.run();
    }
    OwnedFrequencyPriorityLease.Desired effective(ManagedFrequencyPriorityIntent intent,
            OwnedFrequencyPriorityLease.Desired selected) throws Exception { return runtime.effective(intent, selected); }
    boolean keepingAlive() { return keepAlive || running || lockWait.pending(); }
    boolean keepingAliveUnderControllerLock() throws Exception {
        BatteryClockRule rule = runtime.configuration().rule;
        return running || lockWait.pending() || rule.enabled && !rule.id.equals(failedRule);
    }
    void controllerReleased() {
        if (!closed && lockWait.released()) wake.run();
    }
    long nextDelayMs() { return lockWait.remaining(SystemClock.elapsedRealtime()); }
    private void failed(Exception error) {
        try { BatteryClockRuntime.atomic(this.error, "schema=1\nissue=" +
                OwnedFrequencyPriorityLease.boundedDiagnostic(error.getClass().getSimpleName() + ": " + error.getMessage()) + "\n"); }
        catch (Exception unavailable) { System.err.println("Battery clock status unavailable"); }
    }
    void step() {
        if (closed || running) return;
        long delay = nextDelayMs();
        if (!signalled.getAndSet(false) && delay != 0) return;
        boolean explicit = forced.getAndSet(false);
        if (!explicit && delay > 0 && delay != Long.MAX_VALUE) return;
        boolean force = explicit || delay == 0;
        running = true;
        long releases = lockWait.begin(explicit);
        effect = new Thread(() -> {
            try { reconcile(force, releases); }
            catch (Exception failure) { failed(failure); }
            finally { running = false; wake.run(); }
        }, "exynos-battery-effects");
        effect.setDaemon(true); effect.start();
    }
    private void reconcile(boolean force, long releases) throws Exception {
        BatteryClockRule.Sample sample;
        String ruleId = null;
        try {
            BatteryClockRule rule = runtime.configuration().rule;
            ruleId = rule.id;
            boolean enabled = rule.enabled;
            if (enabled && rule.id.equals(failedRule)) return;
            if (signals != null && (!enabled || signals.followsSystemSaver() != rule.followSystemSaver)) {
                signals.close(); signals = null;
            }
            if (signals != null && !signals.healthy()) throw new IllegalStateException("Battery event source ended");
            if (enabled && signals == null) signals = new BatteryClockSignals(rule.followSystemSaver, saverReader, () -> signal(false));
            keepAlive = enabled;
            if (!enabled && runtime.load() == null) return;
            sample = signals == null ? null : signals.sample();
        } catch (Exception unavailable) {
            failed(unavailable); failedRule = ruleId; keepAlive = false;
            if (signals != null) { signals.close(); signals = null; }
            return;
        }
        String fingerprint = sample == null ? "disabled" : sample.percent + ":" + sample.charging + ":" + sample.systemSaver;
        if (!force && Objects.equals(fingerprint, lastSample)) return;
        BatteryClockLease.State result = closed ? null : runtime.update(sample);
        if (result != null) {
            lastSample = fingerprint;
            boolean unknown = runtime.configuration().rule.trigger(sample) == BatteryClockRule.Trigger.UNKNOWN;
            String issue = unknown ? "Battery observation unavailable" : "";
            if (result.withdrawalFailed()) issue = BatteryClockLease.WITHDRAWAL_FAILED;
            BatteryClockRuntime.atomic(error, "schema=1\nissue=" + issue + "\n");
        } else if (!closed) {
            lockWait.denied(releases, SystemClock.elapsedRealtime());
        }
    }
    @Override public void close() {
        closed = true;
        if (effect != null && effect.isAlive()) {
            try { effect.join(8000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        if (signals != null) { signals.close(); signals = null; }
        saverReader.close();
    }
}
