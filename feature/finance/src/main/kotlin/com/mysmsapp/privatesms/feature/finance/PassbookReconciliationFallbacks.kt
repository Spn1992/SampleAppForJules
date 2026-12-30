package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus

@Composable
internal fun ActivityReconciliationStatusControl(
    sourceSmsId: String,
    status: TransactionReconciliationStatus,
    onToggleCleared: (() -> Unit)?,
) {
    if (onToggleCleared == null && status == TransactionReconciliationStatus.UNCLEARED) return
    val isReconciled = status == TransactionReconciliationStatus.RECONCILED
    val isInteractive = !isReconciled && onToggleCleared != null
    val statusCd = stringResource(reconciliationStatusDescriptionRes(status))
    val icon = reconciliationStatusIcon(status)
    val tint =
        if (status == TransactionReconciliationStatus.UNCLEARED) {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.primary
        }
    val interactionModifier =
        if (isInteractive) {
            Modifier.clickable(role = Role.Checkbox, onClick = onToggleCleared)
        } else {
            Modifier
        }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .size(48.dp)
                .then(interactionModifier)
                .semantics {
                    if (isInteractive) role = Role.Checkbox
                    contentDescription = statusCd
                }.testTag(PassbookReconciliationTestTags.rowStatusToggleTag(sourceSmsId)),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(if (isReconciled) 16.dp else 18.dp),
        )
    }
}

private fun reconciliationStatusDescriptionRes(status: TransactionReconciliationStatus): Int =
    when (status) {
        TransactionReconciliationStatus.UNCLEARED -> R.string.passbook_reconciliation_toggle_to_cleared_cd
        TransactionReconciliationStatus.CLEARED -> R.string.passbook_reconciliation_toggle_to_uncleared_cd
        TransactionReconciliationStatus.RECONCILED -> R.string.passbook_reconciliation_locked_cd
    }

private fun reconciliationStatusIcon(status: TransactionReconciliationStatus) =
    when (status) {
        TransactionReconciliationStatus.UNCLEARED -> Icons.Outlined.RadioButtonUnchecked
        TransactionReconciliationStatus.CLEARED -> Icons.Filled.CheckCircle
        TransactionReconciliationStatus.RECONCILED -> Icons.Outlined.Lock
    }

internal fun executeBulkReconciliationAction(
    context: Context,
    selectedIds: Set<String>,
    targetStatus: TransactionReconciliationStatus,
    onBulkSetReconciliationStatus: ((Set<String>, TransactionReconciliationStatus) -> Unit)?,
    onLocalFeedback: (PassbookBulkActionKind, PassbookBulkUndoAction) -> Unit,
) {
    if (selectedIds.isEmpty()) return
    if (onBulkSetReconciliationStatus != null) {
        onBulkSetReconciliationStatus(selectedIds, targetStatus)
        return
    }
    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
    val existing = store.annotations.value
    val unlocked =
        selectedIds.filterTo(LinkedHashSet()) { txnId ->
            (existing[txnId]?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED) !=
                TransactionReconciliationStatus.RECONCILED
        }
    if (unlocked.isEmpty()) return
    val prior = unlocked.associateWith { existing[it] }
    store.batchSetReconciliationStatus(transactionIds = unlocked, status = targetStatus)
    val skipped = selectedIds.size - unlocked.size
    val kind =
        if (targetStatus == TransactionReconciliationStatus.CLEARED) {
            PassbookBulkActionKind.MarkedCleared(affectedCount = unlocked.size, skippedReconciledCount = skipped)
        } else {
            PassbookBulkActionKind.MarkedUncleared(affectedCount = unlocked.size, skippedReconciledCount = skipped)
        }
    onLocalFeedback(kind, PassbookBulkUndoAction.ReconciliationStatus(prior))
}

internal fun executeToggleTransactionClearedFallback(
    context: Context,
    transactionId: String,
    callback: ((String) -> Unit)?,
) {
    if (callback != null) {
        callback(transactionId)
        return
    }
    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
    val current = store.annotations.value[transactionId]?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
    if (current == TransactionReconciliationStatus.RECONCILED) return
    val next =
        if (current == TransactionReconciliationStatus.CLEARED) {
            TransactionReconciliationStatus.UNCLEARED
        } else {
            TransactionReconciliationStatus.CLEARED
        }
    store.batchSetReconciliationStatus(setOf(transactionId), next)
}

internal fun executeCompleteAccountReconciliationFallback(
    context: Context,
    state: PassbookUiState,
    accountId: String,
    statementBalancePaise: Long,
    callback: ((String, Long) -> Unit)?,
) {
    if (callback != null) {
        callback(accountId, statementBalancePaise)
        return
    }
    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
    val account = (state.summary.accounts + state.hiddenAccounts).firstOrNull { it.accountId == accountId } ?: return
    val reconSummary =
        PassbookReconciliationCalculator.computeSummary(
            account = account,
            allTransactions = state.summary.allTransactions,
            annotations = store.annotations.value,
            checkpoint = store.reconciliationCheckpoints.value[accountId],
            cashWalletOpeningBalance = state.cashWalletOpeningBalance,
        )
    val now = state.referenceTimeMillis
    if (reconSummary.clearedUnlockedTransactionIds.isNotEmpty()) {
        store.batchSetReconciliationStatus(
            transactionIds = reconSummary.clearedUnlockedTransactionIds.toSet(),
            status = TransactionReconciliationStatus.RECONCILED,
            reconciledAtEpochMillis = now,
        )
    }
    store.setAccountReconciliationCheckpoint(
        accountId = accountId,
        reconciledAtEpochMillis = now,
        reconciledBalancePaise = statementBalancePaise,
    )
}

internal fun executeCreateReconciliationAdjustmentFallback(
    context: Context,
    state: PassbookUiState,
    accountId: String,
    differencePaise: Long,
    callback: ((String, Long) -> Unit)?,
) {
    if (callback != null) {
        callback(accountId, differencePaise)
        return
    }
    val direction = PassbookReconciliationCalculator.adjustmentDirectionForDifference(differencePaise) ?: return
    val account = (state.summary.accounts + state.hiddenAccounts).firstOrNull { it.accountId == accountId } ?: return
    val entry =
        ManualCashExpense(
            merchantName = context.getString(R.string.passbook_reconcile_adjustment_merchant),
            amountPaise = kotlin.math.abs(differencePaise),
            category = PassbookExpenseCategory.OTHER,
            occurredAtEpochMillis = state.referenceTimeMillis,
            note = context.getString(R.string.passbook_reconcile_adjustment_note),
            state = FinancialTransactionState.POSTED_EXPENSE,
            direction = direction,
            accountId = account.accountId,
            institution = account.institution,
            accountKind = account.accountKind,
            last4 = account.last4,
        )
    val store = PassbookLocalMetadataStoreRegistry.getOrCreate(context)
    store.upsertManualCashExpense(entry)
    store.batchSetReconciliationStatus(setOf(entry.id), TransactionReconciliationStatus.CLEARED)
}
