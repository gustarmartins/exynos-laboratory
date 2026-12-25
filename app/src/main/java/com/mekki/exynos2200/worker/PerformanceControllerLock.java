package com.mekki.exynos2200.worker;

import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class PerformanceControllerLock implements java.io.Closeable {
    private static final Path CANONICAL_HELPER = Paths.get("/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perf-fsync");
    private static final Path LEGACY_HELPER = Paths.get("/data/adb/modules/exynos2200_perf/system/bin/exynos2200-perf-fsync");
    private static final Map<Path, PerformanceControllerLock> claims = new HashMap<>();
    private final Path root, helper;
    private final String pid, token = UUID.randomUUID().toString();
    private java.lang.Process child;
    private boolean held, closed;

    private PerformanceControllerLock(Path root, Path helper, String pid) {
        this.root = root; this.helper = helper; this.pid = pid;
    }

    static Path defaultHelper() {
        return Files.isExecutable(CANONICAL_HELPER) ? CANONICAL_HELPER : LEGACY_HELPER;
    }

    static PerformanceControllerLock acquire(Path root) throws Exception {
        return acquire(root, defaultHelper(), Integer.toString(Process.myPid()));
    }

    static synchronized PerformanceControllerLock acquire(Path root, Path helper, String pid) throws Exception {
        PerformanceControllerLock prior = claims.get(root);
        if (prior != null) {
            if (prior.held || prior.child != null && prior.child.isAlive()) return null;
            if (prior.command("abandon") == null) return null;
            claims.remove(root);
        }
        PerformanceControllerLock claim = new PerformanceControllerLock(root, helper, pid);
        claims.put(root, claim);
        String acknowledgement = claim.command("acquire");
        if (acknowledgement == null) { claims.remove(root); return null; }
        if (!claim.token.equals(acknowledgement)) throw new IOException("Invalid controller lock acknowledgement");
        claim.held = true;
        return claim;
    }

    private String command(String operation) throws Exception {
        child = new ProcessBuilder(helper.toString(), "--controller-lock", operation, root.toString(), pid, token)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            if (!child.waitFor(3, TimeUnit.SECONDS)) throw new IOException("Controller lock deadline");
            if (child.exitValue() == 75) return null;
            if (child.exitValue() != 0) throw new IOException("Controller lock " + operation + " failed");
            try (InputStream input = child.getInputStream(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] bytes = new byte[128]; int count;
                while ((count = input.read(bytes)) != -1) {
                    if (output.size() + count > 128) throw new IOException("Controller lock acknowledgement bound");
                    output.write(bytes, 0, count);
                }
                return new String(output.toByteArray(), StandardCharsets.US_ASCII).trim();
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
            child.getInputStream().close(); child.getOutputStream().close(); child.getErrorStream().close();
        }
    }

    @Override public void close() throws IOException {
        synchronized (PerformanceControllerLock.class) {
            if (closed) return;
            held = false;
            try {
                if (command("release") == null) throw new IOException("Controller lock release is busy");
                claims.remove(root); closed = true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Controller lock release interrupted", interrupted);
            } catch (Exception failed) { throw new IOException("Controller lock release failed", failed); }
        }
    }
}
