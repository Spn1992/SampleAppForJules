package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

private val COUNTERPARTY_ENTRY_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy")

@StringRes
internal fun passbookIouShareErrorResId(result: ActivityLaunchResult): Int? =
    when (result) {
        ActivityLaunchResult.LaunchedPrimary,
        ActivityLaunchResult.LaunchedFallback,
        -> null
        ActivityLaunchResult.Unavailable -> R.string.passbook_iou_share_error_unavailable
        ActivityLaunchResult.SecurityDenied -> R.string.passbook_iou_share_error_security_denied
    }

@StringRes
private fun passbookIouMaskedNoticeResId(
    hasRemind: Boolean,
    hasShare: Boolean,
): Int =
    when {
        hasRemind && hasShare -> R.string.passbook_iou_actions_masked_notice
        hasRemind -> R.string.passbook_iou_remind_masked_notice
        else -> R.string.passbook_iou_share_masked_notice
    }

@Composable
internal fun PassbookIouMaskedActionsNotice(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.VisibilityOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun PassbookIouCounterpartyActionRow(
    counterparty: PassbookIouCounterpartyBalance,
    hideBalances: Boolean,
    onRequestSettleAll: (() -> Unit)?,
    onRemindViaSms: ((String) -> Unit)?,
    onShareSummary: ((String) -> ActivityLaunchResult)?,
) {
    val resources = LocalResources.current
    var shareErrorResId by remember(counterparty.normalizedCounterpartyKey, counterparty.currencyCode, hideBalances) {
        mutableStateOf<Int?>(null)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onRequestSettleAll != null) {
            PrivateSmsOutlinedButton(
                onClick = onRequestSettleAll,
                enabled = counterparty.openEntryCount > 0,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_iou_settle_all_cta))
            }
        }
        if (onRemindViaSms != null && !hideBalances) {
            PrivateSmsOutlinedButton(
                onClick = {
                    if (!hideBalances) {
                        onRemindViaSms(PassbookIouTextFormatter.formatCounterpartyReminderSms(resources, counterparty))
                    }
                },
                enabled = !hideBalances,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookIouTestTags.COUNTERPARTY_REMIND_SMS_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_iou_remind_sms_cta))
            }
        }
        if (onShareSummary != null && !hideBalances) {
            PrivateSmsOutlinedButton(
                onClick = {
                    if (!hideBalances) {
                        val summaryText = PassbookIouTextFormatter.formatCounterpartySummaryText(resources, counterparty)
                        shareErrorResId = passbookIouShareErrorResId(onShareSummary(summaryText))
                    }
                },
                enabled = !hideBalances,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookIouTestTags.COUNTERPARTY_SHARE_SUMMARY_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_iou_share_summary_cta))
            }
        }
        if (hideBalances && (onRemindViaSms != null || onShareSummary != null)) {
            PassbookIouMaskedActionsNotice(
                text =
                    stringResource(
                        passbookIouMaskedNoticeResId(
                            hasRemind = onRemindViaSms != null,
                            hasShare = onShareSummary != null,
                        ),
                    ),
                modifier = Modifier.testTag(PassbookIouTestTags.COUNTERPARTY_MASKED_ACTIONS_NOTICE),
            )
        }
        shareErrorResId?.let { errorResId ->
            AccessibleInlineStatusText(
                text = stringResource(errorResId),
                tone = AccessibleInlineStatusTone.Error,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookIouTestTags.COUNTERPARTY_SHARE_ERROR),
            )
        }
    }
}

@Composable
internal fun PassbookIouSettleAllConfirmDialog(
    counterparty: PassbookIouCounterpartyBalance,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val netDisplay =
        passbookMaskedAmountDisplay(
            paise = abs(counterparty.netBalancePaise),
            hideBalances = hideBalances,
            currencyCode = counterparty.currencyCode,
        )
    PrivateSmsAlertDialog(
        modifier = Modifier.testTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_DIALOG),
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_iou_settle_all_confirm_title, counterparty.displayName),
        text = {
            PassbookMaskedText(
                visualText =
                    stringResource(
                        R.string.passbook_iou_settle_all_confirm_message,
                        counterparty.openEntryCount,
                        counterparty.currencyCode,
                        counterparty.displayName,
                        netDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_iou_settle_all_confirm_message,
                        counterparty.openEntryCount,
                        counterparty.currencyCode,
                        counterparty.displayName,
                        netDisplay.spokenText,
                    ),
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_CONFIRM_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_iou_settle_all_confirm_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookIouTestTags.COUNTERPARTY_SETTLE_ALL_CANCEL_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_iou_cancel_cta))
            }
        },
    )
}

