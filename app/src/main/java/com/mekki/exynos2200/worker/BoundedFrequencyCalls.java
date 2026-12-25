package com.mekki.exynos2200.worker;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class BoundedFrequencyCalls implements AutoCloseable {
    private static final int MAX_ORPHAN_READS = 3;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "exynos-frequency-call");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService readExecutor = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "exynos-frequency-read");
        thread.setDaemon(true);
        return thread;
    });
    private Future<?> inFlight;
    private final java.util.List<FutureTask<?>> orphanReads = new java.util.ArrayList<>();
    private boolean closed;

    synchronized void requireOpen() {
        if (closed) throw new IllegalStateException("Frequency transport retired");
    }

    boolean terminated() { return executor.isTerminated() && readExecutor.isTerminated(); }

    private void reapOrphans() {
        orphanReads.removeIf(FutureTask::isDone);
    }

    private void requireIdle() {
        requireOpen();
        reapOrphans();
        if (orphanReads.size() >= MAX_ORPHAN_READS) {
            close();
            throw new IllegalStateException("Too many timed-out HyPer reads in flight; retiring transport");
        }
        if (inFlight != null)
            throw new IllegalStateException("Frequency call already in progress");
    }

    synchronized void submitRead(FutureTask<?> task) {
        requireIdle();
        readExecutor.execute(task);
    }

    synchronized void detachTimedOutRead(FutureTask<?> task) {
        if (task == null) return;
        task.cancel(true);
        reapOrphans();
        if (!task.isDone()) {
            orphanReads.add(task);
            if (orphanReads.size() >= MAX_ORPHAN_READS) close();
        }
    }

    <T> T call(String operation, long timeoutMs, Callable<T> action) throws Exception {
        Objects.requireNonNull(action);
        if (timeoutMs <= 0) throw new IllegalArgumentException("Positive call deadline required");
        Future<T> pending;
        synchronized (this) {
            requireIdle();
            pending = executor.submit(action);
            inFlight = pending;
        }
        try {
            T result = pending.get(timeoutMs, TimeUnit.MILLISECONDS);
            synchronized (this) { requireOpen(); }
            return result;
        } catch (TimeoutException timeout) {
            close();
            throw new TimeoutException(operation + " timed out; outcome unconfirmed");
        } catch (InterruptedException interrupted) {
            close();
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (CancellationException cancelled) {
            close();
            throw new IllegalStateException(operation + " cancelled; outcome unconfirmed", cancelled);
        } catch (ExecutionException failed) {
            close();
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException(operation + " failed", cause);
        } finally {
            synchronized (this) { if (inFlight == pending) inFlight = null; }
        }
    }

    byte[] readCommand(String operation, long timeoutMs, int limit, Process child) throws Exception {
        InputStream output = child.getInputStream();
        try {
            return call(operation, timeoutMs, () -> {
                byte[] bytes = FrequencyProcReads.bounded(output, limit);
                int exit = child.waitFor();
                if (exit != 0) throw new IOException(operation + " exited with status " + exit + ": " +
                        OwnedFrequencyPriorityLease.boundedDiagnostic(new String(bytes, StandardCharsets.UTF_8)));
                return bytes;
            });
        } finally {
            child.destroyForcibly();
            output.close();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (inFlight != null) inFlight.cancel(true);
        for (FutureTask<?> orphan : orphanReads) orphan.cancel(true);
        orphanReads.clear();
        for (Runnable queued : executor.shutdownNow())
            if (queued instanceof Future<?>) ((Future<?>) queued).cancel(false);
        for (Runnable queued : readExecutor.shutdownNow())
            if (queued instanceof Future<?>) ((Future<?>) queued).cancel(false);
    }
}
