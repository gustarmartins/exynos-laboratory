package com.mekki.exynos2200.worker;

import java.util.HashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPriorityRetirement {
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public final String boot, worker, operation;
    public final int pid;
    public final long birth, revision;

    private ManagedFrequencyPriorityRetirement(Map<String, String> fields) {
        require(fields.size() == 7 && "1".equals(fields.get("schema")), "retirement schema");
        boot = fields.get("boot"); worker = fields.get("worker_session");
        operation = fields.get("operation");
        require(boot != null && boot.matches(UUID) && worker != null && worker.matches(UUID),
                "retirement generation");
        require(operation != null && operation.matches("[A-Za-z0-9_-]{1,96}"), "retirement operation");
        pid = Math.toIntExact(positive(fields.get("pid")));
        birth = positive(fields.get("birth")); revision = positive(fields.get("revision"));
    }

    private static long positive(String text) {
        require(text != null && text.matches("[1-9][0-9]*"), "retirement number");
        return Long.parseLong(text);
    }

    private static Map<String, String> fields(String text, int limit) {
        require(text != null && text.length() <= limit && text.indexOf('\0') < 0 &&
                text.indexOf('\r') < 0 && text.indexOf('\uFFFD') < 0, "retirement encoding");
        Map<String, String> values = new HashMap<>();
        for (String line : text.split("\n", -1)) {
            if (line.isEmpty()) continue;
            int equal = line.indexOf('=');
            require(equal > 0, "retirement field encoding");
            String key = line.substring(0, equal);
            require(key.matches("[A-Za-z0-9_]+") &&
                    values.put(key, line.substring(equal + 1)) == null, "duplicate retirement field");
        }
        return values;
    }

    public static ManagedFrequencyPriorityRetirement parse(String text) {
        return new ManagedFrequencyPriorityRetirement(fields(text, 2048));
    }

    public static boolean withinDeadline(String deadline, long nowMs) {
        return nowMs >= 0 && deadline != null && deadline.matches("[1-9][0-9]{0,18}") &&
                nowMs < Long.parseLong(deadline);
    }

    public boolean admits(String currentBoot, String currentWorker, int currentPid, long currentBirth,
                          String managed, String request, String journalRevision) {
        Map<String, String> state = fields(managed, 65536);
        Map<String, String> intent = fields(request, 2048);
        String expected = intent.get("expected");
        require(expected != null && expected.matches("0|[1-9][0-9]*"), "recovery prior revision");
        long prior = Long.parseLong(expected);
        String origin = intent.get("origin");
        return boot.equals(currentBoot) && worker.equals(currentWorker) && pid == currentPid &&
                birth == currentBirth && Long.toString(revision).equals(journalRevision.trim()) &&
                Long.toString(revision).equals(state.get("REVISION")) &&
                boot.equals(state.get("FREQUENCY_WORKER_BOOT")) &&
                worker.equals(state.get("FREQUENCY_WORKER_SESSION")) &&
                intent.size() == 4 && "1".equals(intent.get("schema")) &&
                ("app".equals(origin) || "cli".equals(origin)) && prior == revision - 1 &&
                ("at-boot " + boot + " frequency-recover " + worker).equals(intent.get("operation"));
    }
}
