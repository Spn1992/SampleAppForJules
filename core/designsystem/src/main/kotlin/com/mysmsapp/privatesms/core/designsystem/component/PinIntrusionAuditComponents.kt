package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Immutable
data class PinIntrusionAuditDisplayItem(
    val timestampMillis: Long,
    val surfaceLabel: String,
)

@Immutable
data class PinIntrusionAuditTestTags(
    val alertBanner: String = DEFAULT_ALERT_BANNER,
    val alertDismissButton: String = DEFAULT_ALERT_DISMISS_BUTTON,
    val alertReviewLogButton: String = DEFAULT_ALERT_REVIEW_LOG_BUTTON,
    val historyCard: String = DEFAULT_HISTORY_CARD,
    val historySheet: String = DEFAULT_HISTORY_SHEET,
    val historySheetCloseButton: String = DEFAULT_HISTORY_SHEET_CLOSE_BUTTON,
    val historyItemPrefix: String = DEFAULT_HISTORY_ITEM_PREFIX,
    val historyClearButton: String = DEFAULT_HISTORY_CLEAR_BUTTON,
    val historyClearDialog: String = DEFAULT_HISTORY_CLEAR_DIALOG,
    val historyClearConfirmButton: String = DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON,
    val historyClearCancelButton: String = DEFAULT_HISTORY_CLEAR_CANCEL_BUTTON,
) {
    companion object {
        const val DEFAULT_ALERT_BANNER = "vault_intrusion_alert_banner"
        const val DEFAULT_ALERT_DISMISS_BUTTON = "vault_intrusion_alert_dismiss"
        const val DEFAULT_ALERT_REVIEW_LOG_BUTTON = "vault_intrusion_alert_review_log"
        const val DEFAULT_HISTORY_CARD = "vault_intrusion_history_card"
        const val DEFAULT_HISTORY_SHEET = "vault_intrusion_history_sheet"
        const val DEFAULT_HISTORY_SHEET_CLOSE_BUTTON = "vault_intrusion_history_sheet_close"
        const val DEFAULT_HISTORY_ITEM_PREFIX = "vault_intrusion_history_item_"
        const val DEFAULT_HISTORY_CLEAR_BUTTON = "vault_intrusion_history_clear_button"
        const val DEFAULT_HISTORY_CLEAR_DIALOG = "vault_intrusion_history_clear_dialog"
        const val DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON = "vault_intrusion_history_clear_confirm_button"
        const val DEFAULT_HISTORY_CLEAR_CANCEL_BUTTON = "vault_intrusion_history_clear_cancel_button"
    }
}

@Composable
fun PinIntrusionAlertBannerSection(
    isAuthenticated: Boolean,
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onReviewLog: (() -> Unit)? = null,
    testTags: PinIntrusionAuditTestTags = PinIntrusionAuditTestTags(),
) {
    if (isAuthenticated && unacknowledgedCount > 0) {
        PinIntrusionAlertBanner(
            unacknowledgedCount = unacknowledgedCount,
            onDismiss = onDismiss,
            modifier = modifier,
            onReviewLog = onReviewLog,
            testTags = testTags,
        )
    }
}

@Composable
fun PinIntrusionHistoryCardSection(
    isAuthenticated: Boolean,
    entries: List<PinIntrusionAuditDisplayItem>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
    testTags: PinIntrusionAuditTestTags = PinIntrusionAuditTestTags(),
) {
    if (isAuthenticated && entries.isNotEmpty()) {
        PinIntrusionHistoryCard(
            entries = entries,
            onClearHistory = onClearHistory,
            formatTimestamp = formatTimestamp,
            modifier = modifier,
            testTags = testTags,
        )
    }
}

