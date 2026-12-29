@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.BackupHealthIssueKind
import com.mysmsapp.privatesms.core.model.BackupHealthLevel
import com.mysmsapp.privatesms.core.model.BackupHealthSnapshot
import com.mysmsapp.privatesms.core.model.OemSkin

object SettingsSystemHealthTestTags {
    const val CHECKLIST_SECTION = "settings_system_health_checklist_section"
    const val SUMMARY_BADGE = "settings_system_health_summary_badge"
    const val REFRESH_BUTTON = "settings_system_health_refresh_button"
    const val HUB_WARNING_BADGE = "settings_system_health_hub_warning_badge"

    fun checkRow(id: SystemHealthCheckId): String = "settings_system_health_row_${id.diagnosticsKey}"

    fun checkBadge(id: SystemHealthCheckId): String = "settings_system_health_badge_${id.diagnosticsKey}"

    fun fixButton(id: SystemHealthCheckId): String = "settings_system_health_fix_${id.diagnosticsKey}"
}

enum class SystemHealthCheckId(
    val diagnosticsKey: String,
) {
    DEFAULT_SMS_ROLE("default_sms_role"),
    NOTIFICATIONS("notifications"),
    BATTERY_OPTIMIZATION("battery_optimization"),
    EXACT_ALARMS("exact_alarms"),
    CONTACTS_PERMISSION("contacts_permission"),
    BACKUP_HEALTH("backup_health"),
}

enum class SystemHealthSeverity {
    PASS,
    WARNING,
    CRITICAL,
}

enum class SystemHealthDetailCode {
    DEFAULT_SMS_ACTIVE,
    DEFAULT_SMS_MISSING,
    NOTIFICATIONS_OK,
    NOTIFICATIONS_PERMISSION_DENIED,
    NOTIFICATIONS_CHANNELS_MUTED,
    BATTERY_EXEMPTED,
    BATTERY_RESTRICTED,
    BATTERY_UNKNOWN,
    EXACT_ALARMS_ALLOWED,
    EXACT_ALARMS_NOT_RESTRICTED_PRE_S,
    EXACT_ALARMS_DENIED,
    CONTACTS_GRANTED,
    CONTACTS_DENIED,
    BACKUP_HEALTHY,
    BACKUP_PERMISSION_EXPIRED,
    BACKUP_SCHEDULED_FAILED,
    BACKUP_FOLDER_NOT_CONFIGURED,
    BACKUP_NEVER_VERIFIED,
    BACKUP_OVERDUE,
}

enum class SystemHealthRemediationAction {
    REQUEST_DEFAULT_SMS_ROLE,
    OPEN_NOTIFICATION_SETTINGS,
    OPEN_CHANNEL_SETTINGS,
    OPEN_BATTERY_SETTINGS,
    REQUEST_EXACT_ALARM,
    REQUEST_CONTACTS_PERMISSION,
    OPEN_CONTACTS_APP_INFO,
    OPEN_BACKUP_SCREEN,
}

data class SystemHealthCheckItem(
    val id: SystemHealthCheckId,
    val severity: SystemHealthSeverity,
    val detailCode: SystemHealthDetailCode,
    val remediationAction: SystemHealthRemediationAction? = null,
    val mutedChannelId: String? = null,
    val mutedChannelCount: Int = 0,
) {
    val isPassing: Boolean
        get() = severity == SystemHealthSeverity.PASS
}

data class SystemHealthChecklistState(
    val items: List<SystemHealthCheckItem>,
) {
    val warningCount: Int
        get() = items.count { !it.isPassing }

    val criticalCount: Int
        get() = items.count { it.severity == SystemHealthSeverity.CRITICAL }

    val allPassing: Boolean
        get() = warningCount == 0

    fun itemFor(id: SystemHealthCheckId): SystemHealthCheckItem? = items.firstOrNull { it.id == id }

    fun isPassing(id: SystemHealthCheckId): Boolean = itemFor(id)?.isPassing == true
}

