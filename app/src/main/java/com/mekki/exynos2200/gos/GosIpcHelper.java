package com.mekki.exynos2200.gos;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

/**
 * Standalone app_process helper invoked under root to read and update Samsung GOS's Room SQLite
 * database (gos-db.db) using Android's built-in SQLiteDatabase.
 *
 * Usage:
 *   snapshot <dbPath>
 *   write <dbPath> <command> <jsonBase64>
 */
public final class GosIpcHelper {
    private static final int MAX_GAMES = 120;

    private GosIpcHelper() {}

    public static void main(String[] args) {
        if (args == null || args.length < 2) {
            fail("usage: snapshot <dbPath> | write <dbPath> <command> <jsonBase64>");
            return;
        }
        String mode = args[0];
        String dbPath = args[1];
        try {
            if ("snapshot".equals(mode)) {
                String payload = runSnapshot(dbPath);
                emitOk(payload);
            } else if ("write".equals(mode) && args.length >= 4) {
                String command = args[2];
                String jsonStr = new String(Base64.decode(args[3], Base64.DEFAULT), StandardCharsets.UTF_8);
                String payload = runWrite(dbPath, command, new JSONObject(jsonStr));
                emitOk(payload);
            } else {
                fail("unknown mode or missing arguments");
            }
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            fail(cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    private static String runSnapshot(String dbPath) throws Exception {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READONLY);
        try {
            JSONObject root = new JSONObject();

            // 1. GlobalFeatureFlag
            JSONObject globalFlags = new JSONObject();
            boolean ipmEffective = false;
            try (Cursor c = db.rawQuery(
                    "SELECT name, available, state, inheritedFlag, forcedFlag, enabledFlagByServer, enabledFlagByUser FROM GlobalFeatureFlag",
                    null)) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    if (name == null) continue;
                    boolean available = c.getInt(1) != 0;
                    boolean inherited = c.getInt(3) != 0;
                    boolean forced = c.getInt(4) != 0;
                    boolean byServer = c.getInt(5) != 0;
                    boolean byUser = c.getInt(6) != 0;
                    JSONObject f = new JSONObject();
                    f.put("available", available);
                    f.put("inherited", inherited);
                    f.put("forced", forced);
                    f.put("enabled_by_server", byServer);
                    f.put("enabled_by_user", byUser);
                    globalFlags.put(name, f);
                    if ("ipm".equals(name)) {
                        ipmEffective = available && (forced ? byServer : byUser);
                    }
                }
            }

            // 2. Global
            JSONObject globalObj = new JSONObject();
            try (Cursor c = db.rawQuery(
                    "SELECT siopMode, performanceMode, allowMoreHeatValue, resolutionMode, customDss, eachModeDss, "
                            + "dfsMode, customDfs, eachModeDfs, ipmTargetTemperature, ipmPolicy, deviceName "
                            + "FROM Global LIMIT 1",
                    null)) {
                if (c.moveToFirst()) {
                    globalObj.put("siop_mode", c.getInt(0));
                    globalObj.put("performance_mode", c.getInt(1));
                    globalObj.put("allow_more_heat_value", c.getInt(2));
                    globalObj.put("allow_more_heat_available", true);
                    globalObj.put("custom_resolution_mode", c.getInt(3));
                    globalObj.put("custom_dss_value", c.getDouble(4));
                    globalObj.put("each_mode_dss", safeStr(c.getString(5)));
                    globalObj.put("custom_dfs_mode", c.getInt(6));
                    globalObj.put("custom_dfs_value", c.getDouble(7));
                    globalObj.put("each_mode_dfs", safeStr(c.getString(8)));
                    int targetTemp = c.getInt(9);
                    String ipmPolicy = c.getString(10);
                    if (ipmPolicy != null && !ipmPolicy.isEmpty()) {
                        try {
                            JSONObject pol = new JSONObject(ipmPolicy);
                            int lrp = pol.optInt("ipm_target_lrp_high", -1);
                            if (lrp > 0) targetTemp = lrp;
                        } catch (Throwable ignored) {
                        }
                    }
                    globalObj.put("ipm_target_temp", targetTemp);
                    globalObj.put("device_name", safeStr(c.getString(11)));
                    globalObj.put("ipm", ipmEffective);
                }
            }
            globalObj.put("feature_flags", globalFlags);
            root.put("global", globalObj);

            // 3. Per-package FeatureFlags indexed by pkgName
            Map<String, JSONObject> pkgFlags = new HashMap<>();
            try (Cursor c = db.rawQuery(
                    "SELECT pkgName, name, usingPkgValue, inheritedFlag, forcedFlag, enabledFlagByServer, enabledFlagByUser, enabled FROM FeatureFlag",
                    null)) {
                while (c.moveToNext()) {
                    String pkg = c.getString(0);
                    String name = c.getString(1);
                    if (pkg == null || name == null) continue;
                    JSONObject map = pkgFlags.get(pkg);
                    if (map == null) {
                        map = new JSONObject();
                        pkgFlags.put(pkg, map);
                    }
                    JSONObject f = new JSONObject();
                    f.put("using_pkg_value", c.getInt(2) != 0);
                    f.put("inherited", c.getInt(3) != 0);
                    f.put("forced", c.getInt(4) != 0);
                    f.put("enabled_by_server", c.getInt(5) != 0);
                    f.put("enabled_by_user", c.getInt(6) != 0);
                    f.put("enabled", c.getInt(7) != 0);
                    map.put(name, f);
                }
            }

            // 4. Packages classified as game
            JSONObject packagesObj = new JSONObject();
            int count = 0;
            try (Cursor c = db.rawQuery(
                    "SELECT pkgName, customResolutionMode, customDss, appliedDss, eachModeTargetShortSide, "
                            + "customDfsMode, customDfs, eachModeDfs, customSiopMode, allowMoreHeatValue, "
                            + "cpuMaxLevel, gpuMaxLevel, performanceMode, gfiPolicy "
                            + "FROM Package WHERE categoryCode = 'game' ORDER BY pkgName ASC",
                    null)) {
                while (c.moveToNext() && count < MAX_GAMES) {
                    String pkg = c.getString(0);
                    if (pkg == null || pkg.isEmpty()) continue;
                    JSONObject p = new JSONObject();
                    p.put("custom_resolution_mode", c.getInt(1));
                    p.put("custom_dss_value", c.getDouble(2));
                    double appliedDss = c.getDouble(3);
                    p.put("default_dss_value", (appliedDss >= 1.0 && appliedDss <= 100.0) ? appliedDss : 100.0);
                    p.put("each_mode_target_short_side", safeStr(c.getString(4)));
                    p.put("custom_dfs_mode", c.getInt(5));
                    p.put("custom_dfs_value", c.getDouble(6));
                    p.put("default_dfs_value", 120.0);
                    p.put("each_mode_dfs", safeStr(c.getString(7)));
                    p.put("custom_siop_mode", c.getInt(8));
                    p.put("allow_more_heat_value", c.getInt(9));
                    int cpuLvl = c.getInt(10);
                    int gpuLvl = c.getInt(11);
                    p.put("cpu_max_level", cpuLvl > 0 ? cpuLvl : 4);
                    p.put("gpu_max_level", gpuLvl > 0 ? gpuLvl : 4);
                    p.put("performance_mode", c.getInt(12));
                    String gfiPol = safeStr(c.getString(13));
                    p.put("gfi_policy", gfiPol);
                    p.put("gfi_policy_enabled", gfiPol.contains("\"enabled\":true") || gfiPol.contains("\"enabled\": true"));
                    JSONObject flags = pkgFlags.get(pkg);
                    if (flags != null) {
                        p.put("feature_flags", flags);
                    }
                    packagesObj.put(pkg, p);
                    count++;
                }
            }
            root.put("packages", packagesObj);
            return root.toString();
        } finally {
            db.close();
        }
    }

