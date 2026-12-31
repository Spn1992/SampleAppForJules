package com.mysmsapp.privatesms.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

@Serializable
data class PassbookManualCashExpenseWireRecord(
    val id: String,
    val merchantName: String,
    val amountPaise: Long,
    val category: String? = null,
    val occurredAtEpochMillis: Long,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = occurredAtEpochMillis,
    val state: String = FinancialTransactionState.POSTED_EXPENSE.name,
    val direction: String = TransactionDirection.DEBIT.name,
    val accountId: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_ACCOUNT_ID,
    val institution: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_INSTITUTION,
    val accountKind: String = AccountKind.WALLET.name,
    val last4: String = PassbookLocalMetadataJsonCodec.DEFAULT_MANUAL_CASH_LAST4,
    val counterpartyAccountId: String? = null,
    val adjustsManualNetWorthBalance: Boolean = false,
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
)

@Serializable
data class PassbookCategorySplitWireRecord(
    val categoryKey: String,
    val amountPaise: Long,
    val note: String = "",
)

@Serializable
data class PassbookTransactionAnnotationWireRecord(
    val transactionId: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val updatedAtEpochMillis: Long = 0L,
    val excludedFromSpend: Boolean = false,
    val personalSharePaise: Long? = null,
    val categorySplits: List<PassbookCategorySplitWireRecord> = emptyList(),
    val billedInrOverridePaise: Long? = null,
    val excludeFromSpendOverride: Boolean? = null,
    val reconciliationStatus: String = TransactionReconciliationStatus.UNCLEARED.name,
    val reconciledAtEpochMillis: Long? = null,
)

@Serializable
data class PassbookAccountReconciliationCheckpointWireRecord(
    val accountId: String,
    val lastReconciledAtEpochMillis: Long,
    val lastReconciledBalancePaise: Long,
    val currencyCode: String = FinancialTransaction.DEFAULT_CURRENCY_CODE,
)

@Serializable
data class PassbookOfflineFxRateWireRecord(
    val currencyCode: String,
    val rateMicroInrPerUnit: Long,
    val updatedAtEpochMillis: Long = 0L,
)

@Serializable
data class PassbookRefundLinkWireRecord(
    val refundTransactionId: String,
    val debitTransactionId: String,
    val appliedAmountPaise: Long,
    val updatedAtEpochMillis: Long = 0L,
)

@Serializable
data class PassbookMergedDuplicateLinkWireRecord(
    val keptTransactionId: String,
    val droppedTransactionId: String,
    val mergedAtEpochMillis: Long = 0L,
)

@Serializable
data class PassbookCashWalletOpeningBalanceWireRecord(
    val openingBalancePaise: Long,
    val effectiveDateEpochMillis: Long,
    val updatedAtEpochMillis: Long = effectiveDateEpochMillis,
)

/**
 * Canonical pure-JVM JSON codec for Passbook local metadata stored in `app_metadata`.
 * Shared by `:feature:finance` and `:feature:backup` without cross-feature dependencies.
 */
