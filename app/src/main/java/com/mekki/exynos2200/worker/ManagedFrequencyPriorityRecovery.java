package com.mekki.exynos2200.worker;

import java.util.HashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedFrequencyPriorityRecovery {
    public final int pid;
    public final long birth;

    private ManagedFrequencyPriorityRecovery(int pid, long birth) {
        this.pid = pid;
        this.birth = birth;
    }

    public static ManagedFrequencyPriorityRecovery parse(String owner,
            ManagedFrequencyPriorityActivation activation, ManagedFrequencyPriorityIntent intent,
            HyPerClockResource resource, String boot, String worker, String session) {
        require(owner != null && owner.length() <= 65536 && owner.indexOf('\0') < 0 &&
                owner.indexOf('\r') < 0 && owner.indexOf('\uFFFD') < 0, "owner encoding");
        activation.requireMatches(resource, boot, worker, intent);
        require(activation.session.equals(session), "different resource session");
        Map<String, String> fields = new HashMap<>();
        for (String line : owner.split("\n", -1)) {
            if (line.isEmpty()) continue;
            int equal = line.indexOf('=');
            require(equal > 0 && equal == line.lastIndexOf('='), "owner field encoding");
            require(fields.put(line.substring(0, equal), line.substring(equal + 1)) == null,
                    "duplicate owner field");
        }
        require("2".equals(fields.get("schema")) && boot.equals(fields.get("boot")) &&
                worker.equals(fields.get("worker_session")) && session.equals(fields.get("session")) &&
                resourceKey(resource).equals(fields.get("resource")), "previous owner generation");
        String phase = fields.get("phase");
        require("STARTING".equals(phase) || "RUNNING".equals(phase) || "STOPPED".equals(phase),
                "previous owner phase");
        String pid = fields.get("pid"), birth = fields.get("birth");
        require(pid != null && pid.matches("[1-9][0-9]*") &&
                birth != null && birth.matches("[1-9][0-9]*"), "previous process identity");
        return new ManagedFrequencyPriorityRecovery(Integer.parseInt(pid), Long.parseLong(birth));
    }

    public static HyPerClockResource resource(String value) {
        for (HyPerClockResource resource:HyPerClockResource.values())
            if (resource.wireKey.equals(value)) return resource;
        throw new IllegalArgumentException("unknown frequency resource");
    }

    public static String resourceKey(HyPerClockResource resource) {
        require(resource != null, "resource required");
        return resource.wireKey;
    }
}
