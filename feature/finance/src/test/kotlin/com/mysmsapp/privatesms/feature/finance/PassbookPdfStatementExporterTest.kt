package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.ZoneOffset

class PassbookPdfStatementExporterTest {
    @Test
    fun `pdf export writes valid PDF 1_4 structure with four structured sections`() {
        val transactions =
            listOf(
                samplePdfTxn(id = "t-spend", merchant = "Swiggy", amountPaise = 50000L),
                samplePdfTxn(
                    id = "t-income",
                    merchant = "ACME Payroll",
                    amountPaise = 200000L,
                    direction = TransactionDirection.CREDIT,
                ),
            )
        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = transactions,
                outputStream = out,
                options =
                    PassbookPdfStatementOptions(
                        periodLabel = "March 2026",
                        scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                        exportedAtEpochMillis = 1_710_000_000_000L,
                        zoneId = ZoneOffset.UTC,
                    ),
            )

        assertEquals(2, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected %PDF-1.4 header", pdf.startsWith("%PDF-1.4\n"))
        assertTrue("Expected xref table", pdf.contains("\nxref\n"))
        assertTrue("Expected trailer and EOF", pdf.contains("%%EOF"))
        assertTrue("Expected statement header", pdf.contains("PASSBOOK FINANCIAL STATEMENT"))
        assertTrue("Expected period label", pdf.contains("March 2026"))
        assertTrue("Expected summary KPIs section", pdf.contains("SUMMARY KPIs"))
        assertTrue("Expected total spend", pdf.contains("Total Spend: INR 500.00"))
        assertTrue("Expected total income", pdf.contains("Total Income: INR 2000.00"))
        assertTrue("Expected net flow", pdf.contains("Net Flow: +INR 1500.00"))
        assertTrue("Expected category section", pdf.contains("CATEGORY SPEND BREAKDOWN"))
        assertTrue("Expected ledger section", pdf.contains("TRANSACTION LEDGER"))
        assertTrue("Expected Swiggy ledger entry", pdf.contains("Swiggy"))
    }

    @Test
    fun `pdf export paginates cleanly across multiple pages for 520 transactions`() {
        val transactions =
            (1..520).map { index ->
                samplePdfTxn(
                    id = "txn-$index",
                    merchant = "Merchant $index",
                    amountPaise = 10000L,
                ).copy(occurredAtEpochMillis = 1_710_000_000_000L + index * 60_000L)
            }
        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = transactions,
                outputStream = out,
                options =
                    PassbookPdfStatementOptions(
                        periodLabel = "Full Year 2026",
                        scope = PassbookCsvExportScope.FULL_SETTLED,
                        exportedAtEpochMillis = 1_710_000_000_000L,
                        zoneId = ZoneOffset.UTC,
                    ),
            )

        assertEquals(520, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        val pageMatches = Regex("/Type /Page\\b").findAll(pdf).count()
        assertTrue("Expected >= 10 pages for 520 transactions, got $pageMatches", pageMatches >= 10)
        assertTrue("Expected Pages /Count $pageMatches", pdf.contains("/Count $pageMatches"))
        assertTrue("Expected continuation header", pdf.contains("TRANSACTION LEDGER \\(CONTINUED\\)"))
        assertTrue("Expected first transaction", pdf.contains("Merchant 1"))
        assertTrue("Expected last transaction", pdf.contains("Merchant 520"))
        assertTrue("Expected total spend INR 52000.00", pdf.contains("Total Spend: INR 52000.00"))
    }

    @Test
    fun `pdf summary and category breakdown match net spend after refunds splits overrides and custom categories`() {
        val customCat = PassbookCustomCategory(id = "custom-pets", label = "Pet Care")
        val transactions =
            listOf(
                samplePdfTxn(id = "d-1", merchant = "MegaMart", amountPaise = 100000L),
                samplePdfTxn(
                    id = "r-1",
                    merchant = "MegaMart Refund",
                    amountPaise = 20000L,
                    direction = TransactionDirection.CREDIT,
                ),
                samplePdfTxn(id = "d-2", merchant = "Vet Clinic", amountPaise = 30000L),
                samplePdfTxn(id = "d-3", merchant = "Reimbursable Flight", amountPaise = 90000L),
            )
        val out = ByteArrayOutputStream()
        PassbookPdfStatementExporter.writeStatementToStream(
            transactions = transactions,
            outputStream = out,
            options = buildRefundSplitStatementOptions(customCat),
        )
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())

