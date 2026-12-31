package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.rememberNotificationPermissionGuard

data class PassbookRecurringRenewalCallbacks(
    val onSetRecurringCommitmentReminderSettings: ((String, Boolean, Int?) -> Unit)? = null,
    val onSetRecurringRenewalAlertsEnabled: ((Boolean) -> Unit)? = null,
    val onSetRecurringRenewalDefaultLeadDays: ((Int) -> Unit)? = null,
)

val LocalPassbookRecurringRenewalCallbacks =
    staticCompositionLocalOf<PassbookRecurringRenewalCallbacks?> { null }

@Suppress("LongParameterList")
@Composable
internal fun PassbookRecurringRenewalAlertSettingsDialog(
    alertsEnabled: Boolean,
    defaultLeadDays: Int,
    onSetAlertsEnabled: (Boolean) -> Unit,
    onSetDefaultLeadDays: (Int) -> Unit,
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)?,
    onDismiss: () -> Unit,
) {
    var localAlertsEnabled by remember(alertsEnabled) { mutableStateOf(alertsEnabled) }
    var localDefaultLeadDays by remember(defaultLeadDays) { mutableStateOf(defaultLeadDays) }
    var permissionDeniedInSession by remember { mutableStateOf(false) }
    val notificationPermissionGuard =
        rememberNotificationPermissionGuard(
            onRequestPermission = onRequestNotificationPermission,
        )
    LaunchedEffect(notificationPermissionGuard.canPostNotifications) {
        if (notificationPermissionGuard.canPostNotifications) {
            permissionDeniedInSession = false
        }
    }
    val showPermissionBlockedBanner =
        !notificationPermissionGuard.canPostNotifications &&
            (localAlertsEnabled || permissionDeniedInSession)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_SETTINGS_DIALOG),
        title = {
            Text(text = stringResource(R.string.passbook_recurring_alerts_dialog_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.passbook_recurring_alerts_dialog_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PassbookRenewalReminderControls(
                    reminderEnabled = localAlertsEnabled,
                    onToggleReminderEnabled = { nextEnabled ->
                        if (!nextEnabled) {
                            permissionDeniedInSession = false
                            localAlertsEnabled = false
                            onSetAlertsEnabled(false)
                        } else {
                            notificationPermissionGuard.requestPermission { granted ->
                                if (granted) {
                                    permissionDeniedInSession = false
                                    localAlertsEnabled = true
                                    onSetAlertsEnabled(true)
                                } else {
                                    permissionDeniedInSession = true
                                    localAlertsEnabled = false
                                }
                            }
                        }
                    },
                    selectedLeadDays = localDefaultLeadDays,
                    onSelectLeadDays = { days ->
                        localDefaultLeadDays = days
                        onSetDefaultLeadDays(days)
                    },
                    toggleTestTag = PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_GLOBAL_TOGGLE,
                    leadDaysChipTestTag = PassbookRecurringCommitmentsTestTags::renewalAlertsDefaultLeadChip,
                    defaultLeadDays = localDefaultLeadDays,
                )
                if (showPermissionBlockedBanner) {
                    NotificationPermissionBlockedBanner(
                        message = stringResource(R.string.passbook_recurring_alerts_permission_blocked),
                        onOpenSettings = notificationPermissionGuard::openSettings,
                        bannerTestTag = PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_PERMISSION_BANNER,
                        settingsButtonTestTag = PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_OPEN_SETTINGS_BUTTON,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookRecurringCommitmentsTestTags.RENEWAL_ALERTS_DONE_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_recurring_alerts_done))
            }
        },
    )
}