/**
 * Pure, offline evaluator aggregating all six live system health signals into a shared
 * read-only [SystemHealthChecklistState] with explicit Android API-level guards.
 */
object SystemHealthEvaluator {
    @Suppress("LongParameterList")
    fun evaluate(
        isSmsRoleHeld: Boolean,
        isNotificationsGranted: Boolean,
        notificationChannels: List<NotificationChannelStatus>,
        simNotificationChannels: List<NotificationChannelStatus> = emptyList(),
        perSimNotificationChannelsEnabled: Boolean = false,
        batteryOptimizationStatus: BatteryOptimizationStatus,
        canScheduleExactAlarms: Boolean,
        isContactsGranted: Boolean,
        hasRequestedContactsPermission: Boolean = false,
        backupHealth: BackupHealthSnapshot = BackupHealthSnapshot(),
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): SystemHealthChecklistState =
        SystemHealthChecklistState(
            items =
                listOf(
                    evaluateDefaultSmsRole(isSmsRoleHeld),
                    evaluateNotifications(
                        isNotificationsGranted = isNotificationsGranted,
                        notificationChannels = notificationChannels,
                        simNotificationChannels = simNotificationChannels,
                        perSimNotificationChannelsEnabled = perSimNotificationChannelsEnabled,
                        sdkInt = sdkInt,
                    ),
                    evaluateBatteryOptimization(batteryOptimizationStatus),
                    evaluateExactAlarms(
                        canScheduleExactAlarms = canScheduleExactAlarms,
                        sdkInt = sdkInt,
                    ),
                    evaluateContactsPermission(
                        isContactsGranted = isContactsGranted,
                        hasRequestedContactsPermission = hasRequestedContactsPermission,
                    ),
                    evaluateBackupHealth(backupHealth),
                ),
        )

