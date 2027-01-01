package com.mysmsapp.privatesms.feature.finance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

@Stable
internal class PassbookAccountsFxModalState(
    reconcileAccountId: String? = null,
    showOfflineFxRatesSheet: Boolean = false,
    offlineFxInitialCurrencyCode: String? = null,
    returnToReconcileAccountIdOnFxDismiss: String? = null,
    reconciliationDraft: PassbookReconciliationDraft? = null,
) {
    var reconcileAccountId by mutableStateOf(reconcileAccountId)
    var showOfflineFxRatesSheet by mutableStateOf(showOfflineFxRatesSheet)
    var offlineFxInitialCurrencyCode by mutableStateOf(offlineFxInitialCurrencyCode)
    var returnToReconcileAccountIdOnFxDismiss by mutableStateOf(returnToReconcileAccountIdOnFxDismiss)
    var reconciliationDraft by mutableStateOf(reconciliationDraft)

    val hasActiveModal: Boolean
        get() = showOfflineFxRatesSheet || reconcileAccountId != null

    fun openOfflineFxRates(currencyCode: String?) {
        offlineFxInitialCurrencyCode = currencyCode
        showOfflineFxRatesSheet = true
    }

    fun dismissOfflineFxRates() {
        showOfflineFxRatesSheet = false
        offlineFxInitialCurrencyCode = null
    }

    fun selectReconcileAccount(accountId: String?) {
        if (accountId != null && reconciliationDraft?.accountId != accountId) {
            reconciliationDraft = null
        }
        reconcileAccountId = accountId
    }

    fun clearAll() {
        reconcileAccountId = null
        showOfflineFxRatesSheet = false
        offlineFxInitialCurrencyCode = null
        returnToReconcileAccountIdOnFxDismiss = null
        reconciliationDraft = null
    }

    companion object {
        val Saver: Saver<PassbookAccountsFxModalState, Any> =
            listSaver(
                save = { state ->
                    val draft = state.reconciliationDraft
                    listOf(
                        state.reconcileAccountId,
                        state.showOfflineFxRatesSheet,
                        state.offlineFxInitialCurrencyCode,
                        state.returnToReconcileAccountIdOnFxDismiss,
                        draft?.accountId,
                        draft?.statementInput,
                        draft?.isNegative,
                        draft?.pendingAdjustmentPaise,
                    )
                },
                restore = { saved ->
                    val draftAccountId = saved.getOrNull(4) as? String
                    val restoredDraft =
                        draftAccountId?.let {
                            PassbookReconciliationDraft(
                                accountId = it,
                                statementInput = (saved.getOrNull(5) as? String).orEmpty(),
                                isNegative = (saved.getOrNull(6) as? Boolean) ?: false,
                                pendingAdjustmentPaise = saved.getOrNull(7) as? Long,
                            )
                        }
                    PassbookAccountsFxModalState(
                        reconcileAccountId = saved.getOrNull(0) as? String,
                        showOfflineFxRatesSheet = (saved.getOrNull(1) as? Boolean) ?: false,
                        offlineFxInitialCurrencyCode = saved.getOrNull(2) as? String,
                        returnToReconcileAccountIdOnFxDismiss = saved.getOrNull(3) as? String,
                        reconciliationDraft = restoredDraft,
                    )
                },
            )
    }
}

@Composable
internal fun rememberPassbookAccountsFxModalState(isFinanceLocked: Boolean): PassbookAccountsFxModalState {
    val state = rememberSaveable(saver = PassbookAccountsFxModalState.Saver) { PassbookAccountsFxModalState() }
    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            state.clearAll()
        }
    }
    return state
}

internal data class PassbookReconciliationDraft(
    val accountId: String,
    val statementInput: String = "",
    val isNegative: Boolean = false,
    val pendingAdjustmentPaise: Long? = null,
) {
    companion object {
        val NullableSaver: Saver<PassbookReconciliationDraft?, Any> =
            listSaver(
                save = { draft ->
                    if (draft == null) {
                        emptyList()
                    } else {
                        listOf(
                            draft.accountId,
                            draft.statementInput,
                            draft.isNegative,
                            draft.pendingAdjustmentPaise,
                        )
                    }
                },
                restore = { saved ->
                    if (saved.isEmpty()) {
                        null
                    } else {
                        PassbookReconciliationDraft(
                            accountId = saved[0] as String,
                            statementInput = saved[1] as String,
                            isNegative = saved[2] as Boolean,
                            pendingAdjustmentPaise = saved[3] as Long?,
                        )
                    }
                },
            )
    }
}
