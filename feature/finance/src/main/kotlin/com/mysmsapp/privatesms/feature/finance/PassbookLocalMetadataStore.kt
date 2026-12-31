@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.PassbookMergedDuplicateObserver
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.TransactionReconciliationStatus
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

const val MANUAL_CASH_ID_PREFIX: String = "cash_"
const val MANUAL_CASH_ACCOUNT_ID: String = "manual_cash_wallet"
const val MANUAL_CASH_LAST4: String = "0000"
const val MANUAL_CASH_INSTITUTION: String = "Cash"
const val MANUAL_CASH_DISPLAY_NAME: String = "Cash Wallet"

/**
 * User-configured opening balance and effective date for the offline Cash wallet.
 * Running balance is computed from this opening balance plus manual cash credits minus
 * manual cash debits occurring on or after [effectiveDateEpochMillis].
 */
data class CashWalletOpeningBalance(
    val openingBalancePaise: Long,
    val effectiveDateEpochMillis: Long,
    val updatedAtEpochMillis: Long = effectiveDateEpochMillis,
)

/**
 * User-logged cash expense stored locally in `feature/finance` without requiring a source SMS row.
 */
data class ManualCashExpense(
    val id: String = "$MANUAL_CASH_ID_PREFIX${UUID.randomUUID()}",
    val merchantName: String,
    val amountPaise: Long,
    val category: PassbookExpenseCategory? = null,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    val direction: TransactionDirection = TransactionDirection.DEBIT,
    val accountId: String = MANUAL_CASH_ACCOUNT_ID,
    val institution: String = MANUAL_CASH_INSTITUTION,
    val accountKind: AccountKind = AccountKind.WALLET,
    val last4: String = MANUAL_CASH_LAST4,
    val counterpartyAccountId: String? = null,
    val adjustsManualNetWorthBalance: Boolean = false,
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
) {
    val isTransfer: Boolean
        get() = state == FinancialTransactionState.INTERNAL_TRANSFER && direction == TransactionDirection.NEUTRAL

    fun toFinancialTransaction(): FinancialTransaction {
        val trimmedMerchant = merchantName.trim()
        val resolvedAccountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(accountId)
        val resolvedInstitution = PassbookLocalMetadataJsonCodec.normalizeManualInstitution(institution)
        val resolvedLast4 = PassbookLocalMetadataJsonCodec.normalizeMaskedLast4(last4)
        val resolvedCounterpartyAccountId =
            PassbookLocalMetadataJsonCodec.normalizeCounterpartyAccountId(
                rawCounterpartyId = counterpartyAccountId,
                sourceAccountId = resolvedAccountId,
            )
        val isNeutralTransfer = direction == TransactionDirection.NEUTRAL
        val resolvedState =
            if (isNeutralTransfer) {
                FinancialTransactionState.INTERNAL_TRANSFER
            } else {
                state
            }
        val resolvedDirection =
            if (isNeutralTransfer) {
                TransactionDirection.NEUTRAL
            } else {
                direction
            }
        val resolvedPaymentRail =
            when (accountKind) {
                AccountKind.WALLET -> PaymentRail.WALLET
                AccountKind.CREDIT_CARD,
                AccountKind.RUPAY_CREDIT_CARD,
                -> PaymentRail.CARD
                AccountKind.BANK_ACCOUNT -> PaymentRail.UPI
            }
        return FinancialTransaction(
            id = id,
            sourceSmsId = "manual_$id",
            accountId = resolvedAccountId,
            counterpartyAccountId = resolvedCounterpartyAccountId,
            institution = resolvedInstitution,
            accountKind = accountKind,
            last4 = resolvedLast4,
            state = resolvedState,
            merchantRaw = trimmedMerchant,
            merchantNormalized = trimmedMerchant.lowercase(Locale.ROOT),
            merchantDisplayName = trimmedMerchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = resolvedPaymentRail,
            direction = resolvedDirection,
            userOverridden = resolvedState != FinancialTransactionState.POSTED_EXPENSE,
            currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(currencyCode),
        )
    }
}

/**
 * Computes the offline Cash Wallet running balance from [openingBalance] and [manualEntries],
 * crediting Cash Wallet when it is a transfer destination, debiting it when it is a transfer
 * source, applying direct Cash Wallet credits/debits, and ignoring entries on other accounts.
 */
fun calculateCashWalletRunningBalancePaise(
    openingBalance: CashWalletOpeningBalance?,
    manualEntries: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation> = emptyMap(),
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long? {
    val config = openingBalance ?: return null
    var balance = config.openingBalancePaise
    for (entry in manualEntries) {
        balance +=
            computeCashWalletEntryDeltaPaise(
                entry = entry,
                effectiveDateEpochMillis = config.effectiveDateEpochMillis,
                annotation = annotations[entry.id],
                offlineFxRates = offlineFxRates,
            )
    }
    return balance
}

private fun computeCashWalletEntryDeltaPaise(
    entry: ManualCashExpense,
    effectiveDateEpochMillis: Long,
    annotation: TransactionAnnotation? = null,
    offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
): Long {
    if (entry.occurredAtEpochMillis < effectiveDateEpochMillis) return 0L
    val affectsCashWallet =
        entry.state == FinancialTransactionState.POSTED_EXPENSE ||
            entry.state == FinancialTransactionState.INTERNAL_TRANSFER
    if (!affectsCashWallet) return 0L

    val resolvedAccountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(entry.accountId)
    val resolvedCounterpartyId =
        PassbookLocalMetadataJsonCodec.normalizeCounterpartyAccountId(
            rawCounterpartyId = entry.counterpartyAccountId,
            sourceAccountId = resolvedAccountId,
        )
    val resolvedInrPaise =
        PassbookOfflineFxResolver.resolveInrPaise(
            transaction = entry.toFinancialTransaction(),
            annotation = annotation,
            offlineFxRates = offlineFxRates,
        ) ?: return 0L
    return resolveCashWalletSignedDeltaPaise(
        direction = entry.direction,
        resolvedAccountId = resolvedAccountId,
        resolvedCounterpartyId = resolvedCounterpartyId,
        resolvedInrPaise = resolvedInrPaise,
    )
}

private fun resolveCashWalletSignedDeltaPaise(
    direction: TransactionDirection,
    resolvedAccountId: String,
    resolvedCounterpartyId: String?,
    resolvedInrPaise: Long,
): Long {
    if (direction == TransactionDirection.NEUTRAL) {
        return when {
            resolvedAccountId == MANUAL_CASH_ACCOUNT_ID && resolvedCounterpartyId != null -> -resolvedInrPaise
            resolvedCounterpartyId == MANUAL_CASH_ACCOUNT_ID && resolvedAccountId != MANUAL_CASH_ACCOUNT_ID ->
                resolvedInrPaise
            else -> 0L
        }
    }
    if (resolvedAccountId != MANUAL_CASH_ACCOUNT_ID) return 0L
    return when (direction) {
        TransactionDirection.CREDIT -> resolvedInrPaise
        TransactionDirection.DEBIT -> -resolvedInrPaise
        TransactionDirection.NEUTRAL,
        TransactionDirection.NOTICE,
        -> 0L
    }
}

/**
 * A single category leg within a multi-category split attached to a debit [TransactionAnnotation].
 */
data class TransactionCategorySplit(
    val categoryKey: PassbookCategoryKey,
    val amountPaise: Long,
    val note: String = "",
)

/**
 * Per-account reconciliation checkpoint persisted in encrypted `app_metadata`.
 */
data class AccountReconciliationCheckpoint(
    val accountId: String,
    val lastReconciledAtEpochMillis: Long,
    val lastReconciledBalancePaise: Long,
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
)

/**
 * Personal note, tags, spend exclusion, split personal share, multi-category splits, and
 * reconciliation status attached locally to any Passbook transaction (SMS-derived or manual cash).
 */
data class TransactionAnnotation(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
    val excludedFromSpend: Boolean = false,
    val personalSharePaise: Long? = null,
    val categorySplits: List<TransactionCategorySplit> = emptyList(),
    val billedInrOverridePaise: Long? = null,
    val excludeFromSpendOverride: Boolean? = null,
    val reconciliationStatus: TransactionReconciliationStatus = TransactionReconciliationStatus.UNCLEARED,
    val reconciledAtEpochMillis: Long? = null,
) {
    val isEmpty: Boolean
        get() =
            note.isBlank() &&
                tags.isEmpty() &&
                !excludedFromSpend &&
                personalSharePaise == null &&
                categorySplits.isEmpty() &&
                billedInrOverridePaise == null &&
                excludeFromSpendOverride == null &&
                reconciliationStatus == TransactionReconciliationStatus.UNCLEARED
}

fun isManualCashTransaction(txn: FinancialTransaction): Boolean = txn.id.startsWith(MANUAL_CASH_ID_PREFIX)

fun isManualCashTransactionId(transactionId: String): Boolean = transactionId.startsWith(MANUAL_CASH_ID_PREFIX)

/**
 * Parses comma- or hash-delimited user tag text into deduplicated, trimmed tag labels.
 */
fun parseTransactionTags(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val seen = HashSet<String>()
    val result = ArrayList<String>()
    raw.split(',', '#').forEach { token ->
        val cleaned = token.trim().removePrefix("#").trim()
        if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
            result.add(cleaned)
        }
    }
    return result
}

fun formatTransactionTags(tags: List<String>): String = tags.joinToString(", ")

/**
 * Resolves the user-visible label for [account], preferring a non-blank custom nickname
 * and falling back cleanly to the formatted [FinancialAccountRef.displayName].
 */
fun resolveAccountDisplayName(
    account: FinancialAccountRef,
    accountNicknames: Map<String, String>,
): String =
    accountNicknames[account.accountId]
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: formatAccountDisplayLabel(account)

internal const val MAX_ACCOUNT_NICKNAME_LENGTH: Int = 48

internal fun normalizeAccountNickname(raw: String): String = raw.trim().take(MAX_ACCOUNT_NICKNAME_LENGTH).trim()

private val EMPTY_OFFLINE_FX_RATES_FLOW: StateFlow<Map<String, OfflineFxRate>> =
    MutableStateFlow(emptyMap<String, OfflineFxRate>()).asStateFlow()

private val EMPTY_MERGED_DUPLICATE_LINKS_FLOW: StateFlow<List<PassbookDuplicateMergeLink>> =
    MutableStateFlow(emptyList<PassbookDuplicateMergeLink>()).asStateFlow()

private val EMPTY_DISMISSED_DUPLICATE_PAIRS_FLOW: StateFlow<Set<String>> =
    MutableStateFlow(emptySet<String>()).asStateFlow()

private val EMPTY_RECONCILIATION_CHECKPOINTS_FLOW: StateFlow<Map<String, AccountReconciliationCheckpoint>> =
    MutableStateFlow(emptyMap<String, AccountReconciliationCheckpoint>()).asStateFlow()

private val EMPTY_SAVED_FILTER_PRESETS_FLOW: StateFlow<List<PassbookSavedFilterPreset>> =
    MutableStateFlow<List<PassbookSavedFilterPreset>>(emptyList()).asStateFlow()

/**
 * Local-only persistence for manual cash expenses, per-transaction personal notes/tags,
 * hidden account IDs, custom bank account nicknames, and offline FX exchange rates.
 */
interface PassbookLocalMetadataStore {
    val manualCashExpenses: StateFlow<List<ManualCashExpense>>
    val annotations: StateFlow<Map<String, TransactionAnnotation>>
    val hiddenAccountIds: StateFlow<Set<String>>
    val accountNicknames: StateFlow<Map<String, String>>
    val refundLinks: StateFlow<List<RefundLink>>
    val financialMonthStartDay: StateFlow<Int>
    val cashWalletOpeningBalance: StateFlow<CashWalletOpeningBalance?>
    val offlineFxRates: StateFlow<Map<String, OfflineFxRate>>
        get() = EMPTY_OFFLINE_FX_RATES_FLOW
    val mergedDuplicateLinks: StateFlow<List<PassbookDuplicateMergeLink>>
        get() = EMPTY_MERGED_DUPLICATE_LINKS_FLOW
    val dismissedDuplicatePairKeys: StateFlow<Set<String>>
        get() = EMPTY_DISMISSED_DUPLICATE_PAIRS_FLOW
    val reconciliationCheckpoints: StateFlow<Map<String, AccountReconciliationCheckpoint>>
        get() = EMPTY_RECONCILIATION_CHECKPOINTS_FLOW
    val savedFilterPresets: StateFlow<List<PassbookSavedFilterPreset>>
        get() = EMPTY_SAVED_FILTER_PRESETS_FLOW

    suspend fun awaitHydration() {}

    fun upsertManualCashExpense(expense: ManualCashExpense)

    fun upsertManualCashExpenses(expenses: List<ManualCashExpense>) {
        expenses.forEach(::upsertManualCashExpense)
    }

    fun deleteManualCashExpense(expenseId: String)

