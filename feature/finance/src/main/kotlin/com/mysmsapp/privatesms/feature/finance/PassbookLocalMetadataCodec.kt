package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.PassbookAccountReconciliationCheckpointWireRecord
import com.mysmsapp.privatesms.core.model.PassbookCashWalletOpeningBalanceWireRecord
import com.mysmsapp.privatesms.core.model.PassbookCategorySplitWireRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PassbookMergedDuplicateLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookOfflineFxRateWireRecord
import com.mysmsapp.privatesms.core.model.PassbookRefundLinkWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import com.mysmsapp.privatesms.core.model.decodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.decodeSavedFilterPresets
import com.mysmsapp.privatesms.core.model.encodeAccountReconciliationCheckpoints
import com.mysmsapp.privatesms.core.model.encodeSavedFilterPresets
import com.mysmsapp.privatesms.core.model.normalizeReconciliationStatus

internal enum class PassbookMetadataDomain {
    MANUAL_EXPENSES,
    ANNOTATIONS,
    HIDDEN_ACCOUNTS,
    ACCOUNT_NICKNAMES,
    REFUND_LINKS,
    FINANCIAL_MONTH_START_DAY,
    CASH_WALLET_OPENING_BALANCE,
    OFFLINE_FX_RATES,
    MERGED_DUPLICATE_LINKS,
    DISMISSED_DUPLICATE_PAIRS,
    RECONCILIATION_CHECKPOINTS,
    SAVED_FILTER_PRESETS,
}

internal data class PersistedPassbookLocalMetadata(
    val expenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val hiddenAccountIds: Set<String>,
    val accountNicknames: Map<String, String> = emptyMap(),
    val refundLinks: List<RefundLink> = emptyList(),
    val financialMonthStartDay: Int = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
    val offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
    val mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
    val dismissedDuplicatePairKeys: Set<String> = emptySet(),
    val reconciliationCheckpoints: Map<String, AccountReconciliationCheckpoint> = emptyMap(),
    val savedFilterPresets: List<PassbookSavedFilterPreset> = emptyList(),
) {
    companion object {
        val EMPTY: PersistedPassbookLocalMetadata =
            PersistedPassbookLocalMetadata(
                expenses = emptyList(),
                annotations = emptyMap(),
                hiddenAccountIds = emptySet(),
                accountNicknames = emptyMap(),
                refundLinks = emptyList(),
                financialMonthStartDay = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
                cashWalletOpeningBalance = null,
                offlineFxRates = emptyMap(),
                mergedDuplicateLinks = emptyList(),
                dismissedDuplicatePairKeys = emptySet(),
                reconciliationCheckpoints = emptyMap(),
                savedFilterPresets = emptyList(),
            )
    }
}