    private fun evaluateDefaultSmsRole(isSmsRoleHeld: Boolean): SystemHealthCheckItem =
        if (isSmsRoleHeld) {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.DEFAULT_SMS_ROLE,
                severity = SystemHealthSeverity.PASS,
                detailCode = SystemHealthDetailCode.DEFAULT_SMS_ACTIVE,
            )
        } else {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.DEFAULT_SMS_ROLE,
                severity = SystemHealthSeverity.CRITICAL,
                detailCode = SystemHealthDetailCode.DEFAULT_SMS_MISSING,
                remediationAction = SystemHealthRemediationAction.REQUEST_DEFAULT_SMS_ROLE,
            )
        }

    private fun evaluateNotifications(
        isNotificationsGranted: Boolean,
        notificationChannels: List<NotificationChannelStatus>,
        simNotificationChannels: List<NotificationChannelStatus>,
        perSimNotificationChannelsEnabled: Boolean,
        sdkInt: Int,
    ): SystemHealthCheckItem {
        val requiresRuntimePermission = sdkInt >= Build.VERSION_CODES.TIRAMISU
        if (requiresRuntimePermission && !isNotificationsGranted) {
            return SystemHealthCheckItem(
                id = SystemHealthCheckId.NOTIFICATIONS,
                severity = SystemHealthSeverity.CRITICAL,
                detailCode = SystemHealthDetailCode.NOTIFICATIONS_PERMISSION_DENIED,
                remediationAction = SystemHealthRemediationAction.OPEN_NOTIFICATION_SETTINGS,
            )
        }
        val activeChannels =
            if (perSimNotificationChannelsEnabled) {
                notificationChannels + simNotificationChannels
            } else {
                notificationChannels
            }
        val mutedChannels = activeChannels.filter { it.isMuted }
        if (mutedChannels.isNotEmpty()) {
            return SystemHealthCheckItem(
                id = SystemHealthCheckId.NOTIFICATIONS,
                severity = SystemHealthSeverity.WARNING,
                detailCode = SystemHealthDetailCode.NOTIFICATIONS_CHANNELS_MUTED,
                remediationAction = SystemHealthRemediationAction.OPEN_CHANNEL_SETTINGS,
                mutedChannelId = mutedChannels.first().channelId,
                mutedChannelCount = mutedChannels.size,
            )
        }
        return SystemHealthCheckItem(
            id = SystemHealthCheckId.NOTIFICATIONS,
            severity = SystemHealthSeverity.PASS,
            detailCode = SystemHealthDetailCode.NOTIFICATIONS_OK,
        )
    }

    private fun evaluateBatteryOptimization(status: BatteryOptimizationStatus): SystemHealthCheckItem =
        when (status) {
            BatteryOptimizationStatus.EXEMPTED ->
                SystemHealthCheckItem(
                    id = SystemHealthCheckId.BATTERY_OPTIMIZATION,
                    severity = SystemHealthSeverity.PASS,
                    detailCode = SystemHealthDetailCode.BATTERY_EXEMPTED,
                )
            BatteryOptimizationStatus.RESTRICTED ->
                SystemHealthCheckItem(
                    id = SystemHealthCheckId.BATTERY_OPTIMIZATION,
                    severity = SystemHealthSeverity.WARNING,
                    detailCode = SystemHealthDetailCode.BATTERY_RESTRICTED,
                    remediationAction = SystemHealthRemediationAction.OPEN_BATTERY_SETTINGS,
                )
            BatteryOptimizationStatus.UNKNOWN ->
                SystemHealthCheckItem(
                    id = SystemHealthCheckId.BATTERY_OPTIMIZATION,
                    severity = SystemHealthSeverity.WARNING,
                    detailCode = SystemHealthDetailCode.BATTERY_UNKNOWN,
                    remediationAction = SystemHealthRemediationAction.OPEN_BATTERY_SETTINGS,
                )
        }

    private fun evaluateExactAlarms(
        canScheduleExactAlarms: Boolean,
        sdkInt: Int,
    ): SystemHealthCheckItem {
        if (sdkInt < Build.VERSION_CODES.S) {
            return SystemHealthCheckItem(
                id = SystemHealthCheckId.EXACT_ALARMS,
                severity = SystemHealthSeverity.PASS,
                detailCode = SystemHealthDetailCode.EXACT_ALARMS_NOT_RESTRICTED_PRE_S,
            )
        }
        return if (canScheduleExactAlarms) {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.EXACT_ALARMS,
                severity = SystemHealthSeverity.PASS,
                detailCode = SystemHealthDetailCode.EXACT_ALARMS_ALLOWED,
            )
        } else {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.EXACT_ALARMS,
                severity = SystemHealthSeverity.WARNING,
                detailCode = SystemHealthDetailCode.EXACT_ALARMS_DENIED,
                remediationAction = SystemHealthRemediationAction.REQUEST_EXACT_ALARM,
            )
        }
    }

    private fun evaluateContactsPermission(
        isContactsGranted: Boolean,
        hasRequestedContactsPermission: Boolean,
    ): SystemHealthCheckItem =
        if (isContactsGranted) {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.CONTACTS_PERMISSION,
                severity = SystemHealthSeverity.PASS,
                detailCode = SystemHealthDetailCode.CONTACTS_GRANTED,
            )
        } else {
            SystemHealthCheckItem(
                id = SystemHealthCheckId.CONTACTS_PERMISSION,
                severity = SystemHealthSeverity.WARNING,
                detailCode = SystemHealthDetailCode.CONTACTS_DENIED,
                remediationAction =
                    if (hasRequestedContactsPermission) {
                        SystemHealthRemediationAction.OPEN_CONTACTS_APP_INFO
                    } else {
                        SystemHealthRemediationAction.REQUEST_CONTACTS_PERMISSION
                    },
            )
        }

    private fun evaluateBackupHealth(snapshot: BackupHealthSnapshot): SystemHealthCheckItem {
        if (snapshot.level == BackupHealthLevel.HEALTHY) {
            return SystemHealthCheckItem(
                id = SystemHealthCheckId.BACKUP_HEALTH,
                severity = SystemHealthSeverity.PASS,
                detailCode = SystemHealthDetailCode.BACKUP_HEALTHY,
            )
        }
        val severity =
            when (snapshot.level) {
                BackupHealthLevel.CRITICAL -> SystemHealthSeverity.CRITICAL
                BackupHealthLevel.WARNING -> SystemHealthSeverity.WARNING
                BackupHealthLevel.HEALTHY -> SystemHealthSeverity.PASS
            }
        val detailCode =
            when (snapshot.issueKind) {
                BackupHealthIssueKind.FOLDER_PERMISSION_EXPIRED -> SystemHealthDetailCode.BACKUP_PERMISSION_EXPIRED
                BackupHealthIssueKind.SCHEDULED_RUN_FAILED -> SystemHealthDetailCode.BACKUP_SCHEDULED_FAILED
                BackupHealthIssueKind.FOLDER_NOT_CONFIGURED -> SystemHealthDetailCode.BACKUP_FOLDER_NOT_CONFIGURED
                BackupHealthIssueKind.NEVER_VERIFIED -> SystemHealthDetailCode.BACKUP_NEVER_VERIFIED
                BackupHealthIssueKind.OVERDUE -> SystemHealthDetailCode.BACKUP_OVERDUE
                BackupHealthIssueKind.NONE -> SystemHealthDetailCode.BACKUP_OVERDUE
            }
        return SystemHealthCheckItem(
            id = SystemHealthCheckId.BACKUP_HEALTH,
            severity = severity,
            detailCode = detailCode,
            remediationAction = SystemHealthRemediationAction.OPEN_BACKUP_SCREEN,
        )
    }
}

