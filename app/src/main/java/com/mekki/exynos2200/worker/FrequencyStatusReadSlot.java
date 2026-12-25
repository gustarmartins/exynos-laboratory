package com.mekki.exynos2200.worker;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class FrequencyStatusReadSlot {
    private FutureTask<?> pending;

    synchronized void requireAvailable(String operation) {
        if (pending != null && !pending.isDone())
            throw new BoundedHyPerDump.DeadlineExceededException(operation + ": previous read still in progress");
        pending = null;
    }

    <T> T call(BoundedFrequencyCalls calls, String operation, long timeoutMs, Callable<T> action) throws Exception {
        if (timeoutMs <= 0) throw new IllegalArgumentException("Positive read deadline required");
        long started = System.nanoTime();
        long budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        FutureTask<T> task = new FutureTask<>(() -> {
            if (System.nanoTime() - started >= budget) throw timeout(operation);
            return action.call();
        });
        synchronized (this) {
            requireAvailable(operation);
            calls.submitRead(task);
            pending = task;
        }
        try {
            long remaining = budget - (System.nanoTime() - started);
            T value = task.get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
            if (System.nanoTime() - started >= budget) {
                calls.detachTimedOutRead(task);
                throw timeout(operation);
            }
            calls.requireOpen();
            return value;
        } catch (TimeoutException expired) {
            calls.detachTimedOutRead(task);
            throw timeout(operation);
        } catch (InterruptedException interrupted) {
            calls.detachTimedOutRead(task);
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new IllegalStateException(operation + " failed", cause);
        } finally {
            synchronized (this) {
                if (pending == task) pending = null;
            }
        }
    }

    private static BoundedHyPerDump.DeadlineExceededException timeout(String operation) {
        return new BoundedHyPerDump.DeadlineExceededException(operation + " deadline exceeded");
    }
}
