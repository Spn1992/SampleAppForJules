@file:Suppress("LongMethod", "LargeClass", "TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class WaveN717PassbookCsvImporterEngineTest {
    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")

    @Test
    fun rfc4180Reader_handlesUtf8BomQuotedCommasEscapedQuotesMultilineAndLineNumbers() {
        val csvWithBom =
            "\uFEFFDate,Merchant,Amount,Note\r\n" +
                "2026-03-01,\"Cafe, \"\"Blue\"\" Tokai\",-350.50,\"Line 1\nLine 2\"\r\n" +
                "2026-03-02,Swiggy,-420.00,Dinner\n"

        val records =
            Rfc4180StreamingCsvReader.readAll(
                ByteArrayInputStream(csvWithBom.toByteArray(StandardCharsets.UTF_8)),
            )

        assertEquals(3, records.size)
        assertEquals(1, records[0].lineNumber)
        assertEquals(listOf("Date", "Merchant", "Amount", "Note"), records[0].fields)

        assertEquals(2, records[1].lineNumber)
        assertEquals("Cafe, \"Blue\" Tokai", records[1].fields[1])
        assertEquals("Line 1\nLine 2", records[1].fields[3])

        // Record 3 starts on line 4 because record 2 spanned lines 2..3
        assertEquals(4, records[2].lineNumber)
        assertEquals("Swiggy", records[2].fields[1])
    }

    @Test
    fun passbook16ColumnExport_autoDetectsAndRoundTripsLosslessly() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 14)
                .atTime(10, 30)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val original =
            FinancialTransaction(
                id = "sms_txn_1",
                sourceSmsId = "101",
                occurredAtEpochMillis = occurredAt,
                amountPaise = 1245_50L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "bank_hdfc_bank_1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "1234",
                merchantRaw = "SWIGGY INSTAMART",
                merchantNormalized = "swiggy instamart",
                merchantDisplayName = "Swiggy Instamart",
                paymentRail = PaymentRail.UPI,
                rrn = "407312345678",
                userOverridden = false,
                confidence = 0.95f,
            )

        val exportedOut = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(
            transactions = listOf(original),
            outputStream = exportedOut,
        )
        val csvText = exportedOut.toString(StandardCharsets.UTF_8.name())
        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(csvText.toByteArray()))

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "passbook_export.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(CsvImportSourcePreset.PASSBOOK_EXPORT, preview.detectedPreset)
        assertTrue(preview.detectedPreset.autoSkipsColumnMapping)
        assertEquals(0, preview.errors.size)
        assertEquals(1, preview.candidates.size)

        val candidate = preview.candidates.single()
        assertEquals(1245_50L, candidate.amountPaise)
        assertEquals(TransactionDirection.DEBIT, candidate.direction)
        assertEquals("HDFC Bank", candidate.institution)
        assertEquals("1234", candidate.last4)
        assertEquals("407312345678", candidate.rrn)
        assertEquals(PaymentRail.UPI, candidate.paymentRail)
        assertFalse(candidate.isProbableDuplicate)
    }

    @Test
    fun bluecoinsStandardAndAdvanced_autoDetectAndParse() {
        val standardCsv =
            "(1)Type,(2)Date,(3)Item or Payee,(4)Amount,(5)Parent Category,(6)Category," +
                "(7)Account Type,(8)Account,(9)Notes,(10)Label,(11)Status,(12)Split\n" +
                "Expense,03/15/2026,Blue Tokai,450.00,Food,Coffee,Bank,HDFC 9876,Morning brew,coffee,,\n" +
                "Income,03/16/2026,Acme Corp,85000.00,Income,Salary,Bank,HDFC 9876,March salary,salary,,\n"

        val standardPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "bluecoins_std.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(standardCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(CsvImportSourcePreset.BLUECOINS_STANDARD, standardPreview.detectedPreset)
        assertEquals(0, standardPreview.errors.size)
        assertEquals(2, standardPreview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, standardPreview.candidates[0].direction)
        assertEquals(450_00L, standardPreview.candidates[0].amountPaise)
        assertEquals("9876", standardPreview.candidates[0].last4)
        assertEquals(TransactionDirection.CREDIT, standardPreview.candidates[1].direction)
        assertEquals(85000_00L, standardPreview.candidates[1].amountPaise)

        val advancedCsv =
            "(1)Type,(2)Date,(3)Time,(4)Item or Payee,(5)Amount,(6)Currency,(7)Exchange Rate," +
                "(8)Parent Category,(9)Category,(10)Account Type,(11)Account,(12)Notes,(13)Label,(14)Status\n" +
                "Expense,2026-03-18,14:15:00,Amazon India,-1999.00,INR,1,Shopping,Electronics,Credit Card,ICICI 4321,USB-C cable,tech,Cleared\n"

        val advancedPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "bluecoins_adv.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(advancedCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(CsvImportSourcePreset.BLUECOINS_ADVANCED, advancedPreview.detectedPreset)
        assertEquals(0, advancedPreview.errors.size)
        assertEquals(1, advancedPreview.candidates.size)
        assertEquals(AccountKind.CREDIT_CARD, advancedPreview.candidates.single().accountKind)
        assertEquals("4321", advancedPreview.candidates.single().last4)
        assertEquals(1999_00L, advancedPreview.candidates.single().amountPaise)
    }

    @Test
    fun customBankCsv_supportsSeparateDebitCredit_singleSigned_andInvertSignToggle() {
        val splitCsv =
            "Txn Date,Narration,Withdrawal Amt,Deposit Amt,Account No\n" +
                "15/03/2026,ZOMATO ORDER,640.00,,50100123456789\n" +
                "16/03/2026,NEFT SALARY,,50000.00,50100123456789\n"

        val splitRecords = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(splitCsv.toByteArray()))
        val splitPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "hdfc_statement.csv",
                records = splitRecords,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(CsvImportSourcePreset.CUSTOM_CSV, splitPreview.detectedPreset)
        assertEquals(CsvAmountMode.SEPARATE_DEBIT_CREDIT, splitPreview.mapping.amountMode)
        assertEquals(2, splitPreview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, splitPreview.candidates[0].direction)
        assertEquals(640_00L, splitPreview.candidates[0].amountPaise)
        assertEquals("6789", splitPreview.candidates[0].last4)
        assertEquals(TransactionDirection.CREDIT, splitPreview.candidates[1].direction)
        assertEquals(50000_00L, splitPreview.candidates[1].amountPaise)

        // Single signed with invertSign = true (positive = debit, negative = credit)
        val signedCsv =
            "Date,Description,Amount\n" +
                "2026-03-19,Uber Trip,280.00\n" +
                "2026-03-20,Uber Refund,-280.00\n"
        val signedRecords = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(signedCsv.toByteArray()))
        val basePreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "card.csv",
                records = signedRecords,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        val invertedPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "card.csv",
                records = signedRecords,
                existingTransactions = emptyList(),
                mappingOverride = basePreview.mapping.copy(invertSign = true),
                zoneId = zoneId,
            )

        assertEquals(TransactionDirection.DEBIT, invertedPreview.candidates[0].direction)
        assertEquals(TransactionDirection.CREDIT, invertedPreview.candidates[1].direction)
    }

    @Test
    fun accountMaskingAndRedaction_neverStoresFullPanOrAccountDigits() {
        val csv =
            "Date,Description,Amount,Account Number,Notes\n" +
                "2026-03-21,Transfer to 4111111111119876,-1500.00,4111111111119876,Paid from acct 123456789012\n"

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "sensitive.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(csv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(1, preview.candidates.size)
        val candidate = preview.candidates.single()
        assertEquals("9876", candidate.last4)
        assertFalse(candidate.merchantRaw.contains("411111111111"))
        assertFalse(candidate.merchantDisplayName.contains("411111111111"))
        assertFalse((candidate.note ?: "").contains("123456789012"))
    }

    @Test
    fun duplicateDetection_matchesSmsPriorImportRrnAndIntraFile_andExcludesByDefault() {
        val dayMillis =
            LocalDate
                .of(2026, 3, 15)
                .atTime(12, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()

        val existingSmsTxn =
            FinancialTransaction(
                id = "sms_1",
                sourceSmsId = "sms_meta_1",
                occurredAtEpochMillis = dayMillis,
                amountPaise = 499_00L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "bank_hdfc_1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC",
                last4 = "1234",
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                paymentRail = PaymentRail.UPI,
                rrn = "555500001111",
                userOverridden = false,
                confidence = 0.9f,
            )
        val existingImportedTxn =
            existingSmsTxn.copy(
                id = "${IMPORTED_CSV_ID_PREFIX}batch1:2",
                sourceSmsId = "${IMPORTED_CSV_ID_PREFIX}batch1:2",
                amountPaise = 999_00L,
                merchantRaw = "AMAZON",
                merchantNormalized = "amazon",
                merchantDisplayName = "Amazon",
                rrn = null,
            )

        val csv =
            "Date,Merchant,Amount,Account,RRN\n" +
                "2026-03-15,Swiggy,-499.00,HDFC 1234,555500001111\n" +
                "2026-03-15,Swiggy,-499.00,HDFC 1234,\n" +
                "2026-03-15,Amazon,-999.00,HDFC 1234,\n" +
                "2026-03-16,Zomato,-300.00,HDFC 1234,\n" +
                "2026-03-16,Zomato,-300.00,HDFC 1234,\n"

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "dups.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(csv.toByteArray())),
                existingTransactions = listOf(existingSmsTxn, existingImportedTxn),
                zoneId = zoneId,
            )

        assertEquals(5, preview.candidates.size)
        assertEquals(CsvDuplicateMatchReason.RRN_MATCH, preview.candidates[0].duplicateReason)
        assertFalse(preview.candidates[0].includeInImport)
        assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, preview.candidates[1].duplicateReason)
        assertFalse(preview.candidates[1].includeInImport)
        assertEquals(CsvDuplicateMatchReason.PREVIOUS_IMPORT_OVERLAP, preview.candidates[2].duplicateReason)
        assertFalse(preview.candidates[2].includeInImport)
        assertNull(preview.candidates[3].duplicateReason)
        assertTrue(preview.candidates[3].includeInImport)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, preview.candidates[4].duplicateReason)
        assertFalse(preview.candidates[4].includeInImport)
        assertEquals(1, preview.selectedToImportCount)
        assertEquals(4, preview.probableDuplicateCount)
    }

    @Test
    fun partialSuccessValidation_andCsvSanitizerOnTemplateAndErrorReport() {
        val csv =
            "Date,Merchant,Amount\n" +
                "2026-03-10,Valid Store,-250.00\n" +
                "NOT-A-DATE,=cmd|'/C calc'!A0,-100.00\n" +
                "2026-03-11,Zero Amount,0.00\n"

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "partial.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(csv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(1, preview.candidates.size)
        assertEquals(2, preview.errors.size)
        assertEquals(3, preview.errors[0].lineNumber)
        assertEquals(4, preview.errors[1].lineNumber)

        val errorCsvOut = ByteArrayOutputStream()
        val errorRowsWritten = PassbookCsvImportEngine.writeErrorReportToStream(preview.errors, errorCsvOut)
        assertEquals(2, errorRowsWritten)
        val errorCsvText = errorCsvOut.toString(StandardCharsets.UTF_8.name())
        assertTrue(errorCsvText.startsWith(PassbookCsvImportEngine.ERROR_REPORT_HEADER))
        // Raw row with formula payload must be neutralized with leading quote via CsvSanitizer
        assertFalse(errorCsvText.contains("\n3,Invalid or missing date,=cmd"))

        val templateOut = ByteArrayOutputStream()
        val sampleRowsWritten = PassbookCsvImportEngine.writeStarterTemplateToStream(templateOut)
        assertTrue(sampleRowsWritten >= 2)
        val templateText = templateOut.toString(StandardCharsets.UTF_8.name())
        assertNotNull(templateText)
        assertTrue(templateText.startsWith(PassbookCsvExporter.CSV_HEADER))
    }

    @Test
    fun zeroDecimalCurrencies_roundTripStripSymbolsAndMatchSmsDedupWithout100xInflation() {
        val baseMillis =
            LocalDate
                .of(2026, 3, 22)
                .atTime(14, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val zeroDecimalCases =
            listOf(
                Triple("JPY", 1500L, "¥1,500"),
                Triple("KRW", 12000L, "₩12,000"),
                Triple("VND", 50000L, "₫50,000"),
                Triple("CLP", 3500L, "CLP 3,500"),
                Triple("ISK", 4200L, "ISK 4,200"),
                Triple("HUF", 8900L, "HUF 8,900"),
                Triple("TWD", 650L, "NT$ 650"),
            )
        val originalTxns =
            zeroDecimalCases.mapIndexed { idx, (currency, minorUnits, _) ->
                FinancialTransaction(
                    id = "sms_zd_$idx",
                    sourceSmsId = "sms_zd_meta_$idx",
                    occurredAtEpochMillis = baseMillis + idx * 60_000L,
                    amountPaise = minorUnits,
                    currencyCode = currency,
                    direction = TransactionDirection.DEBIT,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    accountId = "bank_intl_1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    institution = "Global Bank",
                    last4 = "1234",
                    merchantRaw = "MERCHANT $currency",
                    merchantNormalized = "merchant${currency.lowercase()}",
                    merchantDisplayName = "Merchant $currency",
                    paymentRail = PaymentRail.CARD,
                    rrn = null,
                    userOverridden = false,
                    confidence = 0.95f,
                )
            }

        val exportedOut = ByteArrayOutputStream()
        PassbookCsvExporter.writeTransactionsToStream(transactions = originalTxns, outputStream = exportedOut)
        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(exportedOut.toByteArray()))

        val freshPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "zero_decimal_export.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        assertEquals(0, freshPreview.errors.size)
        assertEquals(zeroDecimalCases.size, freshPreview.candidates.size)
        zeroDecimalCases.forEachIndexed { idx, (currency, minorUnits, formattedSample) ->
            val candidate = freshPreview.candidates[idx]
            assertEquals(currency, candidate.currencyCode)
            assertEquals(minorUnits, candidate.amountPaise)
            val parsedDirect = PassbookCsvImportEngine.parseSignedAmountPaise(formattedSample, currency)
            assertNotNull(parsedDirect)
            assertEquals(minorUnits, parsedDirect!!.absolutePaise)
        }

        val dedupPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "zero_decimal_export.csv",
                records = records,
                existingTransactions = originalTxns,
                zoneId = zoneId,
            )
        assertEquals(zeroDecimalCases.size, dedupPreview.probableDuplicateCount)
        dedupPreview.candidates.forEach { candidate ->
            assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, candidate.duplicateReason)
            assertFalse(candidate.includeInImport)
        }
    }

    @Test
    fun bluecoinsTransfersAndExplicitlySignedRefunds_preserveNumericSignAndInternalTransferState() {
        val standardCsv =
            "(1)Type,(2)Date,(3)Item or Payee,(4)Amount,(5)Parent Category,(6)Category," +
                "(7)Account Type,(8)Account,(9)Notes,(10)Label,(11)Status,(12)Split\n" +
                "Transfer,03/15/2026,Savings Move,-500.00,Transfer,Transfer,Bank,HDFC 9876,Outflow,,,\n" +
                "Transfer,03/15/2026,Savings Move,500.00,Transfer,Transfer,Bank,ICICI 4321,Inflow,,,\n" +
                "Expense,03/16/2026,Blue Tokai Refund,+100.00,Food,Coffee,Bank,HDFC 9876,Refund,,,\n" +
                "Expense,03/16/2026,Blue Tokai,100.00,Food,Coffee,Bank,HDFC 9876,Purchase,,,\n"

        val stdPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "bluecoins_transfers.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(standardCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        assertEquals(0, stdPreview.errors.size)
        assertEquals(4, stdPreview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, stdPreview.candidates[0].direction)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, stdPreview.candidates[0].state)
        assertEquals(TransactionDirection.CREDIT, stdPreview.candidates[1].direction)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, stdPreview.candidates[1].state)
        assertEquals(TransactionDirection.CREDIT, stdPreview.candidates[2].direction)
        assertEquals(100_00L, stdPreview.candidates[2].amountPaise)
        assertEquals(TransactionDirection.DEBIT, stdPreview.candidates[3].direction)
        assertEquals(100_00L, stdPreview.candidates[3].amountPaise)

        val advancedCsv =
            "(1)Type,(2)Date,(3)Time,(4)Item or Payee,(5)Amount,(6)Currency,(7)Exchange Rate," +
                "(8)Parent Category,(9)Category,(10)Account Type,(11)Account,(12)Notes,(13)Label,(14)Status\n" +
                "Transfer,2026-03-18,09:00:00,Tokyo Wallet,-2500,JPY,1,Transfer,Transfer,Bank,SBI 1111,Out,,Cleared\n" +
                "Transfer,2026-03-18,09:00:00,Tokyo Wallet,+2500,JPY,1,Transfer,Transfer,Wallet,Suica 2222,In,,Cleared\n" +
                "Debit,2026-03-19,10:00:00,Hotel Refund,+100.00,USD,1,Travel,Hotel,Credit Card,ICICI 4321,Refund,,Cleared\n" +
                "Debit,2026-03-19,10:05:00,Hotel Charge,100.00,USD,1,Travel,Hotel,Credit Card,ICICI 4321,Charge,,Cleared\n"

        val advPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "bluecoins_adv_transfers.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(advancedCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        assertEquals(0, advPreview.errors.size)
        assertEquals(4, advPreview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, advPreview.candidates[0].direction)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, advPreview.candidates[0].state)
        assertEquals(2500L, advPreview.candidates[0].amountPaise)
        assertEquals(TransactionDirection.CREDIT, advPreview.candidates[1].direction)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, advPreview.candidates[1].state)
        assertEquals(2500L, advPreview.candidates[1].amountPaise)
        assertEquals(TransactionDirection.CREDIT, advPreview.candidates[2].direction)
        assertEquals(100_00L, advPreview.candidates[2].amountPaise)
        assertEquals(TransactionDirection.DEBIT, advPreview.candidates[3].direction)
        assertEquals(100_00L, advPreview.candidates[3].amountPaise)
    }

    @Test
    fun crossCurrencySameMinorUnits_doNotCollideOnRrnOrFuzzyDedup_whileSameCurrencyMatches() {
        val dayMillis =
            LocalDate
                .of(2026, 3, 25)
                .atTime(12, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val existingUsd =
            FinancialTransaction(
                id = "sms_usd_1",
                sourceSmsId = "sms_usd_meta_1",
                occurredAtEpochMillis = dayMillis,
                amountPaise = 1000L,
                currencyCode = "USD",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "bank_hdfc_1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC",
                last4 = "1234",
                merchantRaw = "COFFEE SHOP",
                merchantNormalized = "coffee shop",
                merchantDisplayName = "Coffee Shop",
                paymentRail = PaymentRail.CARD,
                rrn = "999900001111",
                userOverridden = false,
                confidence = 0.95f,
            )

        val csv =
            "Date,Merchant,Amount,Currency,Account,RRN\n" +
                "2026-03-25,Coffee Shop,-10.00,USD,HDFC 1234,999900001111\n" +
                "2026-03-25,Coffee Shop,-10.00,INR,HDFC 1234,999900001111\n" +
                "2026-03-25,Coffee Shop,-1000,JPY,HDFC 1234,999900001111\n" +
                "2026-03-25,Coffee Shop,-10.00,EUR,HDFC 1234,\n" +
                "2026-03-25,Coffee Shop,-10.00,EUR,HDFC 1234,\n"

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "multi_currency.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(csv.toByteArray())),
                existingTransactions = listOf(existingUsd),
                zoneId = zoneId,
            )

        assertEquals(0, preview.errors.size)
        assertEquals(5, preview.candidates.size)
        assertEquals(CsvDuplicateMatchReason.RRN_MATCH, preview.candidates[0].duplicateReason)
        assertNull(preview.candidates[1].duplicateReason)
        assertTrue(preview.candidates[1].includeInImport)
        assertNull(preview.candidates[2].duplicateReason)
        assertTrue(preview.candidates[2].includeInImport)
        assertEquals(1000L, preview.candidates[2].amountPaise)
        assertNull(preview.candidates[3].duplicateReason)
        assertTrue(preview.candidates[3].includeInImport)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, preview.candidates[4].duplicateReason)
        assertFalse(preview.candidates[4].includeInImport)
    }

    @Test
    fun intraFileDuplicateIndexing_handlesEquivalenceEdgeCasesAndScalesLinearlyFor5000Rows() {
        val edgeCsv =
            "Date,Merchant,Amount,Currency,Account,RRN\n" +
                "2026-03-10 23:00:00,Metro Ride,-50.00,INR,HDFC 1234,\n" +
                "2026-03-11 10:00:00,Metro Ride,-50.00,INR,HDFC 1234,\n" +
                "2026-03-10 23:00:00,Metro Ride,+50.00,INR,HDFC 1234,\n" +
                "2026-03-10 23:00:00,Metro Ride,-55.00,INR,HDFC 1234,\n" +
                "2026-03-10 23:00:00,Metro Ride,-50.00,USD,HDFC 1234,\n" +
                "2026-03-10 23:00:00,Metro Ride,-50.00,INR,HDFC 1234,\n" +
                "2026-03-12 09:00:00,Vendor A,-200.00,INR,HDFC 1234,123456789012\n" +
                "2026-03-15 09:00:00,Vendor B,-200.00,INR,HDFC 1234,123456789012\n"

        val edgePreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "edge_dups.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(edgeCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        assertEquals(8, edgePreview.candidates.size)
        assertNull(edgePreview.candidates[0].duplicateReason)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, edgePreview.candidates[1].duplicateReason)
        assertNull(edgePreview.candidates[2].duplicateReason)
        assertNull(edgePreview.candidates[3].duplicateReason)
        assertNull(edgePreview.candidates[4].duplicateReason)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, edgePreview.candidates[5].duplicateReason)
        assertNull(edgePreview.candidates[6].duplicateReason)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, edgePreview.candidates[7].duplicateReason)

        val rowCount = 5_500
        val sb = StringBuilder(rowCount * 64)
        sb.append("Date,Merchant,Amount,Currency,Account,RRN\n")
        val startDate = LocalDate.of(2020, 1, 1)
        for (i in 0 until rowCount) {
            val day = startDate.plusDays((i / 3).toLong())
            val amount = if (i % 50 == 0) "-100.00" else "-${(i % 900) + 1}.00"
            val merchant = if (i % 50 == 0) "Daily Coffee" else "Merchant $i"
            sb.append("$day,$merchant,$amount,INR,HDFC 1234,\n")
        }
        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(sb.toString().toByteArray()))

        val startNanos = System.nanoTime()
        val scalePreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "large_statement.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(0, scalePreview.errors.size)
        assertEquals(rowCount, scalePreview.candidates.size)
        assertTrue("Expected fast near-linear preview for $rowCount rows, took ${elapsedMillis}ms", elapsedMillis < 10_000L)
    }

    @Test
    fun buildDryRunPreview_redactsAccountRunsInHeadersSampleRowsAndErrorReasons() {
        val acct = "1234567890123456"
        val csv =
            "TxnDate,AccountNo_$acct,Narration,Amount,ClosingBalance\n" +
                "2026-12-01,$acct,Rent Payment,-45000.00,987654.32\n" +
                "$acct,$acct,Bad Date Row,-100.00,987554.32\n"

        val records =
            Rfc4180StreamingCsvReader.readAll(
                ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)),
            )
        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "stmt_$acct.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertFalse(preview.fileName.contains(acct))
        assertTrue(preview.fileName.contains("··3456"))

        assertTrue(preview.headers.none { it.contains(acct) })
        assertTrue(preview.headers.any { it.contains("··3456") })

        assertEquals(2, preview.sampleRows.size)
        preview.sampleRows.forEach { row ->
            assertTrue("Expected no unredacted account number in sample row: $row", row.none { it.contains(acct) })
        }
        assertTrue(preview.sampleRows[0].any { it.contains("··3456") })

        assertEquals(1, preview.errors.size)
        val error = preview.errors.single()
        assertFalse(error.reason.contains(acct))
        assertTrue(error.reason.contains("··3456"))
        assertFalse(error.rawRow.contains(acct))

        // Parsing still operates on unredacted numeric values from records.
        assertEquals(1, preview.candidates.size)
        val candidate = preview.candidates.single()
        assertEquals(45000_00L, candidate.amountPaise)
        assertEquals(TransactionDirection.DEBIT, candidate.direction)
        assertEquals("Rent Payment", candidate.merchantDisplayName)

        val errorCsvOut = ByteArrayOutputStream()
        PassbookCsvImportEngine.writeErrorReportToStream(preview.errors, errorCsvOut)
        val exportedErrors = errorCsvOut.toString(StandardCharsets.UTF_8.name())
        assertFalse(exportedErrors.contains(acct))
    }

    @Test
    fun customHeaders_crDrDebitCreditAndDescription_doNotCollideOnDebitOrCredit() {
        val crDrCsv =
            "Date,Description,Amount,Cr/Dr\n" +
                "15/03/2026,Zomato Order,450.00,DR\n" +
                "16/03/2026,Salary Credit,50000.00,CR\n"

        val crDrPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "indian_bank.csv",
                records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(crDrCsv.toByteArray())),
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(CsvAmountMode.SINGLE_SIGNED, crDrPreview.mapping.amountMode)
        assertEquals(1, crDrPreview.mapping.merchantColumnIndex)
        assertEquals(2, crDrPreview.mapping.amountColumnIndex)
        assertEquals(3, crDrPreview.mapping.directionColumnIndex)
        assertNull(crDrPreview.mapping.debitColumnIndex)
        assertNull(crDrPreview.mapping.creditColumnIndex)
        assertEquals(2, crDrPreview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, crDrPreview.candidates[0].direction)
        assertEquals(TransactionDirection.CREDIT, crDrPreview.candidates[1].direction)

        val (_, debitCreditMapping) =
            PassbookCsvImportEngine.detectPresetAndMapping(
                listOf("Date", "Description", "Amount", "Debit/Credit"),
            )
        assertEquals(CsvAmountMode.SINGLE_SIGNED, debitCreditMapping.amountMode)
        assertEquals(3, debitCreditMapping.directionColumnIndex)
        assertNull(debitCreditMapping.debitColumnIndex)
        assertNull(debitCreditMapping.creditColumnIndex)

        val (_, descriptionOnlyMapping) =
            PassbookCsvImportEngine.detectPresetAndMapping(
                listOf("Date", "Description", "Balance"),
            )
        assertEquals(CsvAmountMode.SINGLE_SIGNED, descriptionOnlyMapping.amountMode)
        assertNull(descriptionOnlyMapping.debitColumnIndex)
        assertNull(descriptionOnlyMapping.creditColumnIndex)
        assertNull(descriptionOnlyMapping.amountColumnIndex)
    }

    @Test
    fun dateOrderInference_handlesUsMdyStatementsAndExplicitOverrides() {
        val usCsv =
            "Date,Merchant,Amount,Currency\n" +
                "03/07/2026,Whole Foods,-84.50,USD\n" +
                "03/25/2026,Trader Joes,-42.10,USD\n"
        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(usCsv.toByteArray()))

        val autoPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "us_bank.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = zoneId,
            )

        assertEquals(0, autoPreview.errors.size)
        assertEquals(2, autoPreview.candidates.size)
        val firstAutoDate = Instant.ofEpochMilli(autoPreview.candidates[0].occurredAtEpochMillis).atZone(zoneId).toLocalDate()
        val secondAutoDate = Instant.ofEpochMilli(autoPreview.candidates[1].occurredAtEpochMillis).atZone(zoneId).toLocalDate()
        assertEquals(LocalDate.of(2026, 3, 7), firstAutoDate)
        assertEquals(LocalDate.of(2026, 3, 25), secondAutoDate)

        val ambiguousCsv =
            "Date,Merchant,Amount\n" +
                "03/07/2026,Coffee,-5.00\n"
        val ambiguousRecords = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(ambiguousCsv.toByteArray()))
        val baseMapping = PassbookCsvImportEngine.detectPresetAndMapping(listOf("Date", "Merchant", "Amount")).second

        val dmyPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "ambiguous.csv",
                records = ambiguousRecords,
                existingTransactions = emptyList(),
                mappingOverride = baseMapping.copy(dateOrder = CsvDateOrder.DMY),
                zoneId = zoneId,
            )
        val mdyPreview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "ambiguous.csv",
                records = ambiguousRecords,
                existingTransactions = emptyList(),
                mappingOverride = baseMapping.copy(dateOrder = CsvDateOrder.MDY),
                zoneId = zoneId,
            )

        assertEquals(
            LocalDate.of(2026, 7, 3),
            Instant.ofEpochMilli(dmyPreview.candidates.single().occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )
        assertEquals(
            LocalDate.of(2026, 3, 7),
            Instant.ofEpochMilli(mdyPreview.candidates.single().occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )
    }

    @Test
    fun separateDebitCreditMode_ignoresInvertSign() {
        val splitCsv =
            "Txn Date,Narration,Withdrawal Amt,Deposit Amt\n" +
                "15/03/2026,Zomato,640.00,\n" +
                "16/03/2026,Salary,,50000.00\n"
        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(splitCsv.toByteArray()))
        val detected = PassbookCsvImportEngine.detectPresetAndMapping(records.first().fields).second

        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "split.csv",
                records = records,
                existingTransactions = emptyList(),
                mappingOverride = detected.copy(amountMode = CsvAmountMode.SEPARATE_DEBIT_CREDIT, invertSign = true),
                zoneId = zoneId,
            )

        assertEquals(2, preview.candidates.size)
        assertEquals(TransactionDirection.DEBIT, preview.candidates[0].direction)
        assertEquals(TransactionDirection.CREDIT, preview.candidates[1].direction)
    }

    @Test
    fun streamingCsvReader_enforcesColumnByteAndBufferedCharLimits() {
        val wideLine = "date,merchant,amount" + ",".repeat(200_000)
        var columnLimitThrown = false
        try {
            Rfc4180StreamingCsvReader.readAll(
                ByteArrayInputStream(wideLine.toByteArray(StandardCharsets.UTF_8)),
            )
        } catch (_: CsvInputLimitExceededException) {
            columnLimitThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for >128 columns", columnLimitThrown)

        val largeCell = "A".repeat(16_000)
        val largeCsv =
            buildString {
                append("Date,Merchant,Note\n")
                repeat(400) {
                    append("2026-12-01,")
                    append(largeCell)
                    append(',')
                    append(largeCell)
                    append(',')
                    append(largeCell)
                    append('\n')
                }
            }
        var sizeLimitThrown = false
        try {
            Rfc4180StreamingCsvReader.readAll(
                ByteArrayInputStream(largeCsv.toByteArray(StandardCharsets.UTF_8)),
            )
        } catch (_: CsvInputLimitExceededException) {
            sizeLimitThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for oversized CSV input", sizeLimitThrown)

        var boundedStreamThrown = false
        try {
            Rfc4180StreamingCsvReader.readAll(
                inputStream =
                    Rfc4180StreamingCsvReader.boundedInputStream(
                        inputStream = ByteArrayInputStream("a,b,c\n1,2,3\n".toByteArray(StandardCharsets.UTF_8)),
                        maxBytes = 8L,
                    ),
            )
        } catch (_: CsvInputLimitExceededException) {
            boundedStreamThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for boundedInputStream maxBytes", boundedStreamThrown)
    }

    @Test
    fun intraFileDedup_scalesLinearlyOnSameAmountSameDateRowsAndDetectsExactDuplicates() {
        val rowCount = 16_000
        val sb = StringBuilder(rowCount * 36)
        sb.append("Date,Merchant,Amount\n")
        for (i in 1..rowCount) {
            sb.append("2026-12-01,Shop_%05d,-100.00\n".format(i))
        }
        // Exact duplicate of the very first row at the end of a 16,000-row same-amount same-date bucket.
        sb.append("2026-12-01,Shop_00001,-100.00\n")

        val records = Rfc4180StreamingCsvReader.readAll(ByteArrayInputStream(sb.toString().toByteArray(StandardCharsets.UTF_8)))
        val startNanos = System.nanoTime()
        val preview =
            PassbookCsvImportEngine.buildDryRunPreview(
                fileName = "same_amount_large.csv",
                records = records,
                existingTransactions = emptyList(),
                zoneId = ZoneId.of("UTC"),
            )
        val elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L

        assertEquals(0, preview.errors.size)
        assertEquals(rowCount + 1, preview.candidates.size)
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, preview.candidates.last().duplicateReason)
        assertTrue("Expected linear-time preview for $rowCount same-amount rows, took ${elapsedMillis}ms", elapsedMillis < 10_000L)
    }
}
