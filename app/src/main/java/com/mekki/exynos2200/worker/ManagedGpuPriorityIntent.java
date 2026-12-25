package com.mekki.exynos2200.worker;

import java.util.HashMap;
import java.util.Map;
import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

public final class ManagedGpuPriorityIntent {
    private static final String PREFIX = "GPU_PRIORITY_";
    private static final String UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    public final String boot, session, operation;
    public final long revision;
    public final boolean enabled;
    public final int ceilingKhz;

    private ManagedGpuPriorityIntent(Map<String,String> fields) {
        require(fields.size() == 8 && "1".equals(fields.get(PREFIX+"SCHEMA")), "priority intent schema");
        boot = field(fields,"BOOT");
        session = field(fields,"SESSION");
        operation = field(fields,"OPERATION");
        require(boot.matches(UUID) && session.matches(UUID), "priority intent identity");
        require(operation.matches("[A-Za-z0-9_-]{1,96}"), "priority operation identity");
        revision = number(field(fields,"REVISION"));
        require(revision > 0 && revision <= number(fields.get("REVISION")), "priority revision");
        String on = field(fields,"ENABLED");
        require(on.equals("0") || on.equals("1"), "priority enabled value");
        enabled = on.equals("1");
        long ceiling = number(field(fields,"MAX_KHZ"));
        require(ceiling <= Integer.MAX_VALUE && (!enabled || ceiling > 0), "priority exact ceiling");
        ceilingKhz = (int)ceiling;
    }

    private static String field(Map<String,String> fields, String suffix) {
        String result = fields.get(PREFIX+suffix);
        require(result != null, "missing priority field");
        return result;
    }

    private static long number(String value) {
        require(value != null && value.matches("0|[1-9][0-9]*"), "priority numeric encoding");
        return Long.parseLong(value);
    }

    public static ManagedGpuPriorityIntent parse(String document) {
        require(document != null && document.length() <= 65536 && document.indexOf('\0') < 0 &&
                document.indexOf('\r') < 0 && document.indexOf('\uFFFD') < 0, "managed intent encoding");
        Map<String,String> fields = new HashMap<>();
        for (String line:document.split("\n",-1)) {
            if (line.startsWith(PREFIX) || line.startsWith("REVISION=")) {
                int equal = line.indexOf('=');
                require(equal > 0 && equal == line.lastIndexOf('='), "priority field encoding");
                String key = line.substring(0,equal), value = line.substring(equal+1);
                require(key.equals("REVISION") || key.matches(
                        "GPU_PRIORITY_(SCHEMA|BOOT|SESSION|OPERATION|REVISION|ENABLED|MAX_KHZ)"),
                        "unknown priority field");
                require(fields.put(key,value) == null, "duplicate priority field");
            }
        }
        return new ManagedGpuPriorityIntent(fields);
    }

    public OwnedGpuPriorityLease.Desired desiredFor(String expectedBoot, String expectedSession) {
        require(boot.equals(expectedBoot) && session.equals(expectedSession), "priority session changed");
        return new OwnedGpuPriorityLease.Desired(revision,enabled,ceilingKhz);
    }
}
