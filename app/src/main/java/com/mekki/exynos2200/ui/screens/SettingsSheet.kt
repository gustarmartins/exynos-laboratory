package com.mekki.exynos2200.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mekki.exynos2200.BuildConfig
import com.mekki.exynos2200.R
import com.mekki.exynos2200.overlay.OverlayNotificationStyle
import com.mekki.exynos2200.overlay.OverlayPreferences
import com.mekki.exynos2200.perf.ExynosPerfUiState
import com.mekki.exynos2200.perf.ModuleInstaller
import com.mekki.exynos2200.ui.guide.guideSettingsTitle
import com.mekki.exynos2200.ui.theme.LocalExynosColors
import com.mekki.exynos2200.ui.theme.PollingInterval
import com.mekki.exynos2200.ui.theme.ThemeController
import com.mekki.exynos2200.ui.theme.ThemeMode

private const val REPO_URL = "https://github.com/gustarmartins/exynos-2200-perflab"
private const val ISSUES_URL = "$REPO_URL/issues"

private val THIRD_PARTY_NOTICES = listOf(
    R.string.license_compose_name to R.string.license_compose_notice,
    R.string.license_kotlin_name to R.string.license_kotlin_notice,
    R.string.license_libsu_name to R.string.license_libsu_notice,
    R.string.license_robolectric_name to R.string.license_robolectric_notice,
    R.string.license_android_name to R.string.license_android_notice,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    state: ExynosPerfUiState,
    onDismiss: () -> Unit,
    onExportModule: () -> Unit,
    onInstallModule: () -> Unit,
    onActivateModule: () -> Unit,
    onRestartDevice: () -> Unit,
    onPollingInterval: (PollingInterval) -> Unit,
    onRestoreDefaults: (resetSamsung: Boolean) -> Unit,
    onOpenGuide: () -> Unit = {},
    onOpenOverlaySettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val colors = LocalExynosColors.current
    val overlayConfig by OverlayPreferences.observe(context).collectAsStateWithLifecycle()
    val moduleBusy = "module-install" in state.busyControls
    var showInstallConfirm by remember { mutableStateOf(false) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var resetSamsungChecked by remember { mutableStateOf(false) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var showNoticesDialog by remember { mutableStateOf(false) }

    fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(context, resources.getString(R.string.settings_toast_open_link_failed), Toast.LENGTH_SHORT).show()
        }
    }

    fun openModuleZipInManager() {
        ModuleInstaller.prepareShareUri(context).onSuccess { uri ->
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/zip")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(viewIntent, resources.getString(R.string.settings_chooser_open_zip))
            runCatching { context.startActivity(chooser) }.onFailure {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(sendIntent, resources.getString(R.string.settings_chooser_send_zip)))
                }.onFailure {
                    Toast.makeText(context, resources.getString(R.string.settings_toast_no_zip_app), Toast.LENGTH_SHORT).show()
                }
            }
        }.onFailure {
            Toast.makeText(
                context,
                resources.getString(R.string.settings_toast_prepare_zip_failed, it.message.orEmpty()),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    if (showInstallConfirm) {
        AlertDialog(
            onDismissRequest = { showInstallConfirm = false },
            title = { Text(stringResource(R.string.settings_install_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_module_desc_absent))
                    Text(
                        stringResource(R.string.settings_install_dialog_reboot_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showInstallConfirm = false
                    onInstallModule()
                }) { Text(stringResource(R.string.action_install)) }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirm = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (showRestoreConfirm) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            title = { Text(stringResource(R.string.settings_restore_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.settings_restore_dialog_body))
                    if (state.samsung.isSamsung) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(checked = resetSamsungChecked, onCheckedChange = { resetSamsungChecked = it })
                            Text(
                                stringResource(R.string.settings_restore_dialog_samsung),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showRestoreConfirm = false
                    onRestoreDefaults(resetSamsungChecked)
                    onDismiss()
                }) { Text(stringResource(R.string.action_restore)) }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirm = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text(stringResource(R.string.settings_license_dialog_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.license_mit), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) { Text(stringResource(R.string.action_close)) }
            },
        )
    }

    if (showNoticesDialog) {
        AlertDialog(
            onDismissRequest = { showNoticesDialog = false },
            title = { Text(stringResource(R.string.settings_notices_dialog_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    THIRD_PARTY_NOTICES.forEach { (name, desc) ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(name), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showNoticesDialog = false }) { Text(stringResource(R.string.action_close)) }
            },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
            MonitorSettings()

            Surface(
                onClick = onOpenOverlaySettings,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings-open-overlay"),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.settings_overlay_section_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = if (overlayConfig.isAnyMonitorActive) colors.accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                stringResource(R.string.settings_overlay_entry_title),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                stringResource(R.string.settings_overlay_entry_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val overlayActive = overlayConfig.overlayEnabled
                            val notifActive = overlayConfig.notificationStyle != OverlayNotificationStyle.OFF
                            val statusText = when {
                                overlayActive && notifActive ->
                                    stringResource(R.string.settings_overlay_status_both)
                                overlayActive ->
                                    stringResource(
                                        R.string.settings_overlay_status_overlay,
                                        stringResource(overlayLayoutLabelRes(overlayConfig.layoutStyle)),
                                    )
                                notifActive ->
                                    stringResource(
                                        R.string.settings_overlay_status_notification,
                                        stringResource(overlayNotificationShortLabelRes(overlayConfig.notificationStyle)),
                                    )
                                else -> stringResource(R.string.settings_overlay_status_off)
                            }
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (overlayConfig.isAnyMonitorActive) {
                                    colors.accentContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                },
                            ) {
                                Text(
                                    statusText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (overlayConfig.isAnyMonitorActive) colors.accent else colors.muted,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Icon(
                            Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            ShareAppLogButton()

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.settings_module_title), style = MaterialTheme.typography.titleSmall)
                        val badgeText = when {
                            state.module.active && state.module.pendingReboot ->
                                stringResource(R.string.settings_module_badge_update)
                            state.module.outdated ->
                                stringResource(R.string.settings_module_badge_outdated, state.module.version.orEmpty(), BuildConfig.MODULE_VERSION)
                            state.module.active ->
                                stringResource(R.string.settings_module_badge_active, state.module.version ?: "").trim()
                            state.module.pendingReboot ->
                                stringResource(R.string.settings_module_badge_staged)
                            state.module.installed ->
                                stringResource(R.string.settings_module_badge_disabled)
                            else -> stringResource(R.string.settings_module_badge_absent)
                        }
                        val badgeColor = when {
                            state.module.active && !state.module.pendingReboot && !state.module.outdated -> colors.success
                            state.module.pendingReboot || state.module.installed -> colors.warning
                            else -> colors.muted
                        }
                        Text(badgeText, style = MaterialTheme.typography.labelMedium, color = badgeColor)
                    }
                    if (!state.module.active && !state.module.pendingReboot) {
                        Text(
                            stringResource(R.string.settings_module_desc_absent),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = ::openModuleZipInManager) {
                            Text(stringResource(R.string.settings_module_open_zip))
                        }
                        OutlinedButton(onClick = onExportModule) {
                            Text(stringResource(R.string.settings_module_export_zip))
                        }
                        if (state.isRootReady) {
                            Button(enabled = !moduleBusy, onClick = { showInstallConfirm = true }) {
                                Text(
                                    stringResource(
                                        when {
                                            state.module.outdated -> R.string.action_update
                                            state.module.installed || state.module.pendingReboot ->
                                                R.string.settings_module_reinstall_cli
                                            else -> R.string.settings_module_flash_cli
                                        },
                                    ),
                                )
                            }
                        }
                    }
                    state.moduleExportStatus?.let { status ->
                        Text(status, style = MaterialTheme.typography.bodySmall, color = colors.accent)
                    }
                    if (state.module.pendingReboot && state.isRootReady) {
                        Text(
                            stringResource(R.string.settings_module_reboot_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(enabled = !moduleBusy, onClick = onActivateModule) {
                                Text(stringResource(R.string.settings_module_activate))
                            }
                            OutlinedButton(enabled = !moduleBusy, onClick = onRestartDevice) {
                                Text(stringResource(R.string.settings_module_full_reboot))
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.settings_polling_title), style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PollingInterval.entries.forEach { interval ->
                            FilterChip(
                                selected = ThemeController.pollingInterval == interval,
                                onClick = { onPollingInterval(interval) },
                                label = { Text(stringResource(interval.labelRes)) },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.settings_polling_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.settings_appearance_title), style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            val modeLabel = when (mode) {
                                ThemeMode.AUTO -> stringResource(R.string.settings_theme_auto)
                                ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                                ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                            }
                            FilterChip(
                                selected = ThemeController.mode == mode,
                                onClick = { ThemeController.setMode(context, mode) },
                                label = { Text(modeLabel) },
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_dynamic_color_title), style = MaterialTheme.typography.bodyMedium)
                        }
                        Switch(
                            checked = ThemeController.dynamicColor,
                            onCheckedChange = { ThemeController.setDynamicColor(context, it) },
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = { showRestoreConfirm = true },
                enabled = state.isRootReady,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.settings_restore_defaults))
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.settings_about_title), style = MaterialTheme.typography.titleSmall)
                    guideSettingsTitle()?.let { title ->
                        SettingsLinkRow(
                            icon = Icons.AutoMirrored.Outlined.MenuBook,
                            title = title,
                            onClick = onOpenGuide,
                        )
                    }
                    SettingsLinkRow(
                        icon = Icons.Outlined.Code,
                        title = stringResource(R.string.settings_about_source_title),
                        trailingExternal = true,
                        onClick = { openUrl(REPO_URL) },
                    )
                    SettingsLinkRow(
                        icon = Icons.Outlined.BugReport,
                        title = stringResource(R.string.settings_about_issues_title),
                        trailingExternal = true,
                        onClick = { openUrl(ISSUES_URL) },
                    )
                    SettingsLinkRow(
                        icon = Icons.Outlined.Gavel,
                        title = stringResource(R.string.settings_about_license_title),
                        onClick = { showLicenseDialog = true },
                    )
                    SettingsLinkRow(
                        icon = Icons.Outlined.Description,
                        title = stringResource(R.string.settings_about_notices_title),
                        onClick = { showNoticesDialog = true },
                    )
                }
            }

            HorizontalDivider()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        R.string.settings_footer_version,
                        BuildConfig.VERSION_NAME,
                        BuildConfig.VERSION_CODE,
                        state.deviceLabel.ifBlank { Build.MODEL },
                        state.socLabel.ifBlank { Build.SOC_MODEL },
                        Build.VERSION.RELEASE,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingsLinkRow(
    icon: ImageVector,
    title: String,
    trailingExternal: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (trailingExternal) {
            Icon(
                Icons.AutoMirrored.Outlined.OpenInNew,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
