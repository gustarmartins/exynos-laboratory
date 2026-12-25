package com.mekki.exynos2200.worker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

final class BoundedHyPerDump {
    static final class DeadlineExceededException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        DeadlineExceededException() { this("HyPer dump deadline exceeded"); }
        DeadlineExceededException(String message) { super(message); }
    }
    interface Clock { long elapsedMs(); }
    interface Pipe extends AutoCloseable {
        void dispatch(long deadlineMs) throws Exception;
        int read(byte[] buffer, int waitMs) throws Exception;
        @Override void close() throws IOException;
    }

    private BoundedHyPerDump() {}

    private static void checkClock(long now, long previous, long deadline) {
        require(now >= previous, "dump clock regressed");
        if (now >= deadline) throw new DeadlineExceededException();
    }

    static String read(Pipe pipe, Clock clock, int limit, int timeoutMs) throws Exception {
        try (Pipe owned = pipe) {
            require(limit > 0 && limit <= 1024 * 1024 && timeoutMs > 0 && timeoutMs <= 4000,
                    "invalid dump bounds");
            long previous = clock.elapsedMs();
            require(previous >= 0, "invalid dump clock");
            long deadline = Math.addExact(previous, timeoutMs);
            owned.dispatch(deadline);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[Math.min(8192, limit)];
            while (true) {
                long now = clock.elapsedMs();
                checkClock(now, previous, deadline);
                previous = now;
                int count = owned.read(buffer, (int) (deadline - now));
                now = clock.elapsedMs();
                checkClock(now, previous, deadline);
                previous = now;
                require(count >= -1 && count <= buffer.length, "invalid dump read count");
                if (count == -1) return new String(output.toByteArray(), StandardCharsets.UTF_8);
                require(count <= limit - output.size(), "dump bound exceeded");
                output.write(buffer, 0, count);
            }
        }
    }
}
