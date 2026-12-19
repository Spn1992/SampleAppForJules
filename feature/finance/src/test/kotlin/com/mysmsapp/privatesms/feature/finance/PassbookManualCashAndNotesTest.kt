package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PassbookManualCashAndNotesTest {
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

    private val nov18Millis = ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov20Millis = ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun sharedPreferencesStore_persistsManualCashAndAnnotationsAcrossRestartsAndClearsOnErasure() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsName = "test_passbook_local_meta_${System.nanoTime()}"

        val store1 = SharedPreferencesPassbookLocalMetadataStore(context, prefsName = prefsName)
        val expense =
            ManualCashExpense(
                id = "cash_kirana_1",
                merchantName = "Local Kirana",
                amountPaise = 45_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nov18Millis,
                note = "Monthly rice and pulses",
                tags = listOf("groceries", "Home", "home"),
            )
        store1.upsertManualCashExpense(expense)
        store1.setAnnotation(
            transactionId = "sms-txn-1",
            note = "Client lunch receipt",
            tags = parseTransactionTags("work, #reimburse, Work"),
        )
        runBlocking { store1.awaitPendingWrites() }

        // Re-instantiate store against the same SharedPreferences
        val store2 = SharedPreferencesPassbookLocalMetadataStore(context, prefsName = prefsName)
        assertEquals(1, store2.manualCashExpenses.value.size)
        val restoredExpense = store2.manualCashExpenses.value.first()
        assertEquals("cash_kirana_1", restoredExpense.id)
        assertEquals("Local Kirana", restoredExpense.merchantName)
        assertEquals(45_000L, restoredExpense.amountPaise)
        assertEquals(PassbookExpenseCategory.FOOD_AND_DINING, restoredExpense.category)
        assertEquals("Monthly rice and pulses", restoredExpense.note)
        assertEquals(listOf("groceries", "Home"), restoredExpense.tags)

        val restoredAnnotation = store2.annotations.value["sms-txn-1"]
        assertEquals("Client lunch receipt", restoredAnnotation?.note)
        assertEquals(listOf("work", "reimburse"), restoredAnnotation?.tags)

        // Full erasure wipes persisted store
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        runBlocking { store2.awaitPendingWrites() }
        assertTrue(store2.manualCashExpenses.value.isEmpty())
        assertTrue(store2.annotations.value.isEmpty())

        val store3 = SharedPreferencesPassbookLocalMetadataStore(context, prefsName = prefsName)
        assertTrue(store3.manualCashExpenses.value.isEmpty())
        assertTrue(store3.annotations.value.isEmpty())
    }

    @Test
    fun passbookViewModel_mergesManualCashIntoSpendCategoriesBudgetsAndSearchesNotesAndTags() {
        val vm =
            createSeededViewModel(
                localStore = InMemoryPassbookLocalMetadataStore(),
                budgetStore = createBudgetStoreForManualCashTest(),
            )

        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        assertEquals(60_000L, vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])
        assertTrue(
            vm.uiState.value.budgetSummary.activeAlerts
                .isEmpty(),
        )

        vm.upsertManualCashExpense(sampleCashTravelExpense())

        val afterAdd = vm.uiState.value
        assertEquals(95_000L, afterAdd.summary.netSpendPaise)
        assertEquals(2, afterAdd.summary.settledExpenseCount)
        assertEquals(35_000L, afterAdd.categoryTotalsPaise[PassbookExpenseCategory.TRAVEL])
        assertEquals(60_000L, afterAdd.categoryTotalsPaise[PassbookExpenseCategory.FOOD_AND_DINING])
        assertEquals(BudgetAlertLevel.WARNING_80, afterAdd.budgetSummary.overallProgress?.alertLevel)
        assertEquals(
            BudgetAlertLevel.EXCEEDED_100,
            afterAdd.budgetSummary.categoryProgresses
                .first { it.category == PassbookExpenseCategory.TRAVEL }
                .alertLevel,
        )
        assertTrue(afterAdd.summary.spendChartBuckets.any { it.key == "manual_cash" && it.amountPaise == 35_000L })

        val smsTxnId =
            afterAdd.summary.settledActivity
                .first { !isManualCashTransaction(it) }
                .id
        vm.setTransactionAnnotation(smsTxnId, "Team offsite dinner", listOf("team-outing", "receipt-saved"))

        assertSearchMatchesSingleId(vm, "offsite", smsTxnId)
        assertSearchMatchesSingleId(vm, "receipt-saved", smsTxnId)
        assertSearchMatchesSingleId(vm, "Airport drop", "cash_auto_1")
        assertSearchMatchesSingleId(vm, "reimburse", "cash_auto_1")

        vm.setSearchQuery("")
        vm.deleteManualCashExpense("cash_auto_1")
        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        assertNull(vm.uiState.value.categoryTotalsPaise[PassbookExpenseCategory.TRAVEL])
        assertFalse(
            vm.uiState.value.summary.settledActivity
                .any { it.id == "cash_auto_1" },
        )
    }

    @Test
    fun passbookScreen_addEditDeleteManualCashAndSearchNotesTagsEndToEnd() {
        val vm = createSeededViewModel(localStore = InMemoryPassbookLocalMetadataStore())
        renderPassbook(vm)

        val createdCash = addManualCashExpenseViaSheet(vm)
        assertEquals(85_000L, vm.uiState.value.summary.netSpendPaise)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_${createdCash.id}"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_cash_badge_${createdCash.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("txn_note_${createdCash.id}", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("txn_tag_${createdCash.id}_office", useUnmergedTree = true).assertIsDisplayed()

        annotateSwiggyViaDetailSheet(vm)

        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("passbook_search_input"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("passbook_search_input").performTextInput("celebration")
        composeRule.waitForIdle()
        assertEquals(1, vm.uiState.value.filteredSettledActivity.size)
        assertEquals(
            "SMS-SWIGGY-1",
            vm.uiState.value.filteredSettledActivity
                .first()
                .sourceSmsId,
        )

        composeRule.onNodeWithTag("passbook_search_input").performTextClearance()
        composeRule.waitForIdle()
        deleteManualCashViaDetailSheet(vm, createdCash.id)
        assertEquals(60_000L, vm.uiState.value.summary.netSpendPaise)
        composeRule.onNodeWithText("Chai Stall").assertDoesNotExist()
    }

    private fun createBudgetStoreForManualCashTest(): PassbookBudgetStore =
        InMemoryPassbookBudgetStore(
            initialBudgets =
                listOf(
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 100_000L,
                    ),
                    PassbookBudgetConfig(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 30_000L,
                    ),
                ),
        )

    private fun sampleCashTravelExpense(): ManualCashExpense =
        ManualCashExpense(
            id = "cash_auto_1",
            merchantName = "Auto Rickshaw",
            amountPaise = 35_000L,
            category = PassbookExpenseCategory.TRAVEL,
            occurredAtEpochMillis = nov20Millis,
            note = "Airport drop in rain",
            tags = listOf("commute", "reimburse"),
        )

    private fun assertSearchMatchesSingleId(
        vm: PassbookViewModel,
        query: String,
        expectedId: String,
    ) {
        vm.setSearchQuery(query)
        assertEquals(
            listOf(expectedId),
            vm.uiState.value.filteredSettledActivity
                .map { it.id },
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
                    onSearchQueryChange = vm::setSearchQuery,
                    onSaveManualCashExpense = vm::upsertManualCashExpense,
                    onDeleteManualCashExpense = vm::deleteManualCashExpense,
                    onSaveTransactionAnnotation = vm::setTransactionAnnotation,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun addManualCashExpenseViaSheet(vm: PassbookViewModel): ManualCashExpense {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookManualCashTestTags.ADD_CASH_BUTTON))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.ADD_CASH_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookManualCashTestTags.AMOUNT_INPUT).performScrollTo().performTextInput("250")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.MERCHANT_INPUT).performScrollTo().performTextInput("Chai Stall")
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.categoryChip(PassbookExpenseCategory.FOOD_AND_DINING))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.NOTE_INPUT).performScrollTo().performTextInput("Evening snacks")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.TAGS_INPUT).performScrollTo().performTextInput("office, cash-tip")
        composeRule.onNodeWithTag(PassbookManualCashTestTags.SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.manualCashExpenses.size == 1
        }
        composeRule.waitForIdle()
        return vm.uiState.value.manualCashExpenses
            .first()
    }

    private fun annotateSwiggyViaDetailSheet(vm: PassbookViewModel) {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-SWIGGY-1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_SMS-SWIGGY-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_detail_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("detail_note_input").performScrollTo().performTextInput("Birthday pizza")
        composeRule.onNodeWithTag("detail_tags_input").performScrollTo().performTextInput("celebration, family")
        composeRule.onNodeWithTag("save_override_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.selectedTransactionId == null &&
                vm.uiState.value.transactionAnnotations.values
                    .any { it.note == "Birthday pizza" }
        }
        composeRule.waitForIdle()
    }

    private fun deleteManualCashViaDetailSheet(
        vm: PassbookViewModel,
        cashId: String,
    ) {
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_$cashId"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_manual_$cashId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DELETE_CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            vm.uiState.value.manualCashExpenses
                .isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createSeededViewModel(
        localStore: PassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
        budgetStore: PassbookBudgetStore = InMemoryPassbookBudgetStore(),
    ): PassbookViewModel {
        val sms =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-SWIGGY-1",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.600.00 From HDFC Bank A/C *1234 To SWIGGY On 18-11-26 Ref 631812345678. Avl Bal Rs.25,000.00",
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
                budgetStore = budgetStore,
                localMetadataStore = localStore,
            )
        runBlocking {
            vm.ingestMessages(
                messages = sms,
                referenceTimeMillis = nov20Millis,
                monthLabelOverride = "Nov 2026",
            )
        }
        return vm
    }
}
