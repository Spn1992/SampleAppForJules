package com.mysmsapp.privatesms.feature.finance

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.common.CountingOutputStream
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.PdfTextEncoder
import com.mysmsapp.privatesms.core.model.AccountMaskValidator
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class PassbookExportFormat(
    val displayName: String,
    val extension: String,
    val mimeType: String,
    @StringRes val labelResId: Int,
) {
    CSV("CSV", "csv", "text/csv", R.string.passbook_export_format_csv),
    PDF("PDF", "pdf", "application/pdf", R.string.passbook_export_format_pdf),
}

data class CreatePassbookExportDocumentRequest(
    val format: PassbookExportFormat,
    val fileName: String,
)

/**
 * Storage Access Framework contract delegating to [ActivityResultContracts.CreateDocument]
 * with the exact MIME type for the chosen [PassbookExportFormat] (zero new permissions).
 */
class CreatePassbookExportDocumentContract : ActivityResultContract<CreatePassbookExportDocumentRequest, Uri?>() {
    override fun createIntent(
        context: Context,
        input: CreatePassbookExportDocumentRequest,
    ): Intent = ActivityResultContracts.CreateDocument(input.format.mimeType).createIntent(context, input.fileName)

    override fun parseResult(
        resultCode: Int,
        intent: Intent?,
    ): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

private val UNSAFE_FILENAME_CHARS_REGEX = Regex("[^a-z0-9-]+")
private val MULTI_HYPHEN_REGEX = Regex("-+")
private val EXPORT_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
private val EXPORT_TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
private val LEDGER_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

/**
 * Builds a default export filename for Passbook exports.
 *
 * - CSV retains the legacy `privatesms-passbook.csv` default filename.
 * - PDF includes the sanitized report period (for active filtered exports) or export date.
 */
fun buildPassbookExportFileName(
    format: PassbookExportFormat,
    scope: PassbookCsvExportScope = PassbookCsvExportScope.ACTIVE_FILTERED,
    periodLabel: String = "",
    exportedAtEpochMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    if (format == PassbookExportFormat.CSV) {
        return "privatesms-passbook.csv"
    }
    val dateSlug =
        Instant
            .ofEpochMilli(exportedAtEpochMillis.coerceAtLeast(0L))
            .atZone(zoneId)
            .format(EXPORT_DATE_FORMATTER)
    val periodSlug =
        if (scope == PassbookCsvExportScope.ACTIVE_FILTERED) {
            periodLabel
                .trim()
                .lowercase(Locale.US)
                .replace(UNSAFE_FILENAME_CHARS_REGEX, "-")
                .replace(MULTI_HYPHEN_REGEX, "-")
                .trim('-')
                .take(MAX_FILENAME_SLUG_LENGTH)
        } else {
            ""
        }
    val suffix = if (periodSlug.isNotEmpty()) periodSlug else dateSlug
    return "privatesms-passbook-$suffix.pdf"
}

internal fun resolveExportPeriodLabel(snapshot: PassbookUiState): String =
    when (val period = snapshot.periodScope) {
        PassbookPeriodScope.Month -> snapshot.activeFinancialCycleDateRange ?: snapshot.summary.monthLabel
        is PassbookPeriodScope.Quarter -> "Q${period.quarter} ${period.year}"
        is PassbookPeriodScope.Year -> period.year.toString()
        is PassbookPeriodScope.CustomRange -> "${period.startDate} to ${period.endDate}"
    }

internal fun resolveExcludedIncomeSmsIds(snapshot: PassbookUiState): Set<String> {
    val result = HashSet<String>(snapshot.persistedExcludedIncomeSmsIds)
    for (msg in snapshot.messages) {
        if (isRefundOrReversalSmsBody(msg.body)) {
            result += msg.smsId
        }
    }
    return result
}

data class PassbookPdfStatementOptions(
    val periodLabel: String = "",
    val scope: PassbookCsvExportScope = PassbookCsvExportScope.ACTIVE_FILTERED,
    val categoryOverrides: Map<String, PassbookExpenseCategory> = emptyMap(),
    val categoryKeyOverrides: Map<String, PassbookCategoryKey> = emptyMap(),
    val manualCashCategories: Map<String, PassbookExpenseCategory> = emptyMap(),
    val merchantCategoryRules: Map<String, PassbookCategoryKey> = emptyMap(),
    val merchantPatternRules: List<PassbookMerchantPatternRule> = emptyList(),
    val exactMerchantRuleActions: Map<String, PassbookMerchantRuleActions> = emptyMap(),
    val customCategories: List<PassbookCustomCategory> = emptyList(),
    val refundLinks: List<RefundLink> = emptyList(),
    val annotations: Map<String, TransactionAnnotation> = emptyMap(),
    val excludedIncomeSmsIds: Set<String> = emptySet(),
    val exportedAtEpochMillis: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault(),
)

private enum class PdfLineStyle {
    TITLE,
    SECTION,
    BOLD,
    BODY,
}

private data class PdfStyledLine(
    val text: String,
    val style: PdfLineStyle = PdfLineStyle.BODY,
)

private data class CurrencyKpiTotals(
    val currencyCode: String,
    val totalSpendMinor: Long,
    val totalIncomeMinor: Long,
    val spendCount: Int,
    val incomeCount: Int,
    val transactionCount: Int,
) {
    val netFlowMinor: Long
        get() = totalIncomeMinor - totalSpendMinor
}

private data class CategoryBreakdownRow(
    val currencyCode: String,
    val label: String,
    val amountMinor: Long,
    val sharePercent: Int,
    val transactionCount: Int,
)

private data class PdfLedgerRow(
    val dateLabel: String,
    val merchant: String,
    val category: String,
    val maskedAccount: String,
    val amountLabel: String,
    val note: String,
)

private data class PreparedStatementData(
    val settledTransactions: List<FinancialTransaction>,
    val currencyTotals: List<CurrencyKpiTotals>,
    val categoryRows: List<CategoryBreakdownRow>,
    val ledgerRows: List<PdfLedgerRow>,
)

/**
 * Pure-Kotlin 100% offline single-pass PDF 1.4 statement exporter for Finance Passbook.
 *
 * Renders four structured sections:
 * 1. Statement header (report period, scope, export timestamp, privacy notice)
 * 2. Summary KPIs (total spend, total income, net flow, transaction count; multi-currency aware)
 * 3. Category spend breakdown (with split allocations, overrides, merchant rules, refunds)
 * 4. Paginated transaction ledger (date, merchant, category, masked account, net amount)
 *
 * Security guardrail: enforces [AccountMaskValidator.redactAccountRuns] on all merchant,
 * institution, category, and note fields; emits masked last4 digits only; excludes non-settled
 * mandate/OTP rows.
 */
object PassbookPdfStatementExporter {
    fun writeStatementToStream(
        transactions: List<FinancialTransaction>,
        outputStream: OutputStream,
        options: PassbookPdfStatementOptions = PassbookPdfStatementOptions(),
    ): Int {
        val prepared = StatementDataBuilder.prepare(transactions, options)
        val writer = StreamingStatementPdfWriter(BufferedOutputStream(outputStream))
        writer.writeHeaderAndFonts()

        val paginator = StatementPagePaginator(writer)
        StatementSectionRenderer.renderHeader(paginator, options)
        StatementSectionRenderer.renderSummaryKpis(paginator, prepared)
        StatementSectionRenderer.renderCategoryBreakdown(paginator, prepared)
        StatementSectionRenderer.renderTransactionLedger(paginator, prepared)
        paginator.flushFinalPage()

        writer.finishAndFlush()
        return prepared.settledTransactions.size
    }
}

private object StatementDataBuilder {
    @Suppress("LongMethod")
    fun prepare(
        transactions: List<FinancialTransaction>,
        options: PassbookPdfStatementOptions,
    ): PreparedStatementData {
        val settled = transactions.filter { isExportableSettledState(it.state) }
        val refundTotalsByDebitId = PassbookRefundMatchRanker.linkedRefundTotalsByDebitId(options.refundLinks)
        val linkedRefundCreditIds = options.refundLinks.mapTo(HashSet()) { it.refundTransactionId }
        val customCategoriesById = options.customCategories.associateBy { it.id }
        val compiledRuleIndex =
            CompiledMerchantRuleIndex.compile(
                exactRules = options.merchantCategoryRules,
                patternRules = options.merchantPatternRules,
                exactRuleActions = options.exactMerchantRuleActions,
            )

        val currencyAccumulators = LinkedHashMap<String, MutableCurrencyAccumulator>()
        val categoryAccumulators = LinkedHashMap<Pair<String, PassbookCategoryKey>, MutableCategoryAccumulator>()
        val ledgerRows = ArrayList<PdfLedgerRow>(settled.size)

        for (txn in settled) {
            val currency = InrCurrencyFormatter.normalizeCurrencyCode(txn.currencyCode)
            val acc = currencyAccumulators.getOrPut(currency) { MutableCurrencyAccumulator(currency) }
            acc.transactionCount += 1

            val annotation = options.annotations[txn.id]
            val overlay = resolveEffectiveTransactionOverlay(txn, annotation, compiledRuleIndex)
            val rawDebitRefund = refundTotalsByDebitId[txn.id] ?: 0L
            val resolvedCategory = resolveFallbackCategory(txn, options, customCategoriesById, compiledRuleIndex)

            val isIncome = countsTowardPassbookIncome(txn, options.excludedIncomeSmsIds, linkedRefundCreditIds)
            val effectiveSpend =
                effectiveSpendPaise(
                    transaction = txn,
                    annotation = annotation,
                    linkedRefundPaise = rawDebitRefund,
                    ruleExcludedFromSpend = overlay.isExcludedByRule,
                )

            if (isIncome) {
                acc.totalIncomeMinor += txn.amountPaise
                acc.incomeCount += 1
            } else if (effectiveSpend > 0L) {
                acc.totalSpendMinor += effectiveSpend
                acc.spendCount += 1
                accumulateCategoryAllocations(
                    txn = txn,
                    currency = currency,
                    annotation = annotation,
                    fallbackCategory = resolvedCategory,
                    customCategoriesById = customCategoriesById,
                    rawDebitRefund = rawDebitRefund,
                    categoryAccumulators = categoryAccumulators,
                    ruleExcludedFromSpend = overlay.isExcludedByRule,
                )
            }

            ledgerRows +=
                buildLedgerRow(
                    txn = txn,
                    currency = currency,
                    annotation = annotation,
                    overlay = overlay,
                    fallbackCategory = resolvedCategory,
                    customCategoriesById = customCategoriesById,
                    rawDebitRefund = rawDebitRefund,
                    isIncome = isIncome,
                    effectiveSpend = effectiveSpend,
                    zoneId = options.zoneId,
                )
        }

        val sortedCurrencyTotals = buildSortedCurrencyTotals(currencyAccumulators)
        val spendByCurrency = sortedCurrencyTotals.associate { it.currencyCode to it.totalSpendMinor }
        val categoryRows = buildSortedCategoryRows(categoryAccumulators, spendByCurrency)
        return PreparedStatementData(
            settledTransactions = settled,
            currencyTotals = sortedCurrencyTotals,
            categoryRows = categoryRows,
            ledgerRows = ledgerRows,
        )
    }

