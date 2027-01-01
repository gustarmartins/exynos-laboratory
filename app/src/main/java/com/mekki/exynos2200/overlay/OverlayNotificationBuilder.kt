package com.mekki.exynos2200.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.mekki.exynos2200.MainActivity
import com.mekki.exynos2200.R
import com.mekki.exynos2200.perf.ClusterPowerReading
import com.mekki.exynos2200.perf.PowerTelemetrySnapshot

/**
 * Pure signature-dedup + minimum-interval throttle gate for live notifications.
 * Prevents SystemUI Binder churn when formatted telemetry has not changed or is within
 * [OverlayConfig.notificationMinIntervalMs], while allowing immediate updates on
 * control/mode transitions (`force = true`).
 */
internal class NotificationThrottleGate {
    var lastSignature: String? = null
        private set
    var lastPostMs: Long = Long.MIN_VALUE
        private set
    var nextChipPageIndex: Int = 0
        private set
    var currentDisplayChipPageIndex: Int = 0
        private set

    fun shouldPost(
        signature: String,
        nowMs: Long,
        minIntervalMs: Int,
        force: Boolean = false,
    ): Boolean {
        if (force) return true
        if (signature == lastSignature) return false
        if (lastPostMs != Long.MIN_VALUE && (nowMs - lastPostMs) < minIntervalMs.toLong()) {
            return false
        }
        return true
    }

    fun recordPosted(signature: String, nowMs: Long, advanceChipPage: Boolean = false) {
        lastSignature = signature
        lastPostMs = nowMs
        currentDisplayChipPageIndex = nextChipPageIndex
        if (advanceChipPage) {
            nextChipPageIndex = (nextChipPageIndex + 1) and 0x7FFFFFFF
        }
    }

    fun resetChipPage() {
        nextChipPageIndex = 0
        currentDisplayChipPageIndex = 0
    }

    fun reset() {
        lastSignature = null
        lastPostMs = Long.MIN_VALUE
        nextChipPageIndex = 0
        currentDisplayChipPageIndex = 0
    }
}

internal object OverlayNotificationBuilder {
    const val NOTIFICATION_ID = 2210
    const val CHANNEL_QUIET = "exynos_live_telemetry_quiet"
    const val CHANNEL_LIVE_CHIP = "exynos_live_telemetry_chip"

    private const val REQ_OPEN_SETTINGS = 2210
    private const val REQ_TOGGLE_PAUSE = 2211
    private const val REQ_TOGGLE_OVERLAY = 2212
    private const val REQ_STOP = 2213

    @Volatile
    private var channelsCreated = false

    private fun manager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    internal fun resetForTests() {
        channelsCreated = false
    }

    fun channelFor(style: OverlayNotificationStyle): String = when (style) {
        OverlayNotificationStyle.LIVE_CHIP_PROMOTED -> CHANNEL_LIVE_CHIP
        OverlayNotificationStyle.STANDARD_ONGOING,
        OverlayNotificationStyle.OFF,
        -> CHANNEL_QUIET
    }

