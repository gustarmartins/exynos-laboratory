package com.mekki.exynos2200.worker;

import java.io.Closeable;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

final class FrequencyFrameworkLifecycle implements Closeable {
    interface Port {
        AutoCloseable subscribe(Runnable died) throws Exception;
        void requestRecovery() throws Exception;
        default boolean recoveryRunning() { return false; }
    }

    private enum State { LISTENING, PENDING, DISPATCHED, EXITING, CLOSED }

    private final Port port;
    private final Runnable wake;
    private final AutoCloseable subscription;
    private final AtomicReference<State> state = new AtomicReference<>(State.LISTENING);

    FrequencyFrameworkLifecycle(Port port, Runnable wake) throws Exception {
        this.port = Objects.requireNonNull(port);
        this.wake = Objects.requireNonNull(wake);
        subscription = Objects.requireNonNull(port.subscribe(this::serviceEnded));
    }

    static boolean missingHyPer(int servicePid, String stage, String type, String message) {
        if (servicePid <= 0 || stage == null || type == null || message == null) return false;
        if ("identity".equals(stage)) {
            if ("NoSuchFileException".equals(type)) {
                return ("/proc/" + servicePid + "/stat").equals(message) ||
                        ("/proc/" + servicePid + "/cmdline").equals(message);
            }
            if ("IllegalStateException".equals(type)) {
                return "HyPer process changed".equals(message) ||
                        "process incarnation changed".equals(message) ||
                        "frequency backend generation changed".equals(message);
            }
        }
        return "IllegalStateException".equals(type) &&
                ("HyPer dump service died".equals(message) ||
                 "HyPer dump service unavailable".equals(message));
    }

    static boolean recoverableLaneFailure(OwnedFrequencyPriorityLease.Result result) {
        if (result == null) return false;
        if (result.status == OwnedFrequencyPriorityLease.Status.SESSION_CHANGED) return true;
        if (result.status != OwnedFrequencyPriorityLease.Status.UNCERTAIN) return false;
        if ("identity".equals(result.failureStage) &&
                "CFM service connection ended".equals(result.failureMessage)) return true;
        if ("validate-adoption".equals(result.failureStage) &&
                "adoption-unverified".equals(result.failureType)) return true;
        return ("observe-before-acquire".equals(result.failureStage) ||
                "observe-after-acquire".equals(result.failureStage) ||
                "backend-open".equals(result.failureStage)) &&
                result.failureType != null &&
                (result.failureType.contains("DeadlineExceededException") ||
                 result.failureType.contains("BusySnapshotException") ||
                 (result.failureMessage != null &&
                  (result.failureMessage.contains("CFM service") ||
                   result.failureMessage.contains("HyPer"))));
    }

    void serviceEnded() {
        if (state.compareAndSet(State.LISTENING, State.PENDING)) wake.run();
    }

    synchronized void step() throws Exception {
        if (state.compareAndSet(State.PENDING, State.DISPATCHED)) port.requestRecovery();
    }

    synchronized boolean keepingAlive() {
        State current = state.get();
        return current == State.PENDING || current == State.DISPATCHED && port.recoveryRunning();
    }

    synchronized boolean tryBeginIdleExit() {
        State current = state.get();
        if (current != State.LISTENING && current != State.DISPATCHED) return false;
        if (current == State.DISPATCHED && port.recoveryRunning()) return false;
        return state.compareAndSet(current, State.EXITING);
    }

    @Override public synchronized void close() throws IOException {
        if (state.getAndSet(State.CLOSED) == State.CLOSED) return;
        try { subscription.close(); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Framework subscription close interrupted", interrupted);
        } catch (Exception failure) { throw new IOException("Framework subscription close failed", failure); }
    }
}
