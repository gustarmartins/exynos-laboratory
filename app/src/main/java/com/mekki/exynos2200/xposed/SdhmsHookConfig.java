package com.mekki.exynos2200.xposed;

import android.content.ContentResolver;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;

import de.robv.android.xposed.XposedBridge;

final class SdhmsHookConfig {
    private static final Object LOCK = new Object();
    private static final long PASSIVE_RETRY_MS = 1_000L;
    private static final Snapshot INACTIVE = Snapshot.defaults().disabled();
    private static volatile Snapshot snapshot;
    private static ContentResolver resolver;
    private static ContentObserver activeObserver;
    private static volatile long retryAfter;
    private static volatile SnapshotListener snapshotListener;
    private static volatile boolean coreReady;
    private static volatile boolean modemReady;

    private SdhmsHookConfig() {
    }

    static Snapshot current(ContentResolver candidate) {
        return effective(desired(candidate));
    }

    static Snapshot desired(ContentResolver candidate) {
        ensureObserver(candidate, null);
        return snapshot;
    }

    static void setCoreReady(boolean ready) {
        coreReady = ready;
        if (!ready) {
            modemReady = false;
        }
    }

    static void setModemReady(boolean ready) {
        modemReady = coreReady && ready;
    }

    static boolean isCoreReady() {
        return coreReady;
    }

    static boolean isModemReady() {
        return coreReady && modemReady;
    }

    static void setBaselineReady(boolean ready) {
        setCoreReady(ready);
        setModemReady(ready);
    }

    static Snapshot effective(Snapshot requested) {
        if (requested == null) return INACTIVE;
        if (!coreReady) return requested.disabled();
        return modemReady ? requested : requested.withoutModem();
    }

    static void observe(ContentResolver candidate, SnapshotListener listener) {
        if (listener == null) {
            synchronized (LOCK) {
                snapshotListener = null;
            }
        }
        ensureObserver(candidate, listener);
    }

    private static void ensureObserver(ContentResolver candidate, SnapshotListener listener) {
        if (listener == null && (candidate == null || snapshot != null || SystemClock.uptimeMillis() < retryAfter)) {
            return;
        }
        Snapshot observed;
        SnapshotListener target;
        synchronized (LOCK) {
            boolean newListener = listener != null && listener != snapshotListener;
            if (listener != null) snapshotListener = listener;
            observed = snapshot;
            if (observed == null) {
                if (listener == null && SystemClock.uptimeMillis() < retryAfter) return;
                if (activeObserver == null && (candidate == null || !registerObserverLocked(candidate))) return;
                observed = readSnapshotLocked();
            } else if (!newListener) {
                return;
            }
            target = snapshotListener;
        }
        notifyListener(target, observed);
    }

    private static boolean registerObserverLocked(ContentResolver candidate) {
        Looper main = Looper.getMainLooper();
        if (main == null) {
            retryAfter = SystemClock.uptimeMillis() + PASSIVE_RETRY_MS;
            return false;
        }
        ContentObserver observer = new ContentObserver(new Handler(main)) {
            @Override
            public void onChange(boolean selfChange) {
                reload(this);
            }
        };
        try {
            register(candidate, observer, SdhmsHookContract.KEY_ENABLED);
            register(candidate, observer, SdhmsHookContract.KEY_LAST_DELTA);
            register(candidate, observer, SdhmsHookContract.KEY_RELEASE_BRIGHTNESS);
            register(candidate, observer, SdhmsHookContract.KEY_RELEASE_MODEM);
            register(candidate, observer, SdhmsHookContract.KEY_RELEASE_MULTIWINDOW);
            register(candidate, observer, SdhmsHookContract.KEY_CPU_CAP_RELEASE);
            register(candidate, observer, SdhmsHookContract.KEY_GPU_CAP_RELEASE);
            register(candidate, observer, SdhmsHookContract.KEY_RELEASE_CHARGING);
            resolver = candidate;
            activeObserver = observer;
            return true;
        } catch (Throwable error) {
            retryAfter = SystemClock.uptimeMillis() + PASSIVE_RETRY_MS;
            try {
                candidate.unregisterContentObserver(observer);
            } catch (Throwable cleanupError) {
                XposedBridge.log(cleanupError);
            }
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS settings observer failed");
            XposedBridge.log(error);
            return false;
        }
    }

