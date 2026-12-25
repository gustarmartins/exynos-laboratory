package com.mekki.exynos2200.worker;

final class BatteryPowerEventFilter {
    private final String supply;
    private String last;
    private long fallback = -1;
    BatteryPowerEventFilter(String supply) { this.supply = supply; }
    synchronized void resetAfterLoss() { last = null; fallback = -1; }
    static String field(String event, String key) {
        String result = null;
        for (String part : event.split("[\\x00\\n]")) if (part.startsWith(key + "=")) {
            if (result != null) return null;
            result = part.substring(key.length() + 1);
        }
        return result;
    }
    synchronized boolean accept(String event, long elapsedMs) {
        if (!"power_supply".equals(field(event, "SUBSYSTEM"))) return false;
        String name = field(event, "POWER_SUPPLY_NAME");
        if (supply != null && name != null && !supply.equals(name)) return false;
        String percent = field(event, "POWER_SUPPLY_CAPACITY"), status = field(event, "POWER_SUPPLY_STATUS");
        if (percent != null && percent.matches("[0-9]{1,3}") && Integer.parseInt(percent) <= 100 &&
                status != null && !status.isEmpty()) {
            String key = percent + ":" + status;
            if (key.equals(last)) return false;
            last = key; return true;
        }
        if (fallback >= 0 && elapsedMs >= fallback && elapsedMs - fallback < 30000) return false;
        fallback = elapsedMs; return true;
    }
}
