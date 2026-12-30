package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookPdfExportViewModelTest {
    @Test
    fun `exportPdfToStream writes valid PDF with overrides and updates PDF success feedback`() {
        val authManager = unlockedAuthManager()
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-1",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs. 750.00 debited from A/c XX4321 to SRI LAKSHMI KIRANA on 10-03-2026. UPI Ref 412345678901.",
                        timestampEpochMillis = 1_773_100_800_000L,
                    ),
                ),
            )
        }
        ShadowLooper.idleMainLooper()
        val txnId =
            viewModel.uiState.value.summary.settledActivity
                .first()
                .id
        viewModel.setCategoryOverride(txnId, PassbookExpenseCategory.FOOD_AND_DINING)
        ShadowLooper.idleMainLooper()

        val out = ByteArrayOutputStream()
        viewModel.exportPdfToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { out }
        ShadowLooper.idleMainLooper()

        val pdf = out.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected %PDF-1.4 output", pdf.startsWith("%PDF-1.4\n"))
        assertTrue("Expected overridden category in PDF", pdf.contains("Food & Dining"))
        val state = viewModel.uiState.value
        assertFalse(state.isExportingCsv)
        assertNull(state.activeExportFormat)
        assertEquals(
            PassbookCsvExportFeedback.Success(
                exportedCount = 1,
                scope = PassbookCsvExportScope.ACTIVE_FILTERED,
                format = PassbookExportFormat.PDF,
            ),
            state.csvExportFeedback,
        )
    }

    @Test
    fun `exportPdfToStream aborts cleanly when finance lock is active without opening stream`() {
        val authManager = FinanceAuthSessionManager()
        authManager.setFinanceLockEnabled(true)
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = Dispatchers.Unconfined,
            )
        var streamOpened = false
        viewModel.exportPdfToStream(PassbookCsvExportScope.FULL_SETTLED) {
            streamOpened = true
            ByteArrayOutputStream()
        }
        ShadowLooper.idleMainLooper()

        assertFalse("Stream must not open when finance lock is active", streamOpened)
        assertFalse(viewModel.uiState.value.isExportingCsv)
        assertNull(viewModel.uiState.value.csvExportFeedback)
    }

    @Test
    fun `exportPdfToStream aborts cleanly when finance locks mid-flight before writing`() {
        val authManager = unlockedAuthManager()
        val ioDispatcher = StandardTestDispatcher()
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = ioDispatcher,
            )
        var streamOpened = false
        val out = ByteArrayOutputStream()
        viewModel.exportPdfToStream(PassbookCsvExportScope.ACTIVE_FILTERED) {
            streamOpened = true
            out
        }
        assertTrue(viewModel.uiState.value.isExportingCsv)
        assertEquals(PassbookExportFormat.PDF, viewModel.uiState.value.activeExportFormat)

        authManager.setFinanceLockEnabled(true)
        authManager.lockSession()
        ioDispatcher.scheduler.advanceUntilIdle()
        ShadowLooper.idleMainLooper()

        assertFalse("Stream must not open after mid-flight lock", streamOpened)
        assertEquals("Zero bytes should be written when aborted", 0, out.size())
        assertFalse("Loading state must clear after abort", viewModel.uiState.value.isExportingCsv)
        assertNull(viewModel.uiState.value.activeExportFormat)
        assertNull(viewModel.uiState.value.csvExportFeedback)
    }

    @Test
    fun `exportPdfToStream sets PdfOpenFileError when stream opener returns null`() {
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = unlockedAuthManager(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-open-err",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs. 250.00 debited from A/c XX4321 to LOCAL STORE on 10-03-2026. UPI Ref 412345678902.",
                        timestampEpochMillis = 1_773_100_800_000L,
                    ),
                ),
            )
        }
        ShadowLooper.idleMainLooper()

        viewModel.exportPdfToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { null }
        ShadowLooper.idleMainLooper()

        val state = viewModel.uiState.value
        assertFalse(state.isExportingCsv)
        assertEquals(PassbookCsvExportFeedback.PdfOpenFileError, state.csvExportFeedback)
    }

    @Test
    fun `exportPdfToStream catches IOException and sets PdfFailed without leaking raw message`() {
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = unlockedAuthManager(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-io-err",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs. 250.00 debited from A/c XX4321 to LOCAL STORE on 10-03-2026. UPI Ref 412345678903.",
                        timestampEpochMillis = 1_773_100_800_000L,
                    ),
                ),
            )
        }
        ShadowLooper.idleMainLooper()

        viewModel.exportPdfToStream(PassbookCsvExportScope.FULL_SETTLED) {
            throw IOException("EACCES /data/private/secret.db")
        }
        ShadowLooper.idleMainLooper()

        val state = viewModel.uiState.value
        assertFalse(state.isExportingCsv)
        assertEquals(PassbookCsvExportFeedback.PdfFailed, state.csvExportFeedback)
        assertFalse(state.csvExportFeedbackMessage.orEmpty().contains("EACCES"))
    }

    @Test
    fun `CreatePassbookExportDocumentContract builds ACTION_CREATE_DOCUMENT with dynamic MIME types`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val contract = CreatePassbookExportDocumentContract()

        val csvIntent =
            contract.createIntent(
                context,
                CreatePassbookExportDocumentRequest(
                    format = PassbookExportFormat.CSV,
                    fileName = "privatesms-passbook.csv",
                ),
            )
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, csvIntent.action)
        assertEquals("text/csv", csvIntent.type)
        assertEquals("privatesms-passbook.csv", csvIntent.getStringExtra(Intent.EXTRA_TITLE))

        val pdfIntent =
            contract.createIntent(
                context,
                CreatePassbookExportDocumentRequest(
                    format = PassbookExportFormat.PDF,
                    fileName = "privatesms-passbook-march-2026.pdf",
                ),
            )
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, pdfIntent.action)
        assertEquals("application/pdf", pdfIntent.type)
        assertEquals("privatesms-passbook-march-2026.pdf", pdfIntent.getStringExtra(Intent.EXTRA_TITLE))
    }

    @Test
    fun `exportCsvToStream and exportPdfToStream preserve built-in manualCashCategories and custom override precedence`() {
        val viewModel =
            PassbookViewModel(
                initialReferenceTimeMillis = 1_773_100_800_000L,
                financeAuthSessionManager = unlockedAuthManager(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        val customPets = (viewModel.addCustomCategory("Pet Care") as PassbookCustomCategoryCreateResult.Created).category
        viewModel.upsertManualCashExpenseWithCategoryKey(
            expense =
                ManualCashExpense(
                    id = "cash_built_in",
                    merchantName = "Corner Hardware",
                    amountPaise = 42_000L,
                    occurredAtEpochMillis = 1_773_100_800_000L,
                ),
            categoryKey = PassbookCategoryKey.of(PassbookExpenseCategory.TRAVEL),
        )
        viewModel.upsertManualCashExpenseWithCategoryKey(
            expense =
                ManualCashExpense(
                    id = "cash_custom",
                    merchantName = "Local Groomer",
                    amountPaise = 31_000L,
                    occurredAtEpochMillis = 1_773_100_800_000L,
                ),
            categoryKey = customPets.key,
        )
        ShadowLooper.idleMainLooper()

        val csvOut = ByteArrayOutputStream()
        viewModel.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { csvOut }
        ShadowLooper.idleMainLooper()
        val csv = csvOut.toString(StandardCharsets.UTF_8.name())
        assertTrue("Expected built-in manual cash Travel category in CSV:\n$csv", csv.contains("Corner Hardware,Travel,"))
        assertTrue("Expected custom manual cash Pet Care category in CSV:\n$csv", csv.contains("Local Groomer,Pet Care,"))
        assertFalse("Must not misclassify manual cash as Other in CSV:\n$csv", csv.contains("Corner Hardware,Other,"))

        val pdfOut = ByteArrayOutputStream()
        viewModel.exportPdfToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { pdfOut }
        ShadowLooper.idleMainLooper()
        val pdf = pdfOut.toString(StandardCharsets.ISO_8859_1.name())
        assertTrue("Expected %PDF-1.4 output", pdf.startsWith("%PDF-1.4\n"))
        assertTrue("Expected built-in manual cash Travel breakdown in PDF", pdf.contains("Travel - INR 420.00"))
        assertTrue("Expected custom manual cash Pet Care breakdown in PDF", pdf.contains("Pet Care - INR 310.00"))
        assertFalse("Must not misclassify manual cash as Other in PDF", pdf.contains("Other - INR"))
    }
}

private fun unlockedAuthManager(): FinanceAuthSessionManager =
    FinanceAuthSessionManager().apply {
        setFinanceLockEnabled(false)
        unlockWithBiometricSuccess()
    }