    private fun isExportableSettledState(state: FinancialTransactionState): Boolean =
        state != FinancialTransactionState.UPCOMING_MANDATE &&
            state != FinancialTransactionState.MANDATE_REGISTRATION

    private fun resolveFallbackCategory(
        txn: FinancialTransaction,
        options: PassbookPdfStatementOptions,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        compiledRuleIndex: CompiledMerchantRuleIndex,
    ): PassbookResolvedCategory {
        val effectiveOverrideKey =
            options.categoryKeyOverrides[txn.id]
                ?: options.categoryOverrides[txn.id]?.let(PassbookCategoryKey::of)
                ?: options.manualCashCategories[txn.id]?.let(PassbookCategoryKey::of)
        val resolvedKey =
            PassbookExpenseCategorizer.categorizeKey(
                txn = txn,
                categoryOverrideKey = effectiveOverrideKey,
                compiledRuleIndex = compiledRuleIndex,
                validCustomCategoryIds = customCategoriesById.keys,
            )
        return resolvePassbookCategory(resolvedKey, customCategoriesById)
    }

    @Suppress("LongParameterList")
    private fun accumulateCategoryAllocations(
        txn: FinancialTransaction,
        currency: String,
        annotation: TransactionAnnotation?,
        fallbackCategory: PassbookResolvedCategory,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        rawDebitRefund: Long,
        categoryAccumulators: LinkedHashMap<Pair<String, PassbookCategoryKey>, MutableCategoryAccumulator>,
        ruleExcludedFromSpend: Boolean = false,
    ) {
        val allocations =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = annotation,
                fallbackCategory = fallbackCategory,
                customCategoriesById = customCategoriesById,
                linkedRefundPaise = rawDebitRefund,
                ruleExcludedFromSpend = ruleExcludedFromSpend,
            )
        for (allocation in allocations) {
            val mapKey = currency to allocation.categoryKey
            val catAcc =
                categoryAccumulators.getOrPut(mapKey) {
                    MutableCategoryAccumulator(
                        currencyCode = currency,
                        label = AccountMaskValidator.redactAccountRuns(allocation.resolvedCategory.label),
                    )
                }
            catAcc.amountMinor += allocation.amountPaise
            catAcc.transactionIds += txn.id
        }
    }

