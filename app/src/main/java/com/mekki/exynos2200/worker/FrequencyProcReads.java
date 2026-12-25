package com.mekki.exynos2200.worker;

import java.util.Arrays;
import java.io.InputStream;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

final class FrequencyProcReads {
    private FrequencyProcReads() {}

    private static final ThreadLocal<byte[]> FIRST = ThreadLocal.withInitial(() -> new byte[512]);

    static byte[] bounded(InputStream input, int limit) throws Exception {
        try (InputStream in = input) {
            require(limit > 0 && limit <= 65536, "invalid read bound");
            byte[] bytes = FIRST.get();
            int length = 0;
            while (true) {
                int room = Math.min(limit, bytes.length) - length;
                if (room == 0) {
                    int next = in.read();
                    if (next == -1) break;
                    require(length < limit, "read bound exceeded");
                    bytes = Arrays.copyOf(bytes, Math.min(limit, length * 2));
                    bytes[length++] = (byte) next;
                } else {
                    int count = in.read(bytes, length, room);
                    if (count == -1) break;
                    length += count;
                }
            }
            return bytes != FIRST.get() && length == bytes.length ? bytes : Arrays.copyOf(bytes, length);
        }
    }

    static long birth(String raw, int process) {
        int first = fieldsStart(raw, process);
        int start = first;
        for (int field = 3; field < 22; field++) {
            while (start < raw.length() && !space(raw.charAt(start))) start++;
            while (start < raw.length() && space(raw.charAt(start))) start++;
            require(start < raw.length(), "process stat incomplete");
        }
        int end = start;
        while (end < raw.length() && !space(raw.charAt(end))) end++;
        require(end > start, "process stat incomplete");
        return Long.parseLong(raw.substring(start, end));
    }

    static boolean exited(String raw, int process, long expectedBirth) {
        long observed = birth(raw, process);
        int start = fieldsStart(raw, process);
        char state = raw.charAt(start);
        boolean single = start + 1 == raw.length() || space(raw.charAt(start + 1));
        return observed != expectedBirth || single && (state == 'Z' || state == 'X');
    }

    private static int fieldsStart(String raw, int process) {
        require(raw != null && raw.startsWith(process + " ("), "process stat identity");
        int end = raw.lastIndexOf(") ");
        require(end >= 0 && end + 2 < raw.length(), "process stat identity");
        return end + 2;
    }

    private static boolean space(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000b';
    }
}
