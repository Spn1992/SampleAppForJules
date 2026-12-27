package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsToggleRow
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistUnavailableReason

@Composable
internal fun SystemBlocklistSyncCard(
    isSyncEnabled: Boolean,
    isAvailable: Boolean,
    unavailableReason: SystemBlocklistUnavailableReason?,
    isSyncing: Boolean,
    onToggleSync: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
                .testTag("blocking_system_sync_card"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PrivateSmsToggleRow(
                title = stringResource(R.string.blocking_system_sync_title),
                subtitle = stringResource(R.string.blocking_system_sync_disclosure),
                checked = isSyncEnabled && isAvailable,
                onCheckedChange = onToggleSync,
                enabled = isAvailable && !isSyncing,
                modifier = Modifier.testTag("blocking_system_sync_toggle"),
            )
            if (!isAvailable) {
                Text(
                    text = stringResource(unavailableReason.toUnavailableMessageRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("blocking_system_sync_unavailable_notice"),
                )
            } else if (isSyncEnabled) {
                PrivateSmsOutlinedButton(
                    onClick = onSyncNow,
                    enabled = !isSyncing,
                    modifier = Modifier.testTag("blocking_system_sync_now_button"),
                ) {
                    Text(
                        text =
                            if (isSyncing) {
                                stringResource(R.string.blocking_system_sync_syncing)
                            } else {
                                stringResource(R.string.blocking_system_sync_now_cta)
                            },
                    )
                }
            }
        }
    }
}

internal fun SystemBlocklistUnavailableReason?.toUnavailableMessageRes(): Int =
    when (this) {
        SystemBlocklistUnavailableReason.SMS_ROLE_NOT_HELD -> R.string.blocking_system_sync_unavailable_role
        SystemBlocklistUnavailableReason.USER_CANNOT_BLOCK -> R.string.blocking_system_sync_unavailable_user
        SystemBlocklistUnavailableReason.SECURITY_EXCEPTION -> R.string.blocking_system_sync_unavailable_security
        SystemBlocklistUnavailableReason.PROVIDER_ERROR, null -> R.string.blocking_system_sync_unavailable_generic
    }

@Composable
internal fun BlockingTextResource.SystemSyncSummary.resolveSystemSyncSummary(): String {
    val parts =
        buildList {
            if (importedCount > 0) {
                add(
                    pluralStringResource(
                        R.plurals.blocking_count_system_sync_pulled,
                        importedCount,
                        importedCount,
                    ),
                )
            }
            if (pushedCount > 0) {
                add(
                    pluralStringResource(
                        R.plurals.blocking_count_system_sync_pushed,
                        pushedCount,
                        pushedCount,
                    ),
                )
            }
            if (pushFailedCount > 0) {
                add(
                    pluralStringResource(
                        R.plurals.blocking_count_system_sync_failed,
                        pushFailedCount,
                        pushFailedCount,
                    ),
                )
            }
        }
    val summary = parts.joinToString(", ")
    return if (pushFailedCount > 0) {
        stringResource(R.string.blocking_status_system_sync_partial_failure_format, summary)
    } else {
        stringResource(R.string.blocking_status_system_sync_summary_format, summary)
    }
}
