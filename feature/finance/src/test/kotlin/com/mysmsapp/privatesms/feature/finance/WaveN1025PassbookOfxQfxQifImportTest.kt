@file:Suppress("LongMethod", "LargeClass", "TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN1025PassbookOfxQfxQifImportTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<android.app.Application>()
                val shadowPm = Shadows.shadowOf(app.packageManager)
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                shadowPm.addOrUpdateActivity(activityInfo)
                shadowPm.getInternalMutablePackageInfo(app.packageName)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testDispatcher = StandardTestDispatcher()
    private val zoneId = ZoneId.of("Asia/Kolkata")

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun formatSniffer_detectsOfxSgmlOfxXmlQfxQifAndCsvBySignatureAndExtension() {
        val sgmlBytes = "OFXHEADER:100\nDATA:OFXSGML\n<OFX>".toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.OFX_QFX,
            PassbookCsvImportEngine.sniffStatementFormat("download.txt", sgmlBytes),
        )

        val xmlBytes =
            "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<?OFX OFXHEADER=\"200\"?>\n<OFX></OFX>"
                .toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.OFX_QFX,
            PassbookCsvImportEngine.sniffStatementFormat("statement.xml", xmlBytes),
        )

        val qifBytes = "\uFEFF!Type:Bank\nD15/03/2026\nT-450.00\n^".toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.QIF,
            PassbookCsvImportEngine.sniffStatementFormat("export.txt", qifBytes),
        )

        val qifAccountBytes = "!Account\nNHDFC Savings 4321\nTBank\n^\n!Type:Bank\n".toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.QIF,
            PassbookCsvImportEngine.sniffStatementFormat("unknown.dat", qifAccountBytes),
        )

        val csvBytes = "Date,Merchant,Amount\n2026-03-15,Swiggy,-450.00\n".toByteArray(StandardCharsets.UTF_8)
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.CSV,
            PassbookCsvImportEngine.sniffStatementFormat("march.csv", csvBytes),
        )

        // Extension fallbacks when content lacks standard header
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.OFX_QFX,
            PassbookCsvImportEngine.sniffStatementFormat("bank.qfx", ByteArray(0)),
        )
        assertEquals(
            PassbookCsvImportEngine.StatementImportFormat.QIF,
            PassbookCsvImportEngine.sniffStatementFormat("bluecoins.qif", ByteArray(0)),
        )
    }

    @Test
    fun ofx1xSgml_parsesHeadersTransactionsMasksAcctIdAndBuildsScopedFitId() {
        val ofx1x =
            """
            OFXHEADER:100
            DATA:OFXSGML
            VERSION:102
            SECURITY:NONE
            ENCODING:USASCII
            CHARSET:1252

            <OFX>
            <SIGNONMSGSRSV1>
            <SONRS>
            <FI>
            <ORG>HDFC Bank
            </FI>
            </SONRS>
            </SIGNONMSGSRSV1>
            <BANKMSGSRSV1>
            <STMTTRNRS>
            <STMTRS>
            <CURDEF>INR
            <BANKACCTFROM>
            <BANKID>HDFC0001
            <ACCTID>50100123456789
            <ACCTTYPE>SAVINGS
            </BANKACCTFROM>
            <BANKTRANLIST>
            <STMTTRN>
            <TRNTYPE>POS
            <DTPOSTED>20260315103000[+5.5:IST]
            <TRNAMT>-450.50
            <FITID>20260315000001
            <NAME>BLUE TOKAI &amp; CO
            <MEMO>Card 4111222233334444 purchase
            </STMTTRN>
            <STMTTRN>
            <TRNTYPE>DIRECTDEP
            <DTPOSTED>20260316
            <TRNAMT>85000.00
            <FITID>20260316000002
            <NAME>ACME PAYROLL
            <CHECKNUM>1042
            </STMTTRN>
            <STMTTRN>
            <TRNTYPE>XFER
            <DTPOSTED>20260317090000Z
            <TRNAMT>-5000.00
            <FITID>20260317000003
            <NAME>CREDIT CARD BILL
            </STMTTRN>
            </BANKTRANLIST>
            </STMTRS>
            </STMTTRNRS>
            </BANKMSGSRSV1>
            </OFX>
            """.trimIndent()

        val loaded =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "acct_50100123456789.ofx",
                inputStream = ByteArrayInputStream(ofx1x.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )

        assertEquals(PassbookCsvImportEngine.StatementImportFormat.OFX_QFX, loaded.format)
        val preview = loaded.preview!!
        assertEquals(CsvImportSourcePreset.OFX_QFX, preview.detectedPreset)
        assertTrue(preview.detectedPreset.autoSkipsColumnMapping)
        assertFalse(preview.detectedPreset.supportsColumnMapping)
        assertFalse(preview.fileName.contains("50100123456789"))
        assertTrue(preview.fileName.contains("··6789"))
        assertEquals(3, preview.totalDataRows)
        assertEquals(3, preview.candidates.size)
        assertEquals(0, preview.errors.size)

        val first = preview.candidates[0]
        assertEquals(450_50L, first.amountPaise)
        assertEquals(TransactionDirection.DEBIT, first.direction)
        assertEquals("INR", first.currencyCode)
        assertEquals("HDFC Bank", first.institution)
        assertEquals(AccountKind.BANK_ACCOUNT, first.accountKind)
        assertEquals("6789", first.last4)
        assertFalse(first.accountId.contains("5010012345"))
        assertEquals(PaymentRail.CARD, first.paymentRail)
        assertEquals("BLUE TOKAI & CO", first.merchantRaw)
        assertNotNull(first.rrn)
        assertTrue(first.rrn!!.startsWith("ofx:"))
        assertFalse(first.note!!.contains("4111222233334444"))
        assertTrue(first.note!!.contains("··4444"))

        val second = preview.candidates[1]
        assertEquals(85000_00L, second.amountPaise)
        assertEquals(TransactionDirection.CREDIT, second.direction)
        assertEquals("Check #1042", second.note)
        assertNotEquals(first.rrn, second.rrn)

        val third = preview.candidates[2]
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, third.state)
        assertEquals(5000_00L, third.amountPaise)
    }

    @Test
    fun ofx2xXmlAndQfx_parsesCreditCardStatementAndEntityEscapes() {
        val qfx2x =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <?OFX OFXHEADER="200" VERSION="220" SECURITY="NONE" OLDFILEUID="NONE" NEWFILEUID="NONE"?>
            <OFX>
              <SIGNONMSGSRSV1>
                <SONRS>
                  <FI>
                    <ORG>ICICI Card</ORG>
                    <INTU.BID>12345</INTU.BID>
                  </FI>
                </SONRS>
              </SIGNONMSGSRSV1>
              <CREDITCARDMSGSRSV1>
                <CCSTMTTRNRS>
                  <CCSTMTRS>
                    <CURDEF>USD</CURDEF>
                    <CCACCTFROM>
                      <ACCTID>4532015112830366</ACCTID>
                    </CCACCTFROM>
                    <BANKTRANLIST>
                      <STMTTRN>
                        <TRNTYPE>DEBIT</TRNTYPE>
                        <DTPOSTED>20260318141500[-5:EST]</DTPOSTED>
                        <TRNAMT>-19.99</TRNAMT>
                        <FITID>CC-2026-0318-1</FITID>
                        <NAME>AT&amp;T Wireless</NAME>
                        <MEMO>Monthly plan &lt;auto&gt;</MEMO>
                      </STMTTRN>
                    </BANKTRANLIST>
                  </CCSTMTRS>
                </CCSTMTTRNRS>
              </CREDITCARDMSGSRSV1>
            </OFX>
            """.trimIndent()

        val loaded =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "icici.qfx",
                inputStream = ByteArrayInputStream(qfx2x.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )

        assertEquals(PassbookCsvImportEngine.StatementImportFormat.OFX_QFX, loaded.format)
        val preview = loaded.preview!!
        assertEquals(1, preview.candidates.size)
        val txn = preview.candidates.single()
        assertEquals("USD", txn.currencyCode)
        assertEquals(19_99L, txn.amountPaise)
        assertEquals(TransactionDirection.DEBIT, txn.direction)
        assertEquals(AccountKind.CREDIT_CARD, txn.accountKind)
        assertEquals(PaymentRail.CARD, txn.paymentRail)
        assertEquals("0366", txn.last4)
        assertEquals("AT&T Wireless", txn.merchantRaw)
        assertEquals("Monthly plan <auto>", txn.note)
    }

    @Test
    fun qif_infersDmyAndMdyDates_skipsInvst_andDetectsAmbiguousDates() {
        val qifDmy =
            """
            !Account
            NHDFC Bank 50100123456789
            TBank
            ^
            !Type:Bank
            D25/03/2026
            T-1,250.00
            PSwiggy Instamart
            MOrder for 998877665544
            LFood:Groceries
            N633512345678
            ^
            D26/03/2026
            T2500.00
            PClient Refund
            L[Savings Account]
            ^
            !Type:Invst
            D27/03/2026
            NBuy
            YINFY
            I1500
            Q10
            T15000.00
            ^
            """.trimIndent()

        val loadedDmy =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "bluecoins_dmy.qif",
                inputStream = ByteArrayInputStream(qifDmy.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )
        assertEquals(PassbookCsvImportEngine.StatementImportFormat.QIF, loadedDmy.format)
        val previewDmy = loadedDmy.preview!!
        assertEquals(CsvImportSourcePreset.QIF, previewDmy.detectedPreset)
        assertFalse(previewDmy.hasAmbiguousDates)
        assertEquals(2, previewDmy.candidates.size) // Invst record skipped
        val dmyFirst = previewDmy.candidates[0]
        assertEquals(
            LocalDate.of(2026, 3, 25),
            Instant.ofEpochMilli(dmyFirst.occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )
        assertEquals("6789", dmyFirst.last4)
        assertFalse(dmyFirst.institution.contains("50100123456789"))
        assertEquals("633512345678", dmyFirst.rrn)
        assertEquals("Food:Groceries", dmyFirst.categoryName)
        assertFalse(dmyFirst.note!!.contains("998877665544"))

        val dmySecond = previewDmy.candidates[1]
        assertEquals(TransactionDirection.CREDIT, dmySecond.direction)
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, dmySecond.state)

        // MDY with Quicken apostrophe year format
        val qifMdy =
            """
            !Type:CCard
            D03/25'26
            T-75.00
            PBlue Tokai
            ^
            """.trimIndent()
        val loadedMdy =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "quicken_mdy.qif",
                inputStream = ByteArrayInputStream(qifMdy.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )
        val previewMdy = loadedMdy.preview!!
        assertFalse(previewMdy.hasAmbiguousDates)
        assertEquals(AccountKind.CREDIT_CARD, previewMdy.candidates.single().accountKind)
        assertEquals(
            LocalDate.of(2026, 3, 25),
            Instant.ofEpochMilli(previewMdy.candidates.single().occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )

        // Ambiguous QIF dates (03/04/2026 could be 3 Apr or 4 Mar)
        val qifAmbiguous =
            """
            !Type:Bank
            D03/04/2026
            T-100.00
            PCoffee Shop
            ^
            """.trimIndent()
        val loadedAmb =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "ambiguous.qif",
                inputStream = ByteArrayInputStream(qifAmbiguous.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )
        val previewAmb = loadedAmb.preview!!
        assertTrue(previewAmb.hasAmbiguousDates)
        // Default Auto falls back to DMY -> 3 Apr 2026
        assertEquals(
            LocalDate.of(2026, 4, 3),
            Instant.ofEpochMilli(previewAmb.candidates.single().occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )
        // Switching to MDY -> 4 Mar 2026
        val recomputedMdy =
            PassbookCsvImportEngine.buildQifDryRunPreview(
                fileName = "ambiguous.qif",
                qifRecords = loadedAmb.qifRecords,
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                dateOrderOverride = CsvDateOrder.MDY,
                zoneId = zoneId,
            )
        assertTrue(recomputedMdy.hasAmbiguousDates)
        assertEquals(
            LocalDate.of(2026, 3, 4),
            Instant.ofEpochMilli(recomputedMdy.candidates.single().occurredAtEpochMillis).atZone(zoneId).toLocalDate(),
        )
    }

    @Test
    fun ofxReimport_flagsFitIdMatchAndSmsOverlapAndIntraFileDuplicates() {
        val smsOccurredAt =
            LocalDate
                .of(2026, 3, 16)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val existingSmsTxn =
            FinancialTransaction(
                id = "sms_101",
                sourceSmsId = "sms_101",
                accountId = "bank_account_hdfc_bank_6789",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "6789",
                state = FinancialTransactionState.POSTED_EXPENSE,
                rrn = null,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 320_00L,
                occurredAtEpochMillis = smsOccurredAt,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
                currencyCode = "INR",
            )

        val ofxPayload =
            """
            OFXHEADER:100
            DATA:OFXSGML
            <OFX>
            <SIGNONMSGSRSV1><SONRS><FI><ORG>HDFC Bank</FI></SONRS></SIGNONMSGSRSV1>
            <BANKMSGSRSV1><STMTTRNRS><STMTRS>
            <CURDEF>INR
            <BANKACCTFROM><ACCTID>999900006789<ACCTTYPE>SAVINGS</BANKACCTFROM>
            <BANKTRANLIST>
            <STMTTRN>
            <TRNTYPE>POS
            <DTPOSTED>20260315
            <TRNAMT>-450.00
            <FITID>FIT-UNIQUE-1
            <NAME>BLUE TOKAI
            </STMTTRN>
            <STMTTRN>
            <TRNTYPE>POS
            <DTPOSTED>20260315
            <TRNAMT>-450.00
            <FITID>FIT-UNIQUE-1
            <NAME>BLUE TOKAI
            </STMTTRN>
            <STMTTRN>
            <TRNTYPE>DEBIT
            <DTPOSTED>20260316
            <TRNAMT>-320.00
            <FITID>FIT-SMS-2
            <NAME>SWIGGY BANGALORE
            </STMTTRN>
            </BANKTRANLIST>
            </STMTRS></STMTTRNRS></BANKMSGSRSV1>
            </OFX>
            """.trimIndent()

        val initialIndex =
            PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(listOf(existingSmsTxn), zoneId)
        val firstRun =
            PassbookCsvImportEngine
                .parseAndBuildDryRunPreview(
                    fileName = "statement.ofx",
                    inputStream = ByteArrayInputStream(ofxPayload.toByteArray(StandardCharsets.UTF_8)),
                    existingIndex = initialIndex,
                    zoneId = zoneId,
                ).preview!!

        assertEquals(3, firstRun.candidates.size)
        // Row 1: fresh
        assertNull(firstRun.candidates[0].duplicateReason)
        assertTrue(firstRun.candidates[0].includeInImport)
        // Row 2: intra-file duplicate via identical FITID
        assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, firstRun.candidates[1].duplicateReason)
        assertFalse(firstRun.candidates[1].includeInImport)
        // Row 3: fuzzy 24h overlap with SMS transaction
        assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, firstRun.candidates[2].duplicateReason)
        assertFalse(firstRun.candidates[2].includeInImport)

        // Simulate committing row 1 and re-importing the same OFX file
        val committedFirst =
            FinancialTransaction(
                id = "${IMPORTED_CSV_ID_PREFIX}batch1:1",
                sourceSmsId = "${IMPORTED_CSV_ID_PREFIX}batch1:1",
                accountId = firstRun.candidates[0].accountId,
                institution = firstRun.candidates[0].institution,
                accountKind = firstRun.candidates[0].accountKind,
                last4 = firstRun.candidates[0].last4,
                state = firstRun.candidates[0].state,
                rrn = firstRun.candidates[0].rrn,
                merchantRaw = firstRun.candidates[0].merchantRaw,
                merchantNormalized = firstRun.candidates[0].merchantNormalized,
                merchantDisplayName = firstRun.candidates[0].merchantDisplayName,
                amountPaise = firstRun.candidates[0].amountPaise,
                occurredAtEpochMillis = firstRun.candidates[0].occurredAtEpochMillis,
                paymentRail = firstRun.candidates[0].paymentRail,
                direction = firstRun.candidates[0].direction,
                currencyCode = firstRun.candidates[0].currencyCode,
            )
        val reimportIndex =
            PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(
                listOf(existingSmsTxn, committedFirst),
                zoneId,
            )
        val secondRun =
            PassbookCsvImportEngine
                .parseAndBuildDryRunPreview(
                    fileName = "statement.ofx",
                    inputStream = ByteArrayInputStream(ofxPayload.toByteArray(StandardCharsets.UTF_8)),
                    existingIndex = reimportIndex,
                    zoneId = zoneId,
                ).preview!!

        // Row 1 now deterministically matches via scoped FITID in RRN index
        assertEquals(CsvDuplicateMatchReason.RRN_MATCH, secondRun.candidates[0].duplicateReason)
        assertFalse(secondRun.candidates[0].includeInImport)
        assertEquals(0, secondRun.selectedToImportCount)
    }

    @Test
    fun malformedOfxAndQif_reportPerRowErrorsAndExportRedactedErrorReport() {
        val malformedOfx =
            """
            OFXHEADER:100
            <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><BANKTRANLIST>
            <STMTTRN>
            <DTPOSTED>NOTADATE
            <TRNAMT>-100.00
            <NAME>Account 1234567890123456 charge
            </STMTTRN>
            <STMTTRN>
            <DTPOSTED>20260315
            <TRNAMT>0.00
            <NAME>Zero Amount
            </STMTTRN>
            <STMTTRN>
            <DTPOSTED>20260315
            <TRNAMT>-250.00
            <NAME>Valid Cafe
            </STMTTRN>
            </BANKTRANLIST></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
            """.trimIndent()

        val loaded =
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "broken.ofx",
                inputStream = ByteArrayInputStream(malformedOfx.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                zoneId = zoneId,
            )
        val preview = loaded.preview!!
        assertEquals(3, preview.totalDataRows)
        assertEquals(1, preview.candidates.size)
        assertEquals(2, preview.errors.size)

        val reportOut = ByteArrayOutputStream()
        val written = PassbookCsvImportEngine.writeErrorReportToStream(preview.errors, reportOut)
        assertEquals(2, written)
        val reportCsv = reportOut.toString(StandardCharsets.UTF_8.name())
        assertFalse(reportCsv.contains("1234567890123456"))
        assertTrue(reportCsv.contains("··3456"))
    }

    @Test
    fun limits_enforcesMaxBytesAndMaxRowsOnOfxAndQifStreams() {
        // Test row cap on OFX
        val threeTxnsOfx =
            """
            OFXHEADER:100
            <OFX><BANKTRANLIST>
            <STMTTRN><DTPOSTED>20260315<TRNAMT>-10<NAME>A</STMTTRN>
            <STMTTRN><DTPOSTED>20260316<TRNAMT>-20<NAME>B</STMTTRN>
            <STMTTRN><DTPOSTED>20260317<TRNAMT>-30<NAME>C</STMTTRN>
            </BANKTRANLIST></OFX>
            """.trimIndent()
        var ofxLimitThrown = false
        try {
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "many.ofx",
                inputStream = ByteArrayInputStream(threeTxnsOfx.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                limits = PassbookCsvImportEngine.StatementImportLimits(maxRows = 2),
            )
        } catch (_: CsvInputLimitExceededException) {
            ofxLimitThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for OFX row cap", ofxLimitThrown)

        // Test row cap on QIF
        val threeTxnsQif =
            "!Type:Bank\nD15/03/2026\nT-10\nPA\n^\nD16/03/2026\nT-20\nPB\n^\nD17/03/2026\nT-30\nPC\n^\n"
        var qifLimitThrown = false
        try {
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "many.qif",
                inputStream = ByteArrayInputStream(threeTxnsQif.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                limits = PassbookCsvImportEngine.StatementImportLimits(maxRows = 2),
            )
        } catch (_: CsvInputLimitExceededException) {
            qifLimitThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for QIF row cap", qifLimitThrown)

        // Test byte cap on OFX
        var byteLimitThrown = false
        try {
            PassbookCsvImportEngine.parseAndBuildDryRunPreview(
                fileName = "huge.ofx",
                inputStream = ByteArrayInputStream(threeTxnsOfx.toByteArray(StandardCharsets.UTF_8)),
                existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex(),
                limits = PassbookCsvImportEngine.StatementImportLimits(maxBytes = 64L),
            )
        } catch (_: CsvInputLimitExceededException) {
            byteLimitThrown = true
        }
        assertTrue("Expected CsvInputLimitExceededException for OFX byte cap", byteLimitThrown)
    }

    @Test
    fun viewModel_ofxAndQifSkipMapping_commitUndo_andFileTooLargeLeavesNoPartialState() =
        runTest(testDispatcher) {
            val referenceMillis =
                LocalDate
                    .of(2026, 3, 20)
                    .atTime(12, 0)
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            val csvStore = InMemoryPassbookCsvImportStore()
            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = referenceMillis,
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = csvStore,
                )
            advanceUntilIdle()

            val ofxPayload =
                """
                OFXHEADER:100
                DATA:OFXSGML
                <OFX>
                <SIGNONMSGSRSV1><SONRS><FI><ORG>HDFC Bank</FI></SONRS></SIGNONMSGSRSV1>
                <BANKMSGSRSV1><STMTTRNRS><STMTRS>
                <CURDEF>INR
                <BANKACCTFROM><ACCTID>50100123454321<ACCTTYPE>SAVINGS</BANKACCTFROM>
                <BANKTRANLIST>
                <STMTTRN><TRNTYPE>POS<DTPOSTED>20260315<TRNAMT>-450.00<FITID>FIT-1<NAME>Blue Tokai</STMTTRN>
                <STMTTRN><TRNTYPE>POS<DTPOSTED>20260316<TRNAMT>-550.00<FITID>FIT-2<NAME>Swiggy</STMTTRN>
                </BANKTRANLIST>
                </STMTRS></STMTTRNRS></BANKMSGSRSV1>
                </OFX>
                """.trimIndent()

            vm.openCsvImportSheet()
            vm.loadCsvForImport("march.ofx") {
                ByteArrayInputStream(ofxPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            // Skips COLUMN_MAPPING and opens PREVIEW directly
            assertEquals(CsvImportWizardStep.PREVIEW, vm.uiState.value.csvImportState.step)
            assertEquals(
                CsvImportSourcePreset.OFX_QFX,
                vm.uiState.value.csvImportState.preview
                    ?.detectedPreset,
            )

            // Guard: returnToCsvColumnMapping is a no-op for OFX_QFX
            vm.returnToCsvColumnMapping()
            assertEquals(CsvImportWizardStep.PREVIEW, vm.uiState.value.csvImportState.step)

            // Commit batch
            vm.confirmCsvImportCommit()
            advanceUntilIdle()
            val commitResult = vm.uiState.value.csvImportState.lastCommitResult!!
            assertEquals(CsvImportSourcePreset.OFX_QFX, commitResult.batch.sourcePreset)
            assertEquals(2, commitResult.batch.importedCount)
            assertEquals(1000_00L, vm.uiState.value.summary.netSpendPaise)

            // Re-import same OFX -> all entries flagged as probable duplicates and excluded by default
            vm.loadCsvForImport("march.ofx") {
                ByteArrayInputStream(ofxPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()
            val reimportPreview = vm.uiState.value.csvImportState.preview!!
            assertEquals(2, reimportPreview.probableDuplicateCount)
            assertEquals(0, reimportPreview.selectedToImportCount)

            // Undo removes all imported rows cleanly
            vm.undoCsvImportBatch(commitResult.batch.batchId)
            advanceUntilIdle()
            assertEquals(0, vm.uiState.value.summary.settledActivity.size)
            assertEquals(0, csvStore.recentBatches.first().size)

            // QIF with ambiguous dates updates preview when dateOrder changes
            val qifPayload = "!Type:Bank\nD03/04/2026\nT-200.00\nPCafe\n^\n"
            vm.loadCsvForImport("amb.qif") {
                ByteArrayInputStream(qifPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()
            assertEquals(CsvImportWizardStep.PREVIEW, vm.uiState.value.csvImportState.step)
            assertEquals(
                CsvImportSourcePreset.QIF,
                vm.uiState.value.csvImportState.preview
                    ?.detectedPreset,
            )
            assertTrue(
                vm.uiState.value.csvImportState.preview
                    ?.hasAmbiguousDates == true,
            )

            vm.updateCsvColumnMapping(CsvColumnMapping(dateOrder = CsvDateOrder.MDY))
            advanceUntilIdle()
            val updatedQifPreview = vm.uiState.value.csvImportState.preview!!
            assertEquals(CsvDateOrder.MDY, updatedQifPreview.mapping.dateOrder)
            assertEquals(
                LocalDate.of(2026, 3, 4),
                Instant
                    .ofEpochMilli(updatedQifPreview.candidates.single().occurredAtEpochMillis)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate(),
            )

            // Oversized stream (> 16 MiB) fails cleanly with FileTooLarge and leaves no partial state
            val oversizedStream =
                object : InputStream() {
                    private val header = "OFXHEADER:100\n<OFX>".toByteArray(StandardCharsets.UTF_8)
                    private var emitted = 0L

                    override fun read(): Int {
                        if (emitted < header.size) {
                            return header[emitted++.toInt()].toInt() and 0xFF
                        }
                        emitted++
                        return ' '.code
                    }
                }
            vm.loadCsvForImport("oversized.ofx") { oversizedStream }
            advanceUntilIdle()
            assertEquals(CsvImportFeedback.FileTooLarge, vm.uiState.value.csvImportState.feedback)
            assertTrue(vm.cachedCsvImportRecords.isEmpty())
            assertTrue(vm.cachedQifImportRecords.isEmpty())
        }

    @Test
    fun composeUi_showsSupportedFormats_hidesEditMappingForOfxAndQif_andShowsQifDateOrderToggle() {
        val candidate =
            CsvParsedRowCandidate(
                lineNumber = 2,
                occurredAtEpochMillis =
                    LocalDate
                        .of(2026, 4, 3)
                        .atStartOfDay(zoneId)
                        .toInstant()
                        .toEpochMilli(),
                merchantRaw = "Cafe",
                merchantNormalized = "cafe",
                merchantDisplayName = "Cafe",
                amountPaise = 200_00L,
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                currencyCode = "INR",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "4321",
                accountId = "bank_account_hdfc_bank_4321",
                paymentRail = PaymentRail.NEFT,
            )

        var selectedMapping: CsvColumnMapping? = null
        val qifAmbiguousPreview =
            CsvImportDryRunPreview(
                fileName = "ambiguous.qif",
                detectedPreset = CsvImportSourcePreset.QIF,
                headers = emptyList(),
                sampleRows = emptyList(),
                mapping = CsvColumnMapping(dateOrder = CsvDateOrder.AUTO),
                totalDataRows = 1,
                candidates = listOf(candidate),
                errors = emptyList(),
                hasAmbiguousDates = true,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.PREVIEW,
                            preview = qifAmbiguousPreview,
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = { selectedMapping = it },
                    onProceedToPreview = {},
                    onReturnToMapping = {},
                    onToggleDuplicateInclusion = { _, _ -> },
                    onConfirmCommit = {},
                    onUndoBatch = {},
                    onExportErrorReport = {},
                    onDismissFeedback = {},
                )
            }
        }

        // Shows supported formats (CSV, OFX, QFX, QIF)
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.SUPPORTED_FORMATS_LABEL)
            .assertIsDisplayed()
            .assertTextContains("CSV, OFX, QFX, QIF", substring = true)

        // Hides EDIT_MAPPING_BUTTON for QIF preview
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag(PassbookCsvImportTestTags.EDIT_MAPPING_BUTTON)
                .fetchSemanticsNodes()
                .size,
        )

        // Shows QIF date-order toggle for ambiguous QIF dates and updates mapping when clicked
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.dateOrderChip(CsvDateOrder.MDY))
            .assertIsDisplayed()
            .performClick()
        assertEquals(CsvDateOrder.MDY, selectedMapping?.dateOrder)
    }
}
