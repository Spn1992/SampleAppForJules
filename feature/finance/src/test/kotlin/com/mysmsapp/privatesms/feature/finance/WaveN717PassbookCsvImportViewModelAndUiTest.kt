@file:Suppress("LongMethod", "LargeClass", "TooManyFunctions")

package com.mysmsapp.privatesms.feature.finance

import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.text.TextLayoutResult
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

        // Scroll to settled activity header, open overflow menu, and click Import CSV item
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToKey("settled_activity_header")
        composeRule
            .onNodeWithTag(PassbookActivityFilterTestTags.HEADER_MORE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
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

    @Test
    fun viewModel_financeLockClearsCachedCsvRecordsAndFileName_andReturnToHomeResetsPreview() =
        runTest(testDispatcher) {
            val csvStore = InMemoryPassbookCsvImportStore()
            val vm =
                PassbookViewModel(
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = csvStore,
                )
            advanceUntilIdle()

            val csvPayload =
                "Date,Merchant,Amount\n" +
                    "2026-03-15,Blue Tokai,-450.00\n"

            vm.openCsvImportSheet()
            vm.loadCsvForImport("march_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            assertTrue(vm.cachedCsvImportRecords.isNotEmpty())
            assertEquals("march_statement.csv", vm.cachedCsvImportFileName)
            assertEquals(CsvImportWizardStep.COLUMN_MAPPING, vm.uiState.value.csvImportState.step)

            vm.returnToCsvImportHome()
            assertEquals(CsvImportWizardStep.HOME, vm.uiState.value.csvImportState.step)
            assertNull(vm.uiState.value.csvImportState.preview)
            assertTrue(vm.cachedCsvImportRecords.isEmpty())
            assertEquals("", vm.cachedCsvImportFileName)

            vm.loadCsvForImport("sensitive_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()
            assertTrue(vm.cachedCsvImportRecords.isNotEmpty())
            assertEquals("sensitive_statement.csv", vm.cachedCsvImportFileName)

            vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.isFinanceLocked)
            assertNull(vm.uiState.value.csvImportState.preview)
            assertTrue(vm.cachedCsvImportRecords.isEmpty())
            assertEquals("", vm.cachedCsvImportFileName)
        }

    @Test
    fun composeUi_columnMapping_masksSampleAmountsWhenHideBalancesTrue_usesLocalizedColumnFallback_andSwitchesFile() {
        val preview =
            CsvImportDryRunPreview(
                fileName = "stmt_··3456.csv",
                detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                headers = listOf("Date", "Merchant", "Amount", "", "ClosingBalance"),
                sampleRows = listOf(listOf("2026-12-01", "Rent Payment", "-45000.00", "··3456", "987654.32")),
                mapping =
                    CsvColumnMapping(
                        dateColumnIndex = 0,
                        merchantColumnIndex = 1,
                        amountColumnIndex = 2,
                    ),
                totalDataRows = 1,
                candidates = emptyList(),
                errors = emptyList(),
            )
        var pickFileCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.COLUMN_MAPPING,
                            preview = preview,
                        ),
                    hideBalances = true,
                    onDismiss = {},
                    onPickCsvFile = { pickFileCount++ },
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

        // Headers remain visible for mapping, and blank header uses localized "Column 4" fallback.
        composeRule.onNodeWithText("Date | Merchant | Amount |  | ClosingBalance").assertIsDisplayed()
        composeRule.onNodeWithText("2026-12-01 | Rent Payment | Amount hidden | ··3456 | Amount hidden").assertIsDisplayed()
        composeRule.onNodeWithText("-45000.00", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("987654.32", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Col 4").assertDoesNotExist()

        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.CHOOSE_ANOTHER_FILE_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, pickFileCount)
    }

    @Test
    fun composeUi_previewStep_rendersReadyTransactions_masksErrors_andExpandsPast20DuplicatesAnd25Errors() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val readyCandidates =
            (1..12).map { index ->
                CsvParsedRowCandidate(
                    lineNumber = index + 1,
                    occurredAtEpochMillis = occurredAt,
                    merchantRaw = "Ready Merchant $index",
                    merchantNormalized = "ready merchant $index",
                    merchantDisplayName = "Ready Merchant $index",
                    amountPaise = (index * 100_00L),
                    direction = if (index % 2 == 0) TransactionDirection.CREDIT else TransactionDirection.DEBIT,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    currencyCode = "INR",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    accountId = "bank_hdfc_4321",
                    paymentRail = PaymentRail.UPI,
                    duplicateReason = null,
                    includeInImport = true,
                )
            }
        val duplicateCandidates =
            (1..22).map { index ->
                CsvParsedRowCandidate(
                    lineNumber = 100 + index,
                    occurredAtEpochMillis = occurredAt,
                    merchantRaw = "Dup Merchant $index",
                    merchantNormalized = "dup merchant $index",
                    merchantDisplayName = "Dup Merchant $index",
                    amountPaise = 250_00L,
                    direction = TransactionDirection.DEBIT,
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    currencyCode = "INR",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "4321",
                    accountId = "bank_hdfc_4321",
                    paymentRail = PaymentRail.UPI,
                    duplicateReason = CsvDuplicateMatchReason.RRN_MATCH,
                    includeInImport = false,
                )
            }
        val errors =
            (1..27).map { index ->
                CsvRowValidationError(
                    lineNumber = 200 + index,
                    reason = "Invalid or missing date: '45000.00'",
                    rawRow = "45000.00,Bad Row $index,-100.00",
                )
            }
        val preview =
            CsvImportDryRunPreview(
                fileName = "large.csv",
                detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                headers = listOf("Date", "Merchant", "Amount"),
                sampleRows = emptyList(),
                mapping = CsvColumnMapping(dateColumnIndex = 0, merchantColumnIndex = 1, amountColumnIndex = 2),
                totalDataRows = readyCandidates.size + duplicateCandidates.size + errors.size,
                candidates = readyCandidates + duplicateCandidates,
                errors = errors,
            )
        var pickFileCount = 0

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
                    onPickCsvFile = { pickFileCount++ },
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

        // Plain-language copy replaces developer jargon.
        composeRule.onNodeWithText("Import preview").assertIsDisplayed()
        composeRule.onNodeWithText("Dry-run preview").assertDoesNotExist()
        composeRule.onNodeWithText("Android Storage Access Framework", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Matched by RRN", substring = true).assertDoesNotExist()

        // Ready-to-import transactions render before commit and expand past 10.
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.readyRow(2)).assertExists()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.readyRow(13)).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.READY_SHOW_MORE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.readyRow(13)).assertExists()

        // Duplicates expand past 20 so row 21 & 22 become reachable.
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.duplicateCheckbox(101)).assertExists()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.duplicateCheckbox(122)).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.DUPLICATES_SHOW_MORE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.duplicateCheckbox(122)).assertExists()

        // Errors suppress raw cell/monetary values when hideBalances = true and expand past 25.
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.errorRow(201))
            .assertTextContains("Line 201: Invalid or missing date")
        composeRule.onNodeWithText("45000.00", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.errorRow(227)).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.ERRORS_SHOW_MORE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.errorRow(227)).assertExists()

        composeRule.onNodeWithTag(PassbookCsvImportTestTags.CHOOSE_ANOTHER_FILE_BUTTON).performScrollTo().performClick()
        assertEquals(1, pickFileCount)
    }

    @Test
    fun composeUi_dismissGuards_ignoreWhileBusy_andPromptDiscardInMappingAndPreview() {
        val preview = samplePreviewForUiTests()
        var currentState by androidx.compose.runtime.mutableStateOf(
            CsvImportUiState(
                isSheetVisible = true,
                step = CsvImportWizardStep.COLUMN_MAPPING,
                isBusy = true,
                preview = preview,
            ),
        )
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState = currentState,
                    hideBalances = false,
                    onDismiss = { dismissCount++ },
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

        // Busy state ignores close button without showing discard dialog or dismissing.
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.CLOSE_BUTTON).performClick()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()

        // Non-busy COLUMN_MAPPING prompts discard dialog; Keep editing preserves state.
        currentState = currentState.copy(isBusy = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.CLOSE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.KEEP_EDITING_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertDoesNotExist()
        assertEquals(0, dismissCount)

        // PREVIEW also prompts discard dialog; Discard invokes onDismiss.
        currentState = currentState.copy(step = CsvImportWizardStep.PREVIEW)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookCsvImportTestTags.CLOSE_BUTTON).performClick()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookDiscardChangesTestTags.DISCARD_BUTTON).performClick()
        assertEquals(1, dismissCount)
    }

    @Test
    fun viewModel_updateCsvColumnMapping_reusesCachedDuplicateIndexAndCancelsStaleJobs() =
        runTest(testDispatcher) {
            val delegateStore = InMemoryPassbookCsvImportStore()
            var fullSnapshotQueryCount = 0
            var windowSnapshotQueryCount = 0
            val countingStore =
                object : PassbookCsvImportStore by delegateStore {
                    override suspend fun getAllTransactionsSnapshot(): List<ImportedCsvTransactionRecord> {
                        fullSnapshotQueryCount++
                        return delegateStore.getAllTransactionsSnapshot()
                    }

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<ImportedCsvTransactionRecord> {
                        windowSnapshotQueryCount++
                        return delegateStore.getTransactionsInWindowSnapshot(
                            startInclusiveMillis = startInclusiveMillis,
                            endExclusiveMillis = endExclusiveMillis,
                        )
                    }
                }
            val vm =
                PassbookViewModel(
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = countingStore,
                )
            advanceUntilIdle()

            val csvPayload =
                "Date,Description,Amount,Cr/Dr\n" +
                    "03/07/2026,Whole Foods,84.50,DR\n" +
                    "03/25/2026,Payroll,2500.00,CR\n"
            vm.openCsvImportSheet()
            vm.loadCsvForImport("us_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            assertEquals(0, fullSnapshotQueryCount)
            assertEquals(1, windowSnapshotQueryCount)
            assertTrue(vm.cachedCsvDuplicateIndex != null)
            val initialMapping =
                vm.uiState.value.csvImportState.preview!!
                    .mapping

            // 5 rapid mapping updates should never re-query transaction snapshots when scope is unchanged and should update mapping optimistically.
            val m1 = initialMapping.copy(dateOrder = CsvDateOrder.DMY, invertSign = true)
            val m2 = initialMapping.copy(dateOrder = CsvDateOrder.MDY, invertSign = false)
            vm.updateCsvColumnMapping(m1)
            assertEquals(
                m1,
                vm.uiState.value.csvImportState.preview
                    ?.mapping,
            )
            vm.updateCsvColumnMapping(initialMapping.copy(invertSign = true))
            vm.updateCsvColumnMapping(initialMapping.copy(directionColumnIndex = null))
            vm.updateCsvColumnMapping(initialMapping.copy(dateOrder = CsvDateOrder.DMY))
            vm.updateCsvColumnMapping(m2)
            // Optimistic mapping is visible immediately before the coroutine completes.
            assertEquals(
                m2,
                vm.uiState.value.csvImportState.preview
                    ?.mapping,
            )

            advanceUntilIdle()

            assertEquals(0, fullSnapshotQueryCount)
            assertEquals(1, windowSnapshotQueryCount)
            val finalPreview = vm.uiState.value.csvImportState.preview!!
            assertEquals(m2, finalPreview.mapping)
            assertEquals(TransactionDirection.DEBIT, finalPreview.candidates[0].direction)
            assertEquals(TransactionDirection.CREDIT, finalPreview.candidates[1].direction)

            // Dismissing the sheet clears cached records and cached duplicate index.
            vm.dismissCsvImportSheet()
            assertTrue(vm.cachedCsvImportRecords.isEmpty())
            assertNull(vm.cachedCsvDuplicateIndex)

            // Reload and verify Finance Lock also clears cached duplicate index.
            vm.openCsvImportSheet()
            vm.loadCsvForImport("us_statement.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()
            assertTrue(vm.cachedCsvDuplicateIndex != null)
            vm.setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
            advanceUntilIdle()
            assertNull(vm.cachedCsvDuplicateIndex)
        }

    @Test
    fun viewModel_loadCsvForImport_surfacesFileTooLargeOnColumnLimitExceeded() =
        runTest(testDispatcher) {
            val vm =
                PassbookViewModel(
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = InMemoryPassbookCsvImportStore(),
                )
            advanceUntilIdle()

            val wideCsv = "Date,Merchant,Amount" + ",".repeat(200) + "\n"
            vm.openCsvImportSheet()
            vm.loadCsvForImport("too_wide.csv") {
                ByteArrayInputStream(wideCsv.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            val importState = vm.uiState.value.csvImportState
            assertFalse(importState.isBusy)
            assertEquals(CsvImportFeedback.FileTooLarge, importState.feedback)
            assertTrue(vm.cachedCsvImportRecords.isEmpty())
            assertNull(vm.cachedCsvDuplicateIndex)
        }

    @Test
    fun composeUi_columnMappingStep_supportsDateOrderDirectionCurrencyAccountKindAndResetsInvertSign() {
        val headers = listOf("Date", "Description", "Amount", "Cr/Dr", "Currency", "Account Type")
        var currentMapping by mutableStateOf(
            CsvColumnMapping(
                dateColumnIndex = 0,
                dateOrder = CsvDateOrder.AUTO,
                merchantColumnIndex = 1,
                amountMode = CsvAmountMode.SINGLE_SIGNED,
                amountColumnIndex = 2,
                invertSign = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.COLUMN_MAPPING,
                            preview =
                                CsvImportDryRunPreview(
                                    fileName = "custom_statement.csv",
                                    detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                                    headers = headers,
                                    sampleRows =
                                        listOf(
                                            listOf("03/07/2026", "Coffee", "5.00", "DR", "USD", "Credit Card"),
                                        ),
                                    mapping = currentMapping,
                                    totalDataRows = 1,
                                    candidates = emptyList(),
                                    errors = emptyList(),
                                ),
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = { currentMapping = it },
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

        // Select MM/DD/YYYY date order.
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.dateOrderChip(CsvDateOrder.MDY))
            .performScrollTo()
            .performClick()
        assertEquals(CsvDateOrder.MDY, currentMapping.dateOrder)

        // Select Direction, Currency, and Account type columns.
        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("direction", 3))
            .performScrollTo()
            .performClick()
        assertEquals(3, currentMapping.directionColumnIndex)

        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("currency", 4))
            .performScrollTo()
            .performClick()
        assertEquals(4, currentMapping.currencyColumnIndex)

        composeRule
            .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("account_kind", 5))
            .performScrollTo()
            .performClick()
        assertEquals(5, currentMapping.accountKindColumnIndex)

        // Switching to Separate Debit & Credit resets invertSign to false.
        assertTrue(currentMapping.invertSign)
        composeRule
            .onNodeWithText("Separate Debit & Credit")
            .performScrollTo()
            .performClick()
        assertEquals(CsvAmountMode.SEPARATE_DEBIT_CREDIT, currentMapping.amountMode)
        assertFalse(currentMapping.invertSign)
    }

    @Test
    fun composeUi_feedbackBanner_isolatesLiveRegionFromDismissAndUsesAssertiveErrorPoliteInfo() {
        var currentFeedback by mutableStateOf<CsvImportFeedback?>(CsvImportFeedback.ReadFileFailed)
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.HOME,
                            feedback = currentFeedback,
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
                    onDismissFeedback = { dismissCount++ },
                )
            }
        }

        // Error feedback uses Assertive live region on status text only, isolated from outer banner and Dismiss button.
        val errorBannerNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.FEEDBACK_BANNER)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(errorBannerNode.config.getOrNull(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithText("Could not read the selected CSV file.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))

        val errorDismissButton = composeRule.onNodeWithText("Dismiss")
        errorDismissButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertNull(
            errorDismissButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
        errorDismissButton.performClick()
        assertEquals(1, dismissCount)

        // Info/success feedback uses Polite live region on status text only, isolated from Dismiss button.
        currentFeedback = CsvImportFeedback.TemplateSaved
        composeRule.waitForIdle()

        val infoBannerNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.FEEDBACK_BANNER)
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(infoBannerNode.config.getOrNull(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithText("Starter CSV template saved.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val infoDismissButton = composeRule.onNodeWithText("Dismiss")
        infoDismissButton
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertNull(
            infoDismissButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
        infoDismissButton.performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w320dp-h1200dp-xxhdpi")
    fun composeUi_columnMappingPickers_exposeRadioRoleAndSelectableGroupWithoutHorizontalScroll() {
        val headers =
            listOf(
                "Date",
                "Merchant Description",
                "Amount",
                "Cr/Dr",
                "Currency",
                "Institution",
                "Account Type",
                "Reference RRN",
            )
        var currentMapping by mutableStateOf(
            CsvColumnMapping(
                dateColumnIndex = 0,
                dateOrder = CsvDateOrder.AUTO,
                merchantColumnIndex = 1,
                amountMode = CsvAmountMode.SINGLE_SIGNED,
                amountColumnIndex = 2,
                invertSign = true,
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.COLUMN_MAPPING,
                            preview =
                                CsvImportDryRunPreview(
                                    fileName = "wide_statement.csv",
                                    detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                                    headers = headers,
                                    sampleRows = emptyList(),
                                    mapping = currentMapping,
                                    totalDataRows = 1,
                                    candidates = emptyList(),
                                    errors = emptyList(),
                                ),
                        ),
                    hideBalances = false,
                    onDismiss = {},
                    onPickCsvFile = {},
                    onDownloadTemplate = {},
                    onUpdateMapping = { currentMapping = it },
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

        // No horizontal scrolling containers should exist anywhere inside the vertically scrolling sheet.
        composeRule
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
            .assertCountEquals(0)

        // Date order picker chips expose Role.RadioButton inside a selectableGroup().
        CsvDateOrder.entries.forEach { order ->
            val chipInteraction =
                composeRule
                    .onNodeWithTag(PassbookCsvImportTestTags.dateOrderChip(order))
                    .performScrollTo()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            val chipNode = chipInteraction.fetchSemanticsNode()
            assertTrue(
                "Expected dateOrderChip($order) to be inside a selectableGroup()",
                hasAncestorWithProperty(chipNode, SemanticsProperties.SelectableGroup),
            )
            assertFalse(
                "Expected dateOrderChip($order) not to be inside a horizontal scroll container",
                hasAncestorWithProperty(chipNode, SemanticsProperties.HorizontalScrollAxisRange),
            )
        }

        // Amount mode picker chips expose Role.RadioButton inside a selectableGroup().
        listOf("Single signed amount", "Separate Debit & Credit").forEach { label ->
            val chipInteraction =
                composeRule
                    .onNodeWithText(label)
                    .performScrollTo()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            val chipNode = chipInteraction.fetchSemanticsNode()
            assertTrue(
                "Expected amount mode chip '$label' to be inside a selectableGroup()",
                hasAncestorWithProperty(chipNode, SemanticsProperties.SelectableGroup),
            )
        }

        // Column picker chips expose Role.RadioButton inside a selectableGroup() and wrap across rows at 320dp.
        val dateChipTops = mutableSetOf<Int>()
        headers.indices.forEach { index ->
            val chipInteraction =
                composeRule
                    .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("date", index))
                    .performScrollTo()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            val chipNode = chipInteraction.fetchSemanticsNode()
            assertTrue(
                "Expected date column chip $index to be inside a selectableGroup()",
                hasAncestorWithProperty(chipNode, SemanticsProperties.SelectableGroup),
            )
            dateChipTops += chipNode.boundsInRoot.top.toInt()
        }
        assertTrue(
            "Expected wide column picker chips to wrap across multiple rows at 320dp, tops=$dateChipTops",
            dateChipTops.size > 1,
        )

        // Optional column picker's "Not mapped" chip also exposes Role.RadioButton inside a selectableGroup().
        val directionNoneNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("direction", null))
                .performScrollTo()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .fetchSemanticsNode()
        assertTrue(
            "Expected direction 'Not mapped' chip to be inside a selectableGroup()",
            hasAncestorWithProperty(directionNoneNode, SemanticsProperties.SelectableGroup),
        )

        // Clicking Separate Debit & Credit still updates amountMode and resets invertSign to false.
        composeRule
            .onNodeWithText("Separate Debit & Credit")
            .performScrollTo()
            .performClick()
        assertEquals(CsvAmountMode.SEPARATE_DEBIT_CREDIT, currentMapping.amountMode)
        assertFalse(currentMapping.invertSign)
    }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        qualifiers = "w320dp-h1200dp-xxhdpi",
        fontScale = 2.0f,
    )
    fun composeUi_longFilenamesAndPreviewRows_wrapWithoutEllipsisAt320dpAnd200PercentFontScale() {
        val longFileName = "hdfc_savings_account_statement_fy2025_2026_complete_export.csv"
        val longReadyMerchant = "Sri Lakshmi Narasimha Super Market and Organic Grocery Emporium"
        val longDuplicateMerchant = "International Cloud Infrastructure Hosting & Managed Database Services"
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val expectedReadyMeta = "${PassbookDateFormatters.formatCashDate(occurredAt)} · Debit"
        val expectedDuplicateTitle = "Line 3 · $longDuplicateMerchant"

        val batch =
            CsvImportBatchSummary(
                batchId = "batch-long-1",
                fileName = longFileName,
                sourcePreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                importedAtEpochMillis = occurredAt,
                totalRows = 10,
                importedCount = 8,
                duplicateSkippedCount = 1,
                errorCount = 1,
            )
        val preview =
            CsvImportDryRunPreview(
                fileName = longFileName,
                detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                headers = listOf("Date", "Merchant", "Amount"),
                sampleRows = emptyList(),
                mapping = CsvColumnMapping(dateColumnIndex = 0, merchantColumnIndex = 1, amountColumnIndex = 2),
                totalDataRows = 2,
                candidates =
                    listOf(
                        CsvParsedRowCandidate(
                            lineNumber = 2,
                            occurredAtEpochMillis = occurredAt,
                            merchantRaw = longReadyMerchant,
                            merchantNormalized = longReadyMerchant.lowercase(),
                            merchantDisplayName = longReadyMerchant,
                            amountPaise = 12450_00L,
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
                            merchantRaw = longDuplicateMerchant,
                            merchantNormalized = longDuplicateMerchant.lowercase(),
                            merchantDisplayName = longDuplicateMerchant,
                            amountPaise = 8900_00L,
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
                errors = emptyList(),
            )

        var uiState by mutableStateOf(
            CsvImportUiState(
                isSheetVisible = true,
                step = CsvImportWizardStep.HOME,
                recentBatches = listOf(batch),
                preview = preview,
            ),
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PassbookCsvImportSheet(
                        uiState = uiState,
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

        // Home step: long batch filename wraps across multiple lines with no ellipsis/overflow.
        val fileNameNode =
            composeRule
                .onNodeWithText(longFileName)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val fileNameLayout = requireTextLayoutResult(fileNameNode)
        assertTrue("Expected batch.fileName to wrap to multiple lines, got ${fileNameLayout.lineCount}", fileNameLayout.lineCount > 1)
        assertFalse("Expected batch.fileName not to overflow visually", fileNameLayout.hasVisualOverflow)
        assertFalse(
            "Expected batch.fileName not to ellipsize",
            fileNameLayout.isLineEllipsized(fileNameLayout.lineCount - 1),
        )

        // Preview step: ready merchant, ready metadata, and duplicate title wrap with no ellipsis/overflow.
        uiState = uiState.copy(step = CsvImportWizardStep.PREVIEW)
        composeRule.waitForIdle()

        val readyMerchantNode =
            composeRule
                .onNodeWithText(longReadyMerchant)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val readyMerchantLayout = requireTextLayoutResult(readyMerchantNode)
        assertTrue(
            "Expected ready merchant to wrap to multiple lines, got ${readyMerchantLayout.lineCount}",
            readyMerchantLayout.lineCount > 1,
        )
        assertFalse("Expected ready merchant not to overflow visually", readyMerchantLayout.hasVisualOverflow)
        assertFalse(
            "Expected ready merchant not to ellipsize",
            readyMerchantLayout.isLineEllipsized(readyMerchantLayout.lineCount - 1),
        )

        val readyMetaNode =
            composeRule
                .onNodeWithText(expectedReadyMeta)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val readyMetaLayout = requireTextLayoutResult(readyMetaNode)
        assertFalse("Expected ready metadata not to overflow visually", readyMetaLayout.hasVisualOverflow)
        assertFalse(
            "Expected ready metadata not to ellipsize",
            readyMetaLayout.isLineEllipsized(readyMetaLayout.lineCount - 1),
        )

        val duplicateTitleNode =
            composeRule
                .onNodeWithText(expectedDuplicateTitle, useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val duplicateTitleLayout = requireTextLayoutResult(duplicateTitleNode)
        assertTrue(
            "Expected duplicate titleText to wrap to multiple lines, got ${duplicateTitleLayout.lineCount}",
            duplicateTitleLayout.lineCount > 1,
        )
        assertFalse("Expected duplicate titleText not to overflow visually", duplicateTitleLayout.hasVisualOverflow)
        assertFalse(
            "Expected duplicate titleText not to ellipsize",
            duplicateTitleLayout.isLineEllipsized(duplicateTitleLayout.lineCount - 1),
        )
    }

    @Test
    fun composeUi_undoButtons_exposeUniqueBatchFilenamesInContentDescription() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val marchBatch =
            CsvImportBatchSummary(
                batchId = "batch-march",
                fileName = "march_statement.csv",
                sourcePreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                importedAtEpochMillis = occurredAt,
                totalRows = 5,
                importedCount = 5,
                duplicateSkippedCount = 0,
                errorCount = 0,
            )
        val aprilBatch =
            CsvImportBatchSummary(
                batchId = "batch-april",
                fileName = "april_statement.csv",
                sourcePreset = CsvImportSourcePreset.CUSTOM_CSV,
                importedAtEpochMillis = occurredAt,
                totalRows = 8,
                importedCount = 6,
                duplicateSkippedCount = 2,
                errorCount = 0,
            )
        val mayBatch =
            CsvImportBatchSummary(
                batchId = "batch-may",
                fileName = "may_statement.csv",
                sourcePreset = CsvImportSourcePreset.BLUECOINS_STANDARD,
                importedAtEpochMillis = occurredAt,
                totalRows = 4,
                importedCount = 4,
                duplicateSkippedCount = 0,
                errorCount = 0,
            )

        var uiState by mutableStateOf(
            CsvImportUiState(
                isSheetVisible = true,
                step = CsvImportWizardStep.HOME,
                recentBatches = listOf(marchBatch, aprilBatch),
                lastCommitResult = CsvImportCommitResult(batch = mayBatch, importedTransactions = emptyList()),
            ),
        )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState = uiState,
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

        // Home step: each repeated Undo button carries its unique batch filename in ContentDescription while keeping visible "Undo".
        val marchUndoNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.undoBatchButton(marchBatch.batchId))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Undo import march_statement.csv"),
            marchUndoNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Undo"),
            marchUndoNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        val aprilUndoNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.undoBatchButton(aprilBatch.batchId))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Undo import april_statement.csv"),
            aprilUndoNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Undo"),
            aprilUndoNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        // Result step: Undo button also carries the committed batch filename in ContentDescription while keeping visible "Undo".
        uiState = uiState.copy(step = CsvImportWizardStep.RESULT)
        composeRule.waitForIdle()

        val mayUndoNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.undoBatchButton(mayBatch.batchId))
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Undo import may_statement.csv"),
            mayUndoNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Undo"),
            mayUndoNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
    }

    @Test
    fun composeUi_resultStep_summaryExposesPoliteLiveRegionWithoutStealingFocus() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val batch =
            CsvImportBatchSummary(
                batchId = "batch-result-live",
                fileName = "march_statement.csv",
                sourcePreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                importedAtEpochMillis = occurredAt,
                totalRows = 12,
                importedCount = 9,
                duplicateSkippedCount = 2,
                errorCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.RESULT,
                            lastCommitResult = CsvImportCommitResult(batch = batch, importedTransactions = emptyList()),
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
            .onNodeWithTag(PassbookCsvImportTestTags.RESULT_SUMMARY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Imported 9 of 12 rows from march_statement.csv (2 duplicates skipped, 1 errors).")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        val doneNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.DONE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertNull(doneNode.config.getOrNull(SemanticsProperties.LiveRegion))
    }

    @Test
    fun composeUi_columnPickerRows_exposeHeadingSemanticsAndContextualRadioChipLabels() {
        val headers = listOf("Date", "", "Amount")
        val mapping =
            CsvColumnMapping(
                dateColumnIndex = 0,
                merchantColumnIndex = 1,
                amountColumnIndex = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.COLUMN_MAPPING,
                            preview =
                                CsvImportDryRunPreview(
                                    fileName = "headers_context.csv",
                                    detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                                    headers = headers,
                                    sampleRows = emptyList(),
                                    mapping = mapping,
                                    totalDataRows = 1,
                                    candidates = emptyList(),
                                    errors = emptyList(),
                                ),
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

        // Field labels expose heading() semantics.
        listOf(
            "Date column (required)",
            "Merchant / Description column (required)",
            "Amount column (required)",
            "Direction / Cr-Dr (optional)",
        ).forEach { fieldLabel ->
            composeRule
                .onNodeWithText(fieldLabel)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }

        // Standard header chip exposes visible label followed by field context.
        val dateChipNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("date", 0))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .fetchSemanticsNode()
        assertEquals(
            listOf("Date, Date column (required)"),
            dateChipNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Date"),
            dateChipNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        // Blank CSV header falls back to "Column 2" before building contextual contentDescription.
        val blankHeaderChipNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("merchant", 1))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .fetchSemanticsNode()
        assertEquals(
            listOf("Column 2, Merchant / Description column (required)"),
            blankHeaderChipNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Column 2"),
            blankHeaderChipNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        // Optional field's "Not mapped" chip exposes field context.
        val directionNoneChipNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.columnPickerChip("direction", null))
                .performScrollTo()
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
                .fetchSemanticsNode()
        assertEquals(
            listOf("Not mapped, Direction / Cr-Dr (optional)"),
            directionNoneChipNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Not mapped"),
            directionNoneChipNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
    }

    @Test
    fun composeUi_previewShowMoreButtons_exposeSectionScopedContentDescriptions() {
        val occurredAt =
            LocalDate
                .of(2026, 3, 15)
                .atTime(10, 0)
                .atZone(zoneId)
                .toInstant()
                .toEpochMilli()
        val readyCandidates =
            (1..12).map { index ->
                CsvParsedRowCandidate(
                    lineNumber = index + 1,
                    occurredAtEpochMillis = occurredAt,
                    merchantRaw = "Merchant $index",
                    merchantNormalized = "merchant $index",
                    merchantDisplayName = "Merchant $index",
                    amountPaise = 100_00L * index,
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
                )
            }
        val duplicateCandidates =
            (1..23).map { index ->
                CsvParsedRowCandidate(
                    lineNumber = 100 + index,
                    occurredAtEpochMillis = occurredAt,
                    merchantRaw = "Duplicate $index",
                    merchantNormalized = "duplicate $index",
                    merchantDisplayName = "Duplicate $index",
                    amountPaise = 200_00L,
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
                )
            }
        val errors =
            (1..29).map { index ->
                CsvRowValidationError(
                    lineNumber = 200 + index,
                    reason = "Invalid date on row $index",
                    rawRow = "bad,$index,100",
                )
            }

        composeRule.setContent {
            MySmsTheme {
                PassbookCsvImportSheet(
                    uiState =
                        CsvImportUiState(
                            isSheetVisible = true,
                            step = CsvImportWizardStep.PREVIEW,
                            preview =
                                CsvImportDryRunPreview(
                                    fileName = "large_statement.csv",
                                    detectedPreset = CsvImportSourcePreset.PASSBOOK_EXPORT,
                                    headers = listOf("Date", "Merchant", "Amount"),
                                    sampleRows = emptyList(),
                                    mapping =
                                        CsvColumnMapping(
                                            dateColumnIndex = 0,
                                            merchantColumnIndex = 1,
                                            amountColumnIndex = 2,
                                        ),
                                    totalDataRows = readyCandidates.size + duplicateCandidates.size + errors.size,
                                    candidates = readyCandidates + duplicateCandidates,
                                    errors = errors,
                                ),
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

        val readyShowMoreNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.READY_SHOW_MORE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Show more (2 remaining), Ready"),
            readyShowMoreNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Show more (2 remaining)"),
            readyShowMoreNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        val duplicatesShowMoreNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.DUPLICATES_SHOW_MORE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Show more (3 remaining), Duplicates"),
            duplicatesShowMoreNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Show more (3 remaining)"),
            duplicatesShowMoreNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )

        val errorsShowMoreNode =
            composeRule
                .onNodeWithTag(PassbookCsvImportTestTags.ERRORS_SHOW_MORE_BUTTON)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        assertEquals(
            listOf("Show more (4 remaining), Errors"),
            errorsShowMoreNode.config.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(
            listOf("Show more (4 remaining)"),
            errorsShowMoreNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
    }

    @Test
    @Config(
        sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE],
        qualifiers = "w320dp-h1200dp-xxhdpi",
        fontScale = 2.0f,
    )
    fun composeUi_columnMappingSamplePreview_wrapsWithoutTruncationAt200PercentFontScaleAndMasksAmounts() {
        val headers =
            listOf(
                "Transaction Date",
                "Merchant Description & Branch",
                "Settlement Amount INR",
                "Payment Channel",
                "Reference Number",
            )
        val sampleRow =
            listOf(
                "2026-03-15",
                "Sri Lakshmi Narasimha Organic Super Market Bengaluru",
                "-12450.75",
                "UPI Collect",
                "RRN998877665544",
            )
        val expectedHeaderText = headers.joinToString(" | ")
        val expectedMaskedSampleText =
            listOf(
                "2026-03-15",
                "Sri Lakshmi Narasimha Organic Super Market Bengaluru",
                "Amount hidden",
                "UPI Collect",
                "RRN998877665544",
            ).joinToString(" | ")

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    PassbookCsvImportSheet(
                        uiState =
                            CsvImportUiState(
                                isSheetVisible = true,
                                step = CsvImportWizardStep.COLUMN_MAPPING,
                                preview =
                                    CsvImportDryRunPreview(
                                        fileName = "wide_preview.csv",
                                        detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                                        headers = headers,
                                        sampleRows = listOf(sampleRow),
                                        mapping =
                                            CsvColumnMapping(
                                                dateColumnIndex = 0,
                                                merchantColumnIndex = 1,
                                                amountColumnIndex = 2,
                                            ),
                                        totalDataRows = 1,
                                        candidates = emptyList(),
                                        errors = emptyList(),
                                    ),
                            ),
                        hideBalances = true,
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

        val headerNode =
            composeRule
                .onNodeWithText(expectedHeaderText)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val headerLayout = requireTextLayoutResult(headerNode)
        assertTrue(
            "Expected wide CSV preview header to wrap past 2 lines at 200% font scale, got ${headerLayout.lineCount}",
            headerLayout.lineCount > 2,
        )
        assertFalse("Expected CSV preview header not to overflow visually", headerLayout.hasVisualOverflow)
        assertFalse(
            "Expected CSV preview header not to ellipsize",
            headerLayout.isLineEllipsized(headerLayout.lineCount - 1),
        )

        val sampleNode =
            composeRule
                .onNodeWithText(expectedMaskedSampleText)
                .performScrollTo()
                .assertIsDisplayed()
                .fetchSemanticsNode()
        val sampleLayout = requireTextLayoutResult(sampleNode)
        assertTrue(
            "Expected wide CSV sample row to wrap past 2 lines at 200% font scale, got ${sampleLayout.lineCount}",
            sampleLayout.lineCount > 2,
        )
        assertFalse("Expected CSV sample row not to overflow visually", sampleLayout.hasVisualOverflow)
        assertFalse(
            "Expected CSV sample row not to ellipsize",
            sampleLayout.isLineEllipsized(sampleLayout.lineCount - 1),
        )
    }

    private fun hasAncestorWithProperty(
        node: SemanticsNode,
        property: SemanticsPropertyKey<*>,
    ): Boolean {
        var current = node.parent
        while (current != null) {
            if (current.config.contains(property)) {
                return true
            }
            current = current.parent
        }
        return false
    }

    private fun requireTextLayoutResult(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)
        assertTrue("Expected GetTextLayoutResult semantics action on node", action != null)
        assertTrue(
            "Expected GetTextLayoutResult semantics action to succeed",
            action!!.action?.invoke(results) == true,
        )
        assertTrue("Expected non-empty TextLayoutResult list", results.isNotEmpty())
        return results.first()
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
