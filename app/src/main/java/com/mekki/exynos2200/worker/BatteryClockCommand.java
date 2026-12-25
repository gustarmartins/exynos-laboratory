package com.mekki.exynos2200.worker;

public final class BatteryClockCommand {
    private BatteryClockCommand() {}
    public static void main(String[] args) {
        try {
            if (args.length == 5 && args[0].equals("rebind")) {
                rebind(args); return;
            }
            if (args.length != 2 || !args[0].equals("validate")) throw new IllegalArgumentException("Battery rule command");
            BatteryClockDocuments.Configuration config = BatteryClockDocuments.configuration(BatteryClockDocuments.unhex(args[1]));
            System.out.print(BatteryClockDocuments.encode(config));
        } catch (Exception invalid) {
            System.err.println("Invalid battery clock rule: " + invalid.getClass().getSimpleName());
            System.exit(2);
        }
    }
    private static void rebind(String[] args) throws Exception {
        if (android.os.Process.myUid() != 0 || !args[2].matches("[A-Za-z0-9_-]{1,96}"))
            throw new IllegalArgumentException("Root recovery required");
        java.nio.file.Path root = java.nio.file.Paths.get(args[1]);
        if (!root.isAbsolute() || !root.toRealPath().equals(root) ||
                !BatteryClockRuntime.read(root.resolve(".lock/pid")).trim().equals(args[4]) ||
                !BatteryClockRuntime.read(java.nio.file.Paths.get("/proc/sys/kernel/random/boot_id")).trim().equals(args[3]))
            throw new IllegalArgumentException("Recovery owner changed");
        java.nio.file.Path record = root.resolve("battery-lease.v1");
        if (java.nio.file.Files.notExists(record, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        BatteryClockLease.State state = BatteryClockDocuments.state(BatteryClockRuntime.read(record));
        if (!state.boot.equals(args[3])) return;
        java.nio.file.Path transaction = root.resolve("requests").resolve(args[2]);
        String plan = BatteryClockRuntime.read(transaction.resolve("recovery-started.v1"));
        if (!args[2].equals(BatteryClockDocuments.parse(plan).get("operation")))
            throw new IllegalArgumentException("Recovery transaction changed");
        BatteryClockLease.State rebound = BatteryClockRecovery.rebind(state,
                BatteryClockRuntime.read(transaction.resolve("recovery-managed.v1")),
                plan,
                BatteryClockRuntime.read(transaction.resolve("request")));
        BatteryClockRuntime.atomic(record, BatteryClockDocuments.encode(rebound));
    }

}