@Suppress("TooManyFunctions", "LargeClass")
object PassbookLocalMetadataJsonCodec {
    const val METADATA_KEY_MANUAL_EXPENSES: String = "passbook_local_manual_cash_expenses_json"
    const val METADATA_KEY_ANNOTATIONS: String = "passbook_local_transaction_annotations_json"
    const val METADATA_KEY_HIDDEN_ACCOUNTS: String = "passbook_local_hidden_account_ids_json"
    const val METADATA_KEY_ACCOUNT_NICKNAMES: String = "passbook_local_account_nicknames_json"
    const val METADATA_KEY_FINANCIAL_MONTH_START_DAY: String = "passbook_local_financial_month_start_day"
    const val DEFAULT_FINANCIAL_MONTH_START_DAY: Int = 1
    const val MIN_FINANCIAL_MONTH_START_DAY: Int = 1
    const val MAX_FINANCIAL_MONTH_START_DAY: Int = 28
    const val METADATA_KEY_REFUND_LINKS: String = "passbook_local_refund_links_json"
    const val METADATA_KEY_MERGED_DUPLICATE_LINKS: String = "passbook_local_merged_duplicate_links_json"
    const val METADATA_KEY_DISMISSED_DUPLICATE_PAIRS: String = "passbook_local_dismissed_duplicate_pairs_json"
    const val METADATA_KEY_CASH_WALLET_OPENING_BALANCE: String = "passbook_local_cash_wallet_opening_balance_json"
    const val METADATA_KEY_OFFLINE_FX_RATES: String = "passbook_local_offline_fx_rates_json"
    const val METADATA_KEY_RECONCILIATION_CHECKPOINTS: String = "passbook_local_reconciliation_checkpoints_json"
    const val METADATA_KEY_SAVED_FILTER_PRESETS: String = "passbook_local_saved_filter_presets_json"
    const val DEFAULT_MANUAL_CASH_ACCOUNT_ID: String = "manual_cash_wallet"
    const val DEFAULT_MANUAL_CASH_INSTITUTION: String = "Cash"
    const val DEFAULT_MANUAL_CASH_LAST4: String = "0000"
    const val MAX_ACCOUNT_NICKNAME_LENGTH: Int = 48
    private val ISO_CURRENCY_CODE_REGEX = Regex("^[A-Z]{3}$")

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = false
        }

    fun decodeManualCashExpenses(rawJson: String?): List<PassbookManualCashExpenseWireRecord> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptyList()
        return buildList(array.size) {
            for (element in array) {
                val obj = element as? JsonObject ?: continue
                parseManualExpenseObject(obj)?.let(::add)
            }
        }.sortedByDescending { it.occurredAtEpochMillis }
    }

    fun encodeManualCashExpenses(expenses: List<PassbookManualCashExpenseWireRecord>): String {
        val array =
            buildJsonArray {
                expenses.sortedByDescending { it.occurredAtEpochMillis }.forEach { item ->
                    add(encodeManualCashExpenseObject(item))
                }
            }
        return array.toString()
    }

    private fun encodeManualCashExpenseObject(item: PassbookManualCashExpenseWireRecord): JsonObject =
        buildJsonObject {
            val normalizedDirection = normalizeManualCashDirection(item.direction)
            val normalizedState =
                if (normalizedDirection == TransactionDirection.NEUTRAL) {
                    FinancialTransactionState.INTERNAL_TRANSFER
                } else {
                    normalizeTransactionState(item.state)
                }
            val normalizedCategory = if (normalizedDirection == TransactionDirection.NEUTRAL) "" else item.category.orEmpty()
            put("id", item.id)
            put("merchantName", item.merchantName)
            put("amountPaise", item.amountPaise)
            put("category", normalizedCategory)
            put("occurredAtEpochMillis", item.occurredAtEpochMillis)
            put("note", item.note)
            put("tags", buildJsonArray { item.tags.forEach { tag -> add(JsonPrimitive(tag)) } })
            put("updatedAtEpochMillis", item.updatedAtEpochMillis)
            put("state", normalizedState.name)
            putOptionalManualCashFields(item, normalizedDirection)
        }

    private fun kotlinx.serialization.json.JsonObjectBuilder.putOptionalManualCashFields(
        item: PassbookManualCashExpenseWireRecord,
        normalizedDirection: TransactionDirection,
    ) {
        val normalizedAccountId = normalizeManualAccountId(item.accountId)
        val normalizedInstitution = normalizeManualInstitution(item.institution)
        val normalizedAccountKind = normalizeAccountKind(item.accountKind)
        val normalizedLast4 = normalizeMaskedLast4(item.last4)
        val normalizedCounterpartyId = normalizeCounterpartyAccountId(item.counterpartyAccountId, normalizedAccountId)
        val normalizedCurrencyCode = normalizeCurrencyCode(item.currencyCode)
        if (normalizedDirection != TransactionDirection.DEBIT) put("direction", normalizedDirection.name)
        if (normalizedAccountId != DEFAULT_MANUAL_CASH_ACCOUNT_ID) put("accountId", normalizedAccountId)
        if (normalizedInstitution != DEFAULT_MANUAL_CASH_INSTITUTION) put("institution", normalizedInstitution)
        if (normalizedAccountKind != AccountKind.WALLET) put("accountKind", normalizedAccountKind.name)
        if (normalizedLast4 != DEFAULT_MANUAL_CASH_LAST4) put("last4", normalizedLast4)
        if (normalizedCounterpartyId != null) put("counterpartyAccountId", normalizedCounterpartyId)
        if (item.adjustsManualNetWorthBalance) put("adjustsManualNetWorthBalance", true)
        if (normalizedCurrencyCode != FinancialTransaction.DEFAULT_CURRENCY_CODE) {
            put("currencyCode", normalizedCurrencyCode)
        }
    }

    fun decodeTransactionAnnotations(rawJson: String?): List<PassbookTransactionAnnotationWireRecord> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptyList()
        val result = LinkedHashMap<String, PassbookTransactionAnnotationWireRecord>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val parsed = parseAnnotationObject(obj) ?: continue
            result[parsed.transactionId] = parsed
        }
        return result.values.toList()
    }

    fun encodeTransactionAnnotations(annotations: Collection<PassbookTransactionAnnotationWireRecord>): String {
        val array =
            buildJsonArray {
                annotations.forEach { item ->
                    encodeTransactionAnnotationObject(item)?.let(::add)
                }
            }
        return array.toString()
    }

    private fun encodeTransactionAnnotationObject(item: PassbookTransactionAnnotationWireRecord): JsonObject? {
        val normalizedPersonalShare =
            if (item.excludedFromSpend) null else item.personalSharePaise?.takeIf { it > 0L }
        val normalizedSplits =
            if (item.excludedFromSpend) emptyList() else normalizeCategorySplits(item.categorySplits)
        val normalizedBilledInrOverride = item.billedInrOverridePaise?.takeIf { it > 0L }
        val normalizedReconciliationStatus = normalizeReconciliationStatus(item.reconciliationStatus)
        if (
            !hasAnnotationContent(
                item = item,
                normalizedPersonalShare = normalizedPersonalShare,
                normalizedSplits = normalizedSplits,
                normalizedBilledInrOverride = normalizedBilledInrOverride,
                normalizedReconciliationStatus = normalizedReconciliationStatus,
            )
        ) {
            return null
        }
        return buildJsonObject {
            put("transactionId", item.transactionId)
            put("note", item.note)
            put("tags", buildJsonArray { item.tags.forEach { tag -> add(JsonPrimitive(tag)) } })
            put("updatedAtEpochMillis", item.updatedAtEpochMillis)
            if (item.excludedFromSpend) put("excludedFromSpend", true)
            if (normalizedPersonalShare != null) put("personalSharePaise", normalizedPersonalShare)
            if (normalizedSplits.isNotEmpty()) {
                put("categorySplits", encodeCategorySplitsArray(normalizedSplits))
            }
            if (normalizedBilledInrOverride != null) {
                put("billedInrOverridePaise", normalizedBilledInrOverride)
            }
            item.excludeFromSpendOverride?.let { put("excludeFromSpendOverride", it) }
            with(PassbookReconciliationJsonCodecSupport) {
                putReconciliationFields(normalizedReconciliationStatus, item.reconciledAtEpochMillis)
            }
        }
    }

    private fun hasAnnotationContent(
        item: PassbookTransactionAnnotationWireRecord,
        normalizedPersonalShare: Long?,
        normalizedSplits: List<PassbookCategorySplitWireRecord>,
        normalizedBilledInrOverride: Long?,
        normalizedReconciliationStatus: TransactionReconciliationStatus,
    ): Boolean =
        item.note.isNotBlank() ||
            item.tags.isNotEmpty() ||
            item.excludedFromSpend ||
            normalizedPersonalShare != null ||
            normalizedSplits.isNotEmpty() ||
            normalizedBilledInrOverride != null ||
            item.excludeFromSpendOverride != null ||
            normalizedReconciliationStatus != TransactionReconciliationStatus.UNCLEARED

    private fun encodeCategorySplitsArray(splits: List<PassbookCategorySplitWireRecord>): JsonArray =
        buildJsonArray {
            splits.forEach { split ->
                add(
                    buildJsonObject {
                        put("categoryKey", split.categoryKey)
                        put("amountPaise", split.amountPaise)
                        if (split.note.isNotEmpty()) put("note", split.note)
                    },
                )
            }
        }

    fun decodeHiddenAccountIds(rawJson: String?): Set<String> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptySet()
        val result = LinkedHashSet<String>(array.size)
        for (element in array) {
            val primitive = element as? JsonPrimitive ?: continue
            if (!primitive.isString) continue
            val id = primitive.content.trim()
            if (id.isNotEmpty()) {
                result.add(id)
            }
        }
        return result
    }

    fun encodeHiddenAccountIds(hiddenIds: Collection<String>): String {
        val sorted =
            hiddenIds
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
                .toList()
        val array =
            buildJsonArray {
                sorted.forEach { add(JsonPrimitive(it)) }
            }
        return array.toString()
    }

    fun normalizeAccountNickname(rawNickname: String): String = rawNickname.trim().take(MAX_ACCOUNT_NICKNAME_LENGTH).trim()

    fun normalizeFinancialMonthStartDay(startDay: Int): Int =
        startDay.coerceIn(MIN_FINANCIAL_MONTH_START_DAY, MAX_FINANCIAL_MONTH_START_DAY)

    fun encodeFinancialMonthStartDay(startDay: Int): String = normalizeFinancialMonthStartDay(startDay).toString()

    fun decodeFinancialMonthStartDay(rawValue: String?): Int {
        val trimmed = rawValue?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_FINANCIAL_MONTH_START_DAY
        val parsed = trimmed.toIntOrNull() ?: return DEFAULT_FINANCIAL_MONTH_START_DAY
        return if (parsed in MIN_FINANCIAL_MONTH_START_DAY..MAX_FINANCIAL_MONTH_START_DAY) {
            parsed
        } else {
            DEFAULT_FINANCIAL_MONTH_START_DAY
        }
    }

    fun decodeAccountNicknames(rawJson: String?): Map<String, String> {
        val obj = parseJsonObjectOrNull(rawJson) ?: return emptyMap()
        val result = LinkedHashMap<String, String>(obj.size)
        for ((rawKey, value) in obj) {
            val primitive = value as? JsonPrimitive ?: continue
            if (!primitive.isString) continue
            val accountId = rawKey.trim()
            val nickname = normalizeAccountNickname(primitive.content)
            if (accountId.isNotEmpty() && nickname.isNotEmpty()) {
                result[accountId] = nickname
            }
        }
        return result
    }

    fun encodeAccountNicknames(nicknames: Map<String, String>): String {
        val normalized = LinkedHashMap<String, String>(nicknames.size)
        for ((rawKey, rawValue) in nicknames) {
            val accountId = rawKey.trim()
            val nickname = normalizeAccountNickname(rawValue)
            if (accountId.isNotEmpty() && nickname.isNotEmpty()) {
                normalized[accountId] = nickname
            }
        }
        val obj =
            buildJsonObject {
                normalized.keys.sorted().forEach { accountId ->
                    put(accountId, normalized.getValue(accountId))
                }
            }
        return obj.toString()
    }

    fun normalizeRefundLinks(links: Collection<PassbookRefundLinkWireRecord>): List<PassbookRefundLinkWireRecord> {
        if (links.isEmpty()) return emptyList()
        val byRefundId = LinkedHashMap<String, PassbookRefundLinkWireRecord>(links.size)
        for (link in links) {
            val trimmedRefund = link.refundTransactionId.trim()
            val trimmedDebit = link.debitTransactionId.trim()
            val hasValidIds =
                trimmedRefund.isNotEmpty() &&
                    trimmedDebit.isNotEmpty() &&
                    trimmedRefund != trimmedDebit
            if (hasValidIds && link.appliedAmountPaise > 0L) {
                byRefundId[trimmedRefund] =
                    link.copy(
                        refundTransactionId = trimmedRefund,
                        debitTransactionId = trimmedDebit,
                    )
            }
        }
        return byRefundId.values.sortedWith(
            compareByDescending<PassbookRefundLinkWireRecord> { it.updatedAtEpochMillis }
                .thenBy { it.refundTransactionId },
        )
    }

    fun decodeRefundLinks(rawJson: String?): List<PassbookRefundLinkWireRecord> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptyList()
        val parsed = ArrayList<PassbookRefundLinkWireRecord>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            parseRefundLinkObject(obj)?.let(parsed::add)
        }
        return normalizeRefundLinks(parsed)
    }

    fun encodeRefundLinks(refundLinks: Collection<PassbookRefundLinkWireRecord>): String {
        val array =
            buildJsonArray {
                normalizeRefundLinks(refundLinks).forEach { link ->
                    add(
                        buildJsonObject {
                            put("refundTransactionId", link.refundTransactionId)
                            put("debitTransactionId", link.debitTransactionId)
                            put("appliedAmountPaise", link.appliedAmountPaise)
                            put("updatedAtEpochMillis", link.updatedAtEpochMillis)
                        },
                    )
                }
            }
        return array.toString()
    }

    /**
     * Canonical order-independent sorted `a|b` pair key for persisted dismissed duplicate pairs.
     */
    fun canonicalDuplicatePairKey(
        firstId: String,
        secondId: String,
    ): String {
        val a = firstId.trim()
        val b = secondId.trim()
        if (a.isEmpty() || b.isEmpty() || a == b) return ""
        return if (a < b) "$a|$b" else "$b|$a"
    }

    /**
     * Parses a canonical `a|b` duplicate pair key into two distinct, sorted, trimmed transaction IDs.
     */
    fun parseDuplicatePairKey(rawKey: String?): Pair<String, String>? {
        val trimmed = rawKey?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val separatorIndex = trimmed.indexOf('|')
        if (separatorIndex <= 0 || separatorIndex != trimmed.lastIndexOf('|')) return null
        val first = trimmed.substring(0, separatorIndex).trim()
        val second = trimmed.substring(separatorIndex + 1).trim()
        if (first.isEmpty() || second.isEmpty() || first == second) return null
        return if (first < second) first to second else second to first
    }

    fun normalizeMergedDuplicateLinks(
        links: Collection<PassbookMergedDuplicateLinkWireRecord>,
    ): List<PassbookMergedDuplicateLinkWireRecord> {
        if (links.isEmpty()) return emptyList()
        val byDroppedId = LinkedHashMap<String, PassbookMergedDuplicateLinkWireRecord>(links.size)
        for (link in links) {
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
            compareByDescending<PassbookMergedDuplicateLinkWireRecord> { it.mergedAtEpochMillis }
                .thenBy { it.droppedTransactionId },
        )
    }

    fun decodeMergedDuplicateLinks(rawJson: String?): List<PassbookMergedDuplicateLinkWireRecord> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptyList()
        val parsed = ArrayList<PassbookMergedDuplicateLinkWireRecord>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            parseMergedDuplicateLinkObject(obj)?.let(parsed::add)
        }
        return normalizeMergedDuplicateLinks(parsed)
    }

    fun encodeMergedDuplicateLinks(links: Collection<PassbookMergedDuplicateLinkWireRecord>): String {
        val array =
            buildJsonArray {
                normalizeMergedDuplicateLinks(links).forEach { link ->
                    add(
                        buildJsonObject {
                            put("keptId", link.keptTransactionId)
                            put("droppedId", link.droppedTransactionId)
                            put("mergedAt", link.mergedAtEpochMillis)
                        },
                    )
                }
            }
        return array.toString()
    }

    fun normalizeDismissedDuplicatePairKeys(pairKeys: Collection<String>): Set<String> {
        if (pairKeys.isEmpty()) return emptySet()
        val normalized = LinkedHashSet<String>(pairKeys.size)
        for (raw in pairKeys) {
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                normalized.add(trimmed)
            }
        }
        return normalized
    }

    fun decodeDismissedDuplicatePairKeys(rawJson: String?): Set<String> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptySet()
        val parsed = LinkedHashSet<String>(array.size)
        for (element in array) {
            val primitive = element as? JsonPrimitive ?: continue
            if (!primitive.isString) continue
            val key = primitive.content.trim()
            if (key.isNotEmpty()) {
                parsed.add(key)
            }
        }
        return normalizeDismissedDuplicatePairKeys(parsed)
    }

    fun encodeDismissedDuplicatePairKeys(pairKeys: Collection<String>): String {
        val array =
            buildJsonArray {
                normalizeDismissedDuplicatePairKeys(pairKeys).sorted().forEach { key ->
                    add(JsonPrimitive(key))
                }
            }
        return array.toString()
    }

    fun normalizeCategorySplits(splits: List<PassbookCategorySplitWireRecord>): List<PassbookCategorySplitWireRecord> {
        if (splits.isEmpty()) return emptyList()
        val result = ArrayList<PassbookCategorySplitWireRecord>(splits.size)
        for (split in splits) {
            val key = split.categoryKey.trim()
            if (key.isEmpty() || split.amountPaise <= 0L) continue
            result.add(
                PassbookCategorySplitWireRecord(
                    categoryKey = key,
                    amountPaise = split.amountPaise,
                    note = split.note.trim(),
                ),
            )
        }
        return result
    }

    fun decodeCashWalletOpeningBalance(rawJson: String?): PassbookCashWalletOpeningBalanceWireRecord? {
        val obj = parseJsonObjectOrNull(rawJson) ?: return null
        val openingBalancePaise = obj.optNonNegativeLongOrNull("openingBalancePaise") ?: return null
        val effectiveDateEpochMillis = obj.optPositiveLongOrNull("effectiveDateEpochMillis") ?: return null
        val updatedAtEpochMillis =
            obj.optPositiveLongOrNull("updatedAtEpochMillis") ?: effectiveDateEpochMillis
        return PassbookCashWalletOpeningBalanceWireRecord(
            openingBalancePaise = openingBalancePaise,
            effectiveDateEpochMillis = effectiveDateEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )
    }

    fun encodeCashWalletOpeningBalance(record: PassbookCashWalletOpeningBalanceWireRecord?): String {
        if (record == null || record.openingBalancePaise < 0L || record.effectiveDateEpochMillis <= 0L) {
            return ""
        }
        val normalizedUpdatedAt =
            record.updatedAtEpochMillis.takeIf { it > 0L } ?: record.effectiveDateEpochMillis
        val obj =
            buildJsonObject {
                put("openingBalancePaise", record.openingBalancePaise)
                put("effectiveDateEpochMillis", record.effectiveDateEpochMillis)
                put("updatedAtEpochMillis", normalizedUpdatedAt)
            }
        return obj.toString()
    }

    fun normalizeCurrencyCode(rawCode: String?): String {
        val normalized = rawCode?.trim()?.uppercase(Locale.ENGLISH).orEmpty()
        if (!ISO_CURRENCY_CODE_REGEX.matches(normalized)) {
            return FinancialTransaction.DEFAULT_CURRENCY_CODE
        }
        return normalized
    }

    fun normalizeOfflineFxCurrencyCode(rawCode: String?): String? {
        val normalized = rawCode?.trim()?.uppercase(Locale.ENGLISH).orEmpty()
        if (!ISO_CURRENCY_CODE_REGEX.matches(normalized)) return null
        if (normalized == FinancialTransaction.DEFAULT_CURRENCY_CODE) return null
        return normalized
    }

    fun normalizeOfflineFxRates(rates: Collection<PassbookOfflineFxRateWireRecord>): List<PassbookOfflineFxRateWireRecord> {
        if (rates.isEmpty()) return emptyList()
        val byCode = LinkedHashMap<String, PassbookOfflineFxRateWireRecord>(rates.size)
        for (rate in rates) {
            val code = normalizeOfflineFxCurrencyCode(rate.currencyCode) ?: continue
            if (rate.rateMicroInrPerUnit <= 0L) continue
            byCode[code] =
                PassbookOfflineFxRateWireRecord(
                    currencyCode = code,
                    rateMicroInrPerUnit = rate.rateMicroInrPerUnit,
                    updatedAtEpochMillis = rate.updatedAtEpochMillis.coerceAtLeast(0L),
                )
        }
        return byCode.values.sortedBy { it.currencyCode }
    }

    fun decodeOfflineFxRates(rawJson: String?): List<PassbookOfflineFxRateWireRecord> {
        val array = parseJsonArrayOrNull(rawJson) ?: return emptyList()
        val parsed = ArrayList<PassbookOfflineFxRateWireRecord>(array.size)
        for (element in array) {
            val obj = element as? JsonObject ?: continue
            val code = normalizeOfflineFxCurrencyCode(obj.optTrimmedString("currencyCode")) ?: continue
            val rateMicro = obj.optPositiveLongOrNull("rateMicroInrPerUnit") ?: continue
            val updatedAt = obj.optNonNegativeLongOrNull("updatedAtEpochMillis") ?: 0L
            parsed.add(
                PassbookOfflineFxRateWireRecord(
                    currencyCode = code,
                    rateMicroInrPerUnit = rateMicro,
                    updatedAtEpochMillis = updatedAt,
                ),
            )
        }
        return normalizeOfflineFxRates(parsed)
    }

    fun encodeOfflineFxRates(rates: Collection<PassbookOfflineFxRateWireRecord>): String {
        val array =
            buildJsonArray {
                normalizeOfflineFxRates(rates).forEach { rate ->
                    add(
                        buildJsonObject {
                            put("currencyCode", rate.currencyCode)
                            put("rateMicroInrPerUnit", rate.rateMicroInrPerUnit)
                            if (rate.updatedAtEpochMillis > 0L) {
                                put("updatedAtEpochMillis", rate.updatedAtEpochMillis)
                            }
                        },
                    )
                }
            }
        return array.toString()
    }

    fun normalizeTagList(tags: List<String>): List<String> {
        if (tags.isEmpty()) return emptyList()
        val seen = HashSet<String>(tags.size)
        val result = ArrayList<String>(tags.size)
        for (raw in tags) {
            val cleaned = raw.trim().removePrefix("#").trim()
            if (cleaned.isNotEmpty() && seen.add(cleaned.lowercase(Locale.ROOT))) {
                result.add(cleaned)
            }
        }
        return result
    }

    fun normalizeTransactionState(rawState: String?): FinancialTransactionState {
        val trimmed = rawState?.trim().orEmpty()
        if (trimmed.isEmpty()) return FinancialTransactionState.POSTED_EXPENSE
        return FinancialTransactionState.entries.firstOrNull {
            it.name.equals(trimmed, ignoreCase = true)
        } ?: FinancialTransactionState.POSTED_EXPENSE
    }

    fun normalizeManualCashDirection(rawDirection: String?): TransactionDirection {
        val trimmed = rawDirection?.trim().orEmpty()
        return when {
            trimmed.equals(TransactionDirection.CREDIT.name, ignoreCase = true) -> TransactionDirection.CREDIT
            trimmed.equals(TransactionDirection.NEUTRAL.name, ignoreCase = true) -> TransactionDirection.NEUTRAL
            else -> TransactionDirection.DEBIT
        }
    }

    fun normalizeAccountKind(rawAccountKind: String?): AccountKind {
        val trimmed = rawAccountKind?.trim().orEmpty()
        if (trimmed.isEmpty()) return AccountKind.WALLET
        return AccountKind.entries.firstOrNull {
            it.name.equals(trimmed, ignoreCase = true)
        } ?: AccountKind.WALLET
    }

    fun normalizeManualAccountId(rawAccountId: String?): String =
        rawAccountId?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MANUAL_CASH_ACCOUNT_ID

    fun normalizeManualInstitution(rawInstitution: String?): String =
        rawInstitution?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_MANUAL_CASH_INSTITUTION

    fun normalizeMaskedLast4(rawLast4: String?): String {
        val trimmed = rawLast4?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_MANUAL_CASH_LAST4
        return runCatching {
            AccountMaskValidator.requireMaskedLast4(trimmed)
        }.recoverCatching {
            AccountMaskValidator.extractSafeLast4(trimmed)
        }.getOrDefault(DEFAULT_MANUAL_CASH_LAST4)
    }

    fun normalizeCounterpartyAccountId(
        rawCounterpartyId: String?,
        sourceAccountId: String,
    ): String? {
        val trimmed = rawCounterpartyId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.takeUnless { it == sourceAccountId }
    }

    private fun parseJsonArrayOrNull(rawJson: String?): JsonArray? {
        val raw = rawJson?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            json.parseToJsonElement(raw) as? JsonArray
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun parseJsonObjectOrNull(rawJson: String?): JsonObject? {
        val raw = rawJson?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun parseManualExpenseObject(obj: JsonObject): PassbookManualCashExpenseWireRecord? {
        val id = obj.optTrimmedString("id")
        val merchant = obj.optTrimmedString("merchantName")
        val amount = obj.optLong("amountPaise", 0L)
        val occurredAt = obj.optLong("occurredAtEpochMillis", 0L)
        val hasRequiredText = id.isNotEmpty() && merchant.isNotEmpty()
        if (!hasRequiredText || amount <= 0L || occurredAt <= 0L) return null
        val category = obj.optTrimmedString("category").takeIf { it.isNotEmpty() }
        val note = obj.optTrimmedString("note")
        val tags = decodeTagArray(obj["tags"])
        val updatedAt = obj.optLong("updatedAtEpochMillis", occurredAt)
        val direction = normalizeManualCashDirection(obj.optTrimmedString("direction"))
        val state =
            if (direction == TransactionDirection.NEUTRAL) {
                FinancialTransactionState.INTERNAL_TRANSFER
            } else {
                normalizeTransactionState(obj.optTrimmedString("state"))
            }
        val normalizedCategory = if (direction == TransactionDirection.NEUTRAL) null else category
        val accountId = normalizeManualAccountId(obj.optTrimmedString("accountId"))
        val institution = normalizeManualInstitution(obj.optTrimmedString("institution"))
        val accountKind = normalizeAccountKind(obj.optTrimmedString("accountKind"))
        val last4 = normalizeMaskedLast4(obj.optTrimmedString("last4"))
        val counterpartyAccountId =
            normalizeCounterpartyAccountId(
                rawCounterpartyId = obj.optTrimmedString("counterpartyAccountId"),
                sourceAccountId = accountId,
            )
        val adjustsManualNetWorthBalance = obj.optBoolean("adjustsManualNetWorthBalance", fallback = false)
        val currencyCode = normalizeCurrencyCode(obj.optTrimmedString("currencyCode"))
        return PassbookManualCashExpenseWireRecord(
            id = id,
            merchantName = merchant,
            amountPaise = amount,
            category = normalizedCategory,
            occurredAtEpochMillis = occurredAt,
            note = note,
            tags = tags,
            updatedAtEpochMillis = updatedAt,
            state = state.name,
            direction = direction.name,
            accountId = accountId,
            institution = institution,
            accountKind = accountKind.name,
            last4 = last4,
            counterpartyAccountId = counterpartyAccountId,
            adjustsManualNetWorthBalance = adjustsManualNetWorthBalance,
            currencyCode = currencyCode,
        )
    }

    private fun parseAnnotationObject(obj: JsonObject): PassbookTransactionAnnotationWireRecord? {
        val txnId = obj.optTrimmedString("transactionId")
        if (txnId.isEmpty()) return null
        val note = obj.optTrimmedString("note")
        val tags = decodeTagArray(obj["tags"])
        val excludedFromSpend = obj.optBoolean("excludedFromSpend", fallback = false)
        val rawPersonalShare = obj.optPositiveLongOrNull("personalSharePaise")
        val personalSharePaise = if (excludedFromSpend) null else rawPersonalShare
        val categorySplits = if (excludedFromSpend) emptyList() else decodeCategorySplitsArray(obj["categorySplits"])
        val billedInrOverridePaise = obj.optPositiveLongOrNull("billedInrOverridePaise")
        val excludeFromSpendOverride = obj.optBooleanOrNull("excludeFromSpendOverride")
        val reconciliationStatus = normalizeReconciliationStatus(obj.optTrimmedString("reconciliationStatus"))
        val reconciledAtEpochMillis =
            PassbookReconciliationJsonCodecSupport.normalizeReconciledAt(
                reconciliationStatus,
                obj.optPositiveLongOrNull("reconciledAtEpochMillis"),
            )
        val hasContent =
            note.isNotEmpty() ||
                tags.isNotEmpty() ||
                excludedFromSpend ||
                personalSharePaise != null ||
                categorySplits.isNotEmpty() ||
                billedInrOverridePaise != null ||
                excludeFromSpendOverride != null ||
                reconciliationStatus != TransactionReconciliationStatus.UNCLEARED
        if (!hasContent) return null
        return PassbookTransactionAnnotationWireRecord(
            transactionId = txnId,
            note = note,
            tags = tags,
            updatedAtEpochMillis = obj.optLong("updatedAtEpochMillis", 0L),
            excludedFromSpend = excludedFromSpend,
            personalSharePaise = personalSharePaise,
            categorySplits = categorySplits,
            billedInrOverridePaise = billedInrOverridePaise,
            excludeFromSpendOverride = excludeFromSpendOverride,
            reconciliationStatus = reconciliationStatus.name,
            reconciledAtEpochMillis = reconciledAtEpochMillis,
        )
    }

    private fun decodeCategorySplitsArray(element: JsonElement?): List<PassbookCategorySplitWireRecord> {
        val array = element as? JsonArray ?: return emptyList()
        if (array.isEmpty()) return emptyList()
        val items = ArrayList<PassbookCategorySplitWireRecord>(array.size)
        for (entry in array) {
            val splitObj = entry as? JsonObject ?: continue
            val categoryKey = splitObj.optTrimmedString("categoryKey")
            val amountPaise = splitObj.optPositiveLongOrNull("amountPaise") ?: continue
            if (categoryKey.isEmpty()) continue
            val note = splitObj.optTrimmedString("note")
            items.add(
                PassbookCategorySplitWireRecord(
                    categoryKey = categoryKey,
                    amountPaise = amountPaise,
                    note = note,
                ),
            )
        }
        return items
    }

    private fun parseRefundLinkObject(obj: JsonObject): PassbookRefundLinkWireRecord? {
        val refundId = obj.optTrimmedString("refundTransactionId")
        val debitId = obj.optTrimmedString("debitTransactionId")
        val appliedPaise = obj.optLong("appliedAmountPaise", 0L)
        val hasValidIds = refundId.isNotEmpty() && debitId.isNotEmpty() && refundId != debitId
        if (!hasValidIds || appliedPaise <= 0L) return null
        return PassbookRefundLinkWireRecord(
            refundTransactionId = refundId,
            debitTransactionId = debitId,
            appliedAmountPaise = appliedPaise,
            updatedAtEpochMillis = obj.optLong("updatedAtEpochMillis", 0L),
        )
    }

    private fun parseMergedDuplicateLinkObject(obj: JsonObject): PassbookMergedDuplicateLinkWireRecord? {
        val keptId = obj.optTrimmedString("keptId")
        val droppedId = obj.optTrimmedString("droppedId")
        if (keptId.isEmpty() || droppedId.isEmpty() || keptId == droppedId) return null
        val mergedAt = obj.optLong("mergedAt", 0L).coerceAtLeast(0L)
        return PassbookMergedDuplicateLinkWireRecord(
            keptTransactionId = keptId,
            droppedTransactionId = droppedId,
            mergedAtEpochMillis = mergedAt,
        )
    }

    private fun decodeTagArray(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        if (array.isEmpty()) return emptyList()
        val items = ArrayList<String>(array.size)
        for (entry in array) {
            val value = entry.asOptString().trim()
            if (value.isNotEmpty()) items.add(value)
        }
        return normalizeTagList(items)
    }
}

private fun JsonObject.optTrimmedString(key: String): String = this[key].asOptString().trim()

private fun JsonElement?.asOptString(): String {
    if (this == null || this is JsonNull) return ""
    return when (this) {
        is JsonPrimitive -> content
        else -> toString()
    }
}

private fun JsonObject.optLong(
    key: String,
    fallback: Long,
): Long {
    val primitive = this[key] as? JsonPrimitive ?: return fallback
    if (primitive is JsonNull) return fallback
    return primitive.longOrNull
        ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
        ?: fallback
}

private fun JsonObject.optPositiveLongOrNull(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val parsed =
        primitive.longOrNull
            ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
            ?: return null
    return parsed.takeIf { it > 0L }
}

private fun JsonObject.optNonNegativeLongOrNull(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val parsed =
        primitive.longOrNull
            ?: primitive.doubleOrNull?.takeIf { it.isFinite() }?.toLong()
            ?: return null
    return parsed.takeIf { it >= 0L }
}

private fun JsonObject.optBoolean(
    key: String,
    fallback: Boolean,
): Boolean {
    val primitive = this[key] as? JsonPrimitive ?: return fallback
    if (primitive is JsonNull) return fallback
    return primitive.booleanOrNull ?: fallback
}

private fun JsonObject.optBooleanOrNull(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    return primitive.booleanOrNull
}
