package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PoliteStatusAnnouncement
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
    onOpenOfflineFxRates: ((String?) -> Unit)? = null,
    draft: PassbookReconciliationDraft? = null,
    onDraftChange: ((PassbookReconciliationDraft) -> Unit)? = null,
) {
    var localDraft by rememberSaveable(
        summary.account.accountId,
        stateSaver = PassbookReconciliationDraft.NullableSaver,
    ) {
        mutableStateOf<PassbookReconciliationDraft?>(
            PassbookReconciliationDraft(accountId = summary.account.accountId),
        )
    }
    val activeDraft =
        if (onDraftChange != null) {
            draft?.takeIf { it.accountId == summary.account.accountId }
                ?: PassbookReconciliationDraft(accountId = summary.account.accountId)
        } else {
            localDraft?.takeIf { it.accountId == summary.account.accountId }
                ?: PassbookReconciliationDraft(accountId = summary.account.accountId)
        }
    val updateDraft: ((PassbookReconciliationDraft) -> PassbookReconciliationDraft) -> Unit = { transform ->
        val updated = transform(activeDraft)
        if (onDraftChange != null) {
            onDraftChange(updated)
        } else {
            localDraft = updated
        }
    }
    val maskedAccountHeader =
        remember(accountDisplayName, summary.account.last4) {
            formatMaskedAccountHeader(accountDisplayName, summary.account.last4)
        }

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
                    maskedAccountHeader = maskedAccountHeader,
                    checkpoint = summary.checkpoint,
                    ignoredMismatchedCheckpoint = summary.ignoredMismatchedCheckpoint,
                    currencyCode = summary.currencyCode,
                    hideBalances = hideBalances,
                )
            }
            if (!summary.isNativeForeignMode && summary.unconvertedForeignCount > 0) {
                item(key = "reconciliation_unconverted_fx_banner", contentType = "fx_warning_banner") {
                    ReconciliationUnconvertedFxBanner(
                        unconvertedCount = summary.unconvertedForeignCount,
                        unconvertedCurrencyCodes = summary.unconvertedCurrencyCodes,
                        onOpenOfflineFxRates = onOpenOfflineFxRates,
                    )
                }
            }
            item(key = "reconciliation_statement", contentType = "statement_controls") {
                ReconciliationStatementSection(
                    draft = activeDraft,
                    onDraftChange = updateDraft,
                    accountHeaderLabel = maskedAccountHeader,
                    clearedBalancePaise = summary.clearedBalancePaise,
                    currencyCode = summary.currencyCode,
                    hideBalances = hideBalances,
                    hasBlockedClearedForeignTransactions = summary.hasBlockedClearedForeignTransactions,
                    unconvertedCurrencyCodes = summary.unconvertedCurrencyCodes,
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

@Suppress("LongParameterList")
@Composable
private fun ReconciliationStatementSection(
    draft: PassbookReconciliationDraft,
    onDraftChange: ((PassbookReconciliationDraft) -> PassbookReconciliationDraft) -> Unit,
    accountHeaderLabel: String,
    clearedBalancePaise: Long,
    currencyCode: String,
    hideBalances: Boolean,
    hasBlockedClearedForeignTransactions: Boolean = false,
    unconvertedCurrencyCodes: List<String> = emptyList(),
    onLockReconciled: (statementBalancePaise: Long) -> Unit,
    onCreateAdjustment: (differencePaise: Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val statementInput = draft.statementInput
    val hasExplicitMinus = statementInput.trimStart().startsWith("-")
    val isNegative = draft.isNegative || hasExplicitMinus
    val effectiveStatementInput =
        if (statementInput.isNotBlank() && isNegative && !hasExplicitMinus) {
            "-$statementInput"
        } else {
            statementInput
        }
    val parsedStatementPaise =
        PassbookReconciliationCalculator.parseStatementBalancePaise(
            rawInput = effectiveStatementInput,
            currencyCode = currencyCode,
        )
    val isInputInvalid = statementInput.isNotBlank() && statementInput.trim() != "-" && parsedStatementPaise == null
    val differencePaise =
        PassbookReconciliationCalculator.computeDifferencePaise(
            statementBalancePaise = parsedStatementPaise,
            clearedBalancePaise = clearedBalancePaise,
        )
    val signToggleCd = stringResource(R.string.passbook_reconcile_sign_toggle_cd)
    val signStateDesc =
        stringResource(
            if (isNegative) {
                R.string.passbook_reconcile_sign_state_negative
            } else {
                R.string.passbook_reconcile_sign_state_positive
            },
        )
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
    val statementInputLabel =
        if (currencyLabel.isNotEmpty()) {
            stringResource(R.string.passbook_reconcile_statement_input_label_currency, currencyLabel)
        } else {
            stringResource(R.string.passbook_reconcile_statement_input_label)
        }
    val statementKeyboardType =
        if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
            KeyboardType.Number
        } else {
            KeyboardType.Decimal
        }
    val toggleStatementSign: () -> Unit = {
        onDraftChange { current ->
            if (current.statementInput.trimStart().startsWith("-")) {
                current.copy(
                    statementInput = current.statementInput.trimStart().removePrefix("-"),
                    isNegative = false,
                )
            } else {
                current.copy(isNegative = !current.isNegative)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ReconciliationBalanceCard(
            clearedBalancePaise = clearedBalancePaise,
            differencePaise = differencePaise,
            hideBalances = hideBalances,
            currencyCode = currencyCode,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedButton(
                onClick = toggleStatementSign,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_SIGN_TOGGLE)
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = signToggleCd
                            stateDescription = signStateDesc
                            onClick {
                                toggleStatementSign()
                                true
                            }
                        },
            ) {
                Text(
                    text = if (isNegative) "−" else "+",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            PrivateSmsLabeledTextField(
                value = statementInput,
                onValueChange = { updated ->
                    onDraftChange { current ->
                        current.copy(
                            statementInput = updated,
                            isNegative = if (updated.trimStart().startsWith("-")) true else current.isNegative,
                        )
                    }
                },
                label = statementInputLabel,
                placeholder = stringResource(R.string.passbook_reconcile_statement_input_placeholder),
                singleLine = true,
                isError = isInputInvalid,
                supportingText =
                    if (isInputInvalid) {
                        stringResource(R.string.passbook_reconcile_statement_input_invalid)
                    } else {
                        null
                    },
                keyboardOptions = KeyboardOptions(keyboardType = statementKeyboardType),
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_STATEMENT_INPUT),
            )
        }
        ReconciliationSheetActions(
            accountHeaderLabel = accountHeaderLabel,
            currencyCode = currencyCode,
            hideBalances = hideBalances,
            parsedStatementPaise = parsedStatementPaise,
            differencePaise = differencePaise,
            pendingAdjustmentPaise = draft.pendingAdjustmentPaise,
            onPendingAdjustmentPaiseChange = { nextPending ->
                onDraftChange { current -> current.copy(pendingAdjustmentPaise = nextPending) }
            },
            hasBlockedClearedForeignTransactions = hasBlockedClearedForeignTransactions,
            unconvertedCurrencyCodes = unconvertedCurrencyCodes,
            onLockReconciled = onLockReconciled,
            onCreateAdjustment = onCreateAdjustment,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun ReconciliationUnconvertedFxBanner(
    unconvertedCount: Int,
    unconvertedCurrencyCodes: List<String>,
    onOpenOfflineFxRates: ((String?) -> Unit)?,
) {
    val currencyListLabel = unconvertedCurrencyCodes.joinToString(", ")
    val bodyText =
        if (unconvertedCount == 1) {
            stringResource(R.string.passbook_reconcile_unconverted_fx_banner_single, currencyListLabel)
        } else {
            stringResource(
                R.string.passbook_reconcile_unconverted_fx_banner_plural,
                unconvertedCount,
                currencyListLabel,
            )
        }
    val firstCurrency = unconvertedCurrencyCodes.firstOrNull()
    val ctaText =
        if (unconvertedCurrencyCodes.size == 1 && firstCurrency != null) {
            stringResource(R.string.passbook_reconcile_open_fx_rates_single_cta, firstCurrency)
        } else {
            stringResource(R.string.passbook_reconcile_open_fx_rates_plural_cta)
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookReconciliationTestTags.RECONCILE_UNCONVERTED_FX_BANNER),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_reconcile_unconverted_fx_banner_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            AccessibleInlineStatusText(
                text = bodyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (onOpenOfflineFxRates != null) {
                PrivateSmsOutlinedButton(
                    onClick = { onOpenOfflineFxRates(firstCurrency) },
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                    colors =
                        ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_OPEN_FX_RATES_BUTTON),
                ) {
                    Text(text = ctaText)
                }
            }
        }
    }
}

@Composable
private fun ReconciliationSheetHeader(
    maskedAccountHeader: String,
    checkpoint: AccountReconciliationCheckpoint?,
    ignoredMismatchedCheckpoint: AccountReconciliationCheckpoint? = null,
    currencyCode: String,
    hideBalances: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.passbook_reconcile_sheet_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = maskedAccountHeader,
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
                    currencyCode = currencyCode,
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
        } else if (ignoredMismatchedCheckpoint != null) {
            AccessibleInlineStatusText(
                text =
                    stringResource(
                        R.string.passbook_reconcile_mismatched_checkpoint_notice,
                        InrCurrencyFormatter.normalizeCurrencyCode(ignoredMismatchedCheckpoint.currencyCode),
                        InrCurrencyFormatter.normalizeCurrencyCode(currencyCode),
                    ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_MISMATCHED_CHECKPOINT_NOTICE),
            )
        }
    }
}

@Composable
internal fun ReconciliationBalanceCard(
    clearedBalancePaise: Long,
    differencePaise: Long?,
    hideBalances: Boolean,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
) {
    val clearedDisplay =
        passbookMaskedAmountDisplay(
            paise = clearedBalancePaise,
            hideBalances = hideBalances,
            showNegativeSign = true,
            currencyCode = currencyCode,
        )
    val diffDisplay =
        differencePaise?.let {
            passbookMaskedAmountDisplay(
                paise = it,
                hideBalances = hideBalances,
                showNegativeSign = true,
                currencyCode = currencyCode,
            )
        }
    val zeroAmountFormatted = InrCurrencyFormatter.formatAmount(0L, currencyCode)
    val differenceVisual =
        when {
            differencePaise == null -> stringResource(R.string.passbook_reconcile_difference_pending)
            differencePaise == 0L && hideBalances ->
                stringResource(R.string.passbook_reconcile_difference_matched_masked)
            differencePaise == 0L ->
                stringResource(R.string.passbook_reconcile_difference_matched, zeroAmountFormatted)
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

@Suppress("LongParameterList")
@Composable
private fun ReconciliationSheetActions(
    accountHeaderLabel: String,
    currencyCode: String,
    hideBalances: Boolean,
    parsedStatementPaise: Long?,
    differencePaise: Long?,
    pendingAdjustmentPaise: Long?,
    onPendingAdjustmentPaiseChange: (Long?) -> Unit,
    hasBlockedClearedForeignTransactions: Boolean = false,
    unconvertedCurrencyCodes: List<String> = emptyList(),
    onLockReconciled: (Long) -> Unit,
    onCreateAdjustment: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val canLock = parsedStatementPaise != null && differencePaise == 0L && !hasBlockedClearedForeignTransactions
    val canCreateAdjustment = differencePaise != null && differencePaise != 0L
    val isAdjustmentEnabled = !hideBalances && !hasBlockedClearedForeignTransactions

    val confirmedAdjustmentPaise = pendingAdjustmentPaise
    if (confirmedAdjustmentPaise != null && isAdjustmentEnabled) {
        ReconciliationAdjustmentConfirmDialog(
            accountHeaderLabel = accountHeaderLabel,
            differencePaise = confirmedAdjustmentPaise,
            currencyCode = currencyCode,
            onConfirm = {
                onPendingAdjustmentPaiseChange(null)
                if (isAdjustmentEnabled) {
                    onCreateAdjustment(confirmedAdjustmentPaise)
                }
            },
            onDismiss = { onPendingAdjustmentPaiseChange(null) },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasBlockedClearedForeignTransactions) {
            val currencyListLabel =
                unconvertedCurrencyCodes
                    .ifEmpty { listOf("FX") }
                    .joinToString(", ")
            AccessibleInlineStatusText(
                text =
                    stringResource(
                        R.string.passbook_reconcile_fx_action_guard_helper,
                        currencyListLabel,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_FX_ACTION_GUARD_HELPER),
            )
        }
        if (canCreateAdjustment) {
            OutlinedButton(
                onClick = {
                    if (isAdjustmentEnabled) {
                        onPendingAdjustmentPaiseChange(differencePaise)
                    }
                },
                enabled = isAdjustmentEnabled,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_BUTTON),
            ) {
                Text(stringResource(R.string.passbook_reconcile_adjustment_cta))
            }
            if (!hasBlockedClearedForeignTransactions) {
                AccessibleInlineStatusText(
                    text =
                        stringResource(
                            if (hideBalances) {
                                R.string.passbook_reconcile_adjustment_privacy_guard_helper
                            } else {
                                R.string.passbook_reconcile_adjustment_helper
                            },
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        if (hideBalances) {
                            Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_PRIVACY_HELPER)
                        } else {
                            Modifier
                        },
                )
            }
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
private fun ReconciliationAdjustmentConfirmDialog(
    accountHeaderLabel: String,
    differencePaise: Long,
    currencyCode: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val direction = PassbookReconciliationCalculator.adjustmentDirectionForDifference(differencePaise)
    val directionLabel =
        stringResource(
            if (direction == TransactionDirection.CREDIT) {
                R.string.passbook_reconcile_adjustment_direction_credit
            } else {
                R.string.passbook_reconcile_adjustment_direction_debit
            },
        )
    val formattedAmount =
        InrCurrencyFormatter.formatAmount(
            amountMinorUnits = kotlin.math.abs(differencePaise),
            currencyCode = currencyCode,
        )
    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.passbook_reconcile_adjustment_confirm_title),
        modifier = Modifier.testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_DIALOG),
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_PROCEED),
            ) {
                Text(stringResource(R.string.passbook_reconcile_adjustment_confirm_cta))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookReconciliationTestTags.RECONCILE_ADJUSTMENT_CONFIRM_CANCEL),
            ) {
                Text(stringResource(R.string.passbook_cancel))
            }
        },
    ) {
        Text(
            text =
                stringResource(
                    R.string.passbook_reconcile_adjustment_confirm_body,
                    directionLabel,
                    formattedAmount,
                    accountHeaderLabel,
                ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
internal fun ReconciliationCandidateRow(
    candidate: AccountReconciliationCandidate,
    hideBalances: Boolean,
    onToggle: () -> Unit,
    currencyCode: String = candidate.transaction.currencyCode,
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
            paise = candidate.nativeSignedDeltaMinorUnits,
            hideBalances = hideBalances,
            showNegativeSign = true,
            currencyCode = currencyCode,
        )
    val inrEquivalentDisplay =
        if (candidate.fxStatus == ReconciliationFxStatus.CONVERTED_TO_INR) {
            passbookMaskedAmountDisplay(
                paise = candidate.signedDeltaPaise,
                hideBalances = hideBalances,
                showNegativeSign = true,
                currencyCode = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
            )
        } else {
            null
        }
    val missingFxBadgeText =
        if (candidate.fxStatus == ReconciliationFxStatus.UNCONVERTED_MISSING_RATE) {
            stringResource(R.string.passbook_reconcile_row_missing_fx_badge)
        } else {
            null
        }
    val fxSpokenDetail =
        when (candidate.fxStatus) {
            ReconciliationFxStatus.NATIVE -> null
            ReconciliationFxStatus.UNCONVERTED_MISSING_RATE -> missingFxBadgeText
            ReconciliationFxStatus.CONVERTED_TO_INR ->
                inrEquivalentDisplay?.let {
                    stringResource(R.string.passbook_reconcile_row_inr_equivalent_cd, it.spokenText)
                }
        }
    val statusLabel =
        stringResource(
            if (isCleared) {
                R.string.passbook_reconciliation_status_cleared
            } else {
                R.string.passbook_reconciliation_status_uncleared
            },
        )
    val rowCd =
        if (fxSpokenDetail != null) {
            stringResource(
                R.string.passbook_reconcile_row_toggle_with_fx_cd,
                merchant,
                dateLabel,
                amountDisplay.spokenText,
                fxSpokenDetail,
                statusLabel,
            )
        } else {
            stringResource(
                R.string.passbook_reconcile_row_toggle_cd,
                merchant,
                dateLabel,
                amountDisplay.spokenText,
                statusLabel,
            )
        }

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
                Column(
                    modifier = labelModifier,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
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
                    if (missingFxBadgeText != null) {
                        Text(
                            text = missingFxBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier.testTag(
                                    PassbookReconciliationTestTags.reconcileRowMissingFxTag(candidate.transaction.id),
                                ),
                        )
                    }
                }
            },
            valueContent = {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = amountDisplay.visualText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (inrEquivalentDisplay != null) {
                        Text(
                            text =
                                stringResource(
                                    R.string.passbook_reconcile_row_inr_equivalent,
                                    inrEquivalentDisplay.visualText,
                                ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier =
                                Modifier.testTag(
                                    PassbookReconciliationTestTags.reconcileRowInrEquivalentTag(
                                        candidate.transaction.id,
                                    ),
                                ),
                        )
                    }
                }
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
