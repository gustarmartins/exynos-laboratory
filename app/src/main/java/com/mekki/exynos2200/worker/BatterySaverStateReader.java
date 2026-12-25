package com.mekki.exynos2200.worker;

import android.os.IBinder;
import java.lang.reflect.Method;
import java.util.Objects;

final class BatterySaverStateReader implements AutoCloseable {
    interface Source { boolean enabled() throws Exception; }
    private BoundedFrequencyCalls calls = new BoundedFrequencyCalls();
    private final Source source;
    private final long timeoutMs;
    private boolean closed;

    BatterySaverStateReader() { this(new AndroidSource(), 1500); }
    BatterySaverStateReader(Source source, long timeoutMs) {
        this.source = Objects.requireNonNull(source);
        if (timeoutMs <= 0) throw new IllegalArgumentException("Positive read deadline required");
        this.timeoutMs = timeoutMs;
    }

    private synchronized BoundedFrequencyCalls transport() {
        if (closed) return null;
        try { calls.requireOpen(); }
        catch (IllegalStateException retired) {
            if (!calls.terminated()) return null;
            calls = new BoundedFrequencyCalls();
        }
        return calls;
    }

    Boolean read() {
        BoundedFrequencyCalls current = transport();
        if (current == null) return null;
        try {
            return current.call("Battery Saver state", timeoutMs, () -> {
                try { return source.enabled(); }
                catch (Exception unavailable) { return null; }
            });
        }
        catch (Exception unavailable) { return null; }
    }

    @Override public synchronized void close() { closed = true; calls.close(); }

    private static final class AndroidSource implements Source {
        private IBinder binder;
        private Object service;
        private Method query;

        @Override public boolean enabled() throws Exception {
            try {
                if (binder != null && !binder.isBinderAlive()) {
                    binder = null; service = null; query = null;
                }
                if (service == null) {
                    binder = (IBinder) Class.forName("android.os.ServiceManager")
                            .getMethod("getService", String.class).invoke(null, "power");
                    if (binder == null) throw new IllegalStateException("Power service unavailable");
                    service = Class.forName("android.os.IPowerManager$Stub")
                            .getMethod("asInterface", IBinder.class).invoke(null, binder);
                    query = Class.forName("android.os.IPowerManager").getMethod("isPowerSaveMode");
                }
                if (!binder.isBinderAlive()) throw new IllegalStateException("Power service ended");
                return (Boolean) query.invoke(service);
            } catch (Exception unavailable) {
                binder = null; service = null; query = null;
                throw unavailable;
            }
        }
    }
}
