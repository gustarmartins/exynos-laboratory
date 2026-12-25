package com.mekki.exynos2200

import android.content.Context
import androidx.core.content.edit
import com.mekki.exynos2200.perf.ThermalBypassState

// Modules 105 and 106 store English messages. Translate for display, keep the tokens for actions.
internal fun heatWarningText(raw: String): String = buildList {
    if ("critical surface heat" in raw) add(appString(R.string.warn_surface_critical))
    if ("emergency surface heat" in raw) add(appString(R.string.warn_surface_emergency))
    Regex("(Battery reached|Chip reached|Battery measured) ([0-9]+(?:[.][0-9]+)?)°?C").findAll(raw).forEach {
        val id = when (it.groupValues[1]) {
            "Battery reached" -> R.string.warn_battery
            "Chip reached" -> R.string.warn_chip
            else -> R.string.watch_surface_battery
        }
        add(appString(id, it.groupValues[2]))
    }
}.joinToString(" ").ifBlank { raw }

internal data class ThermalLoss(val ticket: Long, val reason: String?) {
    val watchdogTrip: Boolean get() = isWatchdogTrip(reason)

    // Also decode older modules so an upgrade keeps the stop reason.
    val explanation: String? get() = when {
        reason == null -> null
        reason.startsWith("Battery reached ") || reason.startsWith("SoC reached ") -> {
            val value = Regex("[0-9.]+").find(reason)?.value
            if (value == null) appString(R.string.watch_missing_sensor) else appString(
                if (reason.startsWith("Battery")) R.string.watch_battery_trip else R.string.watch_chip_trip,
                value,
            )
        }
        reason.startsWith("Android skin severity unavailable") -> appString(R.string.watch_missing_heat)
        reason.startsWith("Android skin") -> {
            val emergency = Regex("(?:severity |\\()([456])").find(reason)?.groupValues?.get(1)?.toIntOrNull()
            val level = appString(if (emergency != null && emergency >= 5) R.string.heat_emergency else R.string.heat_critical)
            val battery = Regex("[Bb]attery (?:measured )?([0-9.]+)\\s*°?C").find(reason)
                ?.let { " " + appString(R.string.watch_surface_battery, it.groupValues[1]) }.orEmpty()
            appString(R.string.watch_surface_trip, level, battery)
        }
        reason.startsWith("Watchdog temperature unavailable") -> appString(R.string.watch_missing_sensor)
        reason.startsWith("Watchdog died") || reason.startsWith("Watchdog exited") ->
            appString(R.string.watch_stopped)
        reason.contains("previous boot") -> appString(R.string.watch_reboot)
        reason.startsWith("Orphaned disabled thermal zones") -> appString(R.string.watch_orphans)
        reason.startsWith("Orphaned charging LRP") -> appString(R.string.watch_lrp_orphan)
        reason.startsWith("Watchdog stopped responding.") -> appString(R.string.watch_backup_restore)
        reason.startsWith("The pause ended. A temperature") -> appString(R.string.pause_unavailable)
        reason.startsWith("The pause ended. The phone") -> {
            val values = Regex("[0-9]+(?:[.][0-9]+)?").findAll(reason).map { it.value }.toList()
            if (values.size == 2) appString(R.string.pause_hot, values[0], values[1]) else appString(R.string.pause_still_hot)
        }
        reason == MANUAL_STOP_REASON -> appString(R.string.watch_manual_stop)
        reason == PRESET_STOP_REASON -> appString(R.string.watch_preset_stop)
        else -> reason
    }

    companion object {
        const val MANUAL_STOP_REASON = "You stopped thermal bypass."
        const val PRESET_STOP_REASON = "Preset turned thermal bypass off."
        // Older modules put watchdog trips and reboot cleanup in the same file.
        private val watchdogReasons = listOf("Battery reached ", "SoC reached ", "Android skin estimate reached ",
            "Android skin severity ", "Watchdog temperature unavailable")
        fun isWatchdogTrip(reason: String?) = reason != null && watchdogReasons.any(reason::startsWith)
        fun isIntentionalStop(reason: String?) =
            reason == MANUAL_STOP_REASON || reason == PRESET_STOP_REASON
    }
}

