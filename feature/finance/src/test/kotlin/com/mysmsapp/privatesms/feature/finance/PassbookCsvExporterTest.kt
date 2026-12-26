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

class PassbookCsvExporterTest {
    @Test
    fun `formatTransactionRow delegates RFC 4180 escaping and BOM formula neutralization to CsvSanitizer`() {
        val txn =
            FinancialTransaction(
                id = "txn-escape",
                sourceSmsId = "sms-escape",
                accountId = "acct-hdfc-4321",
                institution = "\uFEFF=HDFC, \"Bank\"",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = "  +412345678901",
                merchantRaw = "Cafe, \"Best\"\nBistro",
                merchantNormalized = "cafe bistro",
                merchantDisplayName = "Cafe, \"Best\"\nBistro",
                amountPaise = 25000L,
                occurredAtEpochMillis = 1_710_000_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )

        val row = PassbookCsvExporter.formatTransactionRow(txn)
        assertTrue("Expected RFC 4180 escaped merchant", row.contains("\"Cafe, \"\"Best\"\"\nBistro\""))
        assertTrue("Expected BOM formula trigger neutralized and quoted", row.contains("\"'\uFEFF=HDFC, \"\"Bank\"\"\""))
        assertTrue("Expected whitespace-prefixed formula trigger neutralized", row.contains("'  +412345678901"))
    }

    @Test
    fun `csv export emits masked last4 digits only and redacts accidental long digit runs`() {
        val txn =
            FinancialTransaction(
                id = "txn-1",
                sourceSmsId = "sms-1",
                accountId = "acct-hdfc-4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = "412345678901",
                merchantRaw = "AMZN, \"Prime\" 4111222233334444",
                merchantNormalized = "amazon",
                merchantDisplayName = "AMZN, \"Prime\" 4111222233334444",
                amountPaise = 149950L,
                occurredAtEpochMillis = 1_710_000_000_000L,
                paymentRail = PaymentRail.CARD,
                direction = TransactionDirection.DEBIT,
            )

        val out = ByteArrayOutputStream()
        val count = PassbookCsvExporter.writeTransactionsToStream(listOf(txn), out)
        assertEquals(1, count)

        val csv = out.toString(StandardCharsets.UTF_8.name())
        val lines = csv.trim().split("\r\n")
        assertEquals(2, lines.size)
        assertEquals(PassbookCsvExporter.CSV_HEADER, lines[0])
        assertTrue("Expected masked last4 format", lines[1].contains("····4321"))
        assertTrue("Expected formatted INR amount", lines[1].contains("1499.50"))
        assertTrue("Expected RFC 4180 escaped merchant", lines[1].contains("\"AMZN, \"\"Prime\"\" ··4444\""))
        assertFalse("Full 16-digit card number must never appear in CSV", csv.contains("4111222233334444"))
    }