    @Suppress("LongParameterList")
    fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean = false,
        personalSharePaise: Long? = null,
        categorySplits: List<TransactionCategorySplit> = emptyList(),
    )

    fun setBilledInrOverride(
        transactionId: String,
        billedInrOverridePaise: Long?,
    ) {}

    fun setExcludeFromSpendOverride(
        transactionId: String,
        excludeFromSpendOverride: Boolean?,
    ) {}

    fun setExcludeFromSpendOverrides(
        transactionIds: Collection<String>,
        excludeFromSpendOverride: Boolean?,
    ) {
        transactionIds.forEach { transactionId ->
            setExcludeFromSpendOverride(transactionId, excludeFromSpendOverride)
        }
    }

    fun setAnnotations(annotations: Map<String, TransactionAnnotation>) {
        annotations.forEach { (transactionId, annotation) ->
            setAnnotation(
                transactionId = transactionId,
                note = annotation.note,
                tags = annotation.tags,
                excludedFromSpend = annotation.excludedFromSpend,
                personalSharePaise = annotation.personalSharePaise,
                categorySplits = annotation.categorySplits,
            )
            if (annotation.billedInrOverridePaise != null) {
                setBilledInrOverride(transactionId, annotation.billedInrOverridePaise)
            }
            if (annotation.excludeFromSpendOverride != null) {
                setExcludeFromSpendOverride(transactionId, annotation.excludeFromSpendOverride)
            }
        }
    }

    fun clearAnnotations(transactionIds: Collection<String>) {
        transactionIds.forEach { transactionId ->
            setAnnotation(
                transactionId = transactionId,
                note = "",
                tags = emptyList(),
            )
        }
    }

    fun batchUpdateAnnotations(
        transactionIds: Set<String>,
        tagsToAppend: List<String> = emptyList(),
        excludedFromSpend: Boolean? = null,
    )

    fun batchSetReconciliationStatus(
        transactionIds: Set<String>,
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long? = null,
    ) = Unit

    fun setAccountReconciliationCheckpoint(
        accountId: String,
        reconciledAtEpochMillis: Long,
        reconciledBalancePaise: Long,
        currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
    ) = Unit

    fun clearAccountReconciliationCheckpoint(accountId: String) = Unit

    fun upsertSavedFilterPreset(preset: PassbookSavedFilterPreset) = Unit

    fun deleteSavedFilterPreset(presetId: String) = Unit

    fun restoreAnnotations(priorAnnotations: Map<String, TransactionAnnotation?>)

    fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    )

    fun restoreAllHiddenAccounts()

    fun setAccountNickname(
        accountId: String,
        nickname: String,
    )

    fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    )

    fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    )

    fun setFinancialMonthStartDay(startDay: Int)

    fun setCashWalletOpeningBalance(
        openingBalancePaise: Long,
        effectiveDateEpochMillis: Long,
    )

    fun clearCashWalletOpeningBalance()

    fun setOfflineFxRate(
        currencyCode: String,
        rateMicroInrPerUnit: Long,
    ) = Unit

    fun removeOfflineFxRate(currencyCode: String) = Unit

    fun recordMergedDuplicateLink(
        keptTransactionId: String,
        droppedTransactionId: String,
    ) = Unit

    fun removeMergedDuplicateLink(droppedTransactionId: String) = Unit

    fun dismissDuplicatePair(pairKey: String) = Unit

    fun restoreDismissedDuplicatePair(pairKey: String) = Unit

    fun clearAll()
}

@Suppress("TooManyFunctions", "LongParameterList")
class InMemoryPassbookLocalMetadataStore(
    initialManualExpenses: List<ManualCashExpense> = emptyList(),
    initialAnnotations: Map<String, TransactionAnnotation> = emptyMap(),
    initialHiddenAccountIds: Set<String> = emptySet(),
    initialAccountNicknames: Map<String, String> = emptyMap(),
    initialRefundLinks: List<RefundLink> = emptyList(),
    initialFinancialMonthStartDay: Int = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
    initialCashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    initialOfflineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    initialMergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    initialDismissedDuplicatePairKeys: Set<String> = emptySet(),
    initialReconciliationCheckpoints: Map<String, AccountReconciliationCheckpoint> = emptyMap(),
    initialSavedFilterPresets: List<PassbookSavedFilterPreset> = emptyList(),
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : PassbookLocalMetadataStore {
    private val _manualCashExpenses = MutableStateFlow(initialManualExpenses)
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations = MutableStateFlow(seedAnnotations(initialManualExpenses, initialAnnotations))
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

    private val _hiddenAccountIds: MutableStateFlow<Set<String>> =
        MutableStateFlow(initialHiddenAccountIds.filterTo(LinkedHashSet()) { it.isNotBlank() })
    override val hiddenAccountIds: StateFlow<Set<String>> = _hiddenAccountIds.asStateFlow()

    private val _accountNicknames: MutableStateFlow<Map<String, String>> =
        MutableStateFlow(normalizeAccountNicknames(initialAccountNicknames))
    override val accountNicknames: StateFlow<Map<String, String>> = _accountNicknames.asStateFlow()

    private val _refundLinks: MutableStateFlow<List<RefundLink>> =
        MutableStateFlow(normalizeRefundLinks(initialRefundLinks))
    override val refundLinks: StateFlow<List<RefundLink>> = _refundLinks.asStateFlow()

    private val _financialMonthStartDay: MutableStateFlow<Int> =
        MutableStateFlow(PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(initialFinancialMonthStartDay))
    override val financialMonthStartDay: StateFlow<Int> = _financialMonthStartDay.asStateFlow()

    private val _cashWalletOpeningBalance: MutableStateFlow<CashWalletOpeningBalance?> =
        MutableStateFlow(sanitizeCashWalletOpeningBalance(initialCashWalletOpeningBalance))
    override val cashWalletOpeningBalance: StateFlow<CashWalletOpeningBalance?> =
        _cashWalletOpeningBalance.asStateFlow()

    private val _offlineFxRates: MutableStateFlow<Map<String, OfflineFxRate>> =
        MutableStateFlow(normalizeOfflineFxRatesMap(initialOfflineFxRates))
    override val offlineFxRates: StateFlow<Map<String, OfflineFxRate>> = _offlineFxRates.asStateFlow()

    private val _mergedDuplicateLinks: MutableStateFlow<List<PassbookDuplicateMergeLink>> =
        MutableStateFlow(normalizeMergedDuplicateLinks(initialMergedDuplicateLinks))
    override val mergedDuplicateLinks: StateFlow<List<PassbookDuplicateMergeLink>> =
        _mergedDuplicateLinks.asStateFlow()

    private val _dismissedDuplicatePairKeys: MutableStateFlow<Set<String>> =
        MutableStateFlow(normalizeDismissedDuplicatePairKeys(initialDismissedDuplicatePairKeys))
    override val dismissedDuplicatePairKeys: StateFlow<Set<String>> =
        _dismissedDuplicatePairKeys.asStateFlow()

    private val _reconciliationCheckpoints: MutableStateFlow<Map<String, AccountReconciliationCheckpoint>> =
        MutableStateFlow(normalizeReconciliationCheckpointsMap(initialReconciliationCheckpoints))
    override val reconciliationCheckpoints: StateFlow<Map<String, AccountReconciliationCheckpoint>> =
        _reconciliationCheckpoints.asStateFlow()

    private val _savedFilterPresets: MutableStateFlow<List<PassbookSavedFilterPreset>> =
        MutableStateFlow(normalizeSavedFilterPresetsList(initialSavedFilterPresets))
    override val savedFilterPresets: StateFlow<List<PassbookSavedFilterPreset>> =
        _savedFilterPresets.asStateFlow()

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        val sanitized = sanitizeManualExpense(expense, clockMillis()) ?: return
        _manualCashExpenses.update { current ->
            val filtered = current.filterNot { it.id == sanitized.id }
            (filtered + sanitized).sortedByDescending { it.occurredAtEpochMillis }
        }
        syncAnnotationForExpense(sanitized)
    }

    override fun upsertManualCashExpenses(expenses: List<ManualCashExpense>) {
        if (expenses.isEmpty()) return
        val sanitizedById = sanitizeManualExpenseBatch(expenses, clockMillis())
        if (sanitizedById.isEmpty()) return
        val sanitizedList = sanitizedById.values.toList()
        _manualCashExpenses.update { current ->
            val filtered = current.filterNot { it.id in sanitizedById }
            (filtered + sanitizedList).sortedByDescending { it.occurredAtEpochMillis }
        }
        syncAnnotationsForExpenses(sanitizedList)
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        _manualCashExpenses.update { current -> current.filterNot { it.id == expenseId } }
        _annotations.update { current -> current - expenseId }
        _refundLinks.update { current ->
            current.filterNot { it.debitTransactionId == expenseId || it.refundTransactionId == expenseId }
        }
    }

    @Suppress("LongParameterList")
    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean,
        personalSharePaise: Long?,
        categorySplits: List<TransactionCategorySplit>,
    ) {
        if (transactionId.isBlank()) return
        val currentAnnotations = _annotations.value
        val (nextAnnotations, nextExpenses) =
            computeSetAnnotation(
                currentAnnotations = currentAnnotations,
                currentExpenses = _manualCashExpenses.value,
                transactionId = transactionId,
                note = note,
                tags = tags,
                excludedFromSpend = excludedFromSpend,
                personalSharePaise = personalSharePaise,
                categorySplits = categorySplits,
                billedInrOverridePaise = currentAnnotations[transactionId]?.billedInrOverridePaise,
                excludeFromSpendOverride = currentAnnotations[transactionId]?.excludeFromSpendOverride,
                reconciliationStatus =
                    currentAnnotations[transactionId]?.reconciliationStatus
                        ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = currentAnnotations[transactionId]?.reconciledAtEpochMillis,
                updatedAtEpochMillis = clockMillis(),
            )
        _annotations.value = nextAnnotations
        _manualCashExpenses.value = nextExpenses
    }

    override fun setBilledInrOverride(
        transactionId: String,
        billedInrOverridePaise: Long?,
    ) {
        if (transactionId.isBlank()) return
        val normalizedOverride = billedInrOverridePaise?.takeIf { it > 0L }
        val now = clockMillis()
        _annotations.update { current ->
            val existing = current[transactionId]
            val candidate =
                TransactionAnnotation(
                    transactionId = transactionId,
                    note = existing?.note.orEmpty(),
                    tags = existing?.tags.orEmpty(),
                    updatedAtEpochMillis = now,
                    excludedFromSpend = existing?.excludedFromSpend == true,
                    personalSharePaise = existing?.personalSharePaise,
                    categorySplits = existing?.categorySplits.orEmpty(),
                    billedInrOverridePaise = normalizedOverride,
                    excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                    reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                    reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
                )
            if (candidate.isEmpty) {
                current - transactionId
            } else {
                current + (transactionId to candidate)
            }
        }
    }

    override fun setExcludeFromSpendOverride(
        transactionId: String,
        excludeFromSpendOverride: Boolean?,
    ) {
        if (transactionId.isBlank()) return
        val now = clockMillis()
        _annotations.update { current ->
            val existing = current[transactionId]
            val candidate =
                TransactionAnnotation(
                    transactionId = transactionId,
                    note = existing?.note.orEmpty(),
                    tags = existing?.tags.orEmpty(),
                    updatedAtEpochMillis = now,
                    excludedFromSpend = existing?.excludedFromSpend == true,
                    personalSharePaise = existing?.personalSharePaise,
                    categorySplits = existing?.categorySplits.orEmpty(),
                    billedInrOverridePaise = existing?.billedInrOverridePaise,
                    excludeFromSpendOverride = excludeFromSpendOverride,
                    reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                    reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
                )
            if (candidate.isEmpty) {
                current - transactionId
            } else {
                current + (transactionId to candidate)
            }
        }
    }

    override fun setExcludeFromSpendOverrides(
        transactionIds: Collection<String>,
        excludeFromSpendOverride: Boolean?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        val now = clockMillis()
        _annotations.update { current ->
            computeSetExcludeFromSpendOverrides(
                currentAnnotations = current,
                transactionIds = sanitizedIds,
                excludeFromSpendOverride = excludeFromSpendOverride,
                updatedAtEpochMillis = now,
            )
        }
    }

    override fun setAnnotations(annotations: Map<String, TransactionAnnotation>) {
        if (annotations.isEmpty()) return
        val now = clockMillis()
        val normalizedUpdates = normalizeAnnotationBatch(annotations, now)
        if (normalizedUpdates.isEmpty()) return
        val (nextAnnotations, nextExpenses) =
            computeSetAnnotations(
                currentAnnotations = _annotations.value,
                currentExpenses = _manualCashExpenses.value,
                normalizedUpdates = normalizedUpdates,
                updatedAtEpochMillis = now,
            )
        _annotations.value = nextAnnotations
        _manualCashExpenses.value = nextExpenses
    }

    override fun clearAnnotations(transactionIds: Collection<String>) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        val (nextAnnotations, nextExpenses) =
            computeClearedAnnotations(
                currentAnnotations = _annotations.value,
                currentExpenses = _manualCashExpenses.value,
                transactionIds = sanitizedIds,
                clearedAtEpochMillis = clockMillis(),
            )
        _annotations.value = nextAnnotations
        _manualCashExpenses.value = nextExpenses
    }

    override fun batchUpdateAnnotations(
        transactionIds: Set<String>,
        tagsToAppend: List<String>,
        excludedFromSpend: Boolean?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        val normalizedAppendTags = normalizeTagList(tagsToAppend)
        if (sanitizedIds.isEmpty() || (normalizedAppendTags.isEmpty() && excludedFromSpend == null)) return
        val (nextAnnotations, nextExpenses) =
            computeBatchUpdatedAnnotations(
                currentAnnotations = _annotations.value,
                currentExpenses = _manualCashExpenses.value,
                transactionIds = sanitizedIds,
                tagsToAppend = normalizedAppendTags,
                excludedFromSpend = excludedFromSpend,
                updatedAtEpochMillis = clockMillis(),
            )
        _annotations.value = nextAnnotations
        _manualCashExpenses.value = nextExpenses
    }

    override fun restoreAnnotations(priorAnnotations: Map<String, TransactionAnnotation?>) {
        val sanitized = priorAnnotations.filterKeys { it.isNotBlank() }
        if (sanitized.isEmpty()) return
        val (nextAnnotations, nextExpenses) =
            computeRestoredAnnotations(
                currentAnnotations = _annotations.value,
                currentExpenses = _manualCashExpenses.value,
                priorAnnotations = sanitized,
                restoredAtEpochMillis = clockMillis(),
            )
        _annotations.value = nextAnnotations
        _manualCashExpenses.value = nextExpenses
    }

    override fun batchSetReconciliationStatus(
        transactionIds: Set<String>,
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        val now = clockMillis()
        val effectiveReconciledAt =
            if (status == TransactionReconciliationStatus.RECONCILED) {
                (reconciledAtEpochMillis ?: now).coerceAtLeast(0L)
            } else {
                null
            }
        _annotations.update { current ->
            computeSetReconciliationStatus(
                currentAnnotations = current,
                transactionIds = sanitizedIds,
                status = status,
                reconciledAtEpochMillis = effectiveReconciledAt,
                updatedAtEpochMillis = now,
            )
        }
    }

    override fun setAccountReconciliationCheckpoint(
        accountId: String,
        reconciledAtEpochMillis: Long,
        reconciledBalancePaise: Long,
        currencyCode: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        val checkpoint =
            AccountReconciliationCheckpoint(
                accountId = trimmedId,
                lastReconciledAtEpochMillis = reconciledAtEpochMillis.coerceAtLeast(0L),
                lastReconciledBalancePaise = reconciledBalancePaise,
                currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(currencyCode),
            )
        _reconciliationCheckpoints.update { current ->
            current + (trimmedId to checkpoint)
        }
    }

    override fun clearAccountReconciliationCheckpoint(accountId: String) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        _reconciliationCheckpoints.update { current ->
            current - trimmedId
        }
    }

    override fun upsertSavedFilterPreset(preset: PassbookSavedFilterPreset) {
        val trimmedId = preset.id.trim()
        if (trimmedId.isEmpty() || !preset.hasAnyFacet) return
        val now = clockMillis()
        _savedFilterPresets.update { current ->
            val existing = current.firstOrNull { it.id == trimmedId }
            val createdAt = existing?.createdAtEpochMillis ?: preset.createdAtEpochMillis.takeIf { it > 0L } ?: now
            val updated =
                preset.copy(
                    id = trimmedId,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = preset.updatedAtEpochMillis.takeIf { it >= createdAt } ?: now,
                )
            normalizeSavedFilterPresetsList(current.filterNot { it.id == trimmedId } + updated)
        }
    }

    override fun deleteSavedFilterPreset(presetId: String) {
        val trimmedId = presetId.trim()
        if (trimmedId.isEmpty()) return
        _savedFilterPresets.update { current ->
            current.filterNot { it.id == trimmedId }
        }
    }

    override fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        val trimmed = accountId.trim()
        if (trimmed.isEmpty()) return
        _hiddenAccountIds.update { current ->
            if (hidden) current + trimmed else current - trimmed
        }
    }

    override fun restoreAllHiddenAccounts() {
        _hiddenAccountIds.value = emptySet()
    }

    override fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        val normalized = normalizeAccountNickname(nickname)
        _accountNicknames.update { current ->
            if (normalized.isEmpty()) {
                current - trimmedId
            } else {
                current + (trimmedId to normalized)
            }
        }
    }

    override fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    ) {
        val sanitized = sanitizeRefundLink(refundTransactionId, debitTransactionId, appliedAmountPaise, clockMillis()) ?: return
        _refundLinks.update { current ->
            normalizeRefundLinks(current.filterNot { it.refundTransactionId == sanitized.refundTransactionId } + sanitized)
        }
    }

    override fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    ) {
        val trimmedRefund = refundTransactionId.trim()
        val trimmedDebit = debitTransactionId.trim()
        if (trimmedRefund.isEmpty() || trimmedDebit.isEmpty()) return
        _refundLinks.update { current ->
            current.filterNot { it.refundTransactionId == trimmedRefund && it.debitTransactionId == trimmedDebit }
        }
    }

    override fun setFinancialMonthStartDay(startDay: Int) {
        _financialMonthStartDay.value = PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(startDay)
    }

    override fun setCashWalletOpeningBalance(
        openingBalancePaise: Long,
        effectiveDateEpochMillis: Long,
    ) {
        val sanitized =
            sanitizeCashWalletOpeningBalance(
                openingBalancePaise = openingBalancePaise,
                effectiveDateEpochMillis = effectiveDateEpochMillis,
                nowMillis = clockMillis(),
            ) ?: return
        _cashWalletOpeningBalance.value = sanitized
    }

    override fun clearCashWalletOpeningBalance() {
        _cashWalletOpeningBalance.value = null
    }

    override fun setOfflineFxRate(
        currencyCode: String,
        rateMicroInrPerUnit: Long,
    ) {
        val sanitized = sanitizeOfflineFxRate(currencyCode, rateMicroInrPerUnit, clockMillis()) ?: return
        _offlineFxRates.update { current ->
            normalizeOfflineFxRatesMap(current + (sanitized.currencyCode to sanitized))
        }
    }

    override fun removeOfflineFxRate(currencyCode: String) {
        val code = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyCode) ?: return
        _offlineFxRates.update { current -> current - code }
    }

    override fun recordMergedDuplicateLink(
        keptTransactionId: String,
        droppedTransactionId: String,
    ) {
        val sanitized = sanitizeMergedDuplicateLink(keptTransactionId, droppedTransactionId, clockMillis()) ?: return
        _mergedDuplicateLinks.update { current ->
            normalizeMergedDuplicateLinks(
                current.filterNot { it.droppedTransactionId == sanitized.droppedTransactionId } + sanitized,
            )
        }
    }

    override fun removeMergedDuplicateLink(droppedTransactionId: String) {
        val trimmed = droppedTransactionId.trim()
        if (trimmed.isEmpty()) return
        _mergedDuplicateLinks.update { current ->
            current.filterNot { it.droppedTransactionId == trimmed }
        }
    }

    override fun dismissDuplicatePair(pairKey: String) {
        val trimmed = pairKey.trim()
        if (trimmed.isEmpty()) return
        _dismissedDuplicatePairKeys.update { current -> current + trimmed }
    }

    override fun restoreDismissedDuplicatePair(pairKey: String) {
        val trimmed = pairKey.trim()
        if (trimmed.isEmpty()) return
        _dismissedDuplicatePairKeys.update { current -> current - trimmed }
    }

    override fun clearAll() {
        _manualCashExpenses.value = emptyList()
        _annotations.value = emptyMap()
        _hiddenAccountIds.value = emptySet()
        _accountNicknames.value = emptyMap()
        _refundLinks.value = emptyList()
        _financialMonthStartDay.value = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY
        _cashWalletOpeningBalance.value = null
        _offlineFxRates.value = emptyMap()
        _mergedDuplicateLinks.value = emptyList()
        _dismissedDuplicatePairKeys.value = emptySet()
        _reconciliationCheckpoints.value = emptyMap()
        _savedFilterPresets.value = emptyList()
    }

    private fun syncAnnotationForExpense(expense: ManualCashExpense) {
        syncAnnotationsForExpenses(listOf(expense))
    }

    private fun syncAnnotationsForExpenses(expenses: List<ManualCashExpense>) {
        if (expenses.isEmpty()) return
        _annotations.update { current ->
            computeAnnotationsSyncedFromExpenses(current, expenses)
        }
    }
}

