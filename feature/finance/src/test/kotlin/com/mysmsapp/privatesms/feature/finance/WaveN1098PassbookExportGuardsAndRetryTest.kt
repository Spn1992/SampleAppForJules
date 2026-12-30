package com.mysmsapp.privatesms.feature.finance

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1098PassbookExportGuardsAndRetryTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun exportStatementToStream_shortCircuitsEmptySelectionBeforeOpeningStream() {
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = unlockedAuthManager(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        var streamOpened = false
        viewModel.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) {
            streamOpened = true
            ByteArrayOutputStream()
        }
        ShadowLooper.idleMainLooper()

        assertFalse("openOutputStream must not be called for empty ACTIVE_FILTERED CSV export", streamOpened)
        assertFalse(viewModel.uiState.value.isExportingCsv)
        assertNull(viewModel.uiState.value.activeExportFormat)
        assertEquals(PassbookCsvExportFeedback.EmptySelection, viewModel.uiState.value.csvExportFeedback)

        viewModel.dismissCsvExportFeedback()
        viewModel.exportPdfToStream(PassbookCsvExportScope.FULL_SETTLED) {
            streamOpened = true
            ByteArrayOutputStream()
        }
        ShadowLooper.idleMainLooper()

        assertFalse("openOutputStream must not be called for empty FULL_SETTLED PDF export", streamOpened)
        assertEquals(PassbookCsvExportFeedback.EmptySelection, viewModel.uiState.value.csvExportFeedback)
    }

    @Test
    fun exportStatementToStream_shortCircuitsWhenActiveFilterMatchesZeroOfFullSettled() {
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = unlockedAuthManager(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking {
            viewModel.ingestMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms-1",
                        senderAddress = "AX-HDFCBK",
                        body = "Rs. 400.00 debited from A/c XX4321 to COFFEE HOUSE on 10-03-2026. UPI Ref 412345678911.",
                        timestampEpochMillis = 1_773_100_800_000L,
                    ),
                ),
            )
        }
        ShadowLooper.idleMainLooper()
        viewModel.setSearchQuery("NON_EXISTENT_MERCHANT_XYZ")
        ShadowLooper.idleMainLooper()
        assertEquals(0, viewModel.uiState.value.filteredSettledActivityCount)

        var streamOpened = false
        viewModel.exportPdfToStream(PassbookCsvExportScope.ACTIVE_FILTERED) {
            streamOpened = true
            ByteArrayOutputStream()
        }
        ShadowLooper.idleMainLooper()

        assertFalse("openOutputStream must not be called when active filter matches zero transactions", streamOpened)
        assertEquals(PassbookCsvExportFeedback.EmptySelection, viewModel.uiState.value.csvExportFeedback)
    }

    @Test
    fun reportCsvExportPickerUnavailable_updatesFeedbackWhenUnlockedAndIgnoresWhenLocked() {
        val authManager = FinanceAuthSessionManager()
        authManager.setFinanceLockEnabled(true)
        val viewModel =
            PassbookViewModel(
                financeAuthSessionManager = authManager,
                ioDispatcher = Dispatchers.Unconfined,
            )

        viewModel.reportCsvExportPickerUnavailable()
        assertNull("Locked vault must not emit picker unavailable feedback", viewModel.uiState.value.csvExportFeedback)

        authManager.unlockWithBiometricSuccess()
        ShadowLooper.idleMainLooper()
        viewModel.reportCsvExportPickerUnavailable()
        assertFalse(viewModel.uiState.value.isExportingCsv)
        assertNull(viewModel.uiState.value.activeExportFormat)
        assertEquals(PassbookCsvExportFeedback.PickerUnavailable, viewModel.uiState.value.csvExportFeedback)
    }

    @Test
    fun exportDialog_preselectsFullSettledWhenFilteredIsZeroAndDisablesConfirmAtZeroCount() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCsvExportDialog(
                    filteredCount = 0,
                    fullSettledCount = 4,
                    onDismiss = {},
                    onConfirm = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_scope_full_settled").assertIsSelected()
        composeRule.onNodeWithTag("passbook_export_scope_active_filtered").assertIsNotSelected()
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").assertIsEnabled()
        composeRule.onNodeWithTag("passbook_export_empty_scope_helper").assertDoesNotExist()

        composeRule.onNodeWithTag("passbook_export_scope_active_filtered").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_scope_active_filtered").assertIsSelected()
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("passbook_export_empty_scope_helper").assertIsDisplayed()
    }

    @Test
    fun exportDialog_disablesConfirmAndShowsHelperWhenBothScopesAreZero() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCsvExportDialog(
                    filteredCount = 0,
                    fullSettledCount = 0,
                    onDismiss = {},
                    onConfirm = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("passbook_export_empty_scope_helper").assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_export_scope_full_settled").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").assertIsNotEnabled()
        composeRule.onNodeWithTag("passbook_export_empty_scope_helper").assertIsDisplayed()
    }

    @Test
    fun exportPendingState_survivesRecreationViaRememberSaveable_andCompletesExport() {
        val restorationTester = StateRestorationTester(composeRule)
        val registry = DeferredActivityResultRegistry()
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        var capturedScope: PassbookCsvExportScope? = null
        var capturedFormat: PassbookExportFormat? = null
        val state =
            PassbookUiState.empty().copy(
                showExportCsvDialog = true,
                fullSettledExportCount = 5,
            )

        restorationTester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    PassbookScreen(
                        state = state,
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = {},
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                        onConfirmExportToStream = { scope, format, _ ->
                            capturedScope = scope
                            capturedFormat = format
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("passbook_export_format_pdf").performClick()
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertNotNull("Expected SAF create-document launch", registry.lastRequestCode)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val tempFile = File.createTempFile("restore_export_", ".pdf", composeRule.activity.cacheDir)
        try {
            registry.dispatchLastResult(Uri.fromFile(tempFile))
            composeRule.waitForIdle()

            assertEquals(PassbookCsvExportScope.FULL_SETTLED, capturedScope)
            assertEquals(PassbookExportFormat.PDF, capturedFormat)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun allFourSafPickers_catchActivityNotFoundExceptionAndReportPickerUnavailable() {
        val throwingOwner = throwingActivityResultRegistryOwner()
        var pickerUnavailableCallbacks = 0
        val screenState =
            androidx.compose.runtime.mutableStateOf(
                PassbookUiState.empty().copy(
                    showExportCsvDialog = true,
                    fullSettledExportCount = 2,
                ),
            )
        val reportCallback = androidx.compose.runtime.mutableStateOf<(() -> Unit)?>(null)

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides throwingOwner) {
                MySmsTheme {
                    PassbookScreen(
                        state = screenState.value,
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = {},
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                        onReportCsvExportPickerUnavailable = reportCallback.value,
                    )
                }
            }
        }

        // 1) Statement export picker (createCsvDocumentLauncher) with local fallback banner
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_csv_export_feedback").assertIsDisplayed()
        composeRule
            .onNodeWithText("No file picker app is available on this device.", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule.onNodeWithTag("passbook_csv_export_feedback_retry").assertIsDisplayed()

        // 2 & 3) CSV import picker & template download
        reportCallback.value = { pickerUnavailableCallbacks += 1 }
        screenState.value = csvImportHomeState()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.PICK_FILE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.TEMPLATE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, pickerUnavailableCallbacks)

        // 4) Error report export picker
        screenState.value = csvImportResultWithErrorsState()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.EXPORT_ERRORS_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(3, pickerUnavailableCallbacks)
    }

    @Test
    fun exportFeedbackBanner_rendersErrorSeverityWithRetryAndInfoSeverityWithoutRetry() {
        var dismissClicks = 0
        var requestExportClicks = 0
        val errorVariants = exportErrorFeedbackVariants()
        val feedbackState =
            androidx.compose.runtime.mutableStateOf<PassbookCsvExportFeedback?>(errorVariants.first().first)

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = PassbookUiState.empty().copy(csvExportFeedback = feedbackState.value),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onRequestExportCsv = { requestExportClicks += 1 },
                    onDismissCsvExportFeedback = { dismissClicks += 1 },
                )
            }
        }

        errorVariants.forEachIndexed { index, (feedback, expectedMessage) ->
            feedbackState.value = feedback
            composeRule.waitForIdle()
            assertErrorExportBannerAndClickRetry(expectedMessage)
            assertEquals(index + 1, dismissClicks)
            assertEquals(index + 1, requestExportClicks)
        }

        feedbackState.value =
            PassbookCsvExportFeedback.Success(
                exportedCount = 3,
                scope = PassbookCsvExportScope.FULL_SETTLED,
                format = PassbookExportFormat.CSV,
            )
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Exported 3 settled transactions to unencrypted CSV (All settled transactions).")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("passbook_csv_export_feedback_retry").assertDoesNotExist()
    }

    @Test
    fun exportDocumentResult_whenScopeIsMissing_surfacesRecoverableErrorBannerInsteadOfDroppingUri() {
        val registry = DeferredActivityResultRegistry()
        val registryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = registry
            }
        var exportInvoked = false
        val screenState =
            androidx.compose.runtime.mutableStateOf(
                PassbookUiState.empty().copy(
                    showExportCsvDialog = true,
                    fullSettledExportCount = 2,
                ),
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    PassbookScreen(
                        state = screenState.value,
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = {},
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                        onConfirmExportToStream = { _, _, _ -> exportInvoked = true },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("passbook_export_csv_confirm_btn").performClick()
        composeRule.waitForIdle()

        // Simulate pendingCsvScopeName being cleared before the picker result returns (e.g. vault locked then unlocked).
        screenState.value = screenState.value.copy(showExportCsvDialog = false, isFinanceLocked = true)
        composeRule.waitForIdle()
        screenState.value = screenState.value.copy(isFinanceLocked = false)
        composeRule.waitForIdle()

        val tempFile = File.createTempFile("missing_scope_", ".csv", composeRule.activity.cacheDir)
        try {
            registry.dispatchLastResult(Uri.fromFile(tempFile))
            composeRule.waitForIdle()

            assertFalse(exportInvoked)
            composeRule.onNodeWithTag("passbook_csv_export_feedback").assertIsDisplayed()
            composeRule
                .onNodeWithText("CSV export failed")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            composeRule.onNodeWithTag("passbook_csv_export_feedback_retry").assertIsDisplayed()
        } finally {
            tempFile.delete()
        }
    }

    private fun throwingActivityResultRegistryOwner(): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ): Unit = throw ActivityNotFoundException("No document picker on device")
                }
        }

    private fun csvImportHomeState(): PassbookUiState =
        PassbookUiState.empty().copy(
            csvImportState =
                CsvImportUiState(
                    isSheetVisible = true,
                    step = CsvImportWizardStep.HOME,
                ),
        )

    private fun csvImportResultWithErrorsState(): PassbookUiState {
        val previewError = CsvRowValidationError(lineNumber = 2, reason = "Bad amount", rawRow = "2026-03-10,abc")
        val batch =
            CsvImportBatchSummary(
                batchId = "batch-1",
                fileName = "statement.csv",
                sourcePreset = CsvImportSourcePreset.CUSTOM_CSV,
                totalRows = 1,
                importedCount = 0,
                duplicateSkippedCount = 0,
                errorCount = 1,
                importedAtEpochMillis = 1_773_100_800_000L,
            )
        return PassbookUiState.empty().copy(
            csvImportState =
                CsvImportUiState(
                    isSheetVisible = true,
                    step = CsvImportWizardStep.RESULT,
                    lastCommitResult = CsvImportCommitResult(batch = batch, importedTransactions = emptyList()),
                    lastCommitErrors = listOf(previewError),
                ),
        )
    }

    private fun exportErrorFeedbackVariants(): List<Pair<PassbookCsvExportFeedback, String>> =
        listOf(
            PassbookCsvExportFeedback.OpenFileError to "Could not open CSV export file",
            PassbookCsvExportFeedback.Failed to "CSV export failed",
            PassbookCsvExportFeedback.PdfOpenFileError to "Could not open PDF statement file",
            PassbookCsvExportFeedback.PdfFailed to "PDF statement export failed",
            PassbookCsvExportFeedback.EmptySelection to "No settled transactions match the selected export scope.",
            PassbookCsvExportFeedback.PickerUnavailable to
                "No file picker app is available on this device. Install or enable a file manager and try again.",
        )

    private fun assertErrorExportBannerAndClickRetry(expectedMessage: String) {
        composeRule
            .onNodeWithTag("passbook_csv_export_feedback")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText(expectedMessage)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule
            .onNodeWithTag("passbook_csv_export_feedback_dismiss")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("passbook_csv_export_feedback_retry")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
    }

    private fun unlockedAuthManager(): FinanceAuthSessionManager =
        FinanceAuthSessionManager().apply {
            setFinanceLockEnabled(false)
            unlockWithBiometricSuccess()
        }

    private class DeferredActivityResultRegistry : ActivityResultRegistry() {
        var lastRequestCode: Int? = null
            private set

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            lastRequestCode = requestCode
        }

        fun dispatchLastResult(uri: Uri?) {
            val requestCode = checkNotNull(lastRequestCode) { "No pending launch requestCode" }
            dispatchResult(requestCode, uri)
        }
    }
}