@Composable
internal fun SettingsHubHealthWarningBadge(
    warningCount: Int,
    hasCritical: Boolean,
    modifier: Modifier = Modifier,
) {
    if (warningCount <= 0) return
    val badgeText = pluralStringResource(R.plurals.settings_health_hub_badge_count, warningCount, warningCount)
    val badgeCd = stringResource(R.string.settings_health_hub_badge_cd, badgeText)
    val containerColor =
        if (hasCritical) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.tertiaryContainer
        }
    val contentColor =
        if (hasCritical) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onTertiaryContainer
        }
    Surface(
        modifier =
            modifier
                .testTag(SettingsSystemHealthTestTags.HUB_WARNING_BADGE)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = badgeCd
                },
        shape = CircleShape,
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (hasCritical) Icons.Filled.Error else Icons.Filled.WarningAmber,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun SettingsSystemHealthChecklistSection(
    checklist: SystemHealthChecklistState,
    selectedOemSkin: OemSkin,
    onRefreshClick: () -> Unit,
    onRestoreDefaultSmsClick: () -> Unit,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
    onOpenExactAlarmSettingsClick: () -> Unit,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    onOpenBackupClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    onOpenSmsParserTesterClick: (() -> Unit)? = null,
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsSystemHealthTestTags.CHECKLIST_SECTION),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SystemHealthChecklistHeader(
            checklist = checklist,
            onRefreshClick = onRefreshClick,
        )
        Text(
            text = stringResource(R.string.settings_health_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        checklist.items.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            SystemHealthChecklistRow(
                item = item,
                appName = appName,
                selectedOemSkin = selectedOemSkin,
                onFixClick =
                    resolveRemediationClick(
                        item = item,
                        onRestoreDefaultSmsClick = onRestoreDefaultSmsClick,
                        onOpenAppNotificationSettings = onOpenAppNotificationSettings,
                        onOpenChannelSettings = onOpenChannelSettings,
                        onOpenBatteryOptimizationSettingsClick = onOpenBatteryOptimizationSettingsClick,
                        onOpenExactAlarmSettingsClick = onOpenExactAlarmSettingsClick,
                        onRequestContactsPermissionClick = onRequestContactsPermissionClick,
                        onOpenContactsAppInfoClick = onOpenContactsAppInfoClick,
                        onOpenBackupClick = onOpenBackupClick,
                    ),
            )
        }

        if (onOpenSmsParserTesterClick != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OutlinedButton(
                onClick = onOpenSmsParserTesterClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsSmsParserTesterTestTags.OPEN_BUTTON),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_health_sms_parser_tester_action),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = stringResource(R.string.settings_health_sms_parser_tester_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemHealthChecklistHeader(
    checklist: SystemHealthChecklistState,
    onRefreshClick: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterVertically),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_health_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            SystemHealthSummaryPill(checklist = checklist)
        }
        val refreshCd = stringResource(R.string.settings_health_refresh_cd)
        OutlinedButton(
            onClick = onRefreshClick,
            modifier =
                Modifier
                    .align(Alignment.CenterVertically)
                    .heightIn(min = 48.dp)
                    .testTag(SettingsSystemHealthTestTags.REFRESH_BUTTON)
                    .semantics { contentDescription = refreshCd },
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.settings_health_refresh_cta),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun SystemHealthSummaryPill(checklist: SystemHealthChecklistState) {
    val summaryText =
        if (checklist.allPassing) {
            stringResource(R.string.settings_health_status_all_passing)
        } else {
            pluralStringResource(
                R.plurals.settings_health_status_warnings_count,
                checklist.warningCount,
                checklist.warningCount,
            )
        }
    val severity =
        when {
            checklist.criticalCount > 0 -> SystemHealthSeverity.CRITICAL
            checklist.warningCount > 0 -> SystemHealthSeverity.WARNING
            else -> SystemHealthSeverity.PASS
        }
    val style = systemHealthBadgeStyle(severity)
    Surface(
        modifier =
            Modifier
                .testTag(SettingsSystemHealthTestTags.SUMMARY_BADGE)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        shape = CircleShape,
        color = style.containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                tint = style.contentColor,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = style.contentColor,
            )
        }
    }
}