    @Test
    fun `csv export applies per-transaction category overrides when provided`() {
        val txn =
            FinancialTransaction(
                id = "txn-kirana",
                sourceSmsId = "sms-kirana",
                accountId = "acct-hdfc-4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = "412345678902",
                merchantRaw = "SRI LAKSHMI KIRANA",
                merchantNormalized = "sri lakshmi kirana",
                merchantDisplayName = "Sri Lakshmi Kirana",
                amountPaise = 75000L,
                occurredAtEpochMillis = 1_710_000_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )

        val defaultOut = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(listOf(txn), defaultOut)
        val defaultCsv = defaultOut.toString(StandardCharsets.UTF_8.name())
        assertTrue("Expected automatic Other category without override", defaultCsv.contains(",Other,"))

        val overriddenOut = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(txn),
            outputStream = overriddenOut,
            categoryOverrides = mapOf(txn.id to PassbookExpenseCategory.FOOD_AND_DINING),
        )
        val overriddenCsv = overriddenOut.toString(StandardCharsets.UTF_8.name())
        assertTrue("Expected overridden Food & Dining category", overriddenCsv.contains(",Food & Dining,"))
        assertFalse("Automatic category must not be emitted when overridden", overriddenCsv.contains(",Other,"))
    }

    @Test
    fun `csv export includes currency column and formats decimal and zero-decimal foreign currencies`() {
        val usdTxn =
            FinancialTransaction(
                id = "txn-usd",
                sourceSmsId = "sms-usd",
                accountId = "card_hdfc_4321",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "OPENAI",
                merchantNormalized = "openai",
                merchantDisplayName = "OpenAI",
                amountPaise = 2000L,
                currencyCode = "USD",
                occurredAtEpochMillis = 1_710_000_000_000L,
                paymentRail = PaymentRail.CARD,
                direction = TransactionDirection.DEBIT,
            )
        val jpyTxn =
            usdTxn.copy(
                id = "txn-jpy",
                sourceSmsId = "sms-jpy",
                merchantRaw = "TOKYO RAIL",
                merchantNormalized = "tokyo rail",
                merchantDisplayName = "Tokyo Rail",
                amountPaise = 1500L,
                currencyCode = "JPY",
            )

        val out = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(listOf(usdTxn, jpyTxn), out)
        val lines = out.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains(",currency,amount,linked_refund,net_spend,"))
        assertTrue("Expected USD decimal formatting", lines[1].contains(",USD,20.00,0.00,20.00,"))
        assertTrue("Expected JPY zero-decimal formatting", lines[2].contains(",JPY,1500,0,1500,"))
    }

    @Test
    fun `csv export resolves custom categories merchant rules overrides and deleted custom categories consistently`() {
        val pets = PassbookCustomCategory(id = "pets", label = "Pets")
        val coffee = PassbookCustomCategory(id = "coffee", label = "Specialty Coffee")
        val customCategories = listOf(pets, coffee)
        val txns =
            listOf(
                sampleDebitTxn("txn-override-custom", "swiggy", "Swiggy"),
                sampleDebitTxn("txn-rule-custom", "blue   tokai", "Blue Tokai"),
                sampleDebitTxn("txn-deleted-custom", "unknown", "Unknown"),
                sampleDebitTxn("txn-legacy-override", "blue tokai", "Blue Tokai"),
            )
        val categoryOverrides = mapOf("txn-legacy-override" to PassbookExpenseCategory.TRAVEL)
        val categoryKeyOverrides =
            mapOf(
                "txn-override-custom" to pets.key,
                "txn-deleted-custom" to PassbookCategoryKey.custom("deleted-id"),
            )
        val merchantRules = mapOf("blue tokai" to coffee.key)

        val out = ByteArrayOutputStream()
        val written =
            PassbookCsvExporter.writeTransactionsToStream(
                transactions = txns,
                outputStream = out,
                categoryOverrides = categoryOverrides,
                categoryKeyOverrides = categoryKeyOverrides,
                merchantCategoryRules = merchantRules,
                customCategories = customCategories,
            )
        assertEquals(4, written)

        val lines = out.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(5, lines.size)
        assertTrue("Expected custom override category", lines[1].contains(",Pets,"))
        assertTrue("Expected merchant rule custom category", lines[2].contains(",Specialty Coffee,"))
        assertTrue("Expected deleted custom category fallback to Other", lines[3].contains(",Other,"))
        assertTrue("Expected legacy built-in override to win over merchant rule", lines[4].contains(",Travel,"))

        txns.forEachIndexed { idx, txn ->
            val directRow =
                PassbookCsvExporter.formatTransactionRow(
                    txn = txn,
                    categoryOverrides = categoryOverrides,
                    categoryKeyOverrides = categoryKeyOverrides,
                    merchantCategoryRules = merchantRules,
                    customCategories = customCategories,
                )
            assertEquals(lines[idx + 1], directRow)
        }
    }

    @Test
    fun `csv export appends pipe-delimited tags and note columns at the end of CSV_HEADER`() {
        val txnWithAnnotation = sampleDebitTxn("txn-tagged", "indigo", "IndiGo")
        val txnWithoutAnnotation = sampleDebitTxn("txn-plain", "swiggy", "Swiggy")
        val annotations =
            mapOf(
                txnWithAnnotation.id to
                    TransactionAnnotation(
                        transactionId = txnWithAnnotation.id,
                        note = "Flight to Goa, \"window\" seat",
                        tags = listOf("GoaTrip", "Reimbursement"),
                    ),
            )

        val out = ByteArrayOutputStream()
        val count =
            PassbookCsvExporter.writeTransactionsToStream(
                transactions = listOf(txnWithAnnotation, txnWithoutAnnotation),
                outputStream = out,
                annotations = annotations,
            )
        assertEquals(2, count)

        val lines = out.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(3, lines.size)
        assertTrue(
            "Existing columns must stay in order with tags,note appended at end",
            lines[0].endsWith(",payment_rail,state,rrn,tags,note"),
        )
        assertTrue(
            "Expected pipe-delimited tags and RFC 4180 escaped note",
            lines[1].endsWith(",GoaTrip|Reimbursement,\"Flight to Goa, \"\"window\"\" seat\""),
        )
        assertTrue(
            "Expected empty trailing tags and note columns for unannotated transaction",
            lines[2].endsWith(",412345678903,,"),
        )
    }

    @Test
    fun `csv export redacts account digit runs and neutralizes spreadsheet formulas in tags and note`() {
        val txn = sampleDebitTxn("txn-sec", "hotel", "Beach Hotel")
        val annotations =
            mapOf(
                txn.id to
                    TransactionAnnotation(
                        transactionId = txn.id,
                        note = "=HYPERLINK(\"http://evil\") acct 4111222233334444",
                        tags = listOf("+Reimburse", "Card987654321098"),
                    ),
            )

        val out = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(txn),
            outputStream = out,
            annotations = annotations,
        )
        val csv = out.toString(StandardCharsets.UTF_8.name())
        val row = csv.trim().split("\r\n")[1]

        assertFalse("Full 16-digit card number in note must be redacted", csv.contains("4111222233334444"))
        assertFalse("Long digit run in tag must be redacted", csv.contains("987654321098"))
        assertTrue("Expected formula trigger in tags neutralized", row.contains("'+Reimburse|Card··1098"))
        assertTrue(
            "Expected formula trigger in note neutralized and account redacted",
            row.contains("\"'=HYPERLINK(\"\"http://evil\"\") acct ··4444\""),
        )
    }

    @Test
    fun `csv export resolves manualCashCategories with override precedence and merchant rule fallback`() {
        val pets = PassbookCustomCategory(id = "pets", label = "Pets")
        val coffee = PassbookCustomCategory(id = "coffee", label = "Specialty Coffee")
        val customCategories = listOf(pets, coffee)
        val txns = manualCashPrecedenceTxns()
        val categoryKeyOverrides = mapOf("cash-key-override" to pets.key)
        val categoryOverrides =
            mapOf(
                "cash-key-override" to PassbookExpenseCategory.TRAVEL,
                "cash-legacy-override" to PassbookExpenseCategory.BILLS_AND_UTILITIES,
            )
        val manualCashCategories =
            mapOf(
                "cash-built-in" to PassbookExpenseCategory.TRAVEL,
                "cash-key-override" to PassbookExpenseCategory.SHOPPING,
                "cash-legacy-override" to PassbookExpenseCategory.SHOPPING,
            )
        val merchantRules =
            mapOf(
                "corner hardware" to PassbookCategoryKey.of(PassbookExpenseCategory.SUBSCRIPTIONS),
                "blue tokai" to coffee.key,
            )
        val out = ByteArrayOutputStream()
        val written =
            PassbookCsvExporter.writeTransactionsToStream(
                transactions = txns,
                outputStream = out,
                categoryOverrides = categoryOverrides,
                categoryKeyOverrides = categoryKeyOverrides,
                manualCashCategories = manualCashCategories,
                merchantCategoryRules = merchantRules,
                customCategories = customCategories,
            )
        assertEquals(5, written)
        val lines = out.toString(StandardCharsets.UTF_8.name()).trim().split("\r\n")
        assertEquals(6, lines.size)
        assertTrue("Expected manualCashCategories built-in category to beat merchant rule", lines[1].contains(",Travel,"))
        assertTrue("Expected categoryKeyOverrides to beat categoryOverrides and manualCashCategories", lines[2].contains(",Pets,"))
        assertTrue("Expected categoryOverrides to beat manualCashCategories", lines[3].contains(",Bills & Utilities,"))
        assertTrue("Expected merchant rule fallback when manualCashCategories is absent", lines[4].contains(",Specialty Coffee,"))
        assertTrue("Expected keyword fallback when no override or rule applies", lines[5].contains(",Food & Dining,"))
        txns.forEachIndexed { idx, txn ->
            assertEquals(
                lines[idx + 1],
                PassbookCsvExporter.formatTransactionRow(
                    txn = txn,
                    categoryOverrides = categoryOverrides,
                    categoryKeyOverrides = categoryKeyOverrides,
                    manualCashCategories = manualCashCategories,
                    merchantCategoryRules = merchantRules,
                    customCategories = customCategories,
                ),
            )
        }
    }

    private fun manualCashPrecedenceTxns(): List<FinancialTransaction> =
        listOf(
            sampleDebitTxn("cash-built-in", "corner hardware", "Corner Hardware"),
            sampleDebitTxn("cash-key-override", "corner hardware", "Corner Hardware"),
            sampleDebitTxn("cash-legacy-override", "corner hardware", "Corner Hardware"),
            sampleDebitTxn("cash-rule-fallback", "blue tokai", "Blue Tokai"),
            sampleDebitTxn("cash-keyword-fallback", "swiggy", "Swiggy"),
        )

    private fun sampleDebitTxn(
        id: String,
        merchantNormalized: String,
        merchantDisplayName: String,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = "acct-hdfc-4321",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4321",
            state = FinancialTransactionState.POSTED_EXPENSE,
            rrn = "412345678903",
            merchantRaw = merchantDisplayName.uppercase(),
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            amountPaise = 40_000L,
            occurredAtEpochMillis = 1_710_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