/**
 * Encrypted Room-backed persistence for manual cash expenses, per-transaction personal notes/tags,
 * and hidden Passbook account IDs stored inside SQLCipher (`app_metadata`).
 *
 * Performs a one-time idempotent migration from legacy plaintext `passbook_local_metadata`
 * SharedPreferences into encrypted `app_metadata` rows and deletes both the `.xml` and `.xml.bak`
 * legacy files only after encrypted persistence succeeds.
 */
@Suppress("TooManyFunctions", "LargeClass")
class RoomPassbookLocalMetadataStore(
    context: Context,
    private val appMetadataDao: AppMetadataDao,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val legacyPrefsName: String = LEGACY_PREFS_NAME,
) : PassbookLocalMetadataStore {
    private val appContext: Context = context.applicationContext
    private val migrationCompleted = AtomicBoolean(false)
    private var isHydrated: Boolean = false
    private val pendingMutations = ArrayDeque<MutationCommand>()

    private val _manualCashExpenses = MutableStateFlow<List<ManualCashExpense>>(emptyList())
    override val manualCashExpenses: StateFlow<List<ManualCashExpense>> = _manualCashExpenses.asStateFlow()

    private val _annotations = MutableStateFlow<Map<String, TransactionAnnotation>>(emptyMap())
    override val annotations: StateFlow<Map<String, TransactionAnnotation>> = _annotations.asStateFlow()

    private val _hiddenAccountIds = MutableStateFlow<Set<String>>(emptySet())
    override val hiddenAccountIds: StateFlow<Set<String>> = _hiddenAccountIds.asStateFlow()

    private val _accountNicknames = MutableStateFlow<Map<String, String>>(emptyMap())
    override val accountNicknames: StateFlow<Map<String, String>> = _accountNicknames.asStateFlow()

    private val _refundLinks = MutableStateFlow<List<RefundLink>>(emptyList())
    override val refundLinks: StateFlow<List<RefundLink>> = _refundLinks.asStateFlow()

    private val _financialMonthStartDay =
        MutableStateFlow(PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY)
    override val financialMonthStartDay: StateFlow<Int> = _financialMonthStartDay.asStateFlow()

    private val _cashWalletOpeningBalance = MutableStateFlow<CashWalletOpeningBalance?>(null)
    override val cashWalletOpeningBalance: StateFlow<CashWalletOpeningBalance?> =
        _cashWalletOpeningBalance.asStateFlow()

    private val _offlineFxRates = MutableStateFlow<Map<String, OfflineFxRate>>(emptyMap())
    override val offlineFxRates: StateFlow<Map<String, OfflineFxRate>> = _offlineFxRates.asStateFlow()

    private val _mergedDuplicateLinks = MutableStateFlow<List<PassbookDuplicateMergeLink>>(emptyList())
    override val mergedDuplicateLinks: StateFlow<List<PassbookDuplicateMergeLink>> =
        _mergedDuplicateLinks.asStateFlow()

    private val _dismissedDuplicatePairKeys = MutableStateFlow<Set<String>>(emptySet())
    override val dismissedDuplicatePairKeys: StateFlow<Set<String>> =
        _dismissedDuplicatePairKeys.asStateFlow()

    private val _reconciliationCheckpoints =
        MutableStateFlow<Map<String, AccountReconciliationCheckpoint>>(emptyMap())
    override val reconciliationCheckpoints: StateFlow<Map<String, AccountReconciliationCheckpoint>> =
        _reconciliationCheckpoints.asStateFlow()

    private val _savedFilterPresets =
        MutableStateFlow<List<PassbookSavedFilterPreset>>(emptyList())
    override val savedFilterPresets: StateFlow<List<PassbookSavedFilterPreset>> =
        _savedFilterPresets.asStateFlow()

    private val coordinator =
        PassbookRoomStoreCoordinator(
            ioDispatcher = ioDispatcher,
            onEraseLocked = {
                clearAllLocked()
            },
        )

    init {
        val migrationJob =
            coordinator.enqueueStartupTask {
                runCatching {
                    migrateAndHydrateLocked()
                }
            }
        coordinator.observeStream(
            flow = appMetadataDao.observeByKeys(OBSERVED_METADATA_KEYS),
            fetchSnapshot = { appMetadataDao.getByKeys(OBSERVED_METADATA_KEYS) },
            map = PassbookLocalMetadataCodec::decodeSnapshot,
            applyLocked = { snapshot ->
                publishSnapshotLocked(snapshot)
                isHydrated = true
            },
            waitForJob = migrationJob,
        )
    }

    override suspend fun awaitHydration() {
        coordinator.awaitPendingWrites()
    }

    internal suspend fun awaitPendingWrites() {
        coordinator.awaitPendingWrites()
    }

    /**
     * One-time idempotent migration from legacy plaintext SharedPreferences into encrypted Room
     * (`app_metadata`), followed by deletion of the legacy `.xml` and `.xml.bak` files.
     * Safe to invoke directly in tests.
     */
    suspend fun migrateLegacySharedPreferencesIfNeeded() {
        coordinator.withPersistLock {
            migrateAndHydrateLocked()
        }
    }

    override fun upsertManualCashExpense(expense: ManualCashExpense) {
        val sanitized = sanitizeManualExpense(expense, clockMillis()) ?: return
        dispatchMutation(MutationCommand.UpsertManualCashExpense(sanitized))
    }

    override fun upsertManualCashExpenses(expenses: List<ManualCashExpense>) {
        if (expenses.isEmpty()) return
        val sanitizedById = sanitizeManualExpenseBatch(expenses, clockMillis())
        if (sanitizedById.isEmpty()) return
        dispatchMutation(MutationCommand.UpsertManualCashExpenses(sanitizedById.values.toList()))
    }

    override fun deleteManualCashExpense(expenseId: String) {
        if (expenseId.isBlank()) return
        dispatchMutation(MutationCommand.DeleteManualCashExpense(expenseId))
    }

    @Suppress("LongParameterList")
    override fun setAnnotation(
        transactionId: String,
        note: String,
        tags: List<String>,
        excludedFromSpend: Boolean,
        personalSharePaise: Long?,
        categorySplits: List<TransactionCategorySplit>,
    ) {
        if (transactionId.isBlank()) return
        val existing = _annotations.value[transactionId]
        dispatchMutation(
            MutationCommand.SetAnnotation(
                transactionId = transactionId,
                note = note,
                tags = tags,
                excludedFromSpend = excludedFromSpend,
                personalSharePaise = personalSharePaise,
                categorySplits = categorySplits,
                billedInrOverridePaise = existing?.billedInrOverridePaise,
                excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
                updatedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun setBilledInrOverride(
        transactionId: String,
        billedInrOverridePaise: Long?,
    ) {
        if (transactionId.isBlank()) return
        val existing = _annotations.value[transactionId]
        val normalizedOverride = billedInrOverridePaise?.takeIf { it > 0L }
        dispatchMutation(
            MutationCommand.SetAnnotation(
                transactionId = transactionId,
                note = existing?.note.orEmpty(),
                tags = existing?.tags.orEmpty(),
                excludedFromSpend = existing?.excludedFromSpend == true,
                personalSharePaise = existing?.personalSharePaise,
                categorySplits = existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = normalizedOverride,
                excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
                updatedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun setExcludeFromSpendOverride(
        transactionId: String,
        excludeFromSpendOverride: Boolean?,
    ) {
        if (transactionId.isBlank()) return
        val existing = _annotations.value[transactionId]
        dispatchMutation(
            MutationCommand.SetAnnotation(
                transactionId = transactionId,
                note = existing?.note.orEmpty(),
                tags = existing?.tags.orEmpty(),
                excludedFromSpend = existing?.excludedFromSpend == true,
                personalSharePaise = existing?.personalSharePaise,
                categorySplits = existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = existing?.billedInrOverridePaise,
                excludeFromSpendOverride = excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
                updatedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun setExcludeFromSpendOverrides(
        transactionIds: Collection<String>,
        excludeFromSpendOverride: Boolean?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        dispatchMutation(
            MutationCommand.SetExcludeFromSpendOverrides(
                transactionIds = sanitizedIds,
                excludeFromSpendOverride = excludeFromSpendOverride,
                updatedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun setAnnotations(annotations: Map<String, TransactionAnnotation>) {
        if (annotations.isEmpty()) return
        val now = clockMillis()
        val normalizedUpdates = normalizeAnnotationBatch(annotations, now)
        if (normalizedUpdates.isEmpty()) return
        dispatchMutation(
            MutationCommand.SetAnnotations(
                normalizedUpdates = normalizedUpdates,
                updatedAtEpochMillis = now,
            ),
        )
    }

    override fun clearAnnotations(transactionIds: Collection<String>) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        dispatchMutation(
            MutationCommand.ClearAnnotations(
                transactionIds = sanitizedIds,
                clearedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun batchUpdateAnnotations(
        transactionIds: Set<String>,
        tagsToAppend: List<String>,
        excludedFromSpend: Boolean?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        val normalizedAppendTags = normalizeTagList(tagsToAppend)
        if (sanitizedIds.isEmpty() || (normalizedAppendTags.isEmpty() && excludedFromSpend == null)) return
        dispatchMutation(
            MutationCommand.BatchUpdateAnnotations(
                transactionIds = sanitizedIds,
                tagsToAppend = normalizedAppendTags,
                excludedFromSpend = excludedFromSpend,
                updatedAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun restoreAnnotations(priorAnnotations: Map<String, TransactionAnnotation?>) {
        val sanitized = priorAnnotations.filterKeys { it.isNotBlank() }
        if (sanitized.isEmpty()) return
        dispatchMutation(
            MutationCommand.RestoreAnnotations(
                priorAnnotations = sanitized,
                restoredAtEpochMillis = clockMillis(),
            ),
        )
    }

    override fun batchSetReconciliationStatus(
        transactionIds: Set<String>,
        status: TransactionReconciliationStatus,
        reconciledAtEpochMillis: Long?,
    ) {
        val sanitizedIds = transactionIds.filterTo(LinkedHashSet()) { it.isNotBlank() }
        if (sanitizedIds.isEmpty()) return
        val now = clockMillis()
        val effectiveReconciledAt =
            if (status == TransactionReconciliationStatus.RECONCILED) {
                (reconciledAtEpochMillis ?: now).coerceAtLeast(0L)
            } else {
                null
            }
        dispatchMutation(
            MutationCommand.BatchSetReconciliationStatus(
                transactionIds = sanitizedIds,
                status = status,
                reconciledAtEpochMillis = effectiveReconciledAt,
                updatedAtEpochMillis = now,
            ),
        )
    }

    override fun setAccountReconciliationCheckpoint(
        accountId: String,
        reconciledAtEpochMillis: Long,
        reconciledBalancePaise: Long,
        currencyCode: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        dispatchMutation(
            MutationCommand.SetAccountReconciliationCheckpoint(
                checkpoint =
                    AccountReconciliationCheckpoint(
                        accountId = trimmedId,
                        lastReconciledAtEpochMillis = reconciledAtEpochMillis.coerceAtLeast(0L),
                        lastReconciledBalancePaise = reconciledBalancePaise,
                        currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(currencyCode),
                    ),
            ),
        )
    }

    override fun clearAccountReconciliationCheckpoint(accountId: String) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        dispatchMutation(MutationCommand.ClearAccountReconciliationCheckpoint(trimmedId))
    }

    override fun upsertSavedFilterPreset(preset: PassbookSavedFilterPreset) {
        val trimmedId = preset.id.trim()
        if (trimmedId.isEmpty() || !preset.hasAnyFacet) return
        dispatchMutation(MutationCommand.UpsertSavedFilterPreset(preset.copy(id = trimmedId)))
    }

    override fun deleteSavedFilterPreset(presetId: String) {
        val trimmedId = presetId.trim()
        if (trimmedId.isEmpty()) return
        dispatchMutation(MutationCommand.DeleteSavedFilterPreset(trimmedId))
    }

    override fun setAccountHidden(
        accountId: String,
        hidden: Boolean,
    ) {
        val trimmed = accountId.trim()
        if (trimmed.isEmpty()) return
        dispatchMutation(MutationCommand.SetAccountHidden(trimmed, hidden))
    }

    override fun restoreAllHiddenAccounts() {
        dispatchMutation(MutationCommand.RestoreAllHiddenAccounts)
    }

    override fun setAccountNickname(
        accountId: String,
        nickname: String,
    ) {
        val trimmedId = accountId.trim()
        if (trimmedId.isEmpty()) return
        val normalized = normalizeAccountNickname(nickname)
        dispatchMutation(MutationCommand.SetAccountNickname(trimmedId, normalized))
    }

    override fun linkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
        appliedAmountPaise: Long,
    ) {
        val sanitized = sanitizeRefundLink(refundTransactionId, debitTransactionId, appliedAmountPaise, clockMillis()) ?: return
        dispatchMutation(MutationCommand.LinkRefund(sanitized))
    }

    override fun unlinkRefund(
        refundTransactionId: String,
        debitTransactionId: String,
    ) {
        val trimmedRefund = refundTransactionId.trim()
        val trimmedDebit = debitTransactionId.trim()
        if (trimmedRefund.isEmpty() || trimmedDebit.isEmpty()) return
        dispatchMutation(MutationCommand.UnlinkRefund(trimmedRefund, trimmedDebit))
    }

    override fun setFinancialMonthStartDay(startDay: Int) {
        val normalized = PassbookLocalMetadataJsonCodec.normalizeFinancialMonthStartDay(startDay)
        dispatchMutation(MutationCommand.SetFinancialMonthStartDay(normalized))
    }

    override fun setCashWalletOpeningBalance(
        openingBalancePaise: Long,
        effectiveDateEpochMillis: Long,
    ) {
        val sanitized =
            sanitizeCashWalletOpeningBalance(
                openingBalancePaise = openingBalancePaise,
                effectiveDateEpochMillis = effectiveDateEpochMillis,
                nowMillis = clockMillis(),
            ) ?: return
        dispatchMutation(MutationCommand.SetCashWalletOpeningBalance(sanitized))
    }

    override fun clearCashWalletOpeningBalance() {
        dispatchMutation(MutationCommand.SetCashWalletOpeningBalance(openingBalance = null))
    }

    override fun setOfflineFxRate(
        currencyCode: String,
        rateMicroInrPerUnit: Long,
    ) {
        val sanitized = sanitizeOfflineFxRate(currencyCode, rateMicroInrPerUnit, clockMillis()) ?: return
        dispatchMutation(MutationCommand.SetOfflineFxRate(sanitized))
    }

    override fun removeOfflineFxRate(currencyCode: String) {
        val code = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyCode) ?: return
        dispatchMutation(MutationCommand.RemoveOfflineFxRate(code))
    }

    override fun recordMergedDuplicateLink(
        keptTransactionId: String,
        droppedTransactionId: String,
    ) {
        val sanitized = sanitizeMergedDuplicateLink(keptTransactionId, droppedTransactionId, clockMillis()) ?: return
        dispatchMutation(MutationCommand.RecordMergedDuplicateLink(sanitized))
    }

    override fun removeMergedDuplicateLink(droppedTransactionId: String) {
        val trimmed = droppedTransactionId.trim()
        if (trimmed.isEmpty()) return
        dispatchMutation(MutationCommand.RemoveMergedDuplicateLink(trimmed))
    }

    override fun dismissDuplicatePair(pairKey: String) {
        val trimmed = pairKey.trim()
        if (trimmed.isEmpty()) return
        dispatchMutation(MutationCommand.DismissDuplicatePair(trimmed))
    }

    override fun restoreDismissedDuplicatePair(pairKey: String) {
        val trimmed = pairKey.trim()
        if (trimmed.isEmpty()) return
        dispatchMutation(MutationCommand.RestoreDismissedDuplicatePair(trimmed))
    }

    override fun clearAll() {
        coordinator.withLock {
            clearAllLocked()
        }
    }

    private fun clearAllLocked() {
        publishSnapshotLocked(PersistedPassbookLocalMetadata.EMPTY)
        if (!isHydrated) {
            pendingMutations.clear()
            pendingMutations.addLast(MutationCommand.ClearAll)
        } else {
            coordinator.enqueuePersistLocked {
                runCatching {
                    PassbookLocalMetadataCodec.deleteAllKeys(appMetadataDao)
                }
            }
        }
    }

    private fun dispatchMutation(command: MutationCommand) {
        coordinator.withLock {
            val current = currentSnapshotLocked()
            val applied = applyMutation(current, command)
            if (applied.dirtyDomains.isNotEmpty()) {
                publishDirtyDomainsLocked(applied.state, applied.dirtyDomains)
            }
            if (!isHydrated) {
                pendingMutations.addLast(command)
            } else if (applied.dirtyDomains.isNotEmpty()) {
                schedulePersistDomainsLocked(applied.state, applied.dirtyDomains)
            }
        }
    }

    private suspend fun migrateAndHydrateLocked() {
        val shouldInspect =
            LegacyPassbookPrefsCleaner.shouldInspectLegacySharedPreferences(appContext, legacyPrefsName)
        if (shouldInspect && migrationCompleted.compareAndSet(false, true)) {
            val migrationResult =
                runCatching {
                    PassbookLocalMetadataCodec.migrateLegacyIfPresent(
                        appContext = appContext,
                        legacyPrefsName = legacyPrefsName,
                        appMetadataDao = appMetadataDao,
                        nowMillis = clockMillis(),
                    )
                }
            if (migrationResult.isFailure) {
                migrationCompleted.set(false)
                throw migrationResult.exceptionOrNull()!!
            }
        }
        if (coordinator.withLock { isHydrated }) return
        val persisted = PassbookLocalMetadataCodec.readSnapshot(appMetadataDao)
        val replayResult =
            coordinator.withLock {
                if (isHydrated) null else replayPendingMutationsLocked(persisted)
            } ?: return
        if (replayResult.shouldDeleteAll) {
            runCatching {
                PassbookLocalMetadataCodec.deleteAllKeys(appMetadataDao)
            }
        }
        if (replayResult.dirtyDomains.isNotEmpty()) {
            PassbookLocalMetadataCodec.writeDomains(
                appMetadataDao = appMetadataDao,
                snapshot = replayResult.state,
                domains = replayResult.dirtyDomains,
                nowMillis = clockMillis(),
            )
        }
    }

    private fun replayPendingMutationsLocked(persisted: PersistedPassbookLocalMetadata): HydrationReplayResult {
        val hasClearBarrier = pendingMutations.firstOrNull() === MutationCommand.ClearAll
        var state =
            if (hasClearBarrier) {
                pendingMutations.removeFirst()
                PersistedPassbookLocalMetadata.EMPTY
            } else {
                persisted.copy(
                    annotations = seedAnnotations(persisted.expenses, persisted.annotations),
                )
            }
        val dirtyDomains = LinkedHashSet<PassbookMetadataDomain>()
        while (pendingMutations.isNotEmpty()) {
            val applied = applyMutation(state, pendingMutations.removeFirst())
            state = applied.state
            dirtyDomains.addAll(applied.dirtyDomains)
        }
        publishSnapshotLocked(state)
        isHydrated = true
        return HydrationReplayResult(
            state = state,
            dirtyDomains = dirtyDomains,
            shouldDeleteAll = hasClearBarrier,
        )
    }

    private fun schedulePersistDomainsLocked(
        snapshot: PersistedPassbookLocalMetadata,
        domains: Set<PassbookMetadataDomain>,
    ) {
        coordinator.enqueuePersistLocked {
            PassbookLocalMetadataCodec.writeDomains(
                appMetadataDao = appMetadataDao,
                snapshot = snapshot,
                domains = domains,
                nowMillis = clockMillis(),
            )
        }
    }

    private fun currentSnapshotLocked(): PersistedPassbookLocalMetadata =
        PersistedPassbookLocalMetadata(
            expenses = _manualCashExpenses.value,
            annotations = _annotations.value,
            hiddenAccountIds = _hiddenAccountIds.value,
            accountNicknames = _accountNicknames.value,
            refundLinks = _refundLinks.value,
            financialMonthStartDay = _financialMonthStartDay.value,
            cashWalletOpeningBalance = _cashWalletOpeningBalance.value,
            offlineFxRates = _offlineFxRates.value,
            mergedDuplicateLinks = _mergedDuplicateLinks.value,
            dismissedDuplicatePairKeys = _dismissedDuplicatePairKeys.value,
            reconciliationCheckpoints = _reconciliationCheckpoints.value,
            savedFilterPresets = _savedFilterPresets.value,
        )

    private fun publishSnapshotLocked(snapshot: PersistedPassbookLocalMetadata) {
        _manualCashExpenses.value = snapshot.expenses
        _annotations.value = snapshot.annotations
        _hiddenAccountIds.value = snapshot.hiddenAccountIds
        _accountNicknames.value = snapshot.accountNicknames
        _refundLinks.value = snapshot.refundLinks
        _financialMonthStartDay.value = snapshot.financialMonthStartDay
        _cashWalletOpeningBalance.value = snapshot.cashWalletOpeningBalance
        _offlineFxRates.value = snapshot.offlineFxRates
        _mergedDuplicateLinks.value = snapshot.mergedDuplicateLinks
        _dismissedDuplicatePairKeys.value = snapshot.dismissedDuplicatePairKeys
        _reconciliationCheckpoints.value = snapshot.reconciliationCheckpoints
        _savedFilterPresets.value = snapshot.savedFilterPresets
    }

    private fun publishDirtyDomainsLocked(
        snapshot: PersistedPassbookLocalMetadata,
        domains: Set<PassbookMetadataDomain>,
    ) {
        if (PassbookMetadataDomain.MANUAL_EXPENSES in domains) {
            _manualCashExpenses.value = snapshot.expenses
        }
        if (PassbookMetadataDomain.ANNOTATIONS in domains) {
            _annotations.value = snapshot.annotations
        }
        if (PassbookMetadataDomain.HIDDEN_ACCOUNTS in domains) {
            _hiddenAccountIds.value = snapshot.hiddenAccountIds
        }
        if (PassbookMetadataDomain.ACCOUNT_NICKNAMES in domains) {
            _accountNicknames.value = snapshot.accountNicknames
        }
        if (PassbookMetadataDomain.REFUND_LINKS in domains) {
            _refundLinks.value = snapshot.refundLinks
        }
        if (PassbookMetadataDomain.FINANCIAL_MONTH_START_DAY in domains) {
            _financialMonthStartDay.value = snapshot.financialMonthStartDay
        }
        if (PassbookMetadataDomain.CASH_WALLET_OPENING_BALANCE in domains) {
            _cashWalletOpeningBalance.value = snapshot.cashWalletOpeningBalance
        }
        if (PassbookMetadataDomain.OFFLINE_FX_RATES in domains) {
            _offlineFxRates.value = snapshot.offlineFxRates
        }
        if (PassbookMetadataDomain.MERGED_DUPLICATE_LINKS in domains) {
            _mergedDuplicateLinks.value = snapshot.mergedDuplicateLinks
        }
        if (PassbookMetadataDomain.DISMISSED_DUPLICATE_PAIRS in domains) {
            _dismissedDuplicatePairKeys.value = snapshot.dismissedDuplicatePairKeys
        }
        if (PassbookMetadataDomain.RECONCILIATION_CHECKPOINTS in domains) {
            _reconciliationCheckpoints.value = snapshot.reconciliationCheckpoints
        }
        if (PassbookMetadataDomain.SAVED_FILTER_PRESETS in domains) {
            _savedFilterPresets.value = snapshot.savedFilterPresets
        }
    }

    private data class AppliedMutation(
        val state: PersistedPassbookLocalMetadata,
        val dirtyDomains: Set<PassbookMetadataDomain>,
    )

    private data class HydrationReplayResult(
        val state: PersistedPassbookLocalMetadata,
        val dirtyDomains: Set<PassbookMetadataDomain>,
        val shouldDeleteAll: Boolean,
    )

    private sealed interface MutationCommand {
        data class UpsertManualCashExpense(
            val expense: ManualCashExpense,
        ) : MutationCommand

        data class UpsertManualCashExpenses(
            val expenses: List<ManualCashExpense>,
        ) : MutationCommand

        data class DeleteManualCashExpense(
            val expenseId: String,
        ) : MutationCommand

        data class SetAnnotation(
            val transactionId: String,
            val note: String,
            val tags: List<String>,
            val excludedFromSpend: Boolean,
            val personalSharePaise: Long?,
            val categorySplits: List<TransactionCategorySplit>,
            val billedInrOverridePaise: Long?,
            val excludeFromSpendOverride: Boolean?,
            val reconciliationStatus: TransactionReconciliationStatus = TransactionReconciliationStatus.UNCLEARED,
            val reconciledAtEpochMillis: Long? = null,
            val updatedAtEpochMillis: Long,
        ) : MutationCommand

        data class BatchSetReconciliationStatus(
            val transactionIds: Set<String>,
            val status: TransactionReconciliationStatus,
            val reconciledAtEpochMillis: Long?,
            val updatedAtEpochMillis: Long,
        ) : MutationCommand

        data class SetAccountReconciliationCheckpoint(
            val checkpoint: AccountReconciliationCheckpoint,
        ) : MutationCommand

        data class ClearAccountReconciliationCheckpoint(
            val accountId: String,
        ) : MutationCommand

        data class UpsertSavedFilterPreset(
            val preset: PassbookSavedFilterPreset,
        ) : MutationCommand

        data class DeleteSavedFilterPreset(
            val presetId: String,
        ) : MutationCommand

        data class SetAnnotations(
            val normalizedUpdates: Map<String, TransactionAnnotation?>,
            val updatedAtEpochMillis: Long,
        ) : MutationCommand

        data class SetExcludeFromSpendOverrides(
            val transactionIds: Set<String>,
            val excludeFromSpendOverride: Boolean?,
            val updatedAtEpochMillis: Long,
        ) : MutationCommand

        data class ClearAnnotations(
            val transactionIds: Set<String>,
            val clearedAtEpochMillis: Long,
        ) : MutationCommand

        data class BatchUpdateAnnotations(
            val transactionIds: Set<String>,
            val tagsToAppend: List<String>,
            val excludedFromSpend: Boolean?,
            val updatedAtEpochMillis: Long,
        ) : MutationCommand

        data class RestoreAnnotations(
            val priorAnnotations: Map<String, TransactionAnnotation?>,
            val restoredAtEpochMillis: Long,
        ) : MutationCommand

        data class SetAccountHidden(
            val accountId: String,
            val hidden: Boolean,
        ) : MutationCommand

        data object RestoreAllHiddenAccounts : MutationCommand

        data class SetAccountNickname(
            val accountId: String,
            val normalizedNickname: String,
        ) : MutationCommand

        data class LinkRefund(
            val refundLink: RefundLink,
        ) : MutationCommand

        data class UnlinkRefund(
            val refundTransactionId: String,
            val debitTransactionId: String,
        ) : MutationCommand

        data class SetFinancialMonthStartDay(
            val startDay: Int,
        ) : MutationCommand

        data class SetCashWalletOpeningBalance(
            val openingBalance: CashWalletOpeningBalance?,
        ) : MutationCommand

        data class SetOfflineFxRate(
            val rate: OfflineFxRate,
        ) : MutationCommand

        data class RemoveOfflineFxRate(
            val currencyCode: String,
        ) : MutationCommand

        data class RecordMergedDuplicateLink(
            val link: PassbookDuplicateMergeLink,
        ) : MutationCommand

        data class RemoveMergedDuplicateLink(
            val droppedTransactionId: String,
        ) : MutationCommand

        data class DismissDuplicatePair(
            val pairKey: String,
        ) : MutationCommand

        data class RestoreDismissedDuplicatePair(
            val pairKey: String,
        ) : MutationCommand

        data object ClearAll : MutationCommand
    }

    @Suppress("CyclomaticComplexMethod")
    private fun applyMutation(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand,
    ): AppliedMutation =
        when (command) {
            is MutationCommand.UpsertManualCashExpense -> applyUpsertManualCashExpense(state, command.expense)
            is MutationCommand.UpsertManualCashExpenses -> applyUpsertManualCashExpenses(state, command.expenses)
            is MutationCommand.DeleteManualCashExpense -> applyDeleteManualCashExpense(state, command.expenseId)
            is MutationCommand.SetAnnotation -> applySetAnnotation(state, command)
            is MutationCommand.BatchSetReconciliationStatus -> applyBatchSetReconciliationStatus(state, command)
            is MutationCommand.SetAccountReconciliationCheckpoint ->
                applySetAccountReconciliationCheckpoint(state, command.checkpoint)
            is MutationCommand.ClearAccountReconciliationCheckpoint ->
                applyClearAccountReconciliationCheckpoint(state, command.accountId)
            is MutationCommand.UpsertSavedFilterPreset ->
                applyUpsertSavedFilterPreset(state, command.preset)
            is MutationCommand.DeleteSavedFilterPreset ->
                applyDeleteSavedFilterPreset(state, command.presetId)
            is MutationCommand.SetAnnotations -> applySetAnnotations(state, command)
            is MutationCommand.SetExcludeFromSpendOverrides -> applySetExcludeFromSpendOverrides(state, command)
            is MutationCommand.ClearAnnotations -> applyClearAnnotations(state, command)
            is MutationCommand.BatchUpdateAnnotations -> applyBatchUpdateAnnotations(state, command)
            is MutationCommand.RestoreAnnotations -> applyRestoreAnnotations(state, command)
            is MutationCommand.SetAccountHidden -> applySetAccountHidden(state, command)
            MutationCommand.RestoreAllHiddenAccounts -> applyRestoreAllHiddenAccounts(state)
            is MutationCommand.SetAccountNickname -> applySetAccountNickname(state, command)
            is MutationCommand.LinkRefund -> applyLinkRefund(state, command.refundLink)
            is MutationCommand.UnlinkRefund -> applyUnlinkRefund(state, command)
            is MutationCommand.SetFinancialMonthStartDay -> applySetFinancialMonthStartDay(state, command.startDay)
            is MutationCommand.SetCashWalletOpeningBalance ->
                applySetCashWalletOpeningBalance(state, command.openingBalance)
            is MutationCommand.SetOfflineFxRate -> applySetOfflineFxRate(state, command.rate)
            is MutationCommand.RemoveOfflineFxRate -> applyRemoveOfflineFxRate(state, command.currencyCode)
            is MutationCommand.RecordMergedDuplicateLink -> applyRecordMergedDuplicateLink(state, command.link)
            is MutationCommand.RemoveMergedDuplicateLink ->
                applyRemoveMergedDuplicateLink(state, command.droppedTransactionId)
            is MutationCommand.DismissDuplicatePair -> applyDismissDuplicatePair(state, command.pairKey)
            is MutationCommand.RestoreDismissedDuplicatePair ->
                applyRestoreDismissedDuplicatePair(state, command.pairKey)
            MutationCommand.ClearAll -> AppliedMutation(PersistedPassbookLocalMetadata.EMPTY, emptySet())
        }

    private fun applyUpsertManualCashExpense(
        state: PersistedPassbookLocalMetadata,
        sanitized: ManualCashExpense,
    ): AppliedMutation = applyUpsertManualCashExpenses(state, listOf(sanitized))

    private fun applyUpsertManualCashExpenses(
        state: PersistedPassbookLocalMetadata,
        sanitizedExpenses: List<ManualCashExpense>,
    ): AppliedMutation {
        if (sanitizedExpenses.isEmpty()) {
            return AppliedMutation(state = state, dirtyDomains = emptySet())
        }
        val updatesById = LinkedHashMap<String, ManualCashExpense>(sanitizedExpenses.size)
        sanitizedExpenses.forEach { expense ->
            updatesById[expense.id] = expense
        }
        val nextExpenses =
            (state.expenses.filterNot { it.id in updatesById } + updatesById.values)
                .sortedByDescending { it.occurredAtEpochMillis }
        val nextAnnotations = computeAnnotationsSyncedFromExpenses(state.annotations, updatesById.values)
        val dirty = LinkedHashSet<PassbookMetadataDomain>(2)
        dirty.add(PassbookMetadataDomain.MANUAL_EXPENSES)
        if (nextAnnotations != state.annotations) {
            dirty.add(PassbookMetadataDomain.ANNOTATIONS)
        }
        return AppliedMutation(
            state = state.copy(expenses = nextExpenses, annotations = nextAnnotations),
            dirtyDomains = dirty,
        )
    }

    private fun applyDeleteManualCashExpense(
        state: PersistedPassbookLocalMetadata,
        expenseId: String,
    ): AppliedMutation {
        val nextExpenses = state.expenses.filterNot { it.id == expenseId }
        val nextAnnotations = state.annotations - expenseId
        val nextRefundLinks =
            state.refundLinks.filterNot { it.debitTransactionId == expenseId || it.refundTransactionId == expenseId }
        val dirty = LinkedHashSet<PassbookMetadataDomain>(3)
        if (nextExpenses != state.expenses) dirty.add(PassbookMetadataDomain.MANUAL_EXPENSES)
        if (nextAnnotations != state.annotations) dirty.add(PassbookMetadataDomain.ANNOTATIONS)
        if (nextRefundLinks != state.refundLinks) dirty.add(PassbookMetadataDomain.REFUND_LINKS)
        return AppliedMutation(
            state =
                state.copy(
                    expenses = nextExpenses,
                    annotations = nextAnnotations,
                    refundLinks = nextRefundLinks,
                ),
            dirtyDomains = dirty,
        )
    }

    private fun applySetAnnotation(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.SetAnnotation,
    ): AppliedMutation {
        val (nextAnnotations, nextExpenses) =
            computeSetAnnotation(
                currentAnnotations = state.annotations,
                currentExpenses = state.expenses,
                transactionId = command.transactionId,
                note = command.note,
                tags = command.tags,
                excludedFromSpend = command.excludedFromSpend,
                personalSharePaise = command.personalSharePaise,
                categorySplits = command.categorySplits,
                billedInrOverridePaise = command.billedInrOverridePaise,
                excludeFromSpendOverride = command.excludeFromSpendOverride,
                reconciliationStatus = command.reconciliationStatus,
                reconciledAtEpochMillis = command.reconciledAtEpochMillis,
                updatedAtEpochMillis = command.updatedAtEpochMillis,
            )
        return buildAnnotationMutationResult(state, nextAnnotations, nextExpenses)
    }

    private fun applyBatchSetReconciliationStatus(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.BatchSetReconciliationStatus,
    ): AppliedMutation {
        val nextAnnotations =
            computeSetReconciliationStatus(
                currentAnnotations = state.annotations,
                transactionIds = command.transactionIds,
                status = command.status,
                reconciledAtEpochMillis = command.reconciledAtEpochMillis,
                updatedAtEpochMillis = command.updatedAtEpochMillis,
            )
        val dirty =
            if (nextAnnotations != state.annotations) {
                setOf(PassbookMetadataDomain.ANNOTATIONS)
            } else {
                emptySet()
            }
        return AppliedMutation(
            state = state.copy(annotations = nextAnnotations),
            dirtyDomains = dirty,
        )
    }

    private fun applySetAccountReconciliationCheckpoint(
        state: PersistedPassbookLocalMetadata,
        checkpoint: AccountReconciliationCheckpoint,
    ): AppliedMutation {
        val nextCheckpoints =
            normalizeReconciliationCheckpointsMap(state.reconciliationCheckpoints + (checkpoint.accountId to checkpoint))
        val dirty =
            if (nextCheckpoints != state.reconciliationCheckpoints) {
                setOf(PassbookMetadataDomain.RECONCILIATION_CHECKPOINTS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(reconciliationCheckpoints = nextCheckpoints), dirty)
    }

    private fun applyClearAccountReconciliationCheckpoint(
        state: PersistedPassbookLocalMetadata,
        accountId: String,
    ): AppliedMutation {
        val nextCheckpoints = state.reconciliationCheckpoints - accountId
        val dirty =
            if (nextCheckpoints != state.reconciliationCheckpoints) {
                setOf(PassbookMetadataDomain.RECONCILIATION_CHECKPOINTS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(reconciliationCheckpoints = nextCheckpoints), dirty)
    }

    private fun applyUpsertSavedFilterPreset(
        state: PersistedPassbookLocalMetadata,
        preset: PassbookSavedFilterPreset,
    ): AppliedMutation {
        val now = clockMillis()
        val existing = state.savedFilterPresets.firstOrNull { it.id == preset.id }
        val createdAt = existing?.createdAtEpochMillis ?: preset.createdAtEpochMillis.takeIf { it > 0L } ?: now
        val updated =
            preset.copy(
                createdAtEpochMillis = createdAt,
                updatedAtEpochMillis = preset.updatedAtEpochMillis.takeIf { it >= createdAt } ?: now,
            )
        val nextPresets =
            normalizeSavedFilterPresetsList(
                state.savedFilterPresets.filterNot { it.id == preset.id } + updated,
            )
        val dirty =
            if (nextPresets != state.savedFilterPresets) {
                setOf(PassbookMetadataDomain.SAVED_FILTER_PRESETS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(savedFilterPresets = nextPresets), dirty)
    }

    private fun applyDeleteSavedFilterPreset(
        state: PersistedPassbookLocalMetadata,
        presetId: String,
    ): AppliedMutation {
        val nextPresets = state.savedFilterPresets.filterNot { it.id == presetId }
        val dirty =
            if (nextPresets != state.savedFilterPresets) {
                setOf(PassbookMetadataDomain.SAVED_FILTER_PRESETS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(savedFilterPresets = nextPresets), dirty)
    }

    private fun applySetAnnotations(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.SetAnnotations,
    ): AppliedMutation {
        val (nextAnnotations, nextExpenses) =
            computeSetAnnotations(
                currentAnnotations = state.annotations,
                currentExpenses = state.expenses,
                normalizedUpdates = command.normalizedUpdates,
                updatedAtEpochMillis = command.updatedAtEpochMillis,
            )
        return buildAnnotationMutationResult(state, nextAnnotations, nextExpenses)
    }

    private fun applySetExcludeFromSpendOverrides(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.SetExcludeFromSpendOverrides,
    ): AppliedMutation {
        val nextAnnotations =
            computeSetExcludeFromSpendOverrides(
                currentAnnotations = state.annotations,
                transactionIds = command.transactionIds,
                excludeFromSpendOverride = command.excludeFromSpendOverride,
                updatedAtEpochMillis = command.updatedAtEpochMillis,
            )
        val dirty =
            if (nextAnnotations != state.annotations) {
                setOf(PassbookMetadataDomain.ANNOTATIONS)
            } else {
                emptySet()
            }
        return AppliedMutation(
            state = state.copy(annotations = nextAnnotations),
            dirtyDomains = dirty,
        )
    }

    private fun applyClearAnnotations(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.ClearAnnotations,
    ): AppliedMutation {
        val (nextAnnotations, nextExpenses) =
            computeClearedAnnotations(
                currentAnnotations = state.annotations,
                currentExpenses = state.expenses,
                transactionIds = command.transactionIds,
                clearedAtEpochMillis = command.clearedAtEpochMillis,
            )
        return buildAnnotationMutationResult(state, nextAnnotations, nextExpenses)
    }

    private fun applyBatchUpdateAnnotations(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.BatchUpdateAnnotations,
    ): AppliedMutation {
        val (nextAnnotations, nextExpenses) =
            computeBatchUpdatedAnnotations(
                currentAnnotations = state.annotations,
                currentExpenses = state.expenses,
                transactionIds = command.transactionIds,
                tagsToAppend = command.tagsToAppend,
                excludedFromSpend = command.excludedFromSpend,
                updatedAtEpochMillis = command.updatedAtEpochMillis,
            )
        return buildAnnotationMutationResult(state, nextAnnotations, nextExpenses)
    }

    private fun applyRestoreAnnotations(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.RestoreAnnotations,
    ): AppliedMutation {
        val (nextAnnotations, nextExpenses) =
            computeRestoredAnnotations(
                currentAnnotations = state.annotations,
                currentExpenses = state.expenses,
                priorAnnotations = command.priorAnnotations,
                restoredAtEpochMillis = command.restoredAtEpochMillis,
            )
        return buildAnnotationMutationResult(state, nextAnnotations, nextExpenses)
    }

    private fun buildAnnotationMutationResult(
        state: PersistedPassbookLocalMetadata,
        nextAnnotations: Map<String, TransactionAnnotation>,
        nextExpenses: List<ManualCashExpense>,
    ): AppliedMutation {
        val dirty = LinkedHashSet<PassbookMetadataDomain>(2)
        if (nextAnnotations != state.annotations) dirty.add(PassbookMetadataDomain.ANNOTATIONS)
        if (nextExpenses != state.expenses) dirty.add(PassbookMetadataDomain.MANUAL_EXPENSES)
        return AppliedMutation(
            state = state.copy(expenses = nextExpenses, annotations = nextAnnotations),
            dirtyDomains = dirty,
        )
    }

    private fun applySetAccountHidden(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.SetAccountHidden,
    ): AppliedMutation {
        val nextHidden =
            if (command.hidden) {
                state.hiddenAccountIds + command.accountId
            } else {
                state.hiddenAccountIds - command.accountId
            }
        val dirty =
            if (nextHidden != state.hiddenAccountIds) {
                setOf(PassbookMetadataDomain.HIDDEN_ACCOUNTS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(hiddenAccountIds = nextHidden), dirty)
    }

    private fun applyRestoreAllHiddenAccounts(state: PersistedPassbookLocalMetadata): AppliedMutation {
        val dirty =
            if (state.hiddenAccountIds.isNotEmpty()) {
                setOf(PassbookMetadataDomain.HIDDEN_ACCOUNTS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(hiddenAccountIds = emptySet()), dirty)
    }

    private fun applySetAccountNickname(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.SetAccountNickname,
    ): AppliedMutation {
        val nextNicknames =
            if (command.normalizedNickname.isEmpty()) {
                state.accountNicknames - command.accountId
            } else {
                state.accountNicknames + (command.accountId to command.normalizedNickname)
            }
        val dirty =
            if (nextNicknames != state.accountNicknames) {
                setOf(PassbookMetadataDomain.ACCOUNT_NICKNAMES)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(accountNicknames = nextNicknames), dirty)
    }

    private fun applyLinkRefund(
        state: PersistedPassbookLocalMetadata,
        sanitized: RefundLink,
    ): AppliedMutation {
        val nextLinks =
            normalizeRefundLinks(
                state.refundLinks.filterNot { it.refundTransactionId == sanitized.refundTransactionId } + sanitized,
            )
        return AppliedMutation(
            state = state.copy(refundLinks = nextLinks),
            dirtyDomains = setOf(PassbookMetadataDomain.REFUND_LINKS),
        )
    }

    private fun applyUnlinkRefund(
        state: PersistedPassbookLocalMetadata,
        command: MutationCommand.UnlinkRefund,
    ): AppliedMutation {
        val nextLinks =
            state.refundLinks.filterNot {
                it.refundTransactionId == command.refundTransactionId &&
                    it.debitTransactionId == command.debitTransactionId
            }
        val dirty =
            if (nextLinks.size != state.refundLinks.size) {
                setOf(PassbookMetadataDomain.REFUND_LINKS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(refundLinks = nextLinks), dirty)
    }

    private fun applySetFinancialMonthStartDay(
        state: PersistedPassbookLocalMetadata,
        startDay: Int,
    ): AppliedMutation {
        val dirty =
            if (state.financialMonthStartDay != startDay) {
                setOf(PassbookMetadataDomain.FINANCIAL_MONTH_START_DAY)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(financialMonthStartDay = startDay), dirty)
    }

    private fun applySetCashWalletOpeningBalance(
        state: PersistedPassbookLocalMetadata,
        openingBalance: CashWalletOpeningBalance?,
    ): AppliedMutation {
        val dirty =
            if (state.cashWalletOpeningBalance != openingBalance) {
                setOf(PassbookMetadataDomain.CASH_WALLET_OPENING_BALANCE)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(cashWalletOpeningBalance = openingBalance), dirty)
    }

    private fun applySetOfflineFxRate(
        state: PersistedPassbookLocalMetadata,
        rate: OfflineFxRate,
    ): AppliedMutation {
        val nextRates = normalizeOfflineFxRatesMap(state.offlineFxRates + (rate.currencyCode to rate))
        val dirty =
            if (nextRates != state.offlineFxRates) {
                setOf(PassbookMetadataDomain.OFFLINE_FX_RATES)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(offlineFxRates = nextRates), dirty)
    }

    private fun applyRemoveOfflineFxRate(
        state: PersistedPassbookLocalMetadata,
        currencyCode: String,
    ): AppliedMutation {
        val nextRates = state.offlineFxRates - currencyCode
        val dirty =
            if (nextRates != state.offlineFxRates) {
                setOf(PassbookMetadataDomain.OFFLINE_FX_RATES)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(offlineFxRates = nextRates), dirty)
    }

    private fun applyRecordMergedDuplicateLink(
        state: PersistedPassbookLocalMetadata,
        link: PassbookDuplicateMergeLink,
    ): AppliedMutation {
        val nextLinks =
            normalizeMergedDuplicateLinks(
                state.mergedDuplicateLinks.filterNot { it.droppedTransactionId == link.droppedTransactionId } + link,
            )
        val dirty =
            if (nextLinks != state.mergedDuplicateLinks) {
                setOf(PassbookMetadataDomain.MERGED_DUPLICATE_LINKS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(mergedDuplicateLinks = nextLinks), dirty)
    }

    private fun applyRemoveMergedDuplicateLink(
        state: PersistedPassbookLocalMetadata,
        droppedTransactionId: String,
    ): AppliedMutation {
        val nextLinks = state.mergedDuplicateLinks.filterNot { it.droppedTransactionId == droppedTransactionId }
        val dirty =
            if (nextLinks != state.mergedDuplicateLinks) {
                setOf(PassbookMetadataDomain.MERGED_DUPLICATE_LINKS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(mergedDuplicateLinks = nextLinks), dirty)
    }

    private fun applyDismissDuplicatePair(
        state: PersistedPassbookLocalMetadata,
        pairKey: String,
    ): AppliedMutation {
        val nextKeys = state.dismissedDuplicatePairKeys + pairKey
        val dirty =
            if (nextKeys != state.dismissedDuplicatePairKeys) {
                setOf(PassbookMetadataDomain.DISMISSED_DUPLICATE_PAIRS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(dismissedDuplicatePairKeys = nextKeys), dirty)
    }

    private fun applyRestoreDismissedDuplicatePair(
        state: PersistedPassbookLocalMetadata,
        pairKey: String,
    ): AppliedMutation {
        val nextKeys = state.dismissedDuplicatePairKeys - pairKey
        val dirty =
            if (nextKeys != state.dismissedDuplicatePairKeys) {
                setOf(PassbookMetadataDomain.DISMISSED_DUPLICATE_PAIRS)
            } else {
                emptySet()
            }
        return AppliedMutation(state.copy(dismissedDuplicatePairKeys = nextKeys), dirty)
    }

    companion object {
        const val LEGACY_PREFS_NAME: String = "passbook_local_metadata"
        internal const val LEGACY_KEY_MANUAL_EXPENSES: String = "manual_cash_expenses_json"
        internal const val LEGACY_KEY_ANNOTATIONS: String = "transaction_annotations_json"
        internal const val LEGACY_KEY_HIDDEN_ACCOUNTS: String = "hidden_account_ids_json"

        internal const val METADATA_KEY_MANUAL_EXPENSES: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_MANUAL_EXPENSES
        internal const val METADATA_KEY_ANNOTATIONS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_ANNOTATIONS
        internal const val METADATA_KEY_HIDDEN_ACCOUNTS: String = "passbook_local_hidden_account_ids_json"
        internal const val METADATA_KEY_ACCOUNT_NICKNAMES: String = "passbook_local_account_nicknames_json"
        internal const val METADATA_KEY_REFUND_LINKS: String = "passbook_local_refund_links_json"
        internal const val METADATA_KEY_FINANCIAL_MONTH_START_DAY: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY
        internal const val METADATA_KEY_CASH_WALLET_OPENING_BALANCE: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE
        internal const val METADATA_KEY_OFFLINE_FX_RATES: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_OFFLINE_FX_RATES
        internal const val METADATA_KEY_MERGED_DUPLICATE_LINKS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_MERGED_DUPLICATE_LINKS
        internal const val METADATA_KEY_DISMISSED_DUPLICATE_PAIRS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS
        internal const val METADATA_KEY_RECONCILIATION_CHECKPOINTS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_RECONCILIATION_CHECKPOINTS
        internal const val METADATA_KEY_SAVED_FILTER_PRESETS: String =
            PassbookLocalMetadataJsonCodec.METADATA_KEY_SAVED_FILTER_PRESETS

        internal val OBSERVED_METADATA_KEYS: List<String> =
            listOf(
                METADATA_KEY_MANUAL_EXPENSES,
                METADATA_KEY_ANNOTATIONS,
                METADATA_KEY_HIDDEN_ACCOUNTS,
                METADATA_KEY_ACCOUNT_NICKNAMES,
                METADATA_KEY_REFUND_LINKS,
                METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                METADATA_KEY_CASH_WALLET_OPENING_BALANCE,
                METADATA_KEY_OFFLINE_FX_RATES,
                METADATA_KEY_MERGED_DUPLICATE_LINKS,
                METADATA_KEY_DISMISSED_DUPLICATE_PAIRS,
                METADATA_KEY_RECONCILIATION_CHECKPOINTS,
                METADATA_KEY_SAVED_FILTER_PRESETS,
            )
    }
}

@Suppress("LongParameterList")
private fun computeSetAnnotation(
    currentAnnotations: Map<String, TransactionAnnotation>,
    currentExpenses: List<ManualCashExpense>,
    transactionId: String,
    note: String,
    tags: List<String>,
    excludedFromSpend: Boolean,
    personalSharePaise: Long?,
    categorySplits: List<TransactionCategorySplit>,
    billedInrOverridePaise: Long?,
    excludeFromSpendOverride: Boolean?,
    reconciliationStatus: TransactionReconciliationStatus = TransactionReconciliationStatus.UNCLEARED,
    reconciledAtEpochMillis: Long? = null,
    updatedAtEpochMillis: Long,
): Pair<Map<String, TransactionAnnotation>, List<ManualCashExpense>> {
    val normalizedNote = note.trim()
    val normalizedTags = normalizeTagList(tags)
    val normalizedPersonalShare = if (excludedFromSpend) null else personalSharePaise?.takeIf { it > 0L }
    val normalizedSplits = if (excludedFromSpend) emptyList() else normalizeCategorySplits(categorySplits)
    val normalizedReconciledAt =
        if (reconciliationStatus == TransactionReconciliationStatus.RECONCILED) {
            reconciledAtEpochMillis?.takeIf { it > 0L }
        } else {
            null
        }
    val candidate =
        TransactionAnnotation(
            transactionId = transactionId,
            note = normalizedNote,
            tags = normalizedTags,
            updatedAtEpochMillis = updatedAtEpochMillis,
            excludedFromSpend = excludedFromSpend,
            personalSharePaise = normalizedPersonalShare,
            categorySplits = normalizedSplits,
            billedInrOverridePaise = billedInrOverridePaise,
            excludeFromSpendOverride = excludeFromSpendOverride,
            reconciliationStatus = reconciliationStatus,
            reconciledAtEpochMillis = normalizedReconciledAt,
        )
    val nextAnnotations =
        if (candidate.isEmpty) {
            currentAnnotations - transactionId
        } else {
            currentAnnotations + (transactionId to candidate)
        }
    val nextExpenses =
        if (isManualCashTransactionId(transactionId)) {
            currentExpenses.map { item ->
                if (item.id == transactionId) {
                    item.copy(
                        note = normalizedNote,
                        tags = normalizedTags,
                        updatedAtEpochMillis = updatedAtEpochMillis,
                    )
                } else {
                    item
                }
            }
        } else {
            currentExpenses
        }
    return nextAnnotations to nextExpenses
}

private fun computeAnnotationsSyncedFromExpenses(
    currentAnnotations: Map<String, TransactionAnnotation>,
    expenses: Collection<ManualCashExpense>,
): Map<String, TransactionAnnotation> {
    if (expenses.isEmpty()) return currentAnnotations
    val nextAnnotations = LinkedHashMap(currentAnnotations)
    expenses.forEach { expense ->
        val existing = nextAnnotations[expense.id]
        val candidate =
            TransactionAnnotation(
                transactionId = expense.id,
                note = expense.note,
                tags = expense.tags,
                updatedAtEpochMillis = expense.updatedAtEpochMillis,
                excludedFromSpend = existing?.excludedFromSpend ?: false,
                personalSharePaise = existing?.personalSharePaise,
                categorySplits = existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = existing?.billedInrOverridePaise,
                excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
            )
        if (candidate.isEmpty) {
            nextAnnotations.remove(expense.id)
        } else {
            nextAnnotations[expense.id] = candidate
        }
    }
    return nextAnnotations
}

@Suppress("LongParameterList")
private fun computeBatchUpdatedAnnotations(
    currentAnnotations: Map<String, TransactionAnnotation>,
    currentExpenses: List<ManualCashExpense>,
    transactionIds: Set<String>,
    tagsToAppend: List<String>,
    excludedFromSpend: Boolean?,
    updatedAtEpochMillis: Long,
): Pair<Map<String, TransactionAnnotation>, List<ManualCashExpense>> {
    val nextAnnotations = LinkedHashMap(currentAnnotations)
    val updatedById = LinkedHashMap<String, TransactionAnnotation?>(transactionIds.size)
    transactionIds.forEach { txnId ->
        val existing = currentAnnotations[txnId]
        val mergedTags =
            if (tagsToAppend.isEmpty()) {
                existing?.tags.orEmpty()
            } else {
                normalizeTagList(existing?.tags.orEmpty() + tagsToAppend)
            }
        val nextExcluded = excludedFromSpend ?: (existing?.excludedFromSpend ?: false)
        val candidate =
            TransactionAnnotation(
                transactionId = txnId,
                note = existing?.note.orEmpty(),
                tags = mergedTags,
                updatedAtEpochMillis = updatedAtEpochMillis,
                excludedFromSpend = nextExcluded,
                personalSharePaise = if (nextExcluded) null else existing?.personalSharePaise?.takeIf { it > 0L },
                categorySplits = if (nextExcluded) emptyList() else existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = existing?.billedInrOverridePaise?.takeIf { it > 0L },
                excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
            )
        if (candidate.isEmpty) {
            nextAnnotations.remove(txnId)
            updatedById[txnId] = null
        } else {
            nextAnnotations[txnId] = candidate
            updatedById[txnId] = candidate
        }
    }
    val nextExpenses = syncManualExpensesWithAnnotationMap(currentExpenses, updatedById, updatedAtEpochMillis)
    return nextAnnotations to nextExpenses
}

private fun computeRestoredAnnotations(
    currentAnnotations: Map<String, TransactionAnnotation>,
    currentExpenses: List<ManualCashExpense>,
    priorAnnotations: Map<String, TransactionAnnotation?>,
    restoredAtEpochMillis: Long,
): Pair<Map<String, TransactionAnnotation>, List<ManualCashExpense>> {
    val nextAnnotations = LinkedHashMap(currentAnnotations)
    priorAnnotations.forEach { (txnId, prior) ->
        if (prior == null || prior.isEmpty) {
            nextAnnotations.remove(txnId)
        } else {
            nextAnnotations[txnId] = prior
        }
    }
    val nextExpenses = syncManualExpensesWithAnnotationMap(currentExpenses, priorAnnotations, restoredAtEpochMillis)
    return nextAnnotations to nextExpenses
}

private fun normalizeAnnotationBatch(
    annotations: Map<String, TransactionAnnotation>,
    updatedAtEpochMillis: Long,
): LinkedHashMap<String, TransactionAnnotation?> {
    val normalized = LinkedHashMap<String, TransactionAnnotation?>(annotations.size)
    annotations.forEach { (txnId, raw) ->
        if (txnId.isBlank()) return@forEach
        val normalizedNote = raw.note.trim()
        val normalizedTags = normalizeTagList(raw.tags)
        val normalizedPersonalShare =
            if (raw.excludedFromSpend) null else raw.personalSharePaise?.takeIf { it > 0L }
        val normalizedSplits =
            if (raw.excludedFromSpend) emptyList() else normalizeCategorySplits(raw.categorySplits)
        val normalizedBilledInrOverride = raw.billedInrOverridePaise?.takeIf { it > 0L }
        val normalizedReconciledAt =
            if (raw.reconciliationStatus == TransactionReconciliationStatus.RECONCILED) {
                raw.reconciledAtEpochMillis?.takeIf { it > 0L }
            } else {
                null
            }
        val candidate =
            TransactionAnnotation(
                transactionId = txnId,
                note = normalizedNote,
                tags = normalizedTags,
                updatedAtEpochMillis = updatedAtEpochMillis,
                excludedFromSpend = raw.excludedFromSpend,
                personalSharePaise = normalizedPersonalShare,
                categorySplits = normalizedSplits,
                billedInrOverridePaise = normalizedBilledInrOverride,
                excludeFromSpendOverride = raw.excludeFromSpendOverride,
                reconciliationStatus = raw.reconciliationStatus,
                reconciledAtEpochMillis = normalizedReconciledAt,
            )
        normalized[txnId] = if (candidate.isEmpty) null else candidate
    }
    return normalized
}

private fun computeSetAnnotations(
    currentAnnotations: Map<String, TransactionAnnotation>,
    currentExpenses: List<ManualCashExpense>,
    normalizedUpdates: Map<String, TransactionAnnotation?>,
    updatedAtEpochMillis: Long,
): Pair<Map<String, TransactionAnnotation>, List<ManualCashExpense>> {
    val nextAnnotations = LinkedHashMap(currentAnnotations)
    normalizedUpdates.forEach { (txnId, candidate) ->
        if (candidate == null || candidate.isEmpty) {
            nextAnnotations.remove(txnId)
        } else {
            nextAnnotations[txnId] = candidate
        }
    }
    val nextExpenses = syncManualExpensesWithAnnotationMap(currentExpenses, normalizedUpdates, updatedAtEpochMillis)
    return nextAnnotations to nextExpenses
}

private fun computeSetExcludeFromSpendOverrides(
    currentAnnotations: Map<String, TransactionAnnotation>,
    transactionIds: Set<String>,
    excludeFromSpendOverride: Boolean?,
    updatedAtEpochMillis: Long,
): Map<String, TransactionAnnotation> {
    if (transactionIds.isEmpty()) return currentAnnotations
    var nextAnnotations: LinkedHashMap<String, TransactionAnnotation>? = null
    transactionIds.forEach { txnId ->
        if (txnId.isBlank()) return@forEach
        val existing = (nextAnnotations ?: currentAnnotations)[txnId]
        if (existing?.excludeFromSpendOverride == excludeFromSpendOverride) return@forEach
        val mutable = nextAnnotations ?: LinkedHashMap(currentAnnotations).also { nextAnnotations = it }
        val candidate =
            TransactionAnnotation(
                transactionId = txnId,
                note = existing?.note.orEmpty(),
                tags = existing?.tags.orEmpty(),
                updatedAtEpochMillis = updatedAtEpochMillis,
                excludedFromSpend = existing?.excludedFromSpend == true,
                personalSharePaise = existing?.personalSharePaise,
                categorySplits = existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = existing?.billedInrOverridePaise,
                excludeFromSpendOverride = excludeFromSpendOverride,
                reconciliationStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED,
                reconciledAtEpochMillis = existing?.reconciledAtEpochMillis,
            )
        if (candidate.isEmpty) {
            mutable.remove(txnId)
        } else {
            mutable[txnId] = candidate
        }
    }
    return nextAnnotations ?: currentAnnotations
}

private fun computeSetReconciliationStatus(
    currentAnnotations: Map<String, TransactionAnnotation>,
    transactionIds: Set<String>,
    status: TransactionReconciliationStatus,
    reconciledAtEpochMillis: Long?,
    updatedAtEpochMillis: Long,
): Map<String, TransactionAnnotation> {
    if (transactionIds.isEmpty()) return currentAnnotations
    val normalizedReconciledAt =
        if (status == TransactionReconciliationStatus.RECONCILED) {
            reconciledAtEpochMillis?.takeIf { it > 0L } ?: updatedAtEpochMillis
        } else {
            null
        }
    var nextAnnotations: LinkedHashMap<String, TransactionAnnotation>? = null
    transactionIds.forEach { txnId ->
        if (txnId.isBlank()) return@forEach
        val existing = (nextAnnotations ?: currentAnnotations)[txnId]
        val existingStatus = existing?.reconciliationStatus ?: TransactionReconciliationStatus.UNCLEARED
        if (existingStatus == status && existing?.reconciledAtEpochMillis == normalizedReconciledAt) {
            return@forEach
        }
        val mutable = nextAnnotations ?: LinkedHashMap(currentAnnotations).also { nextAnnotations = it }
        val candidate =
            TransactionAnnotation(
                transactionId = txnId,
                note = existing?.note.orEmpty(),
                tags = existing?.tags.orEmpty(),
                updatedAtEpochMillis = updatedAtEpochMillis,
                excludedFromSpend = existing?.excludedFromSpend == true,
                personalSharePaise = existing?.personalSharePaise,
                categorySplits = existing?.categorySplits.orEmpty(),
                billedInrOverridePaise = existing?.billedInrOverridePaise,
                excludeFromSpendOverride = existing?.excludeFromSpendOverride,
                reconciliationStatus = status,
                reconciledAtEpochMillis = normalizedReconciledAt,
            )
        if (candidate.isEmpty) {
            mutable.remove(txnId)
        } else {
            mutable[txnId] = candidate
        }
    }
    return nextAnnotations ?: currentAnnotations
}

private fun sanitizeReconciliationCheckpoint(
    accountId: String,
    reconciledAtEpochMillis: Long,
    reconciledBalancePaise: Long,
    currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
): AccountReconciliationCheckpoint? {
    val trimmed = accountId.trim()
    if (trimmed.isEmpty() || reconciledAtEpochMillis <= 0L) return null
    return AccountReconciliationCheckpoint(
        accountId = trimmed,
        lastReconciledAtEpochMillis = reconciledAtEpochMillis,
        lastReconciledBalancePaise = reconciledBalancePaise,
        currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(currencyCode),
    )
}

internal fun normalizeReconciliationCheckpointsMap(
    checkpoints: Map<String, AccountReconciliationCheckpoint>,
): Map<String, AccountReconciliationCheckpoint> {
    if (checkpoints.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, AccountReconciliationCheckpoint>(checkpoints.size)
    checkpoints.values
        .mapNotNull { cp ->
            sanitizeReconciliationCheckpoint(
                accountId = cp.accountId,
                reconciledAtEpochMillis = cp.lastReconciledAtEpochMillis,
                reconciledBalancePaise = cp.lastReconciledBalancePaise,
                currencyCode = cp.currencyCode,
            )
        }.sortedBy { it.accountId }
        .forEach { cp -> result[cp.accountId] = cp }
    return result
}

private fun computeClearedAnnotations(
    currentAnnotations: Map<String, TransactionAnnotation>,
    currentExpenses: List<ManualCashExpense>,
    transactionIds: Set<String>,
    clearedAtEpochMillis: Long,
): Pair<Map<String, TransactionAnnotation>, List<ManualCashExpense>> {
    val nextAnnotations = LinkedHashMap(currentAnnotations)
    val clearedById = LinkedHashMap<String, TransactionAnnotation?>(transactionIds.size)
    transactionIds.forEach { txnId ->
        nextAnnotations.remove(txnId)
        clearedById[txnId] = null
    }
    val nextExpenses = syncManualExpensesWithAnnotationMap(currentExpenses, clearedById, clearedAtEpochMillis)
    return nextAnnotations to nextExpenses
}

private fun syncManualExpensesWithAnnotationMap(
    currentExpenses: List<ManualCashExpense>,
    updatesById: Map<String, TransactionAnnotation?>,
    fallbackUpdatedAtMillis: Long,
): List<ManualCashExpense> {
    if (updatesById.keys.none(::isManualCashTransactionId)) return currentExpenses
    return currentExpenses.map { item ->
        if (updatesById.containsKey(item.id)) {
            val annotation = updatesById[item.id]
            item.copy(
                note = annotation?.note.orEmpty(),
                tags = annotation?.tags.orEmpty(),
                updatedAtEpochMillis = annotation?.updatedAtEpochMillis?.takeIf { it > 0L } ?: fallbackUpdatedAtMillis,
            )
        } else {
            item
        }
    }
}

private fun sanitizeManualExpenseBatch(
    expenses: List<ManualCashExpense>,
    nowMillis: Long,
): LinkedHashMap<String, ManualCashExpense> {
    val sanitizedById = LinkedHashMap<String, ManualCashExpense>(expenses.size)
    expenses.forEach { expense ->
        val sanitized = sanitizeManualExpense(expense, nowMillis)
        if (sanitized != null) {
            sanitizedById[sanitized.id] = sanitized
        }
    }
    return sanitizedById
}

private fun sanitizeManualExpense(
    expense: ManualCashExpense,
    nowMillis: Long,
): ManualCashExpense? {
    val merchant = expense.merchantName.trim()
    if (merchant.isEmpty() || expense.amountPaise <= 0L) return null
    val normalizedAccountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(expense.accountId)
    val rawCounterparty = expense.counterpartyAccountId?.trim()?.takeIf { it.isNotEmpty() }
    if (rawCounterparty != null && rawCounterparty == normalizedAccountId) {
        return null
    }
    val isNeutralTransfer = expense.direction == TransactionDirection.NEUTRAL
    val normalizedId =
        expense.id.trim().let { rawId ->
            when {
                rawId.isEmpty() -> "$MANUAL_CASH_ID_PREFIX${UUID.randomUUID()}"
                rawId.startsWith(MANUAL_CASH_ID_PREFIX) -> rawId
                else -> "$MANUAL_CASH_ID_PREFIX$rawId"
            }
        }
    val occurredAt = if (expense.occurredAtEpochMillis > 0L) expense.occurredAtEpochMillis else nowMillis
    return expense.copy(
        id = normalizedId,
        merchantName = merchant,
        category = if (isNeutralTransfer) null else expense.category,
        occurredAtEpochMillis = occurredAt,
        note = expense.note.trim(),
        tags = normalizeTagList(expense.tags),
        updatedAtEpochMillis = nowMillis,
        state = if (isNeutralTransfer) FinancialTransactionState.INTERNAL_TRANSFER else expense.state,
        accountId = normalizedAccountId,
        institution = PassbookLocalMetadataJsonCodec.normalizeManualInstitution(expense.institution),
        last4 = PassbookLocalMetadataJsonCodec.normalizeMaskedLast4(expense.last4),
        counterpartyAccountId = rawCounterparty,
        currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(expense.currencyCode),
    )
}

internal fun normalizeCategorySplits(splits: List<TransactionCategorySplit>): List<TransactionCategorySplit> {
    if (splits.isEmpty()) return emptyList()
    val result = ArrayList<TransactionCategorySplit>(splits.size)
    for (split in splits) {
        val parsedKey = PassbookCategoryKey.fromPersistedOrNull(split.categoryKey.rawKey) ?: continue
        if (split.amountPaise <= 0L) continue
        result.add(
            TransactionCategorySplit(
                categoryKey = parsedKey,
                amountPaise = split.amountPaise,
                note = split.note.trim(),
            ),
        )
    }
    return result
}

internal fun sanitizeCashWalletOpeningBalance(
    openingBalancePaise: Long,
    effectiveDateEpochMillis: Long,
    nowMillis: Long,
): CashWalletOpeningBalance? {
    if (openingBalancePaise < 0L || effectiveDateEpochMillis <= 0L) return null
    val updatedAt = nowMillis.takeIf { it > 0L } ?: effectiveDateEpochMillis
    return CashWalletOpeningBalance(
        openingBalancePaise = openingBalancePaise,
        effectiveDateEpochMillis = effectiveDateEpochMillis,
        updatedAtEpochMillis = updatedAt,
    )
}

internal fun sanitizeCashWalletOpeningBalance(openingBalance: CashWalletOpeningBalance?): CashWalletOpeningBalance? {
    val value = openingBalance ?: return null
    return sanitizeCashWalletOpeningBalance(
        openingBalancePaise = value.openingBalancePaise,
        effectiveDateEpochMillis = value.effectiveDateEpochMillis,
        nowMillis = value.updatedAtEpochMillis,
    )
}

internal fun normalizeTagList(tags: List<String>): List<String> =
    com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
        .normalizeTagList(tags)

internal fun sanitizeOfflineFxRate(
    currencyCode: String,
    rateMicroInrPerUnit: Long,
    nowMillis: Long,
): OfflineFxRate? {
    val normalizedCode = PassbookOfflineFxResolver.normalizeCurrencyCode(currencyCode) ?: return null
    if (rateMicroInrPerUnit <= 0L) return null
    return OfflineFxRate(
        currencyCode = normalizedCode,
        rateMicroInrPerUnit = rateMicroInrPerUnit,
        updatedAtEpochMillis = nowMillis.coerceAtLeast(0L),
    )
}

internal fun normalizeOfflineFxRatesMap(rates: Map<String, OfflineFxRate>): Map<String, OfflineFxRate> {
    if (rates.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, OfflineFxRate>(rates.size)
    rates.values
        .mapNotNull { rate ->
            sanitizeOfflineFxRate(
                currencyCode = rate.currencyCode,
                rateMicroInrPerUnit = rate.rateMicroInrPerUnit,
                nowMillis = rate.updatedAtEpochMillis,
            )
        }.sortedBy { it.currencyCode }
        .forEach { sanitized ->
            result[sanitized.currencyCode] = sanitized
        }
    return result
}

internal fun normalizeAccountNicknames(nicknames: Map<String, String>): Map<String, String> {
    if (nicknames.isEmpty()) return emptyMap()
    val result = LinkedHashMap<String, String>(nicknames.size)
    nicknames.forEach { (accountId, rawName) ->
        val trimmedId = accountId.trim()
        val normalized = normalizeAccountNickname(rawName)
        if (trimmedId.isNotEmpty() && normalized.isNotEmpty()) {
            result[trimmedId] = normalized
        }
    }
    return result
}

internal fun sanitizeRefundLink(
    refundTransactionId: String,
    debitTransactionId: String,
    appliedAmountPaise: Long,
    nowMillis: Long,
): RefundLink? {
    val trimmedRefund = refundTransactionId.trim()
    val trimmedDebit = debitTransactionId.trim()
    val hasValidIds = trimmedRefund.isNotEmpty() && trimmedDebit.isNotEmpty() && trimmedRefund != trimmedDebit
    if (!hasValidIds || appliedAmountPaise <= 0L) {
        return null
    }
    return RefundLink(
        refundTransactionId = trimmedRefund,
        debitTransactionId = trimmedDebit,
        appliedAmountPaise = appliedAmountPaise,
        updatedAtEpochMillis = nowMillis,
    )
}

internal fun normalizeRefundLinks(links: List<RefundLink>): List<RefundLink> {
    if (links.isEmpty()) return emptyList()
    val byRefundId = LinkedHashMap<String, RefundLink>(links.size)
    links.forEach { link ->
        val trimmedRefund = link.refundTransactionId.trim()
        val trimmedDebit = link.debitTransactionId.trim()
        val hasValidIds = trimmedRefund.isNotEmpty() && trimmedDebit.isNotEmpty() && trimmedRefund != trimmedDebit
        if (hasValidIds && link.appliedAmountPaise > 0L) {
            byRefundId[trimmedRefund] =
                link.copy(
                    refundTransactionId = trimmedRefund,
                    debitTransactionId = trimmedDebit,
                )
        }
    }
    return byRefundId.values.sortedWith(
        compareByDescending<RefundLink> { it.updatedAtEpochMillis }
            .thenBy { it.refundTransactionId },
    )
}

internal fun sanitizeMergedDuplicateLink(
    keptTransactionId: String,
    droppedTransactionId: String,
    nowMillis: Long,
): PassbookDuplicateMergeLink? {
    val kept = keptTransactionId.trim()
    val dropped = droppedTransactionId.trim()
    if (kept.isEmpty() || dropped.isEmpty() || kept == dropped) return null
    return PassbookDuplicateMergeLink(
        keptTransactionId = kept,
        droppedTransactionId = dropped,
        mergedAtEpochMillis = nowMillis.coerceAtLeast(0L),
    )
}

internal fun normalizeMergedDuplicateLinks(links: List<PassbookDuplicateMergeLink>): List<PassbookDuplicateMergeLink> {
    if (links.isEmpty()) return emptyList()
    val byDroppedId = LinkedHashMap<String, PassbookDuplicateMergeLink>(links.size)
    links.forEach { link ->
        val kept = link.keptTransactionId.trim()
        val dropped = link.droppedTransactionId.trim()
        if (kept.isNotEmpty() && dropped.isNotEmpty() && kept != dropped) {
            byDroppedId[dropped] =
                link.copy(
                    keptTransactionId = kept,
                    droppedTransactionId = dropped,
                    mergedAtEpochMillis = link.mergedAtEpochMillis.coerceAtLeast(0L),
                )
        }
    }
    return byDroppedId.values.sortedWith(
        compareByDescending<PassbookDuplicateMergeLink> { it.mergedAtEpochMillis }
            .thenBy { it.droppedTransactionId },
    )
}

internal fun normalizeDismissedDuplicatePairKeys(pairKeys: Set<String>): Set<String> {
    if (pairKeys.isEmpty()) return emptySet()
    val normalized = LinkedHashSet<String>(pairKeys.size)
    pairKeys.forEach { raw ->
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) {
            normalized.add(trimmed)
        }
    }
    return normalized
}

internal fun seedAnnotations(
    expenses: List<ManualCashExpense>,
    annotations: Map<String, TransactionAnnotation>,
): Map<String, TransactionAnnotation> {
    if (expenses.isEmpty()) return annotations
    val merged = LinkedHashMap<String, TransactionAnnotation>(annotations)
    expenses.forEach { expense ->
        if ((expense.note.isNotBlank() || expense.tags.isNotEmpty()) && !merged.containsKey(expense.id)) {
            merged[expense.id] =
                TransactionAnnotation(
                    transactionId = expense.id,
                    note = expense.note.trim(),
                    tags = normalizeTagList(expense.tags),
                    updatedAtEpochMillis = expense.updatedAtEpochMillis,
                )
        }
    }
    return merged
}

internal object PassbookLocalMetadataStoreRegistry :
    PassbookStoreRegistry<PassbookLocalMetadataStore>(
        createFallback = { InMemoryPassbookLocalMetadataStore() },
        onEraseFallback = { store -> store.clearAll() },
    )

@Module
@InstallIn(SingletonComponent::class)
object PassbookLocalMetadataModule {
    @Provides
    @Singleton
    fun providePassbookLocalMetadataStore(
        @ApplicationContext context: Context,
        appMetadataDao: AppMetadataDao,
    ): PassbookLocalMetadataStore =
        RoomPassbookLocalMetadataStore(
            context = context,
            appMetadataDao = appMetadataDao,
        ).also { store ->
            PassbookLocalMetadataStoreRegistry.register(context, store)
        }

    @Provides
    @Singleton
    fun providePassbookMergedDuplicateObserver(store: PassbookLocalMetadataStore): PassbookMergedDuplicateObserver =
        object : PassbookMergedDuplicateObserver {
            override fun observeDroppedDuplicateTransactionIds(): Flow<Set<String>> =
                store.mergedDuplicateLinks
                    .map(PassbookDuplicateMatcher::droppedTransactionIds)
                    .distinctUntilChanged()
        }
}