@Composable
fun PinIntrusionAlertBanner(
    unacknowledgedCount: Int,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onReviewLog: (() -> Unit)? = null,
    testTags: PinIntrusionAuditTestTags = PinIntrusionAuditTestTags(),
) {
    val dismissCd = stringResource(R.string.pin_intrusion_alert_dismiss_cd)
    AccessibleStatusBanner(
        title = stringResource(R.string.pin_intrusion_alert_title),
        message =
            pluralStringResource(
                R.plurals.pin_intrusion_alert_message,
                unacknowledgedCount,
                unacknowledgedCount,
            ),
        severity = AccessibleStatusBannerSeverity.SecurityAlert,
        leadingIcon = Icons.Outlined.GppMaybe,
        hasInteractiveTrailingContent = true,
        trailingContent = {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag(testTags.alertDismissButton),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = dismissCd,
                )
            }
        },
        actionsContent =
            onReviewLog?.let { reviewAction ->
                {
                    PrivateSmsOutlinedButton(
                        onClick = reviewAction,
                        isError = true,
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier.testTag(testTags.alertReviewLogButton),
                    ) {
                        Text(
                            text = stringResource(R.string.pin_intrusion_alert_review_log_cta),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            },
        modifier = modifier.testTag(testTags.alertBanner),
    )
}

@Suppress("LongParameterList", "LongMethod")
@Composable
fun PinIntrusionHistoryCard(
    entries: List<PinIntrusionAuditDisplayItem>,
    onClearHistory: () -> Unit,
    formatTimestamp: ((Long) -> String)? = null,
    modifier: Modifier = Modifier,
    testTags: PinIntrusionAuditTestTags = PinIntrusionAuditTestTags(),
    showCardChrome: Boolean = true,
    onClose: (() -> Unit)? = null,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val context = LocalContext.current
    var showClearConfirmDialog by remember { mutableStateOf(false) }
    val newestFirstEntries = remember(entries) { entries.asReversed() }

    val cardContent: @Composable (Modifier) -> Unit = { contentModifier ->
        Column(
            modifier = contentModifier,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showCardChrome) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    IntrusionHistoryIconBadge()
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        SectionHeader(
                            title = stringResource(R.string.pin_intrusion_history_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text =
                                pluralStringResource(
                                    R.plurals.pin_intrusion_history_subtitle,
                                    entries.size,
                                    entries.size,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IntrusionHistoryIconBadge()
                    SectionHeader(
                        title = stringResource(R.string.pin_intrusion_history_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    if (onClose != null) {
                        val closeCd = stringResource(R.string.pin_intrusion_history_sheet_close_cd)
                        IconButton(
                            onClick = onClose,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(testTags.historySheetCloseButton),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = closeCd,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.pin_intrusion_history_subtitle,
                            entries.size,
                            entries.size,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!showCardChrome) {
                    HorizontalDivider(color = extended.cardBorder)
                }
                newestFirstEntries.forEachIndexed { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(color = extended.cardBorder)
                    }
                    val formattedTime =
                        remember(entry.timestampMillis, formatTimestamp, context) {
                            formatTimestamp?.invoke(entry.timestampMillis)
                                ?: formatIntrusionTimestampDefault(context, entry.timestampMillis)
                        }
                    val entryCd =
                        stringResource(
                            R.string.pin_intrusion_history_entry_cd_format,
                            entry.surfaceLabel,
                            formattedTime,
                        )
                    AdaptiveActionRow(
                        leadingContent = {
                            Text(
                                text = entry.surfaceLabel,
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
                                }.testTag("${testTags.historyItemPrefix}$index"),
                        horizontalSpacing = 12.dp,
                        verticalSpacing = 4.dp,
                    )
                }
                if (!showCardChrome) {
                    HorizontalDivider(color = extended.cardBorder)
                }
            }

            PrivateSmsOutlinedButton(
                onClick = { showClearConfirmDialog = true },
                isError = true,
                shape = if (showCardChrome) MaterialTheme.shapes.medium else CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier =
                    Modifier
                        .let { base -> if (showCardChrome) base else base.fillMaxWidth() }
                        .testTag(testTags.historyClearButton),
            ) {
                Text(
                    text = stringResource(R.string.pin_intrusion_history_clear_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    if (showCardChrome) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = extended.surfaceLowest,
            border = BorderStroke(1.dp, extended.cardBorder),
            modifier =
                modifier
                    .fillMaxWidth()
                    .testTag(testTags.historyCard),
        ) {
            cardContent(Modifier.padding(16.dp))
        }
    } else {
        cardContent(
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)
                .testTag(testTags.historyCard),
        )
    }

    if (showClearConfirmDialog) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.pin_intrusion_history_clear_confirm_title),
            impactSummary =
                pluralStringResource(
                    R.plurals.pin_intrusion_history_clear_confirm_body,
                    entries.size,
                    entries.size,
                ),
            confirmLabel = stringResource(R.string.pin_intrusion_history_clear_confirm_cta),
            cancelLabel = stringResource(R.string.pin_intrusion_history_clear_cancel_cta),
            onConfirm = {
                showClearConfirmDialog = false
                onClearHistory()
            },
            onDismiss = { showClearConfirmDialog = false },
            dialogTestTag = testTags.historyClearDialog,
            confirmTestTag = testTags.historyClearConfirmButton,
            dismissTestTag = testTags.historyClearCancelButton,
        )
    }
}

@Composable
private fun IntrusionHistoryIconBadge() {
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