@Composable
private fun SystemHealthChecklistRow(
    item: SystemHealthCheckItem,
    appName: String,
    selectedOemSkin: OemSkin,
    onFixClick: (() -> Unit)?,
) {
    val style = systemHealthBadgeStyle(item.severity)
    val badgeLabel =
        when (item.severity) {
            SystemHealthSeverity.PASS -> stringResource(R.string.settings_health_badge_pass)
            SystemHealthSeverity.WARNING -> stringResource(R.string.settings_health_badge_warning)
            SystemHealthSeverity.CRITICAL -> stringResource(R.string.settings_health_badge_critical)
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(SettingsSystemHealthTestTags.checkRow(item.id))
                .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = systemHealthCheckTitle(item.id),
                modifier = Modifier.align(Alignment.CenterVertically),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.CenterVertically)
                        .testTag(SettingsSystemHealthTestTags.checkBadge(item.id))
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                shape = CircleShape,
                color = style.containerColor,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = style.icon,
                        contentDescription = null,
                        tint = style.contentColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = style.contentColor,
                    )
                }
            }
        }
        Text(
            text =
                systemHealthCheckExplanation(
                    item = item,
                    appName = appName,
                    selectedOemSkin = selectedOemSkin,
                ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val remediationAction = item.remediationAction
        if (remediationAction != null && onFixClick != null) {
            OutlinedButton(
                onClick = onFixClick,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SettingsSystemHealthTestTags.fixButton(item.id)),
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = systemHealthRemediationLabel(remediationAction),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
private fun resolveRemediationClick(
    item: SystemHealthCheckItem,
    onRestoreDefaultSmsClick: () -> Unit,
    onOpenAppNotificationSettings: () -> Unit,
    onOpenChannelSettings: (String) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
    onOpenExactAlarmSettingsClick: () -> Unit,
    onRequestContactsPermissionClick: () -> Unit,
    onOpenContactsAppInfoClick: () -> Unit,
    onOpenBackupClick: (() -> Unit)?,
): (() -> Unit)? =
    when (item.remediationAction) {
        SystemHealthRemediationAction.REQUEST_DEFAULT_SMS_ROLE -> onRestoreDefaultSmsClick
        SystemHealthRemediationAction.OPEN_NOTIFICATION_SETTINGS -> onOpenAppNotificationSettings
        SystemHealthRemediationAction.OPEN_CHANNEL_SETTINGS -> {
            val channelId = item.mutedChannelId
            if (channelId != null) {
                { onOpenChannelSettings(channelId) }
            } else {
                onOpenAppNotificationSettings
            }
        }
        SystemHealthRemediationAction.OPEN_BATTERY_SETTINGS -> onOpenBatteryOptimizationSettingsClick
        SystemHealthRemediationAction.REQUEST_EXACT_ALARM -> onOpenExactAlarmSettingsClick
        SystemHealthRemediationAction.REQUEST_CONTACTS_PERMISSION -> onRequestContactsPermissionClick
        SystemHealthRemediationAction.OPEN_CONTACTS_APP_INFO -> onOpenContactsAppInfoClick
        SystemHealthRemediationAction.OPEN_BACKUP_SCREEN -> onOpenBackupClick
        null -> null
    }

private data class SystemHealthBadgeStyle(
    val icon: ImageVector,
    val containerColor: Color,
    val contentColor: Color,
)

@Composable
private fun systemHealthBadgeStyle(severity: SystemHealthSeverity): SystemHealthBadgeStyle =
    when (severity) {
        SystemHealthSeverity.PASS ->
            SystemHealthBadgeStyle(
                icon = Icons.Filled.CheckCircle,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        SystemHealthSeverity.WARNING ->
            SystemHealthBadgeStyle(
                icon = Icons.Filled.WarningAmber,
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        SystemHealthSeverity.CRITICAL ->
            SystemHealthBadgeStyle(
                icon = Icons.Filled.Error,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            )
    }

@Composable
private fun systemHealthCheckTitle(id: SystemHealthCheckId): String =
    when (id) {
        SystemHealthCheckId.DEFAULT_SMS_ROLE -> stringResource(R.string.settings_health_check_default_sms_title)
        SystemHealthCheckId.NOTIFICATIONS -> stringResource(R.string.settings_health_check_notifications_title)
        SystemHealthCheckId.BATTERY_OPTIMIZATION -> stringResource(R.string.settings_health_check_battery_title)
        SystemHealthCheckId.EXACT_ALARMS -> stringResource(R.string.settings_health_check_exact_alarms_title)
        SystemHealthCheckId.CONTACTS_PERMISSION -> stringResource(R.string.settings_health_check_contacts_title)
        SystemHealthCheckId.BACKUP_HEALTH -> stringResource(R.string.settings_health_check_backup_title)
    }

@Composable
private fun systemHealthCheckExplanation(
    item: SystemHealthCheckItem,
    appName: String,
    selectedOemSkin: OemSkin,
): String =
    when (item.id) {
        SystemHealthCheckId.BACKUP_HEALTH -> systemHealthBackupExplanation(item.detailCode)
        SystemHealthCheckId.BATTERY_OPTIMIZATION -> systemHealthBatteryExplanation(item.detailCode, selectedOemSkin)
        else -> systemHealthCoreExplanation(item = item, appName = appName)
    }

@Composable
private fun systemHealthCoreExplanation(
    item: SystemHealthCheckItem,
    appName: String,
): String =
    when (item.detailCode) {
        SystemHealthDetailCode.DEFAULT_SMS_ACTIVE ->
            stringResource(R.string.settings_health_check_default_sms_pass, appName)
        SystemHealthDetailCode.DEFAULT_SMS_MISSING ->
            stringResource(R.string.settings_health_check_default_sms_critical, appName)
        SystemHealthDetailCode.NOTIFICATIONS_OK ->
            stringResource(R.string.settings_health_check_notifications_pass)
        SystemHealthDetailCode.NOTIFICATIONS_PERMISSION_DENIED ->
            stringResource(R.string.settings_health_check_notifications_denied)
        SystemHealthDetailCode.NOTIFICATIONS_CHANNELS_MUTED ->
            pluralStringResource(
                R.plurals.settings_health_check_notifications_muted,
                item.mutedChannelCount.coerceAtLeast(1),
                item.mutedChannelCount.coerceAtLeast(1),
            )
        SystemHealthDetailCode.EXACT_ALARMS_ALLOWED ->
            stringResource(R.string.settings_health_check_exact_alarms_pass)
        SystemHealthDetailCode.EXACT_ALARMS_NOT_RESTRICTED_PRE_S ->
            stringResource(R.string.settings_health_check_exact_alarms_pre_s)
        SystemHealthDetailCode.EXACT_ALARMS_DENIED ->
            stringResource(R.string.settings_health_check_exact_alarms_denied)
        SystemHealthDetailCode.CONTACTS_GRANTED ->
            stringResource(R.string.settings_health_check_contacts_pass)
        else ->
            stringResource(R.string.settings_health_check_contacts_denied)
    }

@Composable
private fun systemHealthBatteryExplanation(
    detailCode: SystemHealthDetailCode,
    selectedOemSkin: OemSkin,
): String =
    when (detailCode) {
        SystemHealthDetailCode.BATTERY_EXEMPTED ->
            stringResource(R.string.settings_health_check_battery_pass)
        SystemHealthDetailCode.BATTERY_RESTRICTED ->
            stringResource(R.string.settings_health_check_battery_restricted_format, selectedOemSkin.displayName)
        else ->
            stringResource(R.string.settings_health_check_battery_unknown_format, selectedOemSkin.displayName)
    }

@Composable
private fun systemHealthBackupExplanation(detailCode: SystemHealthDetailCode): String =
    when (detailCode) {
        SystemHealthDetailCode.BACKUP_HEALTHY ->
            stringResource(R.string.settings_health_check_backup_healthy)
        SystemHealthDetailCode.BACKUP_PERMISSION_EXPIRED ->
            stringResource(R.string.settings_health_check_backup_permission_expired)
        SystemHealthDetailCode.BACKUP_SCHEDULED_FAILED ->
            stringResource(R.string.settings_health_check_backup_scheduled_failed)
        SystemHealthDetailCode.BACKUP_FOLDER_NOT_CONFIGURED ->
            stringResource(R.string.settings_health_check_backup_folder_missing)
        SystemHealthDetailCode.BACKUP_NEVER_VERIFIED ->
            stringResource(R.string.settings_health_check_backup_never_verified)
        else ->
            stringResource(R.string.settings_health_check_backup_overdue)
    }

@Composable
private fun systemHealthRemediationLabel(action: SystemHealthRemediationAction): String =
    when (action) {
        SystemHealthRemediationAction.REQUEST_DEFAULT_SMS_ROLE ->
            stringResource(R.string.settings_health_fix_default_sms_cta)
        SystemHealthRemediationAction.OPEN_NOTIFICATION_SETTINGS ->
            stringResource(R.string.settings_health_fix_notifications_cta)
        SystemHealthRemediationAction.OPEN_CHANNEL_SETTINGS ->
            stringResource(R.string.settings_health_fix_channel_cta)
        SystemHealthRemediationAction.OPEN_BATTERY_SETTINGS ->
            stringResource(R.string.settings_health_fix_battery_cta)
        SystemHealthRemediationAction.REQUEST_EXACT_ALARM ->
            stringResource(R.string.settings_health_fix_exact_alarms_cta)
        SystemHealthRemediationAction.REQUEST_CONTACTS_PERMISSION ->
            stringResource(R.string.settings_health_fix_contacts_cta)
        SystemHealthRemediationAction.OPEN_CONTACTS_APP_INFO ->
            stringResource(R.string.settings_health_fix_contacts_settings_cta)
        SystemHealthRemediationAction.OPEN_BACKUP_SCREEN ->
            stringResource(R.string.settings_health_fix_backup_cta)
    }