        // d-1 effective spend = personalShare 600 - refund 200 = 400 (split 200 Food, 200 Shopping)
        // d-2 effective spend = 300 (Pet Care); d-3 excluded = 0; r-1 linked refund excluded from income = 0
        assertTrue("Expected net spend INR 700.00", pdf.contains("Total Spend: INR 700.00"))
        assertTrue("Expected total income INR 0.00", pdf.contains("Total Income: INR 0.00"))
        assertTrue("Expected Pet Care INR 300.00", pdf.contains("Pet Care - INR 300.00"))
        assertTrue("Expected Food & Dining INR 200.00", pdf.contains("Food & Dining - INR 200.00"))
        assertTrue("Expected Shopping INR 200.00", pdf.contains("Shopping - INR 200.00"))
    }

    @Test
    fun `pdf export redacts long digit runs emits masked last4 only and excludes non-settled mandates`() {
        val settled =
            samplePdfTxn(
                id = "t-sec",
                merchant = "Card 4111222233334444 Store",
                amountPaise = 45000L,
            ).copy(institution = "HDFC 987654321098", last4 = "4321")
        val upcomingMandate =
            samplePdfTxn(
                id = "t-mandate",
                merchant = "Secret OTP 123456 AutoPay",
                amountPaise = 99900L,
                state = FinancialTransactionState.UPCOMING_MANDATE,
            )
        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = listOf(settled, upcomingMandate),
                outputStream = out,
                options =
                    PassbookPdfStatementOptions(
                        annotations =
                            mapOf(
                                "t-sec" to TransactionAnnotation("t-sec", note = "Acct 5555666677778888 paid"),
                            ),
                        zoneId = ZoneOffset.UTC,
                    ),
            )

        assertEquals(1, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected masked last4", pdf.contains("****4321"))
        assertFalse("Full card number must be redacted", pdf.contains("4111222233334444"))
        assertFalse("Institution account number must be redacted", pdf.contains("987654321098"))
        assertFalse("Note account number must be redacted", pdf.contains("5555666677778888"))
        assertFalse("Upcoming mandate must be excluded", pdf.contains("Secret OTP"))
    }

    @Test
    fun `pdf export handles multi-currency transactions cleanly without WinAnsi replacement characters`() {
        val inrTxn = samplePdfTxn(id = "t-inr", merchant = "Chai Point", amountPaise = 15000L)
        val usdTxn = samplePdfTxn(id = "t-usd", merchant = "Cloud Host", amountPaise = 2050L).copy(currencyCode = "USD")
        val jpyTxn = samplePdfTxn(id = "t-jpy", merchant = "Tokyo Rail", amountPaise = 1250L).copy(currencyCode = "JPY")

        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = listOf(inrTxn, usdTxn, jpyTxn),
                outputStream = out,
                options = PassbookPdfStatementOptions(zoneId = ZoneOffset.UTC),
            )

        assertEquals(3, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected INR spend", pdf.contains("Total Spend: INR 150.00"))
        assertTrue("Expected USD spend", pdf.contains("USD: Spend USD 20.50"))
        assertTrue("Expected JPY spend", pdf.contains("JPY: Spend JPY 1250"))
        assertFalse("PDF text must not emit WinAnsi '?' fallback for currency symbols", pdf.contains("?150"))
    }

    @Test
    fun `pdf export handles empty transaction list cleanly with single valid page`() {
        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = emptyList(),
                outputStream = out,
                options = PassbookPdfStatementOptions(periodLabel = "April 2026", zoneId = ZoneOffset.UTC),
            )

        assertEquals(0, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue(pdf.startsWith("%PDF-1.4\n"))
        assertTrue(pdf.contains("/Count 1"))
        assertTrue(pdf.contains("No settled spend transactions in this export."))
        assertTrue(pdf.contains("No transactions to display for the selected scope."))
        assertTrue(pdf.contains("%%EOF"))
    }

    @Test
    fun `buildPassbookExportFileName preserves csv default and includes period or date for pdf`() {
        assertEquals(
            "privatesms-passbook.csv",
            buildPassbookExportFileName(
                format = PassbookExportFormat.CSV,
                scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                periodLabel = "March 2026",
            ),
        )
        assertEquals(
            "privatesms-passbook-march-2026.pdf",
            buildPassbookExportFileName(
                format = PassbookExportFormat.PDF,
                scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                periodLabel = "March 2026",
                exportedAtEpochMillis = 1_710_000_000_000L,
                zoneId = ZoneOffset.UTC,
            ),
        )
        assertEquals(
            "privatesms-passbook-2024-03-09.pdf",
            buildPassbookExportFileName(
                format = PassbookExportFormat.PDF,
                scope = PassbookCsvExportScope.FULL_SETTLED,
                periodLabel = "March 2026",
                exportedAtEpochMillis = 1_710_000_000_000L,
                zoneId = ZoneOffset.UTC,
            ),
        )
    }

    @Test
    fun `pdf export resolves manualCashCategories with override precedence and merchant rule fallback`() {
        val pets = PassbookCustomCategory(id = "pets", label = "Pet Care")
        val coffee = PassbookCustomCategory(id = "coffee", label = "Specialty Coffee")
        val transactions =
            listOf(
                samplePdfTxn(id = "cash-built-in", merchant = "Corner Hardware", amountPaise = 25000L),
                samplePdfTxn(id = "cash-key-override", merchant = "Local Vendor", amountPaise = 30000L),
                samplePdfTxn(id = "cash-legacy-override", merchant = "Neighborhood Store", amountPaise = 40000L),
                samplePdfTxn(id = "cash-rule-fallback", merchant = "Blue Tokai", amountPaise = 15000L),
            )
        val out = ByteArrayOutputStream()
        val count =
            PassbookPdfStatementExporter.writeStatementToStream(
                transactions = transactions,
                outputStream = out,
                options =
                    PassbookPdfStatementOptions(
                        periodLabel = "March 2026",
                        categoryOverrides =
                            mapOf(
                                "cash-key-override" to PassbookExpenseCategory.TRAVEL,
                                "cash-legacy-override" to PassbookExpenseCategory.BILLS_AND_UTILITIES,
                            ),
                        categoryKeyOverrides = mapOf("cash-key-override" to pets.key),
                        manualCashCategories =
                            mapOf(
                                "cash-built-in" to PassbookExpenseCategory.TRAVEL,
                                "cash-key-override" to PassbookExpenseCategory.SHOPPING,
                                "cash-legacy-override" to PassbookExpenseCategory.SHOPPING,
                            ),
                        merchantCategoryRules =
                            mapOf(
                                "corner hardware" to PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                                "blue tokai" to coffee.key,
                            ),
                        customCategories = listOf(pets, coffee),
                        zoneId = ZoneOffset.UTC,
                    ),
            )

        assertEquals(4, count)
        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected manual cash Travel breakdown", pdf.contains("Travel - INR 250.00"))
        assertTrue("Expected custom override Pet Care breakdown", pdf.contains("Pet Care - INR 300.00"))
        assertTrue("Expected legacy override Bills & Utilities breakdown", pdf.contains("Bills & Utilities - INR 400.00"))
        assertTrue("Expected merchant rule Specialty Coffee breakdown", pdf.contains("Specialty Coffee - INR 150.00"))
        assertFalse("Must not fall back to Other when manualCashCategories is set", pdf.contains("Other - INR"))
    }
}