@Composable
internal fun PassbookIouCounterpartyEntryCard(
    entrySummary: PassbookIouEntrySummary,
    hideBalances: Boolean,
    onEditEntry: (PassbookIouEntry) -> Unit,
    onOpenSettlement: (PassbookIouEntrySummary) -> Unit,
) {
    val entry = entrySummary.entry
    val remainingDisplay =
        passbookMaskedAmountDisplay(
            paise = entrySummary.remainingPaise,
            hideBalances = hideBalances,
            currencyCode = entry.currencyCode,
        )
    val principalDisplay =
        passbookMaskedAmountDisplay(
            paise = entrySummary.principalPaise,
            hideBalances = hideBalances,
            currencyCode = entry.currencyCode,
        )
    val directionLabel =
        if (entry.direction == PassbookIouDirection.LENT) {
            stringResource(R.string.passbook_iou_direction_lent)
        } else {
            stringResource(R.string.passbook_iou_direction_borrowed)
        }
    val statusLabel =
        if (entrySummary.effectiveStatus == PassbookIouStatus.SETTLED) {
            stringResource(R.string.passbook_iou_status_settled)
        } else {
            stringResource(R.string.passbook_iou_status_open)
        }
    val isEntrySettled =
        entrySummary.effectiveStatus == PassbookIouStatus.SETTLED ||
            entrySummary.remainingPaise == 0L
    val entrySpokenAmount =
        if (isEntrySettled) {
            principalDisplay.spokenText
        } else {
            remainingDisplay.spokenText
        }
    val dueDateText =
        entry.dueDateEpochMillis?.let { dueDateMillis ->
            Instant
                .ofEpochMilli(dueDateMillis)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .format(COUNTERPARTY_ENTRY_DATE_FORMATTER)
        }
    val actionDescriptions =
        passbookIouEntryActionDescriptions(
            directionLabel = directionLabel,
            counterpartyName = entry.counterpartyName,
            spokenAmount = entrySpokenAmount,
            dueDateText = dueDateText,
        )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().testTag(PassbookIouTestTags.entryCard(entry.iouId)),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Text(
                        text = "$directionLabel · $statusLabel",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            if (entrySummary.effectiveStatus == PassbookIouStatus.SETTLED) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else if (entry.direction == PassbookIouDirection.LENT) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        modifier = titleModifier,
                    )
                },
                trailingContent = {
                    IconButton(
                        onClick = { onEditEntry(entry) },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookIouTestTags.editButton(entry.iouId)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = actionDescriptions.edit,
                        )
                    }
                },
            )
            PassbookMaskedText(
                visualText =
                    stringResource(
                        R.string.passbook_iou_entry_remaining,
                        remainingDisplay.visualText,
                        principalDisplay.visualText,
                    ),
                spokenText =
                    stringResource(
                        R.string.passbook_iou_entry_remaining,
                        remainingDisplay.spokenText,
                        principalDisplay.spokenText,
                    ),
                isMasked = hideBalances,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (dueDateText != null) {
                Text(
                    text = stringResource(R.string.passbook_iou_entry_due_date, dueDateText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (entry.sourceTransactionId != null) {
                Text(
                    text = stringResource(R.string.passbook_iou_entry_linked_tx),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!entry.note.isNullOrBlank()) {
                Text(
                    text = entry.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isEntrySettled) {
                PrivateSmsOutlinedButton(
                    onClick = { onOpenSettlement(entrySummary) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = actionDescriptions.viewHistory }
                            .testTag(PassbookIouTestTags.viewHistoryButton(entry.iouId)),
                ) {
                    Text(stringResource(R.string.passbook_iou_view_history_cta))
                }
            } else {
                PrivateSmsOutlinedButton(
                    onClick = { onOpenSettlement(entrySummary) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = actionDescriptions.settle }
                            .testTag(PassbookIouTestTags.settleButton(entry.iouId)),
                ) {
                    Text(stringResource(R.string.passbook_iou_settle_cta))
                }
            }
        }
    }
}
