package com.mekki.exynos2200.worker;

import static com.mekki.exynos2200.worker.HyperGpuRequestSnapshot.require;

final class FrequencyWorkerCgroup {
    enum Outcome { ALREADY_ROOT, NO_UNIFIED_GROUP, PRESERVED_CUSTOM, DETACHED }

    interface Access {
        String membership() throws Exception;
        void moveCurrentProcessToRoot() throws Exception;
    }

    private FrequencyWorkerCgroup() {}

    static Outcome detach(Access access) throws Exception {
        String group = unifiedGroup(access.membership());
        if (group == null) return Outcome.NO_UNIFIED_GROUP;
        if (group.equals("/")) return Outcome.ALREADY_ROOT;
        boolean temporary = group.startsWith("/system/uid_0/pid_") ||
                (group.startsWith("/apps/uid_") && group.contains("/pid_")) ||
                (group.startsWith("/uid_") && group.contains("/pid_"));
        if (!temporary) return Outcome.PRESERVED_CUSTOM;
        require(group.matches("/system/uid_0/pid_[1-9][0-9]*") ||
                group.matches("/apps/uid_[0-9]+/pid_[1-9][0-9]*") ||
                group.matches("/uid_[0-9]+/pid_[1-9][0-9]*"),
                "unrecognized caller PID cgroup");
        access.moveCurrentProcessToRoot();
        require("/".equals(unifiedGroup(access.membership())),
                "worker remained in caller cgroup");
        return Outcome.DETACHED;
    }

    private static String unifiedGroup(String raw) {
        require(raw != null && !raw.isEmpty() && raw.length() <= 8192 &&
                raw.indexOf('\0') < 0 && raw.indexOf('\r') < 0,
                "invalid process cgroup document");
        String unified = null;
        boolean sawRow = false;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] fields = line.split(":", 3);
            require(fields.length == 3 && fields[0].matches("[0-9]+") &&
                    fields[2].startsWith("/"), "invalid process cgroup row");
            sawRow = true;
            if (!fields[0].equals("0")) continue;
            require(fields[1].isEmpty() && unified == null,
                    "ambiguous unified process cgroup");
            unified = fields[2];
        }
        require(sawRow, "empty process cgroup document");
        return unified;
    }
}