    @Suppress("LongParameterList")
    private fun buildLedgerRow(
        txn: FinancialTransaction,
        currency: String,
        annotation: TransactionAnnotation?,
        overlay: EffectiveTransactionOverlay,
        fallbackCategory: PassbookResolvedCategory,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        rawDebitRefund: Long,
        isIncome: Boolean,
        effectiveSpend: Long,
        zoneId: ZoneId,
    ): PdfLedgerRow {
        val dateLabel =
            Instant
                .ofEpochMilli(txn.occurredAtEpochMillis.coerceAtLeast(0L))
                .atZone(zoneId)
                .format(LEDGER_DATE_FORMATTER)
        val baseMerchant = AccountMaskValidator.redactAccountRuns(overlay.displayMerchantName).ifBlank { "Unknown" }
        val merchant = if (isImportedCsvTransaction(txn)) "$baseMerchant [Imported]" else baseMerchant
        val categoryLabel =
            formatCategoryForLedger(
                txn = txn,
                annotation = annotation,
                fallbackCategory = fallbackCategory,
                customCategoriesById = customCategoriesById,
                rawDebitRefund = rawDebitRefund,
                ruleExcludedFromSpend = overlay.isExcludedByRule,
            )
        val institution = AccountMaskValidator.redactAccountRuns(txn.institution).trim()
        val last4 = AccountMaskValidator.requireMaskedLast4(txn.last4)
        val maskedAccount =
            if (institution.isNotEmpty()) {
                "${truncateText(institution, MAX_INSTITUTION_CHARS)} ****$last4"
            } else {
                "****$last4"
            }
        val amountLabel = formatLedgerAmount(txn, currency, isIncome, effectiveSpend)
        val redactedNote = AccountMaskValidator.redactAccountRuns(annotation?.note.orEmpty()).trim()
        return PdfLedgerRow(
            dateLabel = dateLabel,
            merchant = merchant,
            category = categoryLabel,
            maskedAccount = maskedAccount,
            amountLabel = amountLabel,
            note = redactedNote,
        )
    }