    private static String runWrite(String dbPath, String command, JSONObject payload) throws Exception {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READWRITE);
        List<String> updated = new ArrayList<>();
        try {
            db.beginTransaction();
            try {
                if ("set_global_data".equals(command)) {
                    ContentValues cv = new ContentValues();
                    if (payload.has("siop_mode")) {
                        int mode = clamp(payload.getInt("siop_mode"), -1, 1);
                        cv.put("siopMode", mode);
                        cv.put("prevSiopModeByUser", mode);
                        cv.put("performanceMode", mode + 1);
                        updated.add("siop_mode");
                    }
                    if (payload.has("allow_more_heat_value")) {
                        int heat = Math.max(0, payload.getInt("allow_more_heat_value"));
                        cv.put("allowMoreHeatValue", heat);
                        if (!payload.has("siop_mode")) {
                            cv.put("performanceMode", heat > 0 ? 2 : 1);
                        }
                        updated.add("allow_more_heat_value");
                    }
                    if (payload.has("custom_resolution_mode")) {
                        cv.put("resolutionMode", clamp(payload.getInt("custom_resolution_mode"), 0, 4));
                        updated.add("custom_resolution_mode");
                    }
                    if (payload.has("custom_dss_value")) {
                        cv.put("customDss", clampFloat((float) payload.getDouble("custom_dss_value"), 1f, 100f));
                        updated.add("custom_dss_value");
                    }
                    if (payload.has("custom_dfs_mode")) {
                        cv.put("dfsMode", clamp(payload.getInt("custom_dfs_mode"), 0, 4));
                        updated.add("custom_dfs_mode");
                    }
                    if (payload.has("custom_dfs_value")) {
                        cv.put("customDfs", clampFloat((float) payload.getDouble("custom_dfs_value"), 1f, 120f));
                        updated.add("custom_dfs_value");
                    }
                    if (cv.size() > 0) {
                        db.update("Global", cv, "id = 1", null);
                    }
                    if (payload.has("feature_flags")) {
                        JSONObject ff = payload.getJSONObject("feature_flags");
                        Iterator<String> it = ff.keys();
                        while (it.hasNext()) {
                            String name = it.next();
                            JSONObject entry = ff.optJSONObject(name);
                            if (entry == null) continue;
                            if (entry.has("enabled_by_user")) {
                                ContentValues fcv = new ContentValues();
                                boolean wantOn = entry.getBoolean("enabled_by_user");
                                fcv.put("enabledFlagByUser", wantOn ? 1 : 0);
                                if (entry.optBoolean("override_forced", false)) {
                                    fcv.put("forcedFlag", 0);
                                    fcv.put("inheritedFlag", 1);
                                    fcv.put("state", "inherited");
                                }
                                db.update("GlobalFeatureFlag", fcv, "name = ?", new String[]{name});
                                updated.add("flag:" + name);
                            }
                        }
                    }
                } else if ("set_package_data".equals(command)) {
                    String pkg = payload.getString("package_name");
                    if (pkg == null || pkg.isEmpty()) {
                        throw new IllegalArgumentException("package_name required");
                    }
                    ContentValues cv = new ContentValues();
                    if (payload.has("category_code")) {
                        cv.put("categoryCode", payload.getString("category_code"));
                        updated.add("category_code");
                    }
                    if (payload.has("custom_dss_value")) {
                        cv.put("customDss", clampFloat((float) payload.getDouble("custom_dss_value"), 1f, 100f));
                        cv.put("customResolutionMode", 4);
                        updated.add("custom_dss_value");
                    } else if (payload.has("custom_resolution_mode")) {
                        cv.put("customResolutionMode", clamp(payload.getInt("custom_resolution_mode"), 0, 4));
                        updated.add("custom_resolution_mode");
                    }
                    if (payload.has("custom_dfs_value")) {
                        cv.put("customDfs", clampFloat((float) payload.getDouble("custom_dfs_value"), 1f, 120f));
                        updated.add("custom_dfs_value");
                    }
                    if (payload.has("custom_dfs_mode")) {
                        cv.put("customDfsMode", clamp(payload.getInt("custom_dfs_mode"), 0, 4));
                        updated.add("custom_dfs_mode");
                    }
                    if (payload.has("custom_siop_mode")) {
                        int mode = clamp(payload.getInt("custom_siop_mode"), -1, 1);
                        cv.put("customSiopMode", mode);
                        cv.put("performanceMode", mode + 1);
                        updated.add("custom_siop_mode");
                    } else if (payload.optBoolean("sync_global_performance_mode", false)) {
                        try (Cursor gc = db.rawQuery("SELECT performanceMode FROM Global WHERE id = 1 LIMIT 1", null)) {
                            if (gc.moveToFirst()) {
                                cv.put("performanceMode", clamp(gc.getInt(0), 0, 2));
                                updated.add("performance_mode");
                            }
                        }
                    }
                    if (payload.has("allow_more_heat_value")) {
                        cv.put("allowMoreHeatValue", Math.max(0, payload.getInt("allow_more_heat_value")));
                        updated.add("allow_more_heat_value");
                    }
                    if (payload.has("gfi_policy")) {
                        if (payload.isNull("gfi_policy")) {
                            cv.putNull("gfiPolicy");
                        } else {
                            cv.put("gfiPolicy", payload.getString("gfi_policy"));
                        }
                        updated.add("gfi_policy");
                    }
                    if (cv.size() > 0) {
                        int rows = db.update("Package", cv, "pkgName = ?", new String[]{pkg});
                        if (rows == 0) {
                            throw new IllegalStateException("Package not found in GOS DB: " + pkg);
                        }
                    }
                    if (payload.has("feature_flags")) {
                        JSONObject ff = payload.getJSONObject("feature_flags");
                        Iterator<String> it = ff.keys();
                        while (it.hasNext()) {
                            String name = it.next();
                            JSONObject entry = ff.optJSONObject(name);
                            if (entry == null) continue;
                            ContentValues fcv = new ContentValues();
                            if (entry.has("enabled_by_user")) {
                                fcv.put("enabledFlagByUser", entry.getBoolean("enabled_by_user") ? 1 : 0);
                            }
                            if (entry.has("using_pkg_value")) {
                                fcv.put("usingPkgValue", entry.getBoolean("using_pkg_value") ? 1 : 0);
                            }
                            if (fcv.size() > 0) {
                                int rows = db.update("FeatureFlag", fcv, "pkgName = ? AND name = ?", new String[]{pkg, name});
                                if (rows == 0) {
                                    ContentValues ins = new ContentValues();
                                    ins.put("name", name);
                                    ins.put("pkgName", pkg);
                                    ins.put("state", "inherited");
                                    ins.put("usingPkgValue", entry.optBoolean("using_pkg_value", false) ? 1 : 0);
                                    ins.put("inheritedFlag", 1);
                                    ins.put("forcedFlag", 0);
                                    ins.put("enabledFlagByServer", 0);
                                    ins.put("enabledFlagByUser", entry.optBoolean("enabled_by_user", true) ? 1 : 0);
                                    ins.put("enabled", 0);
                                    db.insert("FeatureFlag", null, ins);
                                }
                                updated.add("flag:" + name);
                            }
                        }
                    }
                } else {
                    throw new IllegalArgumentException("unsupported write command: " + command);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            try (Cursor c = db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null)) {
                if (c.moveToFirst()) {
                    // Drain checkpoint result.
                }
            } catch (Throwable ignored) {
            }
        } finally {
            db.close();
        }
        JSONObject resp = new JSONObject();
        resp.put("successful", true);
        resp.put("successful_items", String.join(",", updated));
        return resp.toString();
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clampFloat(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static void emitOk(String payload) {
        String encoded = Base64.encodeToString(payload.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        System.out.println("GOS_OK:" + encoded);
        System.out.flush();
        System.exit(0);
    }

    private static void fail(String message) {
        System.err.println("GOS_ERR:" + message);
        System.err.flush();
        System.exit(1);
    }
}
