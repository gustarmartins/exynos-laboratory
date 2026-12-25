package com.mekki.exynos2200.worker;

final class BatteryClockLockWait {
    private static final long FIRST_DELAY_MS = 250;
    private static final long MAX_DELAY_MS = 30_000;
    private long deadline = Long.MAX_VALUE;
    private long delay = FIRST_DELAY_MS;
    private long releases;

    synchronized boolean pending() { return deadline != Long.MAX_VALUE; }

    synchronized long remaining(long now) {
        return deadline == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0, deadline - now);
    }

    synchronized long begin(boolean explicit) {
        if (deadline == Long.MAX_VALUE || explicit) delay = FIRST_DELAY_MS;
        deadline = Long.MAX_VALUE;
        return releases;
    }

    synchronized void denied(long releasesBeforeAttempt, long now) {
        deadline = releases == releasesBeforeAttempt ? now + delay : 0;
        delay = Math.min(MAX_DELAY_MS, delay * 2);
    }

    synchronized boolean released() {
        ++releases;
        if (deadline == Long.MAX_VALUE || deadline == 0) return false;
        deadline = 0;
        return true;
    }
}