    @Suppress("LongParameterList")
    private fun formatCategoryForLedger(
        txn: FinancialTransaction,
        annotation: TransactionAnnotation?,
        fallbackCategory: PassbookResolvedCategory,
        customCategoriesById: Map<String, PassbookCustomCategory>,
        rawDebitRefund: Long,
        ruleExcludedFromSpend: Boolean = false,
    ): String {
        val rawSplits = annotation?.categorySplits.orEmpty().filter { it.amountPaise > 0L }
        if (rawSplits.isEmpty()) {
            return AccountMaskValidator.redactAccountRuns(fallbackCategory.label)
        }
        val allocations =
            resolveCategoryAllocationsPaise(
                transaction = txn,
                annotation = annotation,
                fallbackCategory = fallbackCategory,
                customCategoriesById = customCategoriesById,
                linkedRefundPaise = rawDebitRefund,
                ruleExcludedFromSpend = ruleExcludedFromSpend,
            )
        if (allocations.isEmpty()) {
            return AccountMaskValidator.redactAccountRuns(fallbackCategory.label)
        }
        if (allocations.size == 1) {
            return AccountMaskValidator.redactAccountRuns(allocations.first().resolvedCategory.label)
        }
        return allocations.joinToString("/") { AccountMaskValidator.redactAccountRuns(it.resolvedCategory.label) }
    }