    private static void register(ContentResolver contentResolver, ContentObserver observer, String key) {
        contentResolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer);
    }

    private static void reload(ContentObserver sender) {
        Snapshot observed;
        SnapshotListener target;
        synchronized (LOCK) {
            if (sender == null || sender != activeObserver) return;
            observed = readSnapshotLocked();
            target = snapshotListener;
        }
        notifyListener(target, observed);
    }

    private static Snapshot readSnapshotLocked() {
        ContentResolver contentResolver = resolver;
        try {
            int savedDelta = SdhmsHookContract.clampDelta(
                    Settings.Global.getInt(contentResolver, SdhmsHookContract.KEY_LAST_DELTA, 0)
            );
            Snapshot updated = new Snapshot(
                    enabled(contentResolver, SdhmsHookContract.KEY_ENABLED, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_RELEASE_BRIGHTNESS, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_RELEASE_MODEM, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_RELEASE_MULTIWINDOW, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_CPU_CAP_RELEASE, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_GPU_CAP_RELEASE, 0),
                    enabled(contentResolver, SdhmsHookContract.KEY_RELEASE_CHARGING, 0),
                    savedDelta
            );
            snapshot = updated;
            retryAfter = 0L;
            return updated;
        } catch (Throwable t) {
            coreReady = false;
            modemReady = false;
            retryAfter = SystemClock.uptimeMillis() + PASSIVE_RETRY_MS;
            snapshot = null;
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS settings reload failed");
            XposedBridge.log(t);
            return null;
        }
    }

    private static boolean enabled(ContentResolver contentResolver, String key, int fallback) {
        return Settings.Global.getInt(contentResolver, key, fallback) == 1;
    }

    private static void notifyListener(SnapshotListener listener, Snapshot updated) {
        if (updated == null || listener == null || listener != snapshotListener || updated != snapshot) return;
        try {
            listener.onChanged(effective(updated));
        } catch (Throwable t) {
            XposedBridge.log(SdhmsHookContract.TAG + ": SDHMS settings listener failed");
            XposedBridge.log(t);
        }
    }

    interface SnapshotListener {
        void onChanged(Snapshot snapshot);
    }

    static final class Snapshot {
        final boolean thermalEnabled;
        final boolean brightnessLimitDisabled;
        final boolean cpThermalMitigationDisabled;
        final boolean ssrmMultiWindowLimitDisabled;
        final boolean cpuCapRelease;
        final boolean gpuCapRelease;
        final boolean chargingLimitDisabled;
        final int savedDelta;

        Snapshot(
                boolean thermalEnabled,
                boolean brightnessLimitDisabled,
                boolean cpThermalMitigationDisabled,
                boolean ssrmMultiWindowLimitDisabled,
                int savedDelta
        ) {
            this(thermalEnabled, brightnessLimitDisabled, cpThermalMitigationDisabled,
                    ssrmMultiWindowLimitDisabled, false, false, false, savedDelta);
        }

        Snapshot(
                boolean thermalEnabled,
                boolean brightnessLimitDisabled,
                boolean cpThermalMitigationDisabled,
                boolean ssrmMultiWindowLimitDisabled,
                boolean cpuCapRelease,
                boolean gpuCapRelease,
                int savedDelta
        ) {
            this(thermalEnabled, brightnessLimitDisabled, cpThermalMitigationDisabled,
                    ssrmMultiWindowLimitDisabled, cpuCapRelease, gpuCapRelease, false, savedDelta);
        }

        Snapshot(
                boolean thermalEnabled,
                boolean brightnessLimitDisabled,
                boolean cpThermalMitigationDisabled,
                boolean ssrmMultiWindowLimitDisabled,
                boolean cpuCapRelease,
                boolean gpuCapRelease,
                boolean chargingLimitDisabled,
                int savedDelta
        ) {
            this.thermalEnabled = thermalEnabled;
            this.brightnessLimitDisabled = brightnessLimitDisabled;
            this.cpThermalMitigationDisabled = cpThermalMitigationDisabled;
            this.ssrmMultiWindowLimitDisabled = ssrmMultiWindowLimitDisabled;
            this.cpuCapRelease = cpuCapRelease;
            this.gpuCapRelease = gpuCapRelease;
            this.chargingLimitDisabled = chargingLimitDisabled;
            this.savedDelta = SdhmsHookContract.clampDelta(savedDelta);
        }

        static Snapshot defaults() {
            return new Snapshot(false, false, false, false, false, false, false, 0);
        }

        Snapshot disabled() {
            return new Snapshot(false, false, false, false, false, false, false, savedDelta);
        }

        Snapshot withoutModem() {
            return new Snapshot(
                    thermalEnabled,
                    brightnessLimitDisabled,
                    false,
                    ssrmMultiWindowLimitDisabled,
                    cpuCapRelease,
                    gpuCapRelease,
                    chargingLimitDisabled,
                    savedDelta
            );
        }

        boolean brightnessChangedSince(Snapshot previous, boolean initialSync) {
            return changed(previous, previous != null && previous.brightnessLimitDisabled,
                    brightnessLimitDisabled, initialSync);
        }

        boolean modemChangedSince(Snapshot previous, boolean initialSync) {
            return changed(previous, previous != null && previous.cpThermalMitigationDisabled,
                    cpThermalMitigationDisabled, initialSync);
        }

        boolean cpuCapActivatedSince(Snapshot previous, boolean initialSync) {
            boolean active = thermalEnabled && cpuCapRelease;
            boolean wasActive = previous != null && previous.thermalEnabled && previous.cpuCapRelease;
            return active && (initialSync || !wasActive);
        }

        boolean gpuCapActivatedSince(Snapshot previous, boolean initialSync) {
            boolean active = thermalEnabled && gpuCapRelease;
            boolean wasActive = previous != null && previous.thermalEnabled && previous.gpuCapRelease;
            return active && (initialSync || !wasActive);
        }

        boolean chargingChangedSince(Snapshot previous, boolean initialSync) {
            return changed(previous, previous != null && previous.chargingLimitDisabled,
                    chargingLimitDisabled, initialSync);
        }

        private boolean changed(Snapshot previous, boolean previousFlag, boolean currentFlag, boolean initialSync) {
            boolean selected = thermalEnabled && currentFlag;
            return (previous != null && (previous.thermalEnabled && previousFlag) != selected)
                    || (initialSync && selected);
        }
    }
}
