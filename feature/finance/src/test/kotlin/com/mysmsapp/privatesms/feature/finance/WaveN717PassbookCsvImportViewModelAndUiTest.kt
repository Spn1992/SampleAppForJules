@file:Suppress("LongMethod", "LargeClass")

package com.mysmsapp.privatesms.feature.finance

import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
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
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h1180dp-xxhdpi")
class WaveN717PassbookCsvImportViewModelAndUiTest {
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
    fun viewModel_importCommitUpdatesSummaryAccountsExport_andUndoDeletesOnlyBatch() =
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

            val csvPayload =
                "Date,Merchant,Amount,Bank,Account Last 4\n" +
                    "2026-03-15,Blue Tokai,-450.00,HDFC Bank,4321\n" +
                    "2026-03-16,Swiggy,-550.00,HDFC Bank,4321\n"

            vm.openCsvImportSheet()
            vm.loadCsvForImport("march_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            assertTrue(vm.uiState.value.csvImportState.isSheetVisible)
            vm.proceedToCsvImportPreview()
            advanceUntilIdle()
            assertEquals(CsvImportWizardStep.PREVIEW, vm.uiState.value.csvImportState.step)

            vm.confirmCsvImportCommit()
            advanceUntilIdle()

            val stateAfterCommit = vm.uiState.value
            assertEquals(CsvImportWizardStep.RESULT, stateAfterCommit.csvImportState.step)
            val batchId =
                stateAfterCommit.csvImportState.lastCommitResult!!
                    .batch.batchId
            assertEquals(2, stateAfterCommit.summary.settledActivity.size)
            assertEquals(1000_00L, stateAfterCommit.summary.netSpendPaise)
            assertTrue(stateAfterCommit.summary.accounts.any { it.last4 == "4321" })
            assertTrue(stateAfterCommit.summary.settledActivity.all(::isImportedCsvTransaction))

            // Verify exported CSV carries "imported" provenance tag
            val exportOut = ByteArrayOutputStream()
            PassbookCsvExporter.writeTransactionsToStream(
                transactions = stateAfterCommit.summary.settledActivity,
                outputStream = exportOut,
            )
            val exportedCsv = exportOut.toString(StandardCharsets.UTF_8.name())
            assertTrue(exportedCsv.contains("imported"))

            // Undo batch removes imported rows cleanly
            vm.undoCsvImportBatch(batchId)
            advanceUntilIdle()

            val stateAfterUndo = vm.uiState.value
            assertEquals(0, stateAfterUndo.summary.settledActivity.size)
            assertEquals(0L, stateAfterUndo.summary.netSpendPaise)
            assertEquals(0, csvStore.recentBatches.first().size)
        }

    @Test
    fun viewModel_financeLockBlocksCsvImportActionsAndClearsOpenSheet() =
        runTest(testDispatcher) {
            val csvStore = InMemoryPassbookCsvImportStore()
            val vm =
                PassbookViewModel(
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = csvStore,
                )
            advanceUntilIdle()

            vm.openCsvImportSheet()
            assertTrue(vm.uiState.value.csvImportState.isSheetVisible)

            // Enable finance lock without unlocking current session -> locked
            vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isFinanceLocked)
            assertFalse(vm.uiState.value.csvImportState.isSheetVisible)

            // Attempting to open or load while locked must be blocked
            vm.openCsvImportSheet()
            assertFalse(vm.uiState.value.csvImportState.isSheetVisible)