    private fun formatLedgerAmount(
        txn: FinancialTransaction,
        currency: String,
        isIncome: Boolean,
        effectiveSpend: Long,
    ): String =
        when {
            isIncome -> "+${PdfAmountFormatter.format(txn.amountPaise, currency)}"
            txn.state == FinancialTransactionState.INTERNAL_TRANSFER ->
                "${PdfAmountFormatter.format(txn.amountPaise, currency)} (Xfer)"
            txn.countsTowardMonthlySpend ->
                "-${PdfAmountFormatter.format(effectiveSpend, currency)}"
            else -> PdfAmountFormatter.format(txn.amountPaise, currency)
        }

    private fun buildSortedCurrencyTotals(accumulators: Map<String, MutableCurrencyAccumulator>): List<CurrencyKpiTotals> =
        accumulators.values
            .map { acc ->
                CurrencyKpiTotals(
                    currencyCode = acc.currencyCode,
                    totalSpendMinor = acc.totalSpendMinor,
                    totalIncomeMinor = acc.totalIncomeMinor,
                    spendCount = acc.spendCount,
                    incomeCount = acc.incomeCount,
                    transactionCount = acc.transactionCount,
                )
            }.sortedWith(
                compareBy<CurrencyKpiTotals> { if (it.currencyCode == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) 0 else 1 }
                    .thenByDescending { it.totalSpendMinor + it.totalIncomeMinor }
                    .thenBy { it.currencyCode },
            )

    private fun buildSortedCategoryRows(
        accumulators: Map<Pair<String, PassbookCategoryKey>, MutableCategoryAccumulator>,
        spendByCurrency: Map<String, Long>,
    ): List<CategoryBreakdownRow> =
        accumulators.values
            .filter { it.amountMinor > 0L }
            .map { acc ->
                val currencyTotalSpend = spendByCurrency[acc.currencyCode] ?: 0L
                val sharePercent =
                    if (currencyTotalSpend > 0L) {
                        ((acc.amountMinor.toDouble() / currencyTotalSpend.toDouble()) * PERCENT_SCALE)
                            .roundToInt()
                            .coerceIn(0, PERCENT_MAX)
                    } else {
                        0
                    }
                CategoryBreakdownRow(
                    currencyCode = acc.currencyCode,
                    label = acc.label,
                    amountMinor = acc.amountMinor,
                    sharePercent = sharePercent,
                    transactionCount = acc.transactionIds.size,
                )
            }.sortedWith(
                compareBy<CategoryBreakdownRow> { if (it.currencyCode == InrCurrencyFormatter.DEFAULT_CURRENCY_CODE) 0 else 1 }
                    .thenBy { it.currencyCode }
                    .thenByDescending { it.amountMinor }
                    .thenBy { it.label },
            )

    private class MutableCurrencyAccumulator(
        val currencyCode: String,
    ) {
        var totalSpendMinor: Long = 0L
        var totalIncomeMinor: Long = 0L
        var spendCount: Int = 0
        var incomeCount: Int = 0
        var transactionCount: Int = 0
    }

    private class MutableCategoryAccumulator(
        val currencyCode: String,
        val label: String,
    ) {
        var amountMinor: Long = 0L
        val transactionIds: LinkedHashSet<String> = LinkedHashSet()
    }
}

