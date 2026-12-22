package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.security.PinIntrusionAuditEntry
import com.mysmsapp.privatesms.core.security.PinIntrusionSurface

internal object VaultIntrusionTestTags {
    const val ALERT_BANNER = "vault_intrusion_alert_banner"
    const val ALERT_DISMISS_BUTTON = "vault_intrusion_alert_dismiss"
    const val HISTORY_CARD = "vault_intrusion_history_card"
    const val HISTORY_ITEM_PREFIX = "vault_intrusion_history_item_"
    const val HISTORY_CLEAR_BUTTON = "vault_intrusion_history_clear_button"
    const val HISTORY_CLEAR_DIALOG = "vault_intrusion_history_clear_dialog"
    const val HISTORY_CLEAR_CONFIRM_BUTTON = "vault_intrusion_history_clear_confirm_button"
    const val HISTORY_CLEAR_CANCEL_BUTTON = "vault_intrusion_history_clear_cancel_button"
}

@Composable
internal fun VaultIntrusionAlertBannerSection(
    isAuthenticated: Boolean,
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isAuthenticated && unacknowledgedCount > 0) {
        VaultIntrusionAlertBanner(
            unacknowledgedCount = unacknowledgedCount,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    }
}

@Composable
internal fun VaultIntrusionHistoryCardSection(
    isAuthenticated: Boolean,
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    if (isAuthenticated && entries.isNotEmpty()) {
        VaultIntrusionHistoryCard(
            entries = entries,
            onClearHistory = onClearHistory,
            formatTimestamp = formatTimestamp,
            modifier = modifier,
        )
    }
}

@Composable
internal fun VaultIntrusionAlertBanner(
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissCd = stringResource(R.string.vault_intrusion_alert_dismiss_cd)
    AccessibleStatusBanner(
        title = stringResource(R.string.vault_intrusion_alert_title),
        message =
            pluralStringResource(
                R.plurals.vault_intrusion_alert_message,
                unacknowledgedCount,
                unacknowledgedCount,
            ),
        severity = AccessibleStatusBannerSeverity.SecurityAlert,
        leadingIcon = Icons.Outlined.GppMaybe,
        trailingContent = {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(VaultIntrusionTestTags.ALERT_DISMISS_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = dismissCd,
                )
            }
        },
        modifier = modifier.testTag(VaultIntrusionTestTags.ALERT_BANNER),
    )
}

@Composable
internal fun VaultIntrusionHistoryCard(
    entries: List<PinIntrusionAuditEntry>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val context = LocalContext.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    val newestFirstEntries = remember(entries) { entries.asReversed() }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(VaultIntrusionTestTags.HISTORY_CARD),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.25f)),
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.vault_intrusion_history_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            pluralStringResource(
                                R.plurals.vault_intrusion_history_subtitle,
                                entries.size,
                                entries.size,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                newestFirstEntries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(color = extended.cardBorder)
                    }
                    val surfaceLabel = surfaceLabelFor(entry.surface)
                    val formattedTime =
                        remember(entry.timestampMillis, formatTimestamp, context) {
                            formatTimestamp?.invoke(entry.timestampMillis)
                                ?: formatIntrusionTimestampDefault(context, entry.timestampMillis)
                        }
                    val entryCd =
                        stringResource(
                            R.string.vault_intrusion_history_entry_cd_format,
                            surfaceLabel,
                            formattedTime,
                        )
                    AdaptiveActionRow(
                        leadingContent = {
                            Text(
                                text = surfaceLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        trailingContent = {
                            Text(
                                text = formattedTime,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        modifier =
                            Modifier
                                .padding(vertical = 4.dp)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = entryCd
                                }.testTag("${VaultIntrusionTestTags.HISTORY_ITEM_PREFIX}$index"),
                        horizontalSpacing = 12.dp,
                        verticalSpacing = 4.dp,
                    )
                }
            }

            OutlinedButton(
                onClick = { showClearConfirmDialog = true },
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(VaultIntrusionTestTags.HISTORY_CLEAR_BUTTON),
            ) {
                Text(
                    text = stringResource(R.string.vault_intrusion_history_clear_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (showClearConfirmDialog) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.vault_intrusion_history_clear_confirm_title),
            impactSummary =
                pluralStringResource(
                    R.plurals.vault_intrusion_history_clear_confirm_body,
                    entries.size,
                    entries.size,
                ),
            confirmLabel = stringResource(R.string.vault_intrusion_history_clear_confirm_cta),
            cancelLabel = stringResource(R.string.vault_intrusion_history_clear_cancel_cta),
            onConfirm = {
                showClearConfirmDialog = false
                onClearHistory()
            },
            onDismiss = { showClearConfirmDialog = false },
            dialogTestTag = VaultIntrusionTestTags.HISTORY_CLEAR_DIALOG,
            confirmTestTag = VaultIntrusionTestTags.HISTORY_CLEAR_CONFIRM_BUTTON,
            dismissTestTag = VaultIntrusionTestTags.HISTORY_CLEAR_CANCEL_BUTTON,
        )
    }
}

@Composable
internal fun surfaceLabelFor(surface: PinIntrusionSurface): String =
    when (surface) {
        PinIntrusionSurface.VAULT -> stringResource(R.string.vault_intrusion_surface_vault)
        PinIntrusionSurface.APP_LOCK -> stringResource(R.string.vault_intrusion_surface_app_lock)
        PinIntrusionSurface.ACTION_ONLY -> stringResource(R.string.vault_intrusion_surface_action_only)
        PinIntrusionSurface.FINANCE -> stringResource(R.string.vault_intrusion_surface_finance)
    }

private fun formatIntrusionTimestampDefault(
    context: Context,
    timestampMillis: Long,
): String =
    DateUtils.formatDateTime(
        context,
        timestampMillis,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR,
    )