/** Last confirmed enable, shared by the activity and the service. */
internal class ThermalWatch(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { app.getSharedPreferences("thermal_watch", Context.MODE_PRIVATE) }

    fun generation(): Long = prefs.getLong("generation", 0)
    fun needsObservation() = when (prefs.getString("phase", null)) {
        "armed", "enabling", "recovering", "paused" -> true
        else -> false
    }
    fun deliverPending() = observe(generation(), null)

    fun beginEnable(): Long = synchronized(lock) {
        transition("enabling").also { inFlightEnable = it }
    }

    fun lossFor(ticket: Long, status: ThermalBypassState): ThermalLoss? = synchronized(lock) {
        if (ticket != generation() || !status.supported || status.active ||
            prefs.getString("phase", null) !in setOf("pending", "notified")) return@synchronized null
        ThermalLoss(ticket, status.lastTripMessage ?: prefs.getString("reason", null))
    }

    fun beginRecovery(loss: ThermalLoss): Long? = synchronized(lock) {
        if (!currentLoss(loss)) return@synchronized null
        transition("recovering", loss.reason).also { inFlightEnable = it }
    }

    fun keepOff(loss: ThermalLoss) = synchronized(lock) {
        if (currentLoss(loss)) {
            AppLog.write(app, appString(R.string.log_bypass_kept_off))
            manualOff()
        }
    }

    private fun currentLoss(loss: ThermalLoss) = loss.ticket == generation() &&
            prefs.getString("phase", null) in setOf("pending", "notified")

    fun finishEnable(ticket: Long, verified: Boolean, reason: String? = null) = synchronized(lock) {
        val phase = prefs.getString("phase", null)
        if (ticket == generation() && phase in setOf("enabling", "recovering")) {
            val next = if (verified) "armed" else if (phase == "recovering") "pending" else "off"
            prefs.edit {
                putString("phase", next)
                if (verified) remove("reason") else if (reason != null) putString("reason", reason)
            }
            inFlightEnable = null
            AppLog.write(app, if (verified) appString(R.string.log_bypass_on) else appString(R.string.log_bypass_unconfirmed))
        }
    }

    fun manualOff() { synchronized(lock) { transition("off") } }

    private fun transition(phase: String, reason: String? = null): Long {
        val next = generation() + 1
        inFlightEnable = null
        prefs.edit { putLong("generation", next); putString("phase", phase); putString("reason", reason) }
        MonitorNotifications.dismissLoss(app)
        clearWarning()
        return next
    }

    private fun clearWarning() {
        if (prefs.contains("shownWarning")) {
            MonitorNotifications.dismissWarning(app)
            prefs.edit { remove("shownWarning") }
        }
    }

    private fun updateWarning(status: ThermalBypassState) {
        val token = status.pauseToken ?: status.warningToken
        val key = token?.let { if (status.pauseToken != null) "paused-$it" else it }
        if (key == null) {
            clearWarning()
        } else {
            val shown = prefs.getString("shownWarning", null)
            if (shown == key) return
            if (shown?.substringBeforeLast(':') == key.substringBeforeLast(':') &&
                (shown.substringAfterLast(':').toLongOrNull() ?: 0) >= (key.substringAfterLast(':').toLongOrNull() ?: 0)) return
            if (!MonitorNotifications.warning(app, status, token)) return
            prefs.edit { putString("shownWarning", key) }
            AppLog.write(app, status.heatWarning?.let(::heatWarningText) ?: appString(R.string.log_pause))
        }
    }

    fun observe(ticket: Long, status: ThermalBypassState?,
                notify: (String?) -> Boolean = { MonitorNotifications.loss(app, it) }) = synchronized(lock) {
        if (ticket != generation()) return@synchronized
        val phase = prefs.getString("phase", null)
        // Only a live session owned by the controller can set the pre-upgrade baseline.
        if (status?.supported == true) {
            if (status.pauseToken != null) {
                if (phase != "paused") transition("paused")
                updateWarning(status)
                return@synchronized
            }
            if (ThermalLoss.isIntentionalStop(status.lastTripMessage)) {
                if (phase != "off") manualOff()
                return@synchronized
            }
        }
        val interruptedEnable = phase in setOf("enabling", "recovering") && inFlightEnable != ticket
        if (phase in setOf("pending", "notified", "paused") && status?.active == true) {
            transition("armed")
        } else if ((phase == null || interruptedEnable) && status?.active == true) {
            prefs.edit { putString("phase", "armed") }
        } else if (phase == "enabling" && inFlightEnable != ticket && status?.supported == true && !status.active) {
            // The process died during enable and the system now reports bypass inactive.
            prefs.edit { putString("phase", "off") }
        } else if ((phase in setOf("armed", "paused") || (phase == "recovering" && interruptedEnable)) && status != null && status.supported && !status.active) {
            val reason = status.lastTripMessage ?: prefs.getString("reason", null)
            prefs.edit { putString("phase", "pending"); putString("reason", reason) }
            AppLog.write(app, appString(R.string.log_bypass_stopped))
            AppLog.write(app, reason ?: appString(R.string.log_no_reason))
        }
        if (status?.supported == true) updateWarning(status)
        if (prefs.getString("phase", null) == "pending" && notify(prefs.getString("reason", null))) {
            prefs.edit { putString("phase", "notified") }
            AppLog.write(app, appString(R.string.log_alert_shown))
        }
    }

    private companion object {
        val lock = Any()
        var inFlightEnable: Long? = null
    }
}