private object StatementSectionRenderer {
    fun renderHeader(
        paginator: StatementPagePaginator,
        options: PassbookPdfStatementOptions,
    ) {
        val periodText =
            if (options.scope == PassbookCsvExportScope.FULL_SETTLED) {
                options.scope.label
            } else {
                val trimmedPeriod = options.periodLabel.trim()
                if (trimmedPeriod.isNotEmpty()) {
                    "$trimmedPeriod (${options.scope.label})"
                } else {
                    options.scope.label
                }
            }
        val exportedAt =
            Instant
                .ofEpochMilli(options.exportedAtEpochMillis.coerceAtLeast(0L))
                .atZone(options.zoneId)
                .format(EXPORT_TIMESTAMP_FORMATTER)

        paginator.appendLine("PASSBOOK FINANCIAL STATEMENT", PdfLineStyle.TITLE)
        paginator.appendWrapped("Period: $periodText", PdfLineStyle.BODY)
        paginator.appendWrapped("Exported: $exportedAt (${options.zoneId.id})", PdfLineStyle.BODY)
        paginator.appendLine("Privacy: Masked last-4 account digits only. Unencrypted offline export.", PdfLineStyle.BODY)
        paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)
    }

    fun renderSummaryKpis(
        paginator: StatementPagePaginator,
        data: PreparedStatementData,
    ) {
        paginator.appendLine("SUMMARY KPIs", PdfLineStyle.SECTION)
        if (data.currencyTotals.isEmpty()) {
            paginator.appendLine("Total Spend: INR 0.00 | Total Income: INR 0.00 | Net Flow: INR 0.00", PdfLineStyle.BODY)
            paginator.appendLine("Transactions: 0", PdfLineStyle.BODY)
            paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)
            return
        }

        val primary = data.currencyTotals.first()
        val spendText = PdfAmountFormatter.format(primary.totalSpendMinor, primary.currencyCode)
        val incomeText = PdfAmountFormatter.format(primary.totalIncomeMinor, primary.currencyCode)
        val netFlowText = PdfAmountFormatter.formatSigned(primary.netFlowMinor, primary.currencyCode)

        paginator.appendWrapped(
            "Total Spend: $spendText | Total Income: $incomeText | Net Flow: $netFlowText",
            PdfLineStyle.BOLD,
        )
        paginator.appendWrapped(
            "Transaction Count: ${data.settledTransactions.size} " +
                "(Expenses: ${primary.spendCount}, Income: ${primary.incomeCount})",
            PdfLineStyle.BODY,
        )

        if (data.currencyTotals.size > 1) {
            paginator.appendLine("Additional Currencies:", PdfLineStyle.BOLD)
            for (foreign in data.currencyTotals.drop(1)) {
                val fSpend = PdfAmountFormatter.format(foreign.totalSpendMinor, foreign.currencyCode)
                val fIncome = PdfAmountFormatter.format(foreign.totalIncomeMinor, foreign.currencyCode)
                val fNet = PdfAmountFormatter.formatSigned(foreign.netFlowMinor, foreign.currencyCode)
                paginator.appendWrapped(
                    "  ${foreign.currencyCode}: Spend $fSpend | Income $fIncome | " +
                        "Net $fNet (${foreign.transactionCount} txns)",
                    PdfLineStyle.BODY,
                )
            }
        }
        paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)
    }

    fun renderCategoryBreakdown(
        paginator: StatementPagePaginator,
        data: PreparedStatementData,
    ) {
        paginator.appendLine("CATEGORY SPEND BREAKDOWN", PdfLineStyle.SECTION)
        if (data.categoryRows.isEmpty()) {
            paginator.appendLine("No settled spend transactions in this export.", PdfLineStyle.BODY)
            paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)
            return
        }
        val showCurrencyPrefix = data.currencyTotals.size > 1
        for (row in data.categoryRows) {
            val labelPrefix = if (showCurrencyPrefix) "[${row.currencyCode}] ${row.label}" else row.label
            val amount = PdfAmountFormatter.format(row.amountMinor, row.currencyCode)
            val txnSuffix = if (row.transactionCount == 1) "1 txn" else "${row.transactionCount} txns"
            val line =
                "${truncateText(labelPrefix, MAX_CATEGORY_LABEL_CHARS)} - " +
                    "$amount (${row.sharePercent}%, $txnSuffix)"
            paginator.appendWrapped(line, PdfLineStyle.BODY)
        }
        paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)
    }

    fun renderTransactionLedger(
        paginator: StatementPagePaginator,
        data: PreparedStatementData,
    ) {
        paginator.setContinuationHeader(
            listOf(
                PdfStyledLine("TRANSACTION LEDGER (CONTINUED)", PdfLineStyle.SECTION),
                PdfStyledLine(LEDGER_COLUMNS_HEADER, PdfLineStyle.BOLD),
                PdfStyledLine(RULE_LINE, PdfLineStyle.BODY),
            ),
        )
        paginator.appendLine("TRANSACTION LEDGER (${data.ledgerRows.size})", PdfLineStyle.SECTION)
        if (data.ledgerRows.isEmpty()) {
            paginator.appendLine("No transactions to display for the selected scope.", PdfLineStyle.BODY)
            paginator.setContinuationHeader(emptyList())
            return
        }
        paginator.appendLine(LEDGER_COLUMNS_HEADER, PdfLineStyle.BOLD)
        paginator.appendLine(RULE_LINE, PdfLineStyle.BODY)

        for (row in data.ledgerRows) {
            val summaryLine =
                "${row.dateLabel} | ${truncateText(row.merchant, MAX_MERCHANT_CHARS)} | " +
                    "${truncateText(row.category, MAX_LEDGER_CAT_CHARS)} | " +
                    "${row.maskedAccount} | ${row.amountLabel}"
            paginator.appendWrapped(summaryLine, PdfLineStyle.BODY)
            if (row.note.isNotEmpty()) {
                paginator.appendWrapped("  Note: ${row.note}", PdfLineStyle.BODY)
            }
        }
        paginator.setContinuationHeader(emptyList())
    }
}

