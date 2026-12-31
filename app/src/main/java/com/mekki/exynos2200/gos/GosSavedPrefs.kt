package com.mekki.exynos2200.gos

import android.content.Context
import org.json.JSONObject

data class GosSavedFlag(
    val enabledByUser: Boolean,
    val overrideForced: Boolean = false,
)

data class GosSavedPrefs(
    val siopMode: GosSiopMode? = null,
    val allowMoreHeat: Boolean? = null,
    val autoTempControl: GosAutoTempMode? = null,
    val featureFlags: Map<String, GosSavedFlag> = emptyMap(),
    val applyOnBoot: Boolean = false,
) {
    val overrideCount: Int
        get() = (if (siopMode != null) 1 else 0) +
            (if (allowMoreHeat != null) 1 else 0) +
            (if (autoTempControl != null) 1 else 0) +
            featureFlags.size

    val hasAny: Boolean get() = overrideCount > 0

    fun toSetGlobalPayload(): JSONObject {
        val payload = JSONObject()
        siopMode?.let { payload.put("siop_mode", it.wireValue) }
        allowMoreHeat?.let { payload.put("allow_more_heat_value", if (it) 30 else 0) }
        val flagsObj = JSONObject()
        featureFlags.forEach { (name, saved) ->
            flagsObj.put(
                name,
                JSONObject()
                    .put("enabled_by_user", saved.enabledByUser)
                    .put("override_forced", saved.overrideForced),
            )
        }
        allowMoreHeat?.let { enabled ->
            if (!flagsObj.has("allow_more_heat")) {
                flagsObj.put(
                    "allow_more_heat",
                    JSONObject().put("enabled_by_user", enabled),
                )
            }
        }
        if (flagsObj.length() > 0) {
            payload.put("feature_flags", flagsObj)
        }
        return payload
    }

    fun withPowerPreset(withFrameBooster: Boolean): GosSavedPrefs {
        val presetFlags = linkedMapOf(
            "ipm" to GosSavedFlag(enabledByUser = withFrameBooster, overrideForced = !withFrameBooster),
            "gfi" to GosSavedFlag(enabledByUser = withFrameBooster),
            "auto_control" to GosSavedFlag(enabledByUser = false, overrideForced = true),
            "allow_more_heat" to GosSavedFlag(enabledByUser = true),
            "launch_boost" to GosSavedFlag(enabledByUser = true),
            "resume_boost" to GosSavedFlag(enabledByUser = true),
            "tsp" to GosSavedFlag(enabledByUser = true),
            "boost_touch" to GosSavedFlag(enabledByUser = true),
            "vrr" to GosSavedFlag(enabledByUser = true),
            "iff" to GosSavedFlag(enabledByUser = true),
            "external_sdk" to GosSavedFlag(enabledByUser = true),
            "clear_bg_process" to GosSavedFlag(enabledByUser = true),
            "gallery_cmh_stop" to GosSavedFlag(enabledByUser = true),
            "md_switch_wifi" to GosSavedFlag(enabledByUser = true),
            "resolution" to GosSavedFlag(enabledByUser = true),
            "dfs" to GosSavedFlag(enabledByUser = true),
            "siop_mode" to GosSavedFlag(enabledByUser = true),
        )
        return copy(
            siopMode = GosSiopMode.PERFORMANCE,
            allowMoreHeat = true,
            autoTempControl = GosAutoTempMode.OFF,
            featureFlags = featureFlags + presetFlags,
        )
    }

    fun withToggledFlag(flag: GosFeatureFlag): GosSavedPrefs {
        val nextEnabled = !flag.effectiveEnabled
        return copy(
            featureFlags = featureFlags + (flag.name to GosSavedFlag(
                enabledByUser = nextEnabled,
                overrideForced = flag.forced,
            )),
        )
    }

    fun toJson(): String {
        val root = JSONObject()
        siopMode?.let { root.put("siop_mode", it.wireValue) }
        allowMoreHeat?.let { root.put("allow_more_heat", it) }
        autoTempControl?.let { root.put("auto_temp_control", it.wireValue) }
        root.put("apply_on_boot", applyOnBoot)
        val flags = JSONObject()
        featureFlags.forEach { (name, saved) ->
            flags.put(
                name,
                JSONObject()
                    .put("enabled_by_user", saved.enabledByUser)
                    .put("override_forced", saved.overrideForced),
            )
        }
        root.put("feature_flags", flags)
        return root.toString()
    }

    companion object {
        fun fromJson(raw: String?): GosSavedPrefs {
            if (raw.isNullOrBlank()) return GosSavedPrefs()
            return runCatching {
                val root = JSONObject(raw)
                val siop = if (root.has("siop_mode")) GosSiopMode.fromWire(root.optInt("siop_mode", 1)) else null
                val moreHeat = if (root.has("allow_more_heat")) root.optBoolean("allow_more_heat") else null
                val autoTemp = if (root.has("auto_temp_control")) {
                    GosAutoTempMode.fromWire(root.optInt("auto_temp_control", 0))
                } else null
                val applyOnBoot = root.optBoolean("apply_on_boot", false)
                val flags = linkedMapOf<String, GosSavedFlag>()
                val flagsObj = root.optJSONObject("feature_flags")
                if (flagsObj != null) {
                    val keys = flagsObj.keys()
                    while (keys.hasNext()) {
                        val name = keys.next()
                        val entry = flagsObj.optJSONObject(name) ?: continue
                        flags[name] = GosSavedFlag(
                            enabledByUser = entry.optBoolean("enabled_by_user", false),
                            overrideForced = entry.optBoolean("override_forced", false),
                        )
                    }
                }
                GosSavedPrefs(
                    siopMode = siop,
                    allowMoreHeat = moreHeat,
                    autoTempControl = autoTemp,
                    featureFlags = flags,
                    applyOnBoot = applyOnBoot,
                )
            }.getOrDefault(GosSavedPrefs())
        }
    }
}

internal object GosSavedPrefsStore {
    private const val PREFS_NAME = "exynos2200_gos_prefs"
    private const val KEY_SAVED_JSON = "saved_global_prefs_v1"

    fun load(context: Context): GosSavedPrefs {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_JSON, null)
        return GosSavedPrefs.fromJson(raw)
    }

    fun save(context: Context, prefs: GosSavedPrefs) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SAVED_JSON, prefs.toJson())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_SAVED_JSON)
            .apply()
    }
}
