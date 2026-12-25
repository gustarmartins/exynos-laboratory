package com.mekki.exynos2200.xposed;

public final class SdhmsHookContract {
    public static final String TAG = "Exynos2200Sdhms";
    public static final String SDHMS_PACKAGE = "com.sec.android.sdhms";
    public static final String SDHMS_SERVICE = "sdhms";
    public static final String SDHMS_DESCRIPTOR = "com.sec.android.sdhms.ISamsungDeviceHealthManager";

    public static final int TX_SET_THERMAL_DELTA = 28;
    public static final int TX_GET_THERMAL_DELTA = 30;
    public static final int TX_GET_SUPPORTED_THERMAL_DELTA = 31;
    public static final int TX_GET_THERMAL_CONTROL_FLAG = 39;

    public static final int THERMAL_DELTA_MIN = -5;
    public static final int THERMAL_DELTA_MAX = 6;
    public static final int VALUE_UNAVAILABLE = Integer.MIN_VALUE;

    public static final String KEY_ENABLED = "exynos2200_sdhms_enabled";
    public static final String KEY_LAST_DELTA = "exynos2200_sdhms_last_delta";
    public static final String KEY_RELEASE_BRIGHTNESS = "exynos2200_sdhms_brightness_release";
    public static final String KEY_RELEASE_MODEM = "exynos2200_sdhms_modem_release";
    public static final String KEY_RELEASE_MULTIWINDOW = "exynos2200_sdhms_multiwindow_release";
    public static final String KEY_CPU_CAP_RELEASE = "exynos2200_sdhms_cpu_cap_release";
    public static final String KEY_GPU_CAP_RELEASE = "exynos2200_sdhms_gpu_cap_release";
    public static final String KEY_RELEASE_CHARGING = "exynos2200_sdhms_charging_release";
    // Wired charging limit (whole °C), shared with the module's charging guard.
    public static final String KEY_CHARGING_MAX_C = "exynos2200_sdhms_charging_max_c";
    public static final int CHARGING_MAX_C_DEFAULT = 43;
    public static final int CHARGING_MAX_C_MIN = 42;
    public static final int CHARGING_MAX_C_MAX = 45;
    // Makes SDHMS treat High and Maximum as supported on firmware without the flag. Read at SDHMS start.
    public static final String KEY_PROCESSING_SUPPORT = "exynos2200_sdhms_processing_support";
    // PID of the SDHMS process that got the answer: proof, not intent.
    public static final String KEY_PROCESSING_APPLIED = "exynos2200_sdhms_processing_applied";
    public static final String FEATURE_PROCESSING =
            "SEC_FLOATING_FEATURE_SYSTEM_SUPPORT_ENHANCED_PROCESSING";
    public static final String KEY_HOOK_STATUS = "exynos2200_sdhms_hook_status";
    public static final String KEY_CP_STATE = "exynos2200_sdhms_cp_state";
    public static final String KEY_CP_SYNC = "exynos2200_sdhms_cp_sync";

    // Only on verified SDHMS builds. While modem release is on, k5.r1.p(int) can only send the 7-byte
    // zero-clear and k5.v2 PowerBackOff is off. k5.r1.k/f/g stay intact so stock can be restored.
    public static final boolean ENABLE_CP_FORCE_SEND_REPAIR = true;

    private static final String RELEASE_PACKAGE = "com.mekki.exynos2200";
    private static final String DEBUG_PACKAGE = "com.mekki.exynos2200.debug";

    private SdhmsHookContract() {
    }

    public static boolean isAllowedCallerPackage(String packageName) {
        return RELEASE_PACKAGE.equals(packageName) || DEBUG_PACKAGE.equals(packageName);
    }

    public static int clampDelta(int delta) {
        return Math.max(THERMAL_DELTA_MIN, Math.min(THERMAL_DELTA_MAX, delta));
    }
}
