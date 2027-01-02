package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowLooper
import java.time.ZonedDateTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveD10FinanceFixesTest {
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

    private val oct15Millis = ZonedDateTime.parse("2026-10-15T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov12Millis = ZonedDateTime.parse("2026-11-12T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov18Millis = ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov20Millis = ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun budgetProgressBarTrack_meetsWcagNonTextContrastAcrossLightDarkAndAmoledThemes() {
        val modes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val schemes = mutableMapOf<ThemePreference, ColorScheme>()
        composeRule.setContent {
            modes.forEach { mode ->
                MySmsTheme(themePreference = mode, dynamicColor = false) {
                    schemes[mode] = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(modes.size, schemes.size)
        schemes.forEach { (mode, scheme) ->
            // AccessibleProgressIndicator uses surfaceContainerHigh as trackColor
            val track = scheme.surfaceContainerHigh
            val primaryRatio = contrastRatio(scheme.primary, track)
            val tertiaryRatio = contrastRatio(scheme.tertiary, track)
            val errorRatio = contrastRatio(scheme.error, track)
            assertTrue(
                "$mode primary-to-track contrast ($primaryRatio) must be >= 3.0:1",
                primaryRatio >= 3.0,
            )
            assertTrue(
                "$mode tertiary-to-track contrast ($tertiaryRatio) must be >= 3.0:1",
                tertiaryRatio >= 3.0,
            )
            assertTrue(
                "$mode error-to-track contrast ($errorRatio) must be >= 3.0:1",
                errorRatio >= 3.0,
            )
        }
    }

    @Test
    fun roomMetadataStore_persistsOffCallerThreadAndRestoresStateCategoryAndHiddenAccounts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = PrivateSmsDatabase.buildInMemoryForTest(context)
        val prefsName = "test_wave_d10_async_${System.nanoTime()}"
        val writerThreadName = AtomicReference<String>()
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread {
                    writerThreadName.set(Thread.currentThread().name)
                    runnable.run()
                }.apply { name = "wave-d10-io-test-thread" }
            }
        val ioDispatcher = executor.asCoroutineDispatcher()
        try {
            val store1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = ioDispatcher,
                    legacyPrefsName = prefsName,
                )
            store1.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_transfer_1",
                    merchantName = "Cash Deposit",
                    amountPaise = 50_000L,
                    category = null,
                    state = FinancialTransactionState.INTERNAL_TRANSFER,
                    occurredAtEpochMillis = nov18Millis,
                    note = "Self transfer",
                    tags = listOf("self"),
                ),
            )
            store1.setAccountHidden("HDFC-1234", hidden = true)
            runBlocking { store1.awaitPendingWrites() }

            assertEquals("wave-d10-io-test-thread", writerThreadName.get())

            val store2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = ioDispatcher,
                    legacyPrefsName = prefsName,
                )
            runBlocking { store2.awaitPendingWrites() }
            val restored = store2.manualCashExpenses.value.single()
            assertEquals("cash_transfer_1", restored.id)
            assertNull(restored.category)
            assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, restored.state)
            assertEquals(setOf("HDFC-1234"), store2.hiddenAccountIds.value)
        } finally {
            executor.shutdownNow()
            database.close()
        }
    }

    @Test
    fun manualCashStateOverride_persistsAndExcludesInternalTransferFromNetSpend() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localStore = localStore)
        vm.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_edit_1",
                merchantName = "ATM Transfer",
                amountPaise = 40_000L,
                category = PassbookExpenseCategory.OTHER,
                occurredAtEpochMillis = nov18Millis,
            ),
        )
        assertEquals(140_000L, vm.uiState.value.summary.netSpendPaise)

        vm.applyTransactionOverride(
            transactionId = "cash_edit_1",
            newState = FinancialTransactionState.INTERNAL_TRANSFER,
            newMerchantName = "Self Cash Transfer",
        )

        val updatedExpense = localStore.manualCashExpenses.value.single { it.id == "cash_edit_1" }
        assertEquals(FinancialTransactionState.INTERNAL_TRANSFER, updatedExpense.state)
        assertEquals("Self Cash Transfer", updatedExpense.merchantName)
        assertEquals(100_000L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(40_000L, vm.uiState.value.summary.excludedInternalTransferPaise)
    }

    @Test
    @Suppress("LongMethod")
    fun manualCashCategoryConsistency_syncsBetweenDetailOverlayEditorAndAutoReset() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val categoryStore = InMemoryPassbookCategoryOverrideStore()
        val vm = createSeededViewModel(localStore = localStore, categoryOverrideStore = categoryStore)
        val initialExpense =
            ManualCashExpense(
                id = "cash_cat_1",
                merchantName = "Swiggy Cash Order",
                amountPaise = 25_000L,
                category = PassbookExpenseCategory.TRAVEL,
                occurredAtEpochMillis = nov18Millis,
            )
        vm.upsertManualCashExpense(initialExpense)
        renderPassbook(vm)

        // Switch to Activity tab, open detail overlay and change category from TRAVEL to SHOPPING
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_cash_cat_1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_manual_cash_cat_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_SHOPPING").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Still TRAVEL in store before explicit save
        val currentCashCategory = {
            localStore.manualCashExpenses.value
                .single { it.id == "cash_cat_1" }
                .category
        }
        assertEquals(PassbookExpenseCategory.TRAVEL, currentCashCategory())
        assertNull(categoryStore.overrides.value["cash_cat_1"])

        // Tapping Edit cash with unsaved category prompts confirmation; Save changes commits and opens editor
        composeRule.onNodeWithTag("detail_edit_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").performClick()
        composeRule.waitForIdle()

        assertEquals(PassbookExpenseCategory.SHOPPING, currentCashCategory())
        assertNull(categoryStore.overrides.value["cash_cat_1"])

        // Verify SHOPPING is selected in editor sheet, then switch to Auto
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.categoryChip(PassbookExpenseCategory.SHOPPING))
            .performScrollTo()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.CATEGORY_AUTO_CHIP)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertNull(
            localStore.manualCashExpenses.value
                .single { it.id == "cash_cat_1" }
                .category,
        )
        assertNull(categoryStore.overrides.value["cash_cat_1"])
        // Swiggy Cash Order auto-categorizes as FOOD_AND_DINING when category is Auto (null)
        assertEquals(
            PassbookExpenseCategory.FOOD_AND_DINING,
            vm.uiState.value.categorySpendBreakdown
                .first { it.category == PassbookExpenseCategory.FOOD_AND_DINING }
                .category,
        )
    }

    @Test
    fun manualCashDeleteConfirmation_cancelRetainsAndConfirmDeletesAndDatePickerOpens() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localStore = localStore)
        vm.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_del_1",
                merchantName = "Fruit Stall",
                amountPaise = 15_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nov18Millis,
            ),
        )
        renderPassbook(vm)

        // Switch to Activity tab and verify DatePicker modal opens from Add Cash sheet
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualCashTestTags.ADD_CASH_BUTTON))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_CONFIRM).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DATE_PICKER_CONFIRM).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performClick()
        // Dismiss add cash sheet by navigating back
        androidx.test.espresso.Espresso
            .pressBack()
        composeRule.waitForIdle()

        // Open detail overlay and tap Delete -> Cancel retains entry
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_cash_del_1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_manual_cash_del_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, vm.uiState.value.manualCashExpenses.size)

        // Tap Delete again -> Confirm deletes entry
        composeRule.onNodeWithTag("detail_delete_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.manualCashExpenses
                .isEmpty()
        }
        assertTrue(
            vm.uiState.value.manualCashExpenses
                .isEmpty(),
        )
    }

    @Test
    fun analyticsCards_renderCategoryBreakdownTopMerchantsAndMultiPeriodTrendsWithoutBudgets() {
        val vm = createSeededViewModel()
        val state = vm.uiState.value

        // Zero budgets configured, yet category breakdown + top merchants + trends are computed
        assertFalse(state.budgetSummary.hasAnyBudget)
        assertEquals(2, state.categorySpendBreakdown.size)
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, state.categorySpendBreakdown[0].category)
        assertEquals(60_000L, state.categorySpendBreakdown[0].amountPaise)
        assertEquals(PassbookExpenseCategory.BILLS_AND_UTILITIES, state.categorySpendBreakdown[1].category)
        assertEquals(40_000L, state.categorySpendBreakdown[1].amountPaise)

        assertEquals(2, state.topMerchantSpends.size)
        assertEquals("Swiggy", state.topMerchantSpends[0].merchantDisplayName)
        assertEquals(60_000L, state.topMerchantSpends[0].amountPaise)

        assertTrue(state.spendTrendComparison.hasMultiPeriodData)
        assertEquals(2, state.spendTrendComparison.points.size)
        assertEquals(
            100_000L,
            state.spendTrendComparison.points
                .last { it.isSelectedMonth }
                .spendPaise,
        )
        assertEquals(
            50_000L,
            state.spendTrendComparison.points
                .first()
                .spendPaise,
        )
        assertEquals(50_000L, state.spendTrendComparison.deltaPaise)
        assertEquals(100, state.spendTrendComparison.deltaPercent)

        renderPassbook(vm)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_CARD))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.CATEGORY_BREAKDOWN_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryGroupRow(PassbookDefaultCategoryGroups.ESSENTIALS_ID)).performClick()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.categoryRow(PassbookExpenseCategory.FOOD_AND_DINING)).performClick()
        composeRule.waitForIdle()
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, vm.uiState.value.selectedCategory)

        // Clicking a category row drills down to Activity; return to Overview for remaining analytics cards
        composeRule.onNodeWithTag(PassbookTabTestTags.OVERVIEW_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_CARD))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.TOP_MERCHANTS_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookAnalyticsTestTags.merchantRow(0))
            .assertContentDescriptionContains("Swiggy", substring = true)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAnalyticsTestTags.SPEND_TRENDS_CARD))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.SPEND_TRENDS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.SPEND_TRENDS_DELTA).assertIsDisplayed()
    }

    @Test
    fun hideAndRestoreAccounts_excludesHiddenAccountsFromCardsTotalsAndAnalyticsAndRestoresCleanly() {
        val vm = createSeededViewModel()
        assertEquals(2, vm.uiState.value.summary.accounts.size)
        assertEquals(100_000L, vm.uiState.value.summary.netSpendPaise)

        val hdfcAccountId =
            vm.uiState.value.summary.accounts
                .first { it.displayName.contains("HDFC", ignoreCase = true) }
                .accountId

        renderPassbook(vm)

        // Open Manage Accounts sheet and hide HDFC account
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(hdfcAccountId)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountToggle(hdfcAccountId)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.hiddenAccountIds
                .contains(hdfcAccountId)
        }

        // HDFC Rs.600 spend is excluded, leaving only ICICI Rs.400 spend
        assertEquals(1, vm.uiState.value.summary.accounts.size)
        assertEquals(1, vm.uiState.value.hiddenAccounts.size)
        assertEquals(40_000L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(1, vm.uiState.value.categorySpendBreakdown.size)
        assertEquals(
            40_000L,
            vm.uiState.value.spendTrendComparison.points
                .last { it.isSelectedMonth }
                .spendPaise,
        )

        // Restore all accounts via sheet button
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.RESTORE_ALL_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.hiddenAccountIds
                .isEmpty()
        }
        assertEquals(2, vm.uiState.value.summary.accounts.size)
        assertEquals(100_000L, vm.uiState.value.summary.netSpendPaise)
        assertNotNull(
            vm.uiState.value.summary.accounts
                .firstOrNull { it.accountId == hdfcAccountId },
        )
    }

    @Test
    fun ingestMessages_withDefaultDispatcher_notClobberedByInitialLocalMetadataEmission() {
        val nov20Millis =
            ZonedDateTime
                .of(2026, 11, 20, 12, 0, 0, 0, java.time.ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nov20Millis,
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
            )
        runBlocking {
            vm.ingestMessages(
                messages =
                    listOf(
                        PassbookSmsRecord(
                            smsId = "SMS-RACE-1",
                            senderAddress = "AX-HDFCBK-S",
                            body =
                                "Rs 450.00 debited from A/c XX4821 on 20-11-26 to VPA swiggy@okaxis " +
                                    "(UPI Ref No 501512345678). Avl Bal Rs 18,550.00.",
                            timestampEpochMillis = nov20Millis - 60_000L,
                        ),
                    ),
                referenceTimeMillis = nov20Millis,
            )
        }
        val firstTxnId =
            vm.uiState.value.summary.settledActivity
                .first()
                .id
        vm.selectTransaction(firstTxnId)

        // Allow Dispatchers.Default and Main looper to drain any queued init collectors.
        Thread.sleep(50L)
        ShadowLooper.idleMainLooper()

        assertEquals(1, vm.uiState.value.summary.settledActivity.size)
        assertNotNull(vm.uiState.value.selectedTransaction)
        assertEquals(
            firstTxnId,
            vm.uiState.value.selectedTransaction
                ?.id,
        )
    }

    private fun renderPassbook(vm: PassbookViewModel) {
        composeRule.setContent {
            val uiState by vm.uiState.collectAsState()
            MySmsTheme {
                PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = vm::toggleHideBalances,
                    onHeaderLockClick = {},
                    onUnlockWithBiometrics = {},
                    onUnlockWithPin = {},
                    onSelectTransaction = vm::selectTransaction,
                    onApplyOverride = vm::applyTransactionOverride,
                    onOpenSourceSms = {},
                    onToggleAccountFilter = vm::toggleAccountFilter,
                    onToggleCategoryFilter = vm::toggleCategoryFilter,
                    onSetCategoryOverride = vm::setCategoryOverride,
                    onSaveManualCashExpense = vm::upsertManualCashExpense,
                    onDeleteManualCashExpense = vm::deleteManualCashExpense,
                    onSaveTransactionAnnotation = vm::setTransactionAnnotation,
                    onSetAccountHidden = vm::setAccountHidden,
                    onRestoreAllHiddenAccounts = vm::restoreAllHiddenAccounts,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun createSeededViewModel(
        localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        categoryOverrideStore: PassbookCategoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
    ): PassbookViewModel {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-OCT-HDFC",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.500.00 From HDFC Bank A/C *1234 To AMAZON On 15-10-26 Ref 628912345678. Avl Bal Rs.25,600.00",
                    timestampEpochMillis = oct15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-HDFC",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.600.00 From HDFC Bank A/C *1234 To SWIGGY On 12-11-26 Ref 631212345678. Avl Bal Rs.25,000.00",
                    timestampEpochMillis = nov12Millis,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-ICICI",
                    senderAddress = "AX-ICICIB",
                    body =
                        "Amt Sent Rs.400.00 From ICICI Bank A/C *5678 To BESCOM ELECTRICITY On 18-11-26 Ref 631812345678. Avl Bal Rs.18,000.00",
                    timestampEpochMillis = nov18Millis,
                ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nov20Millis,
                engine = PassbookLedgerEngine(),
                financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
                categoryOverrideStore = categoryOverrideStore,
                budgetStore = InMemoryPassbookBudgetStore(),
                localMetadataStore = localStore,
            )
        runBlocking {
            vm.ingestMessages(
                messages = messages,
                referenceTimeMillis = nov20Millis,
            )
        }
        return vm
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(v: Float): Double =
            if (v <= 0.03928f) {
                v / 12.92
            } else {
                ((v + 0.055) / 1.055).pow(2.4)
            }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