            var streamOpened = false
            vm.loadCsvForImport("locked.csv") {
                streamOpened = true
                ByteArrayInputStream("Date,Merchant,Amount\n2026-03-10,Test,-10\n".toByteArray())
            }
            advanceUntilIdle()
            assertFalse(streamOpened)
        }

    @Test
    fun composeUi_showsImportButton_previewSheetWithDuplicatesAndErrors_andImportedBadge() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val importedTxn =
            FinancialTransaction(
                id = "${IMPORTED_CSV_ID_PREFIX}b1:2",
                sourceSmsId = "${IMPORTED_CSV_ID_PREFIX}b1:2",
                occurredAtEpochMillis = occurredAt,
                amountPaise = 450_00L,
                currencyCode = "INR",
                direction = TransactionDirection.DEBIT,
                state = FinancialTransactionState.POSTED_EXPENSE,
                accountId = "bank_hdfc_4321",
                accountKind = AccountKind.BANK_ACCOUNT,
                institution = "HDFC Bank",
                last4 = "4321",
                merchantRaw = "Blue Tokai",
                merchantNormalized = "blue tokai",
                merchantDisplayName = "Blue Tokai",
                paymentRail = PaymentRail.UPI,
                rrn = null,
                userOverridden = false,
                confidence = 1f,
            )

        var importClicked = false
        val preview =
            CsvImportDryRunPreview(
                fileName = "statement.csv",
                detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                headers = listOf("Date", "Merchant", "Amount"),
                sampleRows = listOf(listOf("2026-03-15", "Blue Tokai", "-450.00")),
                mapping =
                    CsvColumnMapping(
                        dateColumnIndex = 0,
                        merchantColumnIndex = 1,
                        amountColumnIndex = 2,
                    ),
                totalDataRows = 3,
                candidates =
                    listOf(
                        CsvParsedRowCandidate(
                            lineNumber = 2,
                            occurredAtEpochMillis = occurredAt,
                            merchantRaw = "Blue Tokai",
                            merchantNormalized = "blue tokai",
                            merchantDisplayName = "Blue Tokai",
                            amountPaise = 450_00L,
                            direction = TransactionDirection.DEBIT,
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            currencyCode = "INR",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "4321",
                            accountId = "bank_hdfc_4321",
                            paymentRail = PaymentRail.UPI,
                            duplicateReason = null,
                            includeInImport = true,
                        ),
                        CsvParsedRowCandidate(
                            lineNumber = 3,
                            occurredAtEpochMillis = occurredAt,
                            merchantRaw = "Swiggy",
                            merchantNormalized = "swiggy",
                            merchantDisplayName = "Swiggy",
                            amountPaise = 300_00L,
                            direction = TransactionDirection.DEBIT,
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            currencyCode = "INR",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "4321",
                            accountId = "bank_hdfc_4321",
                            paymentRail = PaymentRail.UPI,
                            duplicateReason = CsvDuplicateMatchReason.SMS_OVERLAP,
                            includeInImport = false,
                        ),
                    ),
                errors =
                    listOf(
                        CsvRowValidationError(
                            lineNumber = 4,
                            reason = "Invalid or missing date",
                            rawRow = "bad-date,Shop,-100",
                        ),
                    ),
            )

        val state =
            PassbookUiState(
                messages = emptyList(),
                summary =
                    MonthlyPassbookSummary(
                        monthLabel = "March 2026",
                        netSpendPaise = 450_00L,
                        settledExpenseCount = 1,
                        excludedInternalTransferPaise = 0L,
                        excludedMandateCapPaise = 0L,
                        expiredOptOutMandatePaise = 0L,
                        supersededNoticeCount = 0,
                        expiredNoticeCount = 0,
                        accounts = emptyList(),
                        openUpcomingMandates = emptyList(),
                        expiredMandates = emptyList(),
                        mandateRegistrations = emptyList(),
                        settledActivity = listOf(importedTxn),
                        allTransactions = listOf(importedTxn),
                        syncedReminders = emptyList(),
                        spendChartBuckets = emptyList(),
                    ),
                csvImportState =
                    CsvImportUiState(
                        isSheetVisible = false,
                        step = CsvImportWizardStep.PREVIEW,
                        preview = preview,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookScreen(
                    state = state,
                    selectedTab = PassbookTab.ACTIVITY,
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onOpenCsvImportSheet = { importClicked = true },
                )
            }
        }

        // Scroll to settled activity header and click Import CSV button
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToKey("settled_activity_header")
        composeRule
            .onNodeWithTag("passbook_import_csv_btn")
            .assertIsDisplayed()
            .performClick()
        assertTrue(importClicked)

        // Imported provenance badge is shown on the imported transaction row
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToKey(importedTxn.id)
        composeRule
            .onNodeWithTag("txn_imported_badge_${importedTxn.id}", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun composeUi_previewSheetRendersDuplicatesUncheckedAndErrorExportButton() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val preview =
            CsvImportDryRunPreview(
                fileName = "statement.csv",
                detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                headers = listOf("Date", "Merchant", "Amount"),
                sampleRows = listOf(listOf("2026-03-15", "Blue Tokai", "-450.00")),
                mapping =
                    CsvColumnMapping(
                        dateColumnIndex = 0,
                        merchantColumnIndex = 1,
                        amountColumnIndex = 2,
                    ),
                totalDataRows = 3,
                candidates =
                    listOf(
                        CsvParsedRowCandidate(
                            lineNumber = 2,
                            occurredAtEpochMillis = occurredAt,
                            merchantRaw = "Blue Tokai",
                            merchantNormalized = "blue tokai",
                            merchantDisplayName = "Blue Tokai",
                            amountPaise = 450_00L,
                            direction = TransactionDirection.DEBIT,
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            currencyCode = "INR",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "4321",
                            accountId = "bank_hdfc_4321",
                            paymentRail = PaymentRail.UPI,
                            duplicateReason = null,
                            includeInImport = true,
                        ),
                        CsvParsedRowCandidate(
                            lineNumber = 3,
                            occurredAtEpochMillis = occurredAt,
                            merchantRaw = "Swiggy",
                            merchantNormalized = "swiggy",
                            merchantDisplayName = "Swiggy",
                            amountPaise = 300_00L,
                            direction = TransactionDirection.DEBIT,
                            state = FinancialTransactionState.POSTED_EXPENSE,
                            currencyCode = "INR",
                            institution = "HDFC Bank",
                            accountKind = AccountKind.BANK_ACCOUNT,
                            last4 = "4321",
                            accountId = "bank_hdfc_4321",
                            paymentRail = PaymentRail.UPI,
                            duplicateReason = CsvDuplicateMatchReason.SMS_OVERLAP,
                            includeInImport = false,
                        ),
                    ),
                errors =
                    listOf(
                        CsvRowValidationError(
                            lineNumber = 4,
                            reason = "Invalid or missing date",
                            rawRow = "bad-date,Shop,-100",
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.PREVIEW,
                            preview = preview,
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = {},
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

        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.duplicateCheckbox(3))
            .assertIsOff()
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.EXPORT_ERRORS_BUTTON)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.COMMIT_BUTTON)
            .assertIsDisplayed()
    }

    @Test
    fun composeUi_columnMappingInvertSignToggleRow_exposesMergedSwitchSemanticsAndMinTouchHeight() {
        val preview = samplePreviewForUiTests()
        var updatedMapping: CsvColumnMapping? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.COLUMN_MAPPING,
                            preview = preview,
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = { updatedMapping = it },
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

        val invertSignNode = composeRule.onNodeWithTag(PassbookCsvImportTestTags.INVERT_SIGN_SWITCH)
        invertSignNode
            .assertIsDisplayed()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertHeightIsAtLeast(48.dp)

        val mergedTexts =
            invertSignNode
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue(
            "Expected merged invert-sign label in toggle row semantics, got: $mergedTexts",
            mergedTexts.any { it.contains("Invert amount signs") },
        )

        invertSignNode.performClick()
        assertEquals(true, updatedMapping?.invertSign)
    }

    @Test
    fun composeUi_previewDuplicateRow_exposesMergedCheckboxSemanticsAndSpokenMaskedAmount() {
        val preview = samplePreviewForUiTests()
        var toggledLine: Int? = null
        var toggledChecked: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.PREVIEW,
                            preview = preview,
                        ),
                    hideBalances = true,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = {},
                    onProceedToPreview = {},
                    onReturnToMapping = {},
                    onToggleDuplicateInclusion = { line, checked ->
                        toggledLine = line
                        toggledChecked = checked
                    },
                    onConfirmCommit = {},
                    onUndoBatch = {},
                    onExportErrorReport = {},
                    onDismissFeedback = {},
                )
            }
        }

        val duplicateRow = composeRule.onNodeWithTag(PassbookCsvImportTestTags.duplicateCheckbox(3))
        duplicateRow
            .assertIsDisplayed()
            .assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertHeightIsAtLeast(48.dp)

        val contentDescriptions =
            duplicateRow
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty()
        assertEquals(
            listOf(
                "Line 3 · Swiggy",
                "Amount hidden · Matches existing SMS transaction",
            ),
            contentDescriptions,
        )

        val roots = composeRule.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        val bulletViolations = roots.flatMap { collectSpokenBulletViolations(it) }
        assertTrue(
            "Expected zero spoken bullet characters when hideBalances=true, found: $bulletViolations",
            bulletViolations.isEmpty(),
        )

        duplicateRow.performClick()
        assertEquals(3, toggledLine)
        assertEquals(true, toggledChecked)
    }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        qualifiers = "w320dp-h960dp-xxhdpi",
        fontScale = 2.0f,
    )
    fun composeUi_previewKpiPills_reflowAt320dpAnd200PercentFontScaleWithMergedSemantics() {
        val preview = samplePreviewForUiTests()

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PassbookCsvImportSheet(
                        uiState =
                            CsvImportUiState(
                                isSheetVisible = true,
                                step = CsvImportWizardStep.PREVIEW,
                                preview = preview,
                            ),
                        hideBalances = false,
                        onDismiss = {},
                        onPickCsvFile = {},
                        onDownloadTemplate = {},
                        onUpdateMapping = {},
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
        }

        val expectedPills =
            listOf(
                "Total rows" to "3",
                "Ready" to "1",
                "Duplicates" to "1",
                "Errors" to "1",
            )
        val sheetBounds = composeRule.onNodeWithTag(PassbookCsvImportTestTags.SHEET).fetchSemanticsNode().boundsInRoot
        val pillTops = mutableSetOf<Int>()

        expectedPills.forEach { (label, value) ->
            val node = composeRule.onNodeWithText(label)
            node.assertIsDisplayed()
            val semanticsNode = node.fetchSemanticsNode()
            val mergedTexts =
                semanticsNode.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .map { it.text }
            assertEquals(listOf(value, label), mergedTexts)
            assertTrue(
                "Expected KPI pill '$label' to stay within sheet width (${semanticsNode.boundsInRoot.right} <= ${sheetBounds.right})",
                semanticsNode.boundsInRoot.right <= sheetBounds.right + 1f,
            )
            pillTops += semanticsNode.boundsInRoot.top.toInt()
        }

        assertTrue(
            "Expected KPI pills to wrap across multiple rows at 320dp/200% font scale, tops=$pillTops",
            pillTops.size > 1,
        )
    }

    @Test
    fun composeUi_busyRow_exposesSinglePoliteLiveRegionAndDecorativeCircularSpinner() {
        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.HOME,
                            isBusy = true,
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = {},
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

        val busyNode = composeRule.onNodeWithText("Processing CSV…")
        busyNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertNull(
            busyNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription),
        )

        composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertCountEquals(1)

        val decorativeSpinners =
            composeRule
                .onAllNodes(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertTrue(
            "Expected decorative progress indicator hidden from accessibility in unmerged tree",
            decorativeSpinners.isNotEmpty(),
        )
    }

    private fun samplePreviewForUiTests(): CsvImportDryRunPreview {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        return CsvImportDryRunPreview(
            fileName = "statement.csv",
            detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
            headers = listOf("Date", "Merchant", "Amount"),
            sampleRows = listOf(listOf("2026-03-15", "Blue Tokai", "-450.00")),
            mapping =
                CsvColumnMapping(
                    dateColumnIndex = 0,
                    merchantColumnIndex = 1,
                    amountColumnIndex = 2,
                ),
            totalDataRows = 3,
            candidates =
                listOf(
                    CsvParsedRowCandidate(
                        lineNumber = 2,
                        occurredAtEpochMillis = occurredAt,
                        merchantRaw = "Blue Tokai",
                        merchantNormalized = "blue tokai",
                        merchantDisplayName = "Blue Tokai",
                        amountPaise = 450_00L,
                        direction = TransactionDirection.DEBIT,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        currencyCode = "INR",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        accountId = "bank_hdfc_4321",
                        paymentRail = PaymentRail.UPI,
                        duplicateReason = null,
                        includeInImport = true,
                    ),
                    CsvParsedRowCandidate(
                        lineNumber = 3,
                        occurredAtEpochMillis = occurredAt,
                        merchantRaw = "Swiggy",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 300_00L,
                        direction = TransactionDirection.DEBIT,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        currencyCode = "INR",
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4321",
                        accountId = "bank_hdfc_4321",
                        paymentRail = PaymentRail.UPI,
                        duplicateReason = CsvDuplicateMatchReason.SMS_OVERLAP,
                        includeInImport = false,
                    ),
                ),
            errors =
                listOf(
                    CsvRowValidationError(
                        lineNumber = 4,
                        reason = "Invalid or missing date",
                        rawRow = "bad-date,Shop,-100",
                    ),
                ),
        )
    }

    private fun collectSpokenBulletViolations(node: SemanticsNode): List<String> {
        val violations = mutableListOf<String>()
        val contentDescriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        val texts =
            node.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        contentDescriptions.forEach { cd ->
            if (cd.contains('•')) {
                violations += "ContentDescription contains bullet: '$cd'"
            }
        }
        if (contentDescriptions.isEmpty()) {
            texts.forEach { text ->
                if (text.contains('•')) {
                    violations += "Unoverridden Text contains bullet: '$text'"
                }
            }
        }
        node.children.forEach { child ->
            violations += collectSpokenBulletViolations(child)
        }
        return violations
    }
}
