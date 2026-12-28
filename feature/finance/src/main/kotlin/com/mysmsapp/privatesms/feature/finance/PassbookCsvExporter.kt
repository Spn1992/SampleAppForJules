package com.mysmsapp.privatesms.feature.finance

import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CsvSanitizer
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import java.io.OutputStream
import java.time.Instant

enum class PassbookCsvExportScope(
    val label: String,
    @StringRes val labelResId: Int,
) {
    ACTIVE_FILTERED("Active filtered view", R.string.passbook_csv_scope_active_filtered),
    FULL_SETTLED("All settled transactions", R.string.passbook_csv_scope_full_settled),
}

/**
 * RFC 4180 CSV exporter for finance passbook transactions.
 *
 * Security guardrail: strictly emits masked `last4` digits only (`····1234`) and redacts any
 * accidental 6–19 digit account/card runs in merchant or institution text.
 */
object PassbookCsvExporter {
    const val CSV_HEADER =
        "occurred_at_utc,merchant,category,direction,currency,amount,linked_refund,net_spend,institution,account_kind,account_last4,payment_rail,state,rrn,tags,note"

    @Suppress("LongParameterList")
    fun writeTransactionsToStream(
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
        categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
        manualCashCategories: Map<String, PassbookExpenseCategory> = emptyMap(),
        merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        refundLinks: List<RefundLink> = emptyList(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    ): Int {
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(refundLinks)
        val refundLinkByCreditId = refundLinks.associateBy { it.refundTransactionId }
        val customCategoriesById = customCategories.associateBy { it.id }
        val compiledRuleIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = merchantCategoryRules,
                patternRules = merchantPatternRules,
            )
        outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(CSV_HEADER)
            writer.write("\r\n")
            transactions.forEach { txn ->
                writer.write(
                    formatTransactionRow(
                        txn = txn,
                        categoryOverrides = categoryOverrides,
                        categoryKeyOverrides = categoryKeyOverrides,
                        manualCashCategories = manualCashCategories,
                        merchantCategoryRules = merchantCategoryRules,
                        customCategories = customCategories,
                        customCategoriesById = customCategoriesById,
                        refundTotalsByDebitId = refundTotalsByDebitId,
                        refundLinkByCreditId = refundLinkByCreditId,
                        annotations = annotations,
                        merchantPatternRules = merchantPatternRules,
                        compiledRuleIndex = compiledRuleIndex,
                    ),
                )
                writer.write("\r\n")
            }
            writer.flush()
        }
        return transactions.size
    }

    @Suppress("LongParameterList")
    internal fun formatTransactionRow(
        txn: FinancialTransaction,
        categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
        categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
        manualCashCategories: Map<String, PassbookExpenseCategory> = emptyMap(),
        merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
        customCategories: List<PassbookCustomCategory> = emptyList(),
        customCategoriesById: Map<String, PassbookCustomCategory> = customCategories.associateBy { it.id },
        refundTotalsByDebitId: Map<String, Long> = emptyMap(),
        refundLinkByCreditId: Map<String, RefundLink> = emptyMap(),
        annotations: Map<String, TransactionAnnotation> = emptyMap(),
        merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
        compiledRuleIndex: CompiledMerchantRuleIndex? = null,
    ): String {
        val occurredAtUtc = Instant.ofEpochMilli(txn.occurredAtEpochMillis).toString()
        val merchant = AccountMaskValidator.redactAccountRuns(txn.merchantDisplayName)
        val effectiveOverrideKey =
            categoryKeyOverrides[txn.id]
                ?: categoryOverrides[txn.id]?.let(PassbookCategoryKey::of)
                ?: manualCashCategories[txn.id]?.let(PassbookCategoryKey::of)
        val resolvedKey =
            if (compiledRuleIndex != null) {
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = effectiveOverrideKey,
                    compiledRuleIndex = compiledRuleIndex,
                    validCustomCategoryIds = customCategoriesById.keys,
                )
            } else {
                PassbookExpenseCategorizer.categorizeKey(
                    txn = txn,
                    categoryOverrideKey = effectiveOverrideKey,
                    merchantRules = merchantCategoryRules,
                    validCustomCategoryIds = customCategoriesById.keys,
                    merchantPatternRules = merchantPatternRules,
                )
            }
        val fallbackResolved = resolvePassbookCategory(resolvedKey, customCategoriesById)
        val currency = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode)
        val rawDebitRefundPaise = refundTotalsByDebitId[txn.id] ?: 0L
        val linkedRefundPaise =
            if (txn.countsTowardMonthlySpend) {
                rawDebitRefundPaise.coerceIn(0L, txn.amountPaise.coerceAtLeast(0L))
            } else {
                refundLinkByCreditId[txn.id]?.appliedAmountPaise ?: 0L
            }
        val annotation = annotations[txn.id]
        val netSpendPaise = effectiveSpendPaise(txn, annotation, rawDebitRefundPaise)
        val category =
            formatCategoryForCsv(txn, annotation, fallbackResolved, customCategoriesById, rawDebitRefundPaise, currency)
        return CsvSanitizer.escapeCsvRow(
            occurredAtUtc,
            merchant,
            category,
            txn.direction.name,
            currency,
            InrCurrencyFormatter.formatDecimalForCsv(txn.amountPaise, currency),
            InrCurrencyFormatter.formatDecimalForCsv(linkedRefundPaise, currency),
            InrCurrencyFormatter.formatDecimalForCsv(netSpendPaise, currency),
            AccountMaskValidator.redactAccountRuns(txn.institution),
            txn.accountKind.name,
            "····${AccountMaskValidator.requireMaskedLast4(txn.last4)}",
            txn.paymentRail.name,
            txn.state.name,
            txn.rrn.orEmpty(),
            formatTagsForCsv(txn, annotation),
            AccountMaskValidator.redactAccountRuns(annotation?.note.orEmpty()),
        )
    }

    @Suppress("LongParameterList")
    private fun formatCategoryForCsv(
        txn: FinancialTransaction,
        annotation: TransactionAnnotation?,
        fallbackResolved: PassbookResolvedCategory,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        rawDebitRefundPaise: Long,
        currency: String,
    ): String {
        val rawSplits = annotation?.categorySplits.orEmpty().filter { it.amountPaise > 0L }
        if (rawSplits.isEmpty()) {
            return fallbackResolved.label
        }
        val allocations =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = annotation,
                fallbackCategory = fallbackResolved,
                customCategoriesById = customCategoriesById,
                linkedRefundPaise = rawDebitRefundPaise,
            )
        if (allocations.isEmpty()) {
            return fallbackResolved.label
        }
        if (allocations.size == 1) {
            return AccountMaskValidator.redactAccountRuns(allocations.first().resolvedCategory.label)
        }
        return allocations.joinToString(" | ") { allocation ->
            val label = AccountMaskValidator.redactAccountRuns(allocation.resolvedCategory.label)
            val allocatedDecimal = InrCurrencyFormatter.formatDecimalForCsv(allocation.amountPaise, currency)
            "$label ($allocatedDecimal)"
        }
    }

    private fun formatTagsForCsv(
        txn: FinancialTransaction,
        annotation: TransactionAnnotation?,
    ): String {
        val baseTags =
            annotation
                ?.tags
                .orEmpty()
                .map { AccountMaskValidator.redactAccountRuns(it.trim()) }
                .filter { it.isNotEmpty() }
        val tags =
            if (isImportedCsvTransaction(txn) && baseTags.none { it.equals("imported", ignoreCase = true) }) {
                baseTags + "imported"
            } else {
                baseTags
            }
        return tags.joinToString("|")
    }
}