private class StatementPagePaginator(
    private val writer: StreamingStatementPdfWriter,
) {
    private val pageBuffer = ArrayList<PdfStyledLine>(PDF_LINES_PER_PAGE)
    private var continuationHeader: List<PdfStyledLine> = emptyList()

    fun setContinuationHeader(lines: List<PdfStyledLine>) {
        continuationHeader = lines
    }

    fun appendLine(
        text: String,
        style: PdfLineStyle,
    ) {
        if (pageBuffer.size >= PDF_LINES_PER_PAGE) {
            emitCurrentPage(isContinuationNext = true)
        }
        pageBuffer += PdfStyledLine(text, style)
    }

    fun appendWrapped(
        text: String,
        style: PdfLineStyle,
    ) {
        for (wrapped in PdfTextEncoder.wrapLines(text, maxCharsPerLine = PDF_MAX_CHARS_PER_LINE)) {
            appendLine(wrapped, style)
        }
    }

    fun flushFinalPage() {
        if (pageBuffer.isNotEmpty() || writer.pageCount == 0) {
            emitCurrentPage(isContinuationNext = false)
        }
    }

    private fun emitCurrentPage(isContinuationNext: Boolean) {
        val pageNumber = writer.pageCount + 1
        val pageLines = ArrayList<PdfStyledLine>(pageBuffer.size + 1)
        pageLines.addAll(pageBuffer)
        pageLines += PdfStyledLine("Page $pageNumber", PdfLineStyle.BODY)
        writer.writePage(pageLines)
        pageBuffer.clear()
        if (isContinuationNext && continuationHeader.isNotEmpty()) {
            pageBuffer.addAll(continuationHeader)
        }
    }
}

private object PdfAmountFormatter {
    fun format(
        amountMinorUnits: Long,
        currencyCode: String,
    ): String {
        val code = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
        val negative = amountMinorUnits < 0L
        val absMinor = abs(amountMinorUnits)
        val decimal = InrCurrencyFormatter.formatDecimalForCsv(absMinor, code)
        val sign = if (negative && absMinor > 0L) "-" else ""
        return "$sign$code $decimal"
    }

    fun formatSigned(
        amountMinorUnits: Long,
        currencyCode: String,
    ): String {
        val formatted = format(abs(amountMinorUnits), currencyCode)
        return when {
            amountMinorUnits > 0L -> "+$formatted"
            amountMinorUnits < 0L -> "-$formatted"
            else -> formatted
        }
    }
}

private fun truncateText(
    value: String,
    maxLength: Int,
): String {
    if (value.length <= maxLength) return value
    return value.take((maxLength - ELLIPSIS_LENGTH).coerceAtLeast(1)) + "..."
}

/**
 * Single-pass PDF 1.4 writer streaming Page/Content objects directly to a byte-counting
 * [BufferedOutputStream] with built-in Helvetica (`/F1`) and Helvetica-Bold (`/F2`) Type1 fonts.
 */