    fun ensureChannels(context: Context) {
        if (channelsCreated) return
        val nm = manager(context)
        val quiet = NotificationChannel(
            CHANNEL_QUIET,
            "Live telemetry (quiet)",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Silent ongoing telemetry readout and floating overlay service status."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        val liveChip = NotificationChannel(
            CHANNEL_LIVE_CHIP,
            "Live telemetry chip (Android 16)",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Silent status-bar Live Updates chip for Exynos 2200 power and thermals."
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        nm.createNotificationChannel(quiet)
        nm.createNotificationChannel(liveChip)
        channelsCreated = true
    }

    fun canPost(context: Context, channelId: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val nm = manager(context)
        if (!nm.areNotificationsEnabled()) return false
        val ch = nm.getNotificationChannel(channelId)
        return ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun buildAnchor(
        context: Context,
        config: OverlayConfig,
        paused: Boolean = false,
        overlayHidden: Boolean = false,
    ): Notification {
        ensureChannels(context)
        val channelId = channelFor(config.notificationStyle)
        val title = when {
            paused -> "Exynos Telemetry (Paused)"
            config.overlayEnabled && config.notificationStyle == OverlayNotificationStyle.OFF ->
                "Floating telemetry overlay active"
            else -> "Exynos Telemetry"
        }
        val body = when {
            paused -> "Sampling paused · Tap Resume or open settings"
            config.overlayEnabled && config.notificationStyle == OverlayNotificationStyle.OFF ->
                "Tap to customize floating overlay or stop"
            else -> "Collecting live hardware telemetry..."
        }
        val shortText = if (paused) "Paused" else "Exynos"
        return buildInternal(
            context = context,
            channelId = channelId,
            config = config,
            title = title,
            body = body,
            shortCriticalText = shortText,
            paused = paused,
            overlayHidden = overlayHidden,
        )
    }

    fun computeSignature(
        channelId: String,
        title: String,
        body: String,
        shortCriticalText: String?,
        paused: Boolean,
        overlayEnabled: Boolean,
        overlayHidden: Boolean,
        promoted: Boolean,
    ): String = buildString(128) {
        append(channelId).append('|')
        append(if (promoted) 'P' else 'S').append('|')
        append(if (paused) '1' else '0')
        append(if (overlayEnabled) '1' else '0')
        append(if (overlayHidden) '1' else '0').append('|')
        append(shortCriticalText.orEmpty()).append('|')
        append(title).append('|')
        append(body)
    }

    fun buildForSnapshot(
        context: Context,
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
        paused: Boolean = false,
        overlayHidden: Boolean = false,
        chipPageIndex: Int = 0,
    ): Pair<String, Notification> {
        ensureChannels(context)
        val channelId = channelFor(config.notificationStyle)
        val promoted = config.notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED

        val title: String
        val body: String
        val shortText: String?

        if (config.notificationStyle == OverlayNotificationStyle.OFF) {
            title = if (paused) "Floating overlay paused" else "Floating telemetry overlay active"
            body = if (paused) {
                "Sampling paused · Tap Resume to continue"
            } else {
                "Tap to configure overlay layout, metrics, or stop"
            }
            shortText = null
        } else if (paused) {
            title = "Exynos Telemetry (Paused)"
            body = OverlayMetricsFormatter.formatNotificationBody(snapshot, config, clusterAttribution)
            shortText = "Paused"
        } else {
            title = OverlayMetricsFormatter.formatNotificationTitle(snapshot, config, clusterAttribution)
            body = OverlayMetricsFormatter.formatNotificationBody(snapshot, config, clusterAttribution)
            shortText = if (promoted) {
                OverlayMetricsFormatter.formatShortCriticalText(
                    snapshot = snapshot,
                    config = config,
                    clusterAttribution = clusterAttribution,
                    pageIndex = chipPageIndex,
                )
            } else {
                null
            }
        }

        val signature = computeSignature(
            channelId = channelId,
            title = title,
            body = body,
            shortCriticalText = shortText,
            paused = paused,
            overlayEnabled = config.overlayEnabled,
            overlayHidden = overlayHidden,
            promoted = promoted,
        )
        val notification = buildInternal(
            context = context,
            channelId = channelId,
            config = config,
            title = title,
            body = body,
            shortCriticalText = shortText,
            paused = paused,
            overlayHidden = overlayHidden,
        )
        return signature to notification
    }

    @SuppressLint("MissingPermission")
    fun notifyIfChanged(
        context: Context,
        gate: NotificationThrottleGate,
        snapshot: PowerTelemetrySnapshot,
        config: OverlayConfig,
        clusterAttribution: Map<String, ClusterPowerReading> = emptyMap(),
        paused: Boolean = false,
        overlayHidden: Boolean = false,
        nowMs: Long = SystemClock.elapsedRealtime(),
        force: Boolean = false,
    ): Boolean {
        val channelId = channelFor(config.notificationStyle)
        ensureChannels(context)
        val promotedActive = config.notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED && !paused
        val pages = if (promotedActive) {
            OverlayMetricsFormatter.formatChipPages(snapshot, config, clusterAttribution)
        } else {
            emptyList()
        }
        val multiPage = pages.size > 1
        val pageIndex = if (multiPage) gate.nextChipPageIndex else 0
        val (signature, notification) = buildForSnapshot(
            context = context,
            snapshot = snapshot,
            config = config,
            clusterAttribution = clusterAttribution,
            paused = paused,
            overlayHidden = overlayHidden,
            chipPageIndex = pageIndex,
        )
        if (!gate.shouldPost(signature, nowMs, config.notificationMinIntervalMs, force = force)) {
            return false
        }
        if (!canPost(context, channelId)) return false
        return try {
            manager(context).notify(NOTIFICATION_ID, notification)
            gate.recordPosted(signature, nowMs, advanceChipPage = multiPage)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun buildInternal(
        context: Context,
        channelId: String,
        config: OverlayConfig,
        title: String,
        body: String,
        shortCriticalText: String?,
        paused: Boolean,
        overlayHidden: Boolean,
    ): Notification {
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_perf_tile)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(openOverlaySettingsPendingIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (config.notificationStyle == OverlayNotificationStyle.LIVE_CHIP_PROMOTED) {
            builder.setRequestPromotedOngoing(true)
            val critical = (shortCriticalText ?: "Exynos")
                .take(config.liveChipSize.maxChars)
            builder.setShortCriticalText(critical)
        }

        builder.addAction(
            0,
            if (paused) "Resume" else "Pause",
            serviceActionPendingIntent(context, REQ_TOGGLE_PAUSE, TelemetryOverlayService.ACTION_TOGGLE_PAUSE),
        )
        if (config.overlayEnabled) {
            builder.addAction(
                0,
                if (overlayHidden) "Show" else "Hide",
                serviceActionPendingIntent(
                    context,
                    REQ_TOGGLE_OVERLAY,
                    TelemetryOverlayService.ACTION_TOGGLE_OVERLAY_VISIBILITY,
                ),
            )
        }
        builder.addAction(
            0,
            "Stop",
            serviceActionPendingIntent(context, REQ_STOP, TelemetryOverlayService.ACTION_STOP),
        )

        return builder.build()
    }

    internal fun openOverlaySettingsPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(TelemetryOverlayController.EXTRA_OPEN_OVERLAY_SETTINGS, true)
        }
        return PendingIntent.getActivity(
            context,
            REQ_OPEN_SETTINGS,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun serviceActionPendingIntent(
        context: Context,
        requestCode: Int,
        action: String,
    ): PendingIntent {
        val intent = Intent(context, TelemetryOverlayService::class.java).setAction(action)
        return PendingIntent.getForegroundService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