private fun buildRefundSplitStatementOptions(customCat: PassbookCustomCategory): PassbookPdfStatementOptions =
    PassbookPdfStatementOptions(
        categoryKeyOverrides = mapOf("d-2" to PassbookCategoryKey.custom(customCat.id)),
        customCategories = listOf(customCat),
        refundLinks =
            listOf(
                RefundLink(
                    refundTransactionId = "r-1",
                    debitTransactionId = "d-1",
                    appliedAmountPaise = 20000L,
                ),
            ),
        annotations =
            mapOf(
                "d-1" to
                    TransactionAnnotation(
                        transactionId = "d-1",
                        personalSharePaise = 60000L,
                        categorySplits =
                            listOf(
                                TransactionCategorySplit(
                                    PassbookCategoryKey.of(PassbookExpenseCategory.FOOD_AND_DINING),
                                    amountPaise = 30000L,
                                ),
                                TransactionCategorySplit(
                                    PassbookCategoryKey.of(PassbookExpenseCategory.SHOPPING),
                                    amountPaise = 30000L,
                                ),
                            ),
                    ),
                "d-3" to TransactionAnnotation(transactionId = "d-3", excludedFromSpend = true),
            ),
        zoneId = ZoneOffset.UTC,
    )

private fun samplePdfTxn(
    id: String,
    merchant: String,
    amountPaise: Long,
    direction: TransactionDirection = TransactionDirection.DEBIT,
    state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
): FinancialTransaction =
    FinancialTransaction(
        id = id,
        sourceSmsId = "sms-$id",
        accountId = "acct-4321",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "4321",
        state = state,
        rrn = "412345678901",
        merchantRaw = merchant,
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        currencyCode = "INR",
        occurredAtEpochMillis = 1_710_000_000_000L,
        paymentRail = PaymentRail.UPI,
        direction = direction,
    )