@Suppress("TooManyFunctions")
internal object PassbookLocalMetadataCodec {
    suspend fun migrateLegacyIfPresent(
        appContext: Context,
        legacyPrefsName: String,
        appMetadataDao: AppMetadataDao,
        nowMillis: Long,
    ) {
        val legacyPrefs = appContext.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
        val legacyExpenses =
            decodeManualExpenses(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_MANUAL_EXPENSES, null),
            )
        val legacyAnnotations =
            decodeAnnotations(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_ANNOTATIONS, null),
            )
        val legacyHidden =
            decodeHiddenAccountIds(
                legacyPrefs.getString(RoomPassbookLocalMetadataStore.LEGACY_KEY_HIDDEN_ACCOUNTS, null),
            )

        val hasLegacyValidData =
            legacyExpenses.isNotEmpty() || legacyAnnotations.isNotEmpty() || legacyHidden.isNotEmpty()
        if (hasLegacyValidData) {
            val existing = readSnapshot(appMetadataDao)
            val existingExpenseIds = existing.expenses.mapTo(HashSet()) { it.id }
            val mergedExpenses =
                (existing.expenses + legacyExpenses.filterNot { it.id in existingExpenseIds })
                    .sortedByDescending { it.occurredAtEpochMillis }
            val mergedAnnotations = LinkedHashMap<String, TransactionAnnotation>(legacyAnnotations)
            mergedAnnotations.putAll(existing.annotations)
            val seededAnnotations = seedAnnotations(mergedExpenses, mergedAnnotations)
            val mergedHidden = existing.hiddenAccountIds + legacyHidden

            writeSnapshot(
                appMetadataDao = appMetadataDao,
                expenses = mergedExpenses,
                annotations = seededAnnotations,
                hiddenAccounts = mergedHidden,
                accountNicknames = existing.accountNicknames,
                refundLinks = existing.refundLinks,
                financialMonthStartDay = existing.financialMonthStartDay,
                cashWalletOpeningBalance = existing.cashWalletOpeningBalance,
                offlineFxRates = existing.offlineFxRates,
                mergedDuplicateLinks = existing.mergedDuplicateLinks,
                dismissedDuplicatePairKeys = existing.dismissedDuplicatePairKeys,
                reconciliationCheckpoints = existing.reconciliationCheckpoints,
                nowMillis = nowMillis,
            )
        }
        LegacyPassbookPrefsCleaner.deleteLegacySharedPreferencesFile(appContext, legacyPrefsName)
    }

    suspend fun readFinancialMonthStartDay(appMetadataDao: AppMetadataDao): Int =
        PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
            appMetadataDao.getByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY)?.metadataValue,
        )

    suspend fun readSnapshot(appMetadataDao: AppMetadataDao): PersistedPassbookLocalMetadata {
        val valuesByKey =
            appMetadataDao
                .getByKeys(RoomPassbookLocalMetadataStore.OBSERVED_METADATA_KEYS)
                .associate { it.metadataKey to it.metadataValue }
        return decodeSnapshotFromValues(valuesByKey = valuesByKey, seedAnnotations = false)
    }

    fun decodeForBudgetEvaluation(
        valuesByKey: Map<String, String>,
        includeFinancialMonthStartDay: Boolean,
    ): PersistedPassbookLocalMetadata =
        PersistedPassbookLocalMetadata(
            expenses =
                decodeManualExpenses(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES],
                ),
            annotations =
                decodeAnnotations(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS],
                ),
            hiddenAccountIds =
                decodeHiddenAccountIds(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS],
                ),
            refundLinks =
                decodeRefundLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS],
                ),
            financialMonthStartDay =
                if (includeFinancialMonthStartDay) {
                    PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                        valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY],
                    )
                } else {
                    PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY
                },
            offlineFxRates =
                decodeOfflineFxRates(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES],
                ),
            mergedDuplicateLinks =
                decodeMergedDuplicateLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS],
                ),
            dismissedDuplicatePairKeys =
                decodeDismissedDuplicatePairKeys(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS],
                ),
        )

    fun decodeForRecurringRenewalEvaluation(valuesByKey: Map<String, String>): PersistedPassbookLocalMetadata =
        PersistedPassbookLocalMetadata(
            expenses = emptyList(),
            annotations =
                decodeAnnotations(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS],
                ),
            hiddenAccountIds =
                decodeHiddenAccountIds(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS],
                ),
            refundLinks =
                decodeRefundLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS],
                ),
            financialMonthStartDay =
                PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY],
                ),
            offlineFxRates =
                decodeOfflineFxRates(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES],
                ),
            mergedDuplicateLinks =
                decodeMergedDuplicateLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS],
                ),
        )

    fun decodeSnapshot(entities: List<AppMetadataEntity>): PersistedPassbookLocalMetadata =
        decodeSnapshotFromValues(
            valuesByKey = entities.associate { it.metadataKey to it.metadataValue },
            seedAnnotations = true,
        )

    private fun decodeSnapshotFromValues(
        valuesByKey: Map<String, String>,
        seedAnnotations: Boolean,
    ): PersistedPassbookLocalMetadata {
        fun valueFor(key: String): String? = valuesByKey[key]

        val expenses = decodeManualExpenses(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES))
        val rawAnnotations = decodeAnnotations(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS))
        val annotations = if (seedAnnotations) seedAnnotations(expenses, rawAnnotations) else rawAnnotations
        return PersistedPassbookLocalMetadata(
            expenses = expenses,
            annotations = annotations,
            hiddenAccountIds = decodeHiddenAccountIds(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS)),
            accountNicknames = decodeAccountNicknames(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES)),
            refundLinks = decodeRefundLinks(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS)),
            financialMonthStartDay =
                PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                    valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY),
                ),
            cashWalletOpeningBalance =
                decodeCashWalletOpeningBalance(
                    valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE),
                ),
            offlineFxRates = decodeOfflineFxRates(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES)),
            mergedDuplicateLinks =
                decodeMergedDuplicateLinks(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS)),
            dismissedDuplicatePairKeys =
                decodeDismissedDuplicatePairKeys(
                    valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS),
                ),
            reconciliationCheckpoints =
                decodeReconciliationCheckpoints(
                    valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_RECONCILIATION_CHECKPOINTS),
                ),
            savedFilterPresets =
                decodeSavedFilterPresets(valueFor(RoomPassbookLocalMetadataStore.METADATA_KEY_SAVED_FILTER_PRESETS)),
        )
    }

    @Suppress("LongParameterList")
    suspend fun writeSnapshot(
        appMetadataDao: AppMetadataDao,
        expenses: List<ManualCashExpense>,
        annotations: Map<String, TransactionAnnotation>,
        hiddenAccounts: Set<String>,
        accountNicknames: Map<String, String> = emptyMap(),
        refundLinks: List<RefundLink> = emptyList(),
        financialMonthStartDay: Int = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
        cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
        offlineFxRates: Map<String, OfflineFxRate> = emptyMap(),
        mergedDuplicateLinks: List<PassbookDuplicateMergeLink> = emptyList(),
        dismissedDuplicatePairKeys: Set<String> = emptySet(),
        reconciliationCheckpoints: Map<String, AccountReconciliationCheckpoint> = emptyMap(),
        savedFilterPresets: List<PassbookSavedFilterPreset> = emptyList(),
        nowMillis: Long,
    ) {
        writeDomains(
            appMetadataDao = appMetadataDao,
            snapshot =
                PersistedPassbookLocalMetadata(
                    expenses = expenses,
                    annotations = annotations,
                    hiddenAccountIds = hiddenAccounts,
                    accountNicknames = accountNicknames,
                    refundLinks = refundLinks,
                    financialMonthStartDay = financialMonthStartDay,
                    cashWalletOpeningBalance = cashWalletOpeningBalance,
                    offlineFxRates = offlineFxRates,
                    mergedDuplicateLinks = mergedDuplicateLinks,
                    dismissedDuplicatePairKeys = dismissedDuplicatePairKeys,
                    reconciliationCheckpoints = reconciliationCheckpoints,
                    savedFilterPresets = savedFilterPresets,
                ),
            domains = PassbookMetadataDomain.entries.toSet(),
            nowMillis = nowMillis,
        )
    }

    suspend fun writeDomains(
        appMetadataDao: AppMetadataDao,
        snapshot: PersistedPassbookLocalMetadata,
        domains: Set<PassbookMetadataDomain>,
        nowMillis: Long,
    ) {
        if (domains.isEmpty()) return
        val entities = ArrayList<AppMetadataEntity>(domains.size)
        val keysToDelete = ArrayList<String>()
        PassbookMetadataDomain.entries.forEach { domain ->
            if (domain in domains) {
                if (domain == PassbookMetadataDomain.CASH_WALLET_OPENING_BALANCE &&
                    snapshot.cashWalletOpeningBalance == null
                ) {
                    keysToDelete.add(RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE)
                } else {
                    val (key, encodedValue) = encodeDomain(domain, snapshot)
                    val existing = appMetadataDao.getByKey(key)
                    entities.add(
                        AppMetadataEntity(
                            metadataKey = key,
                            metadataValue = encodedValue,
                            createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    )
                }
            }
        }
        keysToDelete.forEach { key -> appMetadataDao.deleteByKey(key) }
        if (entities.isNotEmpty()) {
            appMetadataDao.upsertAll(entities)
        }
    }

    suspend fun deleteAllKeys(appMetadataDao: AppMetadataDao) {
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_RECONCILIATION_CHECKPOINTS)
        appMetadataDao.deleteByKey(RoomPassbookLocalMetadataStore.METADATA_KEY_SAVED_FILTER_PRESETS)
    }

    private fun encodeDomain(
        domain: PassbookMetadataDomain,
        snapshot: PersistedPassbookLocalMetadata,
    ): Pair<String, String> =
        when (domain) {
            PassbookMetadataDomain.MANUAL_EXPENSES ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES to encodeManualExpenses(snapshot.expenses)
            PassbookMetadataDomain.ANNOTATIONS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS to encodeAnnotations(snapshot.annotations)
            PassbookMetadataDomain.HIDDEN_ACCOUNTS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS to
                    encodeHiddenAccountIds(snapshot.hiddenAccountIds)
            PassbookMetadataDomain.ACCOUNT_NICKNAMES ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES to
                    encodeAccountNicknames(snapshot.accountNicknames)
            PassbookMetadataDomain.REFUND_LINKS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS to encodeRefundLinks(snapshot.refundLinks)
            PassbookMetadataDomain.FINANCIAL_MONTH_START_DAY ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY to
                    PassbookLocalMetadataJsonCodec.encodeFinancialMonthStartDay(snapshot.financialMonthStartDay)
            PassbookMetadataDomain.CASH_WALLET_OPENING_BALANCE ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE to
                    encodeCashWalletOpeningBalance(snapshot.cashWalletOpeningBalance)
            PassbookMetadataDomain.OFFLINE_FX_RATES ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_OFFLINE_FX_RATES to
                    encodeOfflineFxRates(snapshot.offlineFxRates)
            PassbookMetadataDomain.MERGED_DUPLICATE_LINKS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_MERGED_DUPLICATE_LINKS to
                    encodeMergedDuplicateLinks(snapshot.mergedDuplicateLinks)
            PassbookMetadataDomain.DISMISSED_DUPLICATE_PAIRS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_DISMISSED_DUPLICATE_PAIRS to
                    encodeDismissedDuplicatePairKeys(snapshot.dismissedDuplicatePairKeys)
            PassbookMetadataDomain.RECONCILIATION_CHECKPOINTS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_RECONCILIATION_CHECKPOINTS to
                    encodeReconciliationCheckpoints(snapshot.reconciliationCheckpoints)
            PassbookMetadataDomain.SAVED_FILTER_PRESETS ->
                RoomPassbookLocalMetadataStore.METADATA_KEY_SAVED_FILTER_PRESETS to
                    encodeSavedFilterPresets(snapshot.savedFilterPresets)
        }

    fun encodeSavedFilterPresets(presets: List<PassbookSavedFilterPreset>): String =
        PassbookLocalMetadataJsonCodec.encodeSavedFilterPresets(
            normalizeSavedFilterPresetsList(presets).map { it.toWireRecord() },
        )

    fun decodeSavedFilterPresets(rawJson: String?): List<PassbookSavedFilterPreset> =
        PassbookLocalMetadataJsonCodec
            .decodeSavedFilterPresets(rawJson)
            .mapNotNull { it.toDomainModel() }
            .let(::normalizeSavedFilterPresetsList)

    fun encodeOfflineFxRates(rates: Map<String, OfflineFxRate>): String =
        PassbookLocalMetadataJsonCodec.encodeOfflineFxRates(
            rates.values.map { rate ->
                PassbookOfflineFxRateWireRecord(
                    currencyCode = rate.currencyCode,
                    rateMicroInrPerUnit = rate.rateMicroInrPerUnit,
                    updatedAtEpochMillis = rate.updatedAtEpochMillis,
                )
            },
        )

    fun decodeOfflineFxRates(rawJson: String?): Map<String, OfflineFxRate> =
        PassbookLocalMetadataJsonCodec
            .decodeOfflineFxRates(rawJson)
            .associateTo(LinkedHashMap()) { wire ->
                wire.currencyCode to
                    OfflineFxRate(
                        currencyCode = wire.currencyCode,
                        rateMicroInrPerUnit = wire.rateMicroInrPerUnit,
                        updatedAtEpochMillis = wire.updatedAtEpochMillis,
                    )
            }

    fun encodeCashWalletOpeningBalance(openingBalance: CashWalletOpeningBalance?): String =
        PassbookLocalMetadataJsonCodec.encodeCashWalletOpeningBalance(
            openingBalance?.let {
                PassbookCashWalletOpeningBalanceWireRecord(
                    openingBalancePaise = it.openingBalancePaise,
                    effectiveDateEpochMillis = it.effectiveDateEpochMillis,
                    updatedAtEpochMillis = it.updatedAtEpochMillis,
                )
            },
        )

    fun decodeCashWalletOpeningBalance(rawJson: String?): CashWalletOpeningBalance? =
        PassbookLocalMetadataJsonCodec.decodeCashWalletOpeningBalance(rawJson)?.let { wire ->
            CashWalletOpeningBalance(
                openingBalancePaise = wire.openingBalancePaise,
                effectiveDateEpochMillis = wire.effectiveDateEpochMillis,
                updatedAtEpochMillis = wire.updatedAtEpochMillis,
            )
        }

    fun encodeManualExpenses(expenses: List<ManualCashExpense>): String =
        PassbookLocalMetadataJsonCodec.encodeManualCashExpenses(
            expenses.map { item ->
                PassbookManualCashExpenseWireRecord(
                    id = item.id,
                    merchantName = item.merchantName,
                    amountPaise = item.amountPaise,
                    category = item.category?.name,
                    occurredAtEpochMillis = item.occurredAtEpochMillis,
                    note = item.note,
                    tags = item.tags,
                    updatedAtEpochMillis = item.updatedAtEpochMillis,
                    state = item.state.name,
                    direction = item.direction.name,
                    accountId = item.accountId,
                    institution = item.institution,
                    accountKind = item.accountKind.name,
                    last4 = item.last4,
                    counterpartyAccountId = item.counterpartyAccountId,
                    adjustsManualNetWorthBalance = item.adjustsManualNetWorthBalance,
                    currencyCode = item.currencyCode,
                )
            },
        )

    fun decodeManualExpenses(rawJson: String?): List<ManualCashExpense> =
        PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(rawJson).map { wire ->
            val direction = PassbookLocalMetadataJsonCodec.normalizeManualCashDirection(wire.direction)
            val state =
                if (direction == com.mysmsapp.privatesms.core.model.TransactionDirection.NEUTRAL) {
                    com.mysmsapp.privatesms.core.model.FinancialTransactionState.INTERNAL_TRANSFER
                } else {
                    PassbookLocalMetadataJsonCodec.normalizeTransactionState(wire.state)
                }
            val accountId = PassbookLocalMetadataJsonCodec.normalizeManualAccountId(wire.accountId)
            ManualCashExpense(
                id = wire.id,
                merchantName = wire.merchantName,
                amountPaise = wire.amountPaise,
                category =
                    if (direction == com.mysmsapp.privatesms.core.model.TransactionDirection.NEUTRAL) {
                        null
                    } else {
                        PassbookExpenseCategory.fromPersistedNameOrNull(wire.category)
                    },
                occurredAtEpochMillis = wire.occurredAtEpochMillis,
                note = wire.note,
                tags = wire.tags,
                updatedAtEpochMillis = wire.updatedAtEpochMillis,
                state = state,
                direction = direction,
                accountId = accountId,
                institution = PassbookLocalMetadataJsonCodec.normalizeManualInstitution(wire.institution),
                accountKind = PassbookLocalMetadataJsonCodec.normalizeAccountKind(wire.accountKind),
                last4 = PassbookLocalMetadataJsonCodec.normalizeMaskedLast4(wire.last4),
                counterpartyAccountId =
                    PassbookLocalMetadataJsonCodec.normalizeCounterpartyAccountId(
                        rawCounterpartyId = wire.counterpartyAccountId,
                        sourceAccountId = accountId,
                    ),
                adjustsManualNetWorthBalance = wire.adjustsManualNetWorthBalance,
                currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(wire.currencyCode),
            )
        }

    fun encodeHiddenAccountIds(accountIds: Set<String>): String = PassbookLocalMetadataJsonCodec.encodeHiddenAccountIds(accountIds)

    fun decodeHiddenAccountIds(rawJson: String?): Set<String> = PassbookLocalMetadataJsonCodec.decodeHiddenAccountIds(rawJson)

    fun encodeAnnotations(annotations: Map<String, TransactionAnnotation>): String =
        PassbookLocalMetadataJsonCodec.encodeTransactionAnnotations(
            annotations.values.map { item ->
                PassbookTransactionAnnotationWireRecord(
                    transactionId = item.transactionId,
                    note = item.note,
                    tags = item.tags,
                    updatedAtEpochMillis = item.updatedAtEpochMillis,
                    excludedFromSpend = item.excludedFromSpend,
                    personalSharePaise = item.personalSharePaise,
                    categorySplits =
                        item.categorySplits.map { split ->
                            PassbookCategorySplitWireRecord(
                                categoryKey = split.categoryKey.rawKey,
                                amountPaise = split.amountPaise,
                                note = split.note,
                            )
                        },
                    billedInrOverridePaise = item.billedInrOverridePaise,
                    excludeFromSpendOverride = item.excludeFromSpendOverride,
                    reconciliationStatus = item.reconciliationStatus.name,
                    reconciledAtEpochMillis = item.reconciledAtEpochMillis,
                )
            },
        )

    fun decodeAnnotations(rawJson: String?): Map<String, TransactionAnnotation> =
        PassbookLocalMetadataJsonCodec
            .decodeTransactionAnnotations(rawJson)
            .associateTo(LinkedHashMap()) { wire ->
                wire.transactionId to
                    TransactionAnnotation(
                        transactionId = wire.transactionId,
                        note = wire.note,
                        tags = wire.tags,
                        updatedAtEpochMillis = wire.updatedAtEpochMillis,
                        excludedFromSpend = wire.excludedFromSpend,
                        personalSharePaise = wire.personalSharePaise,
                        categorySplits =
                            wire.categorySplits.map { split ->
                                TransactionCategorySplit(
                                    categoryKey =
                                        PassbookCategoryKey.fromPersistedOrNull(split.categoryKey)
                                            ?: PassbookCategoryKey.of(PassbookExpenseCategory.OTHER),
                                    amountPaise = split.amountPaise,
                                    note = split.note,
                                )
                            },
                        billedInrOverridePaise = wire.billedInrOverridePaise,
                        excludeFromSpendOverride = wire.excludeFromSpendOverride,
                        reconciliationStatus =
                            PassbookLocalMetadataJsonCodec.normalizeReconciliationStatus(wire.reconciliationStatus),
                        reconciledAtEpochMillis = wire.reconciledAtEpochMillis,
                    )
            }

    fun encodeReconciliationCheckpoints(checkpoints: Map<String, AccountReconciliationCheckpoint>): String =
        PassbookLocalMetadataJsonCodec.encodeAccountReconciliationCheckpoints(
            checkpoints.values.map { checkpoint ->
                PassbookAccountReconciliationCheckpointWireRecord(
                    accountId = checkpoint.accountId,
                    lastReconciledAtEpochMillis = checkpoint.lastReconciledAtEpochMillis,
                    lastReconciledBalancePaise = checkpoint.lastReconciledBalancePaise,
                    currencyCode = checkpoint.currencyCode,
                )
            },
        )

    fun decodeReconciliationCheckpoints(rawJson: String?): Map<String, AccountReconciliationCheckpoint> =
        PassbookLocalMetadataJsonCodec
            .decodeAccountReconciliationCheckpoints(rawJson)
            .associateTo(LinkedHashMap()) { wire ->
                wire.accountId to
                    AccountReconciliationCheckpoint(
                        accountId = wire.accountId,
                        lastReconciledAtEpochMillis = wire.lastReconciledAtEpochMillis,
                        lastReconciledBalancePaise = wire.lastReconciledBalancePaise,
                        currencyCode = PassbookLocalMetadataJsonCodec.normalizeCurrencyCode(wire.currencyCode),
                    )
            }

    fun encodeAccountNicknames(accountNicknames: Map<String, String>): String =
        PassbookLocalMetadataJsonCodec.encodeAccountNicknames(accountNicknames)

    fun decodeAccountNicknames(rawJson: String?): Map<String, String> = PassbookLocalMetadataJsonCodec.decodeAccountNicknames(rawJson)

    fun encodeRefundLinks(refundLinks: List<RefundLink>): String =
        PassbookLocalMetadataJsonCodec.encodeRefundLinks(
            refundLinks.map { link ->
                PassbookRefundLinkWireRecord(
                    refundTransactionId = link.refundTransactionId,
                    debitTransactionId = link.debitTransactionId,
                    appliedAmountPaise = link.appliedAmountPaise,
                    updatedAtEpochMillis = link.updatedAtEpochMillis,
                )
            },
        )

    fun decodeRefundLinks(rawJson: String?): List<RefundLink> =
        PassbookLocalMetadataJsonCodec.decodeRefundLinks(rawJson).map { wire ->
            RefundLink(
                refundTransactionId = wire.refundTransactionId,
                debitTransactionId = wire.debitTransactionId,
                appliedAmountPaise = wire.appliedAmountPaise,
                updatedAtEpochMillis = wire.updatedAtEpochMillis,
            )
        }

    fun encodeMergedDuplicateLinks(links: List<PassbookDuplicateMergeLink>): String =
        PassbookLocalMetadataJsonCodec.encodeMergedDuplicateLinks(
            links.map { link ->
                PassbookMergedDuplicateLinkWireRecord(
                    keptTransactionId = link.keptTransactionId,
                    droppedTransactionId = link.droppedTransactionId,
                    mergedAtEpochMillis = link.mergedAtEpochMillis,
                )
            },
        )

    fun decodeMergedDuplicateLinks(rawJson: String?): List<PassbookDuplicateMergeLink> =
        PassbookLocalMetadataJsonCodec.decodeMergedDuplicateLinks(rawJson).map { wire ->
            PassbookDuplicateMergeLink(
                keptTransactionId = wire.keptTransactionId,
                droppedTransactionId = wire.droppedTransactionId,
                mergedAtEpochMillis = wire.mergedAtEpochMillis,
            )
        }

    fun encodeDismissedDuplicatePairKeys(pairKeys: Set<String>): String =
        PassbookLocalMetadataJsonCodec.encodeDismissedDuplicatePairKeys(pairKeys)

    fun decodeDismissedDuplicatePairKeys(rawJson: String?): Set<String> =
        PassbookLocalMetadataJsonCodec.decodeDismissedDuplicatePairKeys(rawJson)
}
