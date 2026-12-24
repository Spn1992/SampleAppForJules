package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.model.PassbookCashWalletOpeningBalanceWireRecord
import com.mysmsapp.privatesms.core.model.PassbookCategorySplitWireRecord
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookManualCashExpenseWireRecord
import com.mysmsapp.privatesms.core.model.PassbookTransactionAnnotationWireRecord
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal enum class PassbookMetadataDomain {
    MANUAL_EXPENSES,
    ANNOTATIONS,
    HIDDEN_ACCOUNTS,
    ACCOUNT_NICKNAMES,
    REFUND_LINKS,
    FINANCIAL_MONTH_START_DAY,
    CASH_WALLET_OPENING_BALANCE,
}

internal data class PersistedPassbookLocalMetadata(
    val expenses: List<ManualCashExpense>,
    val annotations: Map<String, TransactionAnnotation>,
    val hiddenAccountIds: Set<String>,
    val accountNicknames: Map<String, String> = emptyMap(),
    val refundLinks: List<RefundLink> = emptyList(),
    val financialMonthStartDay: Int = PassbookLocalMetadataJsonCodec.DEFAULT_FINANCIAL_MONTH_START_DAY,
    val cashWalletOpeningBalance: CashWalletOpeningBalance? = null,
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
        return PersistedPassbookLocalMetadata(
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
            accountNicknames =
                decodeAccountNicknames(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES],
                ),
            refundLinks =
                decodeRefundLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS],
                ),
            financialMonthStartDay =
                PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY],
                ),
            cashWalletOpeningBalance =
                decodeCashWalletOpeningBalance(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE],
                ),
        )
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
        )

    fun decodeSnapshot(entities: List<AppMetadataEntity>): PersistedPassbookLocalMetadata {
        val valuesByKey = entities.associate { it.metadataKey to it.metadataValue }
        val expenses =
            decodeManualExpenses(
                valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_MANUAL_EXPENSES],
            )
        val annotations =
            seedAnnotations(
                expenses = expenses,
                annotations =
                    decodeAnnotations(
                        valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_ANNOTATIONS],
                    ),
            )
        return PersistedPassbookLocalMetadata(
            expenses = expenses,
            annotations = annotations,
            hiddenAccountIds =
                decodeHiddenAccountIds(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_HIDDEN_ACCOUNTS],
                ),
            accountNicknames =
                decodeAccountNicknames(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES],
                ),
            refundLinks =
                decodeRefundLinks(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_REFUND_LINKS],
                ),
            financialMonthStartDay =
                PassbookLocalMetadataJsonCodec.decodeFinancialMonthStartDay(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY],
                ),
            cashWalletOpeningBalance =
                decodeCashWalletOpeningBalance(
                    valuesByKey[RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE],
                ),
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
                )
            },
        )

    fun decodeManualExpenses(rawJson: String?): List<ManualCashExpense> =
        PassbookLocalMetadataJsonCodec.decodeManualCashExpenses(rawJson).map { wire ->
            ManualCashExpense(
                id = wire.id,
                merchantName = wire.merchantName,
                amountPaise = wire.amountPaise,
                category = PassbookExpenseCategory.fromPersistedNameOrNull(wire.category),
                occurredAtEpochMillis = wire.occurredAtEpochMillis,
                note = wire.note,
                tags = wire.tags,
                updatedAtEpochMillis = wire.updatedAtEpochMillis,
                state = PassbookLocalMetadataJsonCodec.normalizeTransactionState(wire.state),
                direction = PassbookLocalMetadataJsonCodec.normalizeManualCashDirection(wire.direction),
            )
        }

    fun encodeHiddenAccountIds(accountIds: Set<String>): String {
        val array = JSONArray()
        accountIds.sorted().forEach { id ->
            if (id.isNotBlank()) array.put(id)
        }
        return array.toString()
    }

    fun decodeHiddenAccountIds(rawJson: String?): Set<String> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptySet()
        return try {
            val array = JSONArray(raw)
            val result = LinkedHashSet<String>(array.length())
            for (i in 0 until array.length()) {
                val id = array.optString(i).trim()
                if (id.isNotEmpty()) result.add(id)
            }
            result
        } catch (_: JSONException) {
            emptySet()
        }
    }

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
                    )
            }

    fun encodeAccountNicknames(accountNicknames: Map<String, String>): String {
        val obj = JSONObject()
        accountNicknames.entries
            .sortedBy { it.key }
            .forEach { (accountId, nickname) ->
                val trimmedId = accountId.trim()
                val normalized = normalizeAccountNickname(nickname)
                if (trimmedId.isNotEmpty() && normalized.isNotEmpty()) {
                    obj.put(trimmedId, normalized)
                }
            }
        return obj.toString()
    }

    fun decodeAccountNicknames(rawJson: String?): Map<String, String> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>(obj.length())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val accountId = keys.next().trim()
                val nickname = normalizeAccountNickname(obj.optString(accountId))
                if (accountId.isNotEmpty() && nickname.isNotEmpty()) {
                    result[accountId] = nickname
                }
            }
            result
        } catch (_: JSONException) {
            emptyMap()
        }
    }

    fun encodeRefundLinks(refundLinks: List<RefundLink>): String {
        val array = JSONArray()
        normalizeRefundLinks(refundLinks).forEach { link ->
            val obj = JSONObject()
            obj.put("refundTransactionId", link.refundTransactionId)
            obj.put("debitTransactionId", link.debitTransactionId)
            obj.put("appliedAmountPaise", link.appliedAmountPaise)
            obj.put("updatedAtEpochMillis", link.updatedAtEpochMillis)
            array.put(obj)
        }
        return array.toString()
    }

    fun decodeRefundLinks(rawJson: String?): List<RefundLink> {
        val raw = rawJson.orEmpty()
        if (raw.isBlank()) return emptyList()
        return try {
            val array = JSONArray(raw)
            val parsed = ArrayList<RefundLink>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val refundId = obj.optString("refundTransactionId").trim()
                val debitId = obj.optString("debitTransactionId").trim()
                val appliedPaise = obj.optLong("appliedAmountPaise", 0L)
                val updatedAt = obj.optLong("updatedAtEpochMillis", 0L)
                val hasValidIds = refundId.isNotEmpty() && debitId.isNotEmpty() && refundId != debitId
                if (hasValidIds && appliedPaise > 0L) {
                    parsed.add(
                        RefundLink(
                            refundTransactionId = refundId,
                            debitTransactionId = debitId,
                            appliedAmountPaise = appliedPaise,
                            updatedAtEpochMillis = updatedAt,
                        ),
                    )
                }
            }
            normalizeRefundLinks(parsed)
        } catch (_: JSONException) {
            emptyList()
        }
    }
}
