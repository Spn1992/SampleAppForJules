package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAt3FinanceA11yAndCleanupTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val activityInfo =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun settledActivityFilterChips_renderSelectedCheckmarkIconAndRadioRole() {
        composeRule.setContent {
            var selectedDirection by remember { mutableStateOf(PassbookDirectionFilter.ALL) }
            var selectedCategory by remember { mutableStateOf<PassbookExpenseCategory?>(null) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = sampleSummary(),
                            directionFilter = selectedDirection,
                            selectedCategory = selectedCategory,
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                    onSelectDirectionFilter = { selectedDirection = it },
                    onToggleCategoryFilter = { category ->
                        selectedCategory = if (selectedCategory == category) null else category
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookActivityFilterTestTags.FILTERS_BUTTON))
        composeRule.onNodeWithTag(PassbookActivityFilterTestTags.FILTERS_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("passbook_direction_ALL")
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("passbook_direction_ALL")),
                useUnmergedTree = true,
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("passbook_category_FOOD_AND_DINING").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_category_FOOD_AND_DINING").assertIsSelected()
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and
                    hasAnyAncestor(hasTestTag("passbook_category_FOOD_AND_DINING")),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }

    @Test
    fun transactionDetailSheet_stateAndCategoryChips_renderSelectedCheckmarkIconAndSemantics() {
        val summary = sampleSummary()
        val txn = summary.settledActivity.first()
        composeRule.setContent {
            var categoryOverride by remember { mutableStateOf<PassbookExpenseCategory?>(null) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summary,
                            selectedTransactionId = txn.id,
                            categoryOverrides = categoryOverride?.let { mapOf(txn.id to it) } ?: emptyMap(),
                        ),
                    onToggleHideBalances = {},
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onSetCategoryOverride = { _, category -> categoryOverride = category },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_more_details_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertRadioChipSelectedWithCheckmark("state_chip_${FinancialTransactionState.POSTED_EXPENSE.name}")
        assertRadioChipSelectedWithCheckmark("category_chip_AUTO")

        composeRule.onNodeWithTag("category_chip_TRAVEL").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertRadioChipSelectedWithCheckmark("category_chip_TRAVEL")
    }

    private fun assertRadioChipSelectedWithCheckmark(chipTag: String) {
        composeRule
            .onNodeWithTag(chipTag)
            .performScrollTo()
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(chipTag)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
    }

    @Test
    fun budgetEditorDialog_atFontScale200AndAmoled_exposesSemanticsAndReflows() {
        val budgets =
            listOf(
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                ),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme(themePreference = ThemePreference.AMOLED) {
                    PassbookBudgetEditorDialog(
                        initialCategory = null,
                        monthLabel = "Nov 2026",
                        activeYearMonth = "2026-11",
                        existingBudgets = budgets,
                        hideBalances = false,
                        onDismiss = {},
                        onSave = { _, _, _ -> },
                        onClear = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val overallTypeTag = PassbookBudgetTestTags.scopeTypeChip(PassbookBudgetScopeType.OVERALL)
        composeRule
            .onNodeWithTag(overallTypeTag)
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        composeRule
            .onNode(
                hasTestTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG) and hasAnyAncestor(hasTestTag(overallTypeTag)),
                useUnmergedTree = true,
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(null)).assertDoesNotExist()
        composeRule.onNodeWithTag(PassbookBudgetTestTags.scopeChip(PassbookExpenseCategory.FOOD_AND_DINING)).assertDoesNotExist()

        // Clear amount and attempt save -> programmatic error semantics exposed on text field
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT)
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_SAVE_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_AMOUNT_INPUT)
            .performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        composeRule
            .onNodeWithTag(PassbookBudgetTestTags.BUDGET_CLEAR_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun budgetEditorDialog_monthOnlyCheckbox_exposesSingleToggleableRowWithCheckboxRoleAndState() {
        composeRule.setContent {
            MySmsTheme {
                PassbookBudgetEditorDialog(
                    initialCategory = null,
                    monthLabel = "Nov 2026",
                    activeYearMonth = "2026-11",
                    existingBudgets = emptyList(),
                    hideBalances = false,
                    onDismiss = {},
                    onSave = { _, _, _ -> },
                    onClear = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        val checkboxRow = composeRule.onNodeWithTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX)
        checkboxRow
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsOff()

        val nodeText =
            checkboxRow
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString(" ") { it.text }
        assertTrue("Expected merged month-only label text, got: $nodeText", nodeText.contains("Apply to Nov 2026 only"))

        // Verify there is no nested duplicate toggleable Checkbox child inside the row
        val nestedToggleables =
            composeRule
                .onAllNodes(
                    isToggleable() and hasAnyAncestor(hasTestTag(PassbookBudgetTestTags.BUDGET_MONTH_ONLY_CHECKBOX)),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        assertEquals("Checkbox child must be non-interactive (onCheckedChange = null)", 0, nestedToggleables.size)

        checkboxRow.performClick()
        composeRule.waitForIdle()
        checkboxRow
            .assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
    }

    @Test
    fun passbookScreen_statusBannersAndBalanceToggle_exposePoliteLiveRegionsAndStateDescription() {
        val summaryWithMandate = sampleSummary().copy(openUpcomingMandates = listOf(sampleUpcomingMandate()))

        composeRule.setContent {
            var hideBalances by remember { mutableStateOf(false) }
            MySmsTheme {
                PassbookScreen(
                    state =
                        PassbookUiState(
                            messages = emptyList(),
                            summary = summaryWithMandate,
                            hideBalances = hideBalances,
                            isFinanceLockEnabled = true,
                            isFinanceLocked = false,
                            isExportingCsv = true,
                        ),
                    onToggleHideBalances = { hideBalances = !hideBalances },
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = {},
                    onApplyOverride = { _, _, _ -> },
                    onOpenSourceSms = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("finance_lock_active_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("passbook_csv_exporting_banner")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("upcoming_autopay_banner"))
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("upcoming_autopay_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("upcoming_autopay_header")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("mandate_row_SMS-M-A11Y")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val hideBtn = composeRule.onNodeWithTag("toggle_hide_balances")
        assertEquals("Balances visible", hideBtn.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        hideBtn.performClick()
        composeRule.waitForIdle()
        assertEquals("Balances hidden", hideBtn.fetchSemanticsNode().config[SemanticsProperties.StateDescription])
    }

    private fun sampleUpcomingMandate(): FinancialTransaction =
        FinancialTransaction(
            id = "mandate-a11y",
            sourceSmsId = "SMS-M-A11Y",
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.UPCOMING_MANDATE,
            mandateStatus = MandateLifecycleStatus.OPEN,
            umnOrMandateRef = "netflix@hdfcbank",
            merchantRaw = "NETFLIX",
            merchantNormalized = "netflix",
            merchantDisplayName = "Netflix",
            amountPaise = 64_900L,
            scheduledDebitEpochMillis = 1_764_586_400_000L,
            occurredAtEpochMillis = 1_764_500_000_000L,
            paymentRail = PaymentRail.UPI_AUTOPAY,
            direction = TransactionDirection.NOTICE,
        )

    @Test
    fun csvExporter_usesRootLocaleDecimalFormatRegardlessOfDefaultLocale() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val txn =
                FinancialTransaction(
                    id = "txn-fr",
                    sourceSmsId = "sms-fr",
                    accountId = "acct-hdfc-1234",
                    institution = "HDFC Bank",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "SWIGGY",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 149_950L,
                    occurredAtEpochMillis = 1_764_400_000_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                )
            val out = ByteArrayOutputStream()
            PassbookCsvExporter.writeTransactionsToStream(listOf(txn), out)
            val csv = out.toString(StandardCharsets.UTF_8.name())
            assertTrue("Expected dot-decimal amount_inr under Locale.FRANCE: $csv", csv.contains(",1499.50,"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w320dp-h640dp-xxhdpi")
    fun transactionDetailOverlay_manualCashHeader_reflowsAtFontScale200And320dpWidth() {
        val cashExpense =
            ManualCashExpense(
                id = "cash_reflow_1",
                merchantName = "Local Kirana",
                amountPaise = 25_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = 1_764_400_000_000L,
            )
        val cashTxn = cashExpense.toFinancialTransaction()
        val summary = sampleSummary().copy(settledActivity = listOf(cashTxn), allTransactions = listOf(cashTxn))
        var deleteClicked = false
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    PassbookScreen(
                        state =
                            PassbookUiState(
                                messages = emptyList(),
                                summary = summary,
                                manualCashExpenses = listOf(cashExpense),
                                selectedTransactionId = cashTxn.id,
                            ),
                        onToggleHideBalances = {},
                        onHeaderLockClick = {},
                        onUnlockWithBiometrics = {},
                        onUnlockWithPin = {},
                        onSelectTransaction = {},
                        onApplyOverride = { _, _, _ -> },
                        onOpenSourceSms = {},
                        onSaveManualCashExpense = {},
                        onDeleteManualCashExpense = { deleteClicked = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertManualCashHeaderReflowBounds()
        composeRule.onNodeWithTag("detail_edit_cash_button").performClick()
        composeRule.waitForIdle()
        assertTrue(!deleteClicked)
    }

    private fun assertManualCashHeaderReflowBounds() {
        val sheetBounds = composeRule.onNodeWithTag("transaction_detail_sheet").getUnclippedBoundsInRoot()
        val labelNode = composeRule.onNodeWithText("Manual Cash Expense").assertIsDisplayed()
        val editNode = composeRule.onNodeWithTag("detail_edit_cash_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val deleteNode = composeRule.onNodeWithTag("detail_delete_cash_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        val editBounds = editNode.getUnclippedBoundsInRoot()
        val deleteBounds = deleteNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Expected manual cash label within sheet bounds: label=$labelBounds sheet=$sheetBounds",
            labelBounds.left >= sheetBounds.left && labelBounds.right <= sheetBounds.right,
        )
        assertTrue(
            "Expected Edit cash entry button within sheet bounds: edit=$editBounds sheet=$sheetBounds",
            editBounds.left >= sheetBounds.left && editBounds.right <= sheetBounds.right,
        )
        assertTrue(
            "Expected Delete button within sheet bounds: delete=$deleteBounds sheet=$sheetBounds",
            deleteBounds.left >= sheetBounds.left && deleteBounds.right <= sheetBounds.right,
        )
        assertTrue(
            "Expected Edit button to sit below or cleanly beside label without overlap: label=$labelBounds edit=$editBounds",
            editBounds.top >= labelBounds.bottom || editBounds.left >= labelBounds.right,
        )
        assertTrue(
            "Expected Delete button not to overlap Edit button: edit=$editBounds delete=$deleteBounds",
            deleteBounds.top >= editBounds.bottom || deleteBounds.left >= editBounds.right,
        )
    }

    private fun sampleSummary(): MonthlyPassbookSummary {
        val txn =
            FinancialTransaction(
                id = "txn-1",
                sourceSmsId = "SMS-1",
                accountId = "acct-hdfc-1234",
                institution = "HDFC Bank",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                merchantRaw = "SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                amountPaise = 50_000L,
                occurredAtEpochMillis = 1_764_400_000_000L,
                paymentRail = PaymentRail.UPI,
                direction = TransactionDirection.DEBIT,
            )
        return MonthlyPassbookSummary(
            monthLabel = "Nov 2026",
            netSpendPaise = 50_000L,
            settledExpenseCount = 1,
            excludedInternalTransferPaise = 0L,
            excludedMandateCapPaise = 0L,
            accounts = emptyList(),
            openUpcomingMandates = emptyList(),
            expiredMandates = emptyList(),
            mandateRegistrations = emptyList(),
            settledActivity = listOf(txn),
            allTransactions = listOf(txn),
            syncedReminders = emptyList(),
            spendChartBuckets = emptyList(),
        )
    }
}
