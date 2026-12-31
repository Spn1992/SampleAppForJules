package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus

@Composable
internal fun ReconciledTransactionEditConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_reconciled_edit_guard_title),
        modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_DIALOG),
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_PROCEED),
            ) {
                Text(stringResource(R.string.passbook_reconciled_edit_guard_confirm))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILED_EDIT_CONFIRM_CANCEL),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.passbook_reconciled_edit_guard_body),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

internal val LocalReconciliationCandidateRowCompositionObserver =
    staticCompositionLocalOf<((String) -> Unit)?> { null }

@Suppress("LongParameterList")
@Composable
internal fun PassbookAccountReconciliationSheet(
    summary: AccountReconciliationSummary,
    accountDisplayName: String,
    hideBalances: Boolean,
    onToggleTransactionCleared: (String) -> Unit,
    onLockReconciled: (statementBalancePaise: Long) -> Unit,
    onCreateAdjustment: (differencePaise: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val statementInputState = rememberSaveable(summary.account.accountId) { mutableStateOf("") }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        allowScrimDismiss = true,
        includeImeInsets = true,
        testTag = PassbookReconciliationTestTags.RECONCILE_SHEET,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrollable = false,
    ) {
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .testTag(PassbookReconciliationTestTags.RECONCILE_TRANSACTION_LIST),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "reconciliation_header", contentType = "header") {
                ReconciliationSheetHeader(
                    account = summary.account,
                    accountDisplayName = accountDisplayName,
                    checkpoint = summary.checkpoint,
                    hideBalances = hideBalances,
                )
            }
            item(key = "reconciliation_statement", contentType = "statement_controls") {
                ReconciliationStatementSection(
                    statementInputState = statementInputState,
                    clearedBalancePaise = summary.clearedBalancePaise,
                    hideBalances = hideBalances,
                    onLockReconciled = onLockReconciled,
                    onCreateAdjustment = onCreateAdjustment,
                    onDismiss = onDismiss,
                )
            }
            item(key = "reconciliation_unlocked_heading", contentType = "section_header") {
                SectionHeader(
                    title =
                        stringResource(
                            R.string.passbook_reconcile_unlocked_heading,
                            summary.clearedCount,
                            summary.unclearedCount,
                        ),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (summary.unlockedTransactions.isEmpty()) {
                item(key = "reconciliation_unlocked_empty", contentType = "empty_state") {
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.passbook_reconcile_unlocked_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(
                    items = summary.unlockedTransactions,
                    key = { it.transaction.id },
                    contentType = { "candidate_row" },
                ) { candidate ->
                    val onToggle =
                        remember(candidate.transaction.id, onToggleTransactionCleared) {
                            { onToggleTransactionCleared(candidate.transaction.id) }
                        }
                    ReconciliationCandidateRow(
                        candidate = candidate,
                        hideBalances = hideBalances,
                        onToggle = onToggle,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReconciliationStatementSection(
    statementInputState: MutableState<String>,
    clearedBalancePaise: Long,
    hideBalances: Boolean,
    onLockReconciled: (statementBalancePaise: Long) -> Unit,
    onCreateAdjustment: (differencePaise: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val statementInput = statementInputState.value
    val parsedStatementPaise = PassbookReconciliationCalculator.parseStatementBalancePaise(statementInput)
    val isInputInvalid = statementInput.isNotBlank() && parsedStatementPaise == null
    val differencePaise =
        PassbookReconciliationCalculator.computeDifferencePaise(
            statementBalancePaise = parsedStatementPaise,
            clearedBalancePaise = clearedBalancePaise,
        )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReconciliationBalanceCard(
            clearedBalancePaise = clearedBalancePaise,
            differencePaise = differencePaise,
            hideBalances = hideBalances,
        )
        PrivateSmsLabeledTextField(
            value = statementInput,
            onValueChange = { statementInputState.value = it },
            label = stringResource(R.string.passbook_reconcile_statement_input_label),
            placeholder = stringResource(R.string.passbook_reconcile_statement_input_placeholder),
            singleLine = true,
            isError = isInputInvalid,
            supportingText =
                if (isInputInvalid) {
                    stringResource(R.string.passbook_reconcile_statement_input_invalid)
                } else {
                    null
                },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT),
        )
        ReconciliationSheetActions(
            parsedStatementPaise = parsedStatementPaise,
            differencePaise = differencePaise,
            onLockReconciled = onLockReconciled,
            onCreateAdjustment = onCreateAdjustment,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun ReconciliationSheetHeader(
    account: FinancialAccountRef,
    accountDisplayName: String,
    checkpoint: AccountReconciliationCheckpoint?,
    hideBalances: Boolean,
) {
    val maskedLabel = formatMaskedAccountHeader(accountDisplayName, account.last4)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_reconcile_sheet_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = maskedLabel,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.passbook_reconcile_sheet_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (checkpoint != null) {
            val dateText = PassbookDateFormatters.formatCashDate(checkpoint.lastReconciledAtEpochMillis)
            val balanceDisplay =
                passbookMaskedAmountDisplay(
                    paise = checkpoint.lastReconciledBalancePaise,
                    hideBalances = hideBalances,
                    showNegativeSign = true,
                )
            val checkpointText =
                if (hideBalances) {
                    stringResource(R.string.passbook_reconcile_last_checkpoint_masked, dateText)
                } else {
                    stringResource(
                        R.string.passbook_reconcile_last_checkpoint,
                        dateText,
                        balanceDisplay.visualText,
                    )
                }
            Text(
                text = checkpointText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_LAST_CHECKPOINT),
            )
        }
    }
}

@Composable
internal fun ReconciliationBalanceCard(
    clearedBalancePaise: Long,
    differencePaise: Long?,
    hideBalances: Boolean,
) {
    val clearedDisplay =
        passbookMaskedAmountDisplay(
            paise = clearedBalancePaise,
            hideBalances = hideBalances,
            showNegativeSign = true,
        )
    val diffDisplay =
        differencePaise?.let {
            passbookMaskedAmountDisplay(
                paise = it,
                hideBalances = hideBalances,
                showNegativeSign = true,
            )
        }
    val differenceVisual =
        when {
            differencePaise == null -> stringResource(R.string.passbook_reconcile_difference_pending)
            differencePaise == 0L && hideBalances ->
                stringResource(R.string.passbook_reconcile_difference_matched_masked)
            differencePaise == 0L -> stringResource(R.string.passbook_reconcile_difference_matched)
            else -> diffDisplay?.visualText.orEmpty()
        }
    val differenceSpoken =
        when {
            differencePaise == null -> differenceVisual
            differencePaise == 0L -> stringResource(R.string.passbook_reconcile_difference_matched_masked)
            else -> diffDisplay?.spokenText.orEmpty()
        }
    val clearedLabel = stringResource(R.string.passbook_reconcile_cleared_balance_label)
    val diffLabel = stringResource(R.string.passbook_reconcile_difference_label)
    val balanceStatusAnnouncement =
        stringResource(
            R.string.passbook_reconcile_balance_status_announcement,
            clearedLabel,
            clearedDisplay.spokenText,
            diffLabel,
            differenceSpoken,
        )

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PoliteStatusAnnouncement(
                announcement = balanceStatusAnnouncement,
                modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_BALANCE_LIVE_STATUS),
            )
            AdaptiveKeyValueRow(
                modifier =
                    Modifier
                        .testTag(PassbookReconciliationTestTags.RECONCILE_CLEARED_BALANCE)
                        .passbookMaskedContainerSemantics(
                            contentDescription = "$clearedLabel, ${clearedDisplay.spokenText}",
                        ),
                labelContent = { labelModifier ->
                    Text(
                        text = clearedLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = labelModifier,
                    )
                },
                valueContent = {
                    Text(
                        text = clearedDisplay.visualText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            AdaptiveKeyValueRow(
                modifier =
                    Modifier
                        .testTag(PassbookReconciliationTestTags.RECONCILE_DIFFERENCE)
                        .passbookMaskedContainerSemantics(
                            contentDescription = "$diffLabel, $differenceSpoken",
                        ),
                labelContent = { labelModifier ->
                    Text(
                        text = diffLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = labelModifier,
                    )
                },
                valueContent = {
                    Text(
                        text = differenceVisual,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color =
                            when {
                                differencePaise == 0L -> MaterialTheme.colorScheme.primary
                                differencePaise != null -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                },
            )
        }
    }
}

@Composable
private fun ReconciliationSheetActions(
    parsedStatementPaise: Long?,
    differencePaise: Long?,
    onLockReconciled: (Long) -> Unit,
    onCreateAdjustment: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val canLock = parsedStatementPaise != null && differencePaise == 0L
    val canCreateAdjustment = differencePaise != null && differencePaise != 0L

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canCreateAdjustment) {
            OutlinedButton(
                onClick = { onCreateAdjustment(differencePaise) },
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_reconcile_adjustment_cta))
            }
            AccessibleInlineStatusText(
                text = stringResource(R.string.passbook_reconcile_adjustment_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AdaptiveActionRow(
            primaryAction = { actionModifier ->
                Button(
                    onClick = { parsedStatementPaise?.let(onLockReconciled) },
                    enabled = canLock,
                    shape = CircleShape,
                    modifier =
                        actionModifier
                            .heightIn(min = 48.dp)
                            .testTag(PassbookReconciliationTestTags.RECONCILE_LOCK_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.passbook_reconcile_lock_cta),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            },
            secondaryAction = { actionModifier ->
                TextButton(
                    onClick = onDismiss,
                    modifier = actionModifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.passbook_cancel))
                }
            },
        )
    }
}

@Composable
internal fun ReconciliationCandidateRow(
    candidate: AccountReconciliationCandidate,
    hideBalances: Boolean,
    onToggle: () -> Unit,
) {
    LocalReconciliationCandidateRowCompositionObserver.current?.invoke(candidate.transaction.id)
    val isCleared = candidate.status == TransactionReconciliationStatus.CLEARED
    val statusVisual = reconciliationStatusVisual(candidate.status)
    val merchant =
        candidate.transaction.merchantDisplayName.ifBlank {
            stringResource(R.string.passbook_unknown_merchant)
        }
    val dateLabel = PassbookDateFormatters.formatCashDate(candidate.transaction.occurredAtEpochMillis)
    val amountDisplay =
        passbookMaskedAmountDisplay(
            paise = candidate.signedDeltaPaise,
            hideBalances = hideBalances,
            showNegativeSign = true,
        )
    val statusLabel =
        stringResource(
            if (isCleared) {
                R.string.passbook_reconciliation_status_cleared
            } else {
                R.string.passbook_reconciliation_status_uncleared
            },
        )
    val rowCd =
        stringResource(
            R.string.passbook_reconcile_row_toggle_cd,
            merchant,
            dateLabel,
            amountDisplay.spokenText,
            statusLabel,
        )

    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(PassbookReconciliationTestTags.reconcileRowToggleTag(candidate.transaction.id))
                .reconciliationToggleable(
                    status = candidate.status,
                    onToggle = onToggle,
                ),
    ) {
        AdaptiveKeyValueRow(
            modifier =
                Modifier
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .passbookMaskedContainerSemantics(contentDescription = rowCd),
            horizontalSpacing = 10.dp,
            leadingContent = {
                Icon(
                    imageVector = statusVisual.icon,
                    contentDescription = null,
                    tint = statusVisual.tint,
                    modifier = Modifier.size(20.dp),
                )
            },
            labelContent = { labelModifier ->
                Column(modifier = labelModifier) {
                    Text(
                        text = merchant,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = dateLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            valueContent = {
                Text(
                    text = amountDisplay.visualText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
        )
    }
}

private fun formatMaskedAccountHeader(
    displayName: String,
    last4: String,
): String {
    val sanitizedName = AccountMaskValidator.redactAccountRuns(displayName.trim())
    val safeLast4 = AccountMaskValidator.requireMaskedLast4(last4)
    if (sanitizedName.contains(safeLast4)) return sanitizedName
    return "$sanitizedName ••$safeLast4"
}