private class StreamingStatementPdfWriter(
    bufferedOutput: BufferedOutputStream,
) {
    private val countingOut = CountingOutputStream(bufferedOutput, closeDelegate = false)
    private val pageObjIds = ArrayList<Int>()
    private val pageAndContentOffsets = ArrayList<Long>()
    private var regularFontObjOffset: Long = 0L
    private var boldFontObjOffset: Long = 0L
    private var pagesObjOffset: Long = 0L
    private var catalogObjOffset: Long = 0L

    val pageCount: Int
        get() = pageObjIds.size

    fun writeHeaderAndFonts() {
        writeAscii("%PDF-1.4\n")
        // Object 1: Catalog (emitted at end), Object 2: Pages (emitted at end),
        // Object 3: Helvetica Regular (/F1), Object 4: Helvetica Bold (/F2)
        regularFontObjOffset = countingOut.bytesWritten
        writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")
        boldFontObjOffset = countingOut.bytesWritten
        writeAscii("4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n")
    }

    fun writePage(pageLines: List<PdfStyledLine>) {
        val pageObjId = FIRST_PAGE_OBJ_ID + pageObjIds.size * 2
        val contentObjId = pageObjId + 1
        pageObjIds += pageObjId

        val contentBytes = buildPageContentStream(pageLines).toByteArray(Charsets.ISO_8859_1)

        pageAndContentOffsets += countingOut.bytesWritten
        writeAscii(
            "$pageObjId 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents $contentObjId 0 R >>\nendobj\n",
        )

        pageAndContentOffsets += countingOut.bytesWritten
        writeAscii("$contentObjId 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n")
        countingOut.write(contentBytes)
        writeAscii("\nendstream\nendobj\n")
    }

    fun finishAndFlush() {
        pagesObjOffset = countingOut.bytesWritten
        val kids = pageObjIds.joinToString(" ") { "$it 0 R" }
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pageObjIds.size} >>\nendobj\n")

        catalogObjOffset = countingOut.bytesWritten
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        val totalObjects = FIXED_OBJECT_COUNT + pageAndContentOffsets.size
        val xrefOffset = countingOut.bytesWritten
        writeAscii("xref\n0 ${totalObjects + 1}\n")
        writeAscii("0000000000 65535 f \n")
        writeXrefEntry(catalogObjOffset)
        writeXrefEntry(pagesObjOffset)
        writeXrefEntry(regularFontObjOffset)
        writeXrefEntry(boldFontObjOffset)
        for (offset in pageAndContentOffsets) {
            writeXrefEntry(offset)
        }
        writeAscii("trailer\n<< /Size ${totalObjects + 1} /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
        countingOut.flush()
    }

    private fun buildPageContentStream(pageLines: List<PdfStyledLine>): String =
        buildString {
            append("BT\n/F1 9 Tf\n13 TL\n42 752 Td\n")
            var currentFontCmd = "/F1 9 Tf"
            pageLines.forEachIndexed { index, line ->
                if (index > 0) append("T*\n")
                val desiredFontCmd =
                    when (line.style) {
                        PdfLineStyle.TITLE -> "/F2 13 Tf"
                        PdfLineStyle.SECTION -> "/F2 10 Tf"
                        PdfLineStyle.BOLD -> "/F2 9 Tf"
                        PdfLineStyle.BODY -> "/F1 9 Tf"
                    }
                if (desiredFontCmd != currentFontCmd) {
                    append(desiredFontCmd).append('\n')
                    currentFontCmd = desiredFontCmd
                }
                append('(')
                append(PdfTextEncoder.encodeWinAnsiPdfLiteral(line.text))
                append(") Tj\n")
            }
            append("ET")
        }

    private fun writeXrefEntry(offset: Long) {
        writeAscii(String.format(Locale.US, "%010d 00000 n \n", offset))
    }

    private fun writeAscii(text: String) {
        countingOut.write(text.toByteArray(Charsets.US_ASCII))
    }
}

private const val FIXED_OBJECT_COUNT = 4
private const val FIRST_PAGE_OBJ_ID = 5
private const val PDF_LINES_PER_PAGE = 52
private const val PDF_MAX_CHARS_PER_LINE = 96
private const val MAX_FILENAME_SLUG_LENGTH = 36
private const val MAX_CATEGORY_LABEL_CHARS = 36
private const val MAX_MERCHANT_CHARS = 24
private const val MAX_LEDGER_CAT_CHARS = 18
private const val MAX_INSTITUTION_CHARS = 12
private const val ELLIPSIS_LENGTH = 3
private const val PERCENT_SCALE = 100.0
private const val PERCENT_MAX = 100
private const val RULE_LINE = "----------------------------------------------------------------------------------------"
private const val LEDGER_COLUMNS_HEADER = "Date | Merchant | Category | Account | Net Amount"
