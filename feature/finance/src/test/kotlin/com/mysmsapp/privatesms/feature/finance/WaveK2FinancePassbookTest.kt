package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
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
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveK2FinancePassbookTest {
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

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val oct15Millis = ZonedDateTime.parse("2026-10-15T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov12Millis = ZonedDateTime.parse("2026-11-12T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov15Millis = ZonedDateTime.parse("2026-11-15T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov18Millis = ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val nov20Millis = ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()

    @Test
    fun detailOverlay_buffersCategoryAndPromptsOnDismissDiscardAndSave() {
        val categoryStore = InMemoryPassbookCategoryOverrideStore()
        val vm = createSeededViewModel(categoryOverrideStore = categoryStore)
        renderPassbook(vm)

        val targetTxnId =
            vm.uiState.value.summary.settledActivity
                .first { it.sourceSmsId == "SMS-NOV-HDFC" }
                .id

        // Switch to Activity tab, open detail overlay and select a new category chip (buffered, not persisted yet)
        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_SMS-NOV-HDFC"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_SMS-NOV-HDFC").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("category_chip_TRAVEL").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNull(categoryStore.overrides.value[targetTxnId])

        // Close button prompts unsaved changes dialog; Discard drops buffered edit cleanly
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()

        assertNull(vm.uiState.value.selectedTransactionId)
        assertNull(categoryStore.overrides.value[targetTxnId])

        // Re-open, select TRAVEL, close, and choose "Save changes" -> commits & dismisses
        composeRule.onNodeWithTag("txn_row_SMS-NOV-HDFC").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("category_chip_TRAVEL").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_save_button").performClick()
        composeRule.waitForIdle()

        assertNull(vm.uiState.value.selectedTransactionId)
        assertEquals(PassbookExpenseCategory.TRAVEL, categoryStore.overrides.value[targetTxnId])
    }

    @Test
    fun detailOverlay_manualCashHandoff_promptsAndSupportsDiscard() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localStore = localStore)
        vm.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_handoff_1",
                merchantName = "Metro Card",
                amountPaise = 20_000L,
                category = PassbookExpenseCategory.TRAVEL,
                occurredAtEpochMillis = nov18Millis,
            ),
        )
        renderPassbook(vm)

        composeRule.onNodeWithTag(PassbookTabTestTags.ACTIVITY_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag("txn_row_manual_cash_handoff_1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("txn_row_manual_cash_handoff_1").performClick()
        composeRule.waitForIdle()

        // Buffer a category change without saving, then request Edit cash handoff
        composeRule.onNodeWithTag("category_chip_SHOPPING").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_edit_cash_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_unsaved_changes_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detail_unsaved_discard_button").performClick()
        composeRule.waitForIdle()

        // Editor opens with original TRAVEL category and store remains untouched
        composeRule.onNodeWithTag(PassbookManualCashTestTags.DIALOG_SHEET).assertIsDisplayed()
        composeRule
            .onNodeWithTag(PassbookManualCashTestTags.categoryChip(PassbookExpenseCategory.TRAVEL))
            .performScrollTo()
            .assertIsSelected()
        assertEquals(
            PassbookExpenseCategory.TRAVEL,
            localStore.manualCashExpenses.value
                .single { it.id == "cash_handoff_1" }
                .category,
        )
    }

    @Test
    fun accountNicknames_persistAcrossRoomMetadataStoreAndResetOnBlank() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val store1 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = db.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            store1.setAccountNickname("bank_hdfc_1234", "  Salary Account  ")
            assertEquals("Salary Account", store1.accountNicknames.value["bank_hdfc_1234"])

            // Re-instantiate store against the same Room DB to verify persistence
            val store2 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = db.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals("Salary Account", store2.accountNicknames.value["bank_hdfc_1234"])

            // Blank nickname resets cleanly to fallback
            store2.setAccountNickname("bank_hdfc_1234", "   ")
            assertFalse("bank_hdfc_1234" in store2.accountNicknames.value)

            val store3 =
                RoomPassbookLocalMetadataStore(
                    context = context,
                    appMetadataDao = db.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertTrue(store3.accountNicknames.value.isEmpty())

            // clearAll removes persisted nicknames
            store3.setAccountNickname("bank_icici_5678", "Family Savings")
            assertEquals("Family Savings", store3.accountNicknames.value["bank_icici_5678"])
            store3.clearAll()
            assertTrue(store3.accountNicknames.value.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun accountNicknames_manageSheetRenamesAndDisplaysOnCarouselWithFallback() {
        val localStore = InMemoryPassbookLocalMetadataStore()
        val vm = createSeededViewModel(localStore = localStore)
        renderPassbook(vm)

        val hdfcAccount =
            vm.uiState.value.summary.accounts
                .first { it.last4 == "1234" }

        scrollPassbookToTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON)
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()
        val id = hdfcAccount.accountId
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(id)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(id)).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountNicknameInput(hdfcAccount.accountId))
            .performScrollTo()
            .performTextInput("Salary Account")
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountNicknameSaveButton(hdfcAccount.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("Salary Account", localStore.accountNicknames.value[hdfcAccount.accountId])
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitForIdle()

        // Custom nickname appears on the account card
        scrollPassbookToTag("accounts_carousel")
        assertAccountCardLabel(hdfcAccount.accountId, "Salary Account")

        // Resetting nickname to blank restores fallback bank label
        scrollPassbookToTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON)
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.MANAGE_ACCOUNTS_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountOptionsButton(hdfcAccount.accountId)).performScrollTo().performClick()
        composeRule.onNodeWithTag(PassbookAccountCardsTestTags.accountRenameButton(hdfcAccount.accountId)).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountNicknameInput(hdfcAccount.accountId))
            .performScrollTo()
            .performTextClearance()
        composeRule
            .onNodeWithTag(PassbookAccountCardsTestTags.accountNicknameClearButton(hdfcAccount.accountId))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertFalse(hdfcAccount.accountId in localStore.accountNicknames.value)
        composeRule.onNodeWithText("Done").performClick()
        composeRule.waitForIdle()
        scrollPassbookToTag("accounts_carousel")
        assertAccountCardLabel(hdfcAccount.accountId, hdfcAccount.displayName)
    }

    private fun assertAccountCardLabel(
        accountId: String,
        label: String,
    ) {
        val cardTag = "account_card_$accountId"
        composeRule.onNode(hasText(label) and hasAnyAncestor(hasTestTag(cardTag)), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(cardTag).assertIsDisplayed().assertContentDescriptionContains(label, substring = true)
    }

    private fun scrollPassbookToTag(tag: String) {
        composeRule.onNodeWithTag("passbook_lazy_list").performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun recurringMonthlyBills_computesMandatesAndMultiMonthSubscriptionsAndRendersCard() {
        val messages =
            listOf(
                PassbookSmsRecord(
                    smsId = "SMS-OCT-NETFLIX",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.649.00 From HDFC Bank A/C *1234 To NETFLIX On 15-10-26 Ref 628900001111. Avl Bal Rs.25,600.00",
                    timestampEpochMillis = oct15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-NETFLIX",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Amt Sent Rs.649.00 From HDFC Bank A/C *1234 To NETFLIX On 15-11-26 Ref 631200001111. Avl Bal Rs.24,951.00",
                    timestampEpochMillis = nov15Millis,
                ),
                PassbookSmsRecord(
                    smsId = "SMS-NOV-MANDATE",
                    senderAddress = "AD-HDFCBK",
                    body =
                        "Alert: Upcoming AutoPay debit of Rs.299.00 for SPOTIFY on HDFC Bank A/C *1234 scheduled on 25-11-2026.",
                    timestampEpochMillis = nov18Millis,
                ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nov20Millis,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { vm.ingestMessages(messages) }

        val recurring = vm.uiState.value.recurringBillsSummary
        assertFalse(recurring.isEmpty)
        assertTrue(recurring.items.any { it.merchantDisplayName.contains("NETFLIX", ignoreCase = true) })
        assertTrue(recurring.paidCount >= 1)
        assertTrue(recurring.totalMonthlyPaise >= 64_900L)

        renderPassbook(vm)
        composeRule.onNodeWithTag(PassbookTabTestTags.BUDGETS_BILLS_TAB).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("passbook_lazy_list")
            .performScrollToNode(hasTestTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(PassbookAnalyticsTestTags.RECURRING_BILLS_TOTAL).assertIsDisplayed()
    }

    @Test
    fun localMetadataEdits_triggerZeroPersistedRebuildsAndSingleAdjustmentPass() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val repository = OfflinePassbookRepository(db.passbookDao())
            val countingEngine = CountingPassbookLedgerEngine()
            val localStore = InMemoryPassbookLocalMetadataStore()
            val categoryStore = InMemoryPassbookCategoryOverrideStore()
            val adjustmentCalls = AtomicInteger(0)

            seedPersistedTransactions(repository, count = 4)

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = nov20Millis,
                    engine = countingEngine,
                    repository = repository,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = localStore,
                    categoryOverrideStore = categoryStore,
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            val originalRunner = vm.localAdjustmentRunner
            vm.localAdjustmentRunner = { base, expenses, hiddenIds, refTime, monthLabel, annotations, fxRates ->
                adjustmentCalls.incrementAndGet()
                originalRunner(base, expenses, hiddenIds, refTime, monthLabel, annotations, fxRates)
            }
            ShadowLooper.idleMainLooper()

            val persistedBuildsAfterInit = countingEngine.persistedBuildCount.get()
            assertTrue("Expected initial persisted build >= 1", persistedBuildsAfterInit >= 1)
            verifyNonSummaryMetadataEdits(vm, countingEngine, adjustmentCalls, persistedBuildsAfterInit)
            verifySummaryLocalEdits(vm, countingEngine, adjustmentCalls, persistedBuildsAfterInit)
        } finally {
            db.close()
        }
    }

    private fun verifyNonSummaryMetadataEdits(
        vm: PassbookViewModel,
        countingEngine: CountingPassbookLedgerEngine,
        adjustmentCalls: AtomicInteger,
        persistedBuildsAfterInit: Int,
    ) {
        val adjustmentsBefore = adjustmentCalls.get()
        val monthComputesBefore =
            vm.uiState.value.derivedCache.monthMetadataComputeCount
                .get()
        val categoryRebuildsBefore =
            vm.uiState.value.derivedCache.categoryCacheRebuildCount
                .get()
        val firstTxnId =
            vm.uiState.value.summary.settledActivity
                .first()
                .id
        val firstAccountId =
            vm.uiState.value.summary.accounts
                .first()
                .accountId

        vm.setTransactionAnnotation(firstTxnId, "Work lunch", listOf("team"))
        vm.setAccountNickname(firstAccountId, "Primary Bank")
        ShadowLooper.idleMainLooper()

        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore, adjustmentCalls.get())
        assertEquals(
            monthComputesBefore,
            vm.uiState.value.derivedCache.monthMetadataComputeCount
                .get(),
        )
        assertEquals(
            categoryRebuildsBefore,
            vm.uiState.value.derivedCache.categoryCacheRebuildCount
                .get(),
        )

        vm.setCategoryOverride(firstTxnId, PassbookExpenseCategory.FOOD_AND_DINING)
        ShadowLooper.idleMainLooper()
        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore, adjustmentCalls.get())
    }

    private fun verifySummaryLocalEdits(
        vm: PassbookViewModel,
        countingEngine: CountingPassbookLedgerEngine,
        adjustmentCalls: AtomicInteger,
        persistedBuildsAfterInit: Int,
    ) {
        val adjustmentsBefore = adjustmentCalls.get()
        val firstAccountId =
            vm.uiState.value.summary.accounts
                .first()
                .accountId
        val cash =
            ManualCashExpense(
                id = "cash_perf_1",
                merchantName = "Auto Rickshaw",
                amountPaise = 12_000L,
                category = PassbookExpenseCategory.TRAVEL,
                occurredAtEpochMillis = nov18Millis,
            )
        vm.upsertManualCashExpense(cash)
        ShadowLooper.idleMainLooper()
        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore + 1, adjustmentCalls.get())

        vm.setAccountHidden(firstAccountId, true)
        ShadowLooper.idleMainLooper()
        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore + 2, adjustmentCalls.get())

        vm.restoreAllHiddenAccounts()
        ShadowLooper.idleMainLooper()
        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore + 3, adjustmentCalls.get())

        vm.deleteManualCashExpense("cash_perf_1")
        ShadowLooper.idleMainLooper()
        assertEquals(persistedBuildsAfterInit, countingEngine.persistedBuildCount.get())
        assertEquals(adjustmentsBefore + 4, adjustmentCalls.get())
    }

    @Test
    fun selectYearMonth_emitsSinglePersistedRebuild() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val repository = OfflinePassbookRepository(db.passbookDao())
            val countingEngine = CountingPassbookLedgerEngine()
            seedPersistedTransactions(repository, count = 4)

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = nov20Millis,
                    engine = countingEngine,
                    repository = repository,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = InMemoryPassbookLocalMetadataStore(),
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            ShadowLooper.idleMainLooper()

            val beforePrev = countingEngine.persistedBuildCount.get()
            vm.previousMonth()
            ShadowLooper.idleMainLooper()
            assertEquals(beforePrev + 1, countingEngine.persistedBuildCount.get())

            val beforeNext = countingEngine.persistedBuildCount.get()
            vm.nextMonth()
            ShadowLooper.idleMainLooper()
            assertEquals(beforeNext + 1, countingEngine.persistedBuildCount.get())
        } finally {
            db.close()
        }
    }

    @Test
    fun twoThousandTransactionBenchmark_completesWithZeroPersistedRebuildsAcrossFiftyLocalEdits() {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val repository = OfflinePassbookRepository(db.passbookDao())
            val countingEngine = CountingPassbookLedgerEngine()
            val localStore = InMemoryPassbookLocalMetadataStore()
            seedPersistedTransactions(repository, count = 2_000)

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = nov20Millis,
                    engine = countingEngine,
                    repository = repository,
                    financeAuthSessionManager = FinanceAuthSessionManager(),
                    localMetadataStore = localStore,
                    categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                    budgetStore = InMemoryPassbookBudgetStore(),
                    defaultDispatcher = Dispatchers.Unconfined,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            ShadowLooper.idleMainLooper()

            assertEquals(2_000, vm.uiState.value.summary.allTransactions.size)
            val persistedBuildsAfterInit = countingEngine.persistedBuildCount.get()

            val startNanos = System.nanoTime()
            repeat(50) { idx ->
                when (idx % 5) {
                    0 ->
                        vm.upsertManualCashExpense(
                            ManualCashExpense(
                                id = "bench_cash_$idx",
                                merchantName = "Bench Merchant $idx",
                                amountPaise = 10_000L + idx * 100L,
                                occurredAtEpochMillis = nov18Millis,
                            ),
                        )
                    1 -> vm.setTransactionAnnotation("txn_bench_0", "Note $idx", listOf("tag$idx"))
                    2 -> vm.setAccountNickname("bank_hdfc_1234", "Nick $idx")
                    3 -> vm.setCategoryOverride("txn_bench_1", PassbookExpenseCategory.FOOD_AND_DINING)
                    else -> vm.deleteManualCashExpense("bench_cash_${idx - 4}")
                }
            }
            ShadowLooper.idleMainLooper()
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

            assertEquals(
                "50 local metadata edits on 2,000-txn ledger must trigger 0 persisted rebuilds",
                persistedBuildsAfterInit,
                countingEngine.persistedBuildCount.get(),
            )
            assertTrue("Expected 50 local edits to complete in < 10s (actual ${elapsedMs}ms)", elapsedMs < 10_000L)
        } finally {
            db.close()
        }
    }

    private fun seedPersistedTransactions(
        repository: OfflinePassbookRepository,
        count: Int,
    ) = runBlocking {
        val accounts = buildBenchmarkAccounts()
        val transactions = List(count) { idx -> buildBenchmarkTransaction(idx, accounts) }
        val messages = List(count) { idx -> buildBenchmarkSmsRecord(idx) }
        val summary =
            PassbookLedgerEngine().buildSummaryFromPersistedRows(
                transactions = transactions,
                accounts = accounts,
                reminders = emptyList(),
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = nov20Millis,
                monthLabelOverride = null,
            )
        repository.persistComputedLedger(
            messages = messages,
            summary = summary,
            nowMillis = nov20Millis,
            clearExistingDerived = true,
        )
    }

    private fun buildBenchmarkAccounts(): List<FinancialAccountRef> =
        listOf(
            FinancialAccountRef(
                accountId = "bank_hdfc_1234",
                institution = "HDFC Bank",
                displayName = "HDFC Bank ··1234",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                reportedBalancePaise = 2_500_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = nov12Millis,
                lastSmsId = "SMS-BENCH-1",
            ),
            FinancialAccountRef(
                accountId = "bank_icici_5678",
                institution = "ICICI Bank",
                displayName = "ICICI Bank ··5678",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "5678",
                reportedBalancePaise = 1_800_000L,
                availableCreditLimitPaise = null,
                lastSmsTimestampMillis = nov12Millis,
                lastSmsId = "SMS-BENCH-0",
            ),
        )

    private fun buildBenchmarkTransaction(
        idx: Int,
        accounts: List<FinancialAccountRef>,
    ): FinancialTransaction {
        val isOct = idx % 2 == 0
        val account = if (idx % 3 == 0) accounts[1] else accounts[0]
        val merchant = if (idx % 4 == 0) "Swiggy" else "Merchant $idx"
        return FinancialTransaction(
            id = "txn_bench_$idx",
            sourceSmsId = "SMS-BENCH-$idx",
            accountId = account.accountId,
            institution = account.institution,
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = account.last4,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 25_000L + (idx % 10) * 1_000L,
            state = FinancialTransactionState.POSTED_EXPENSE,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            occurredAtEpochMillis = if (isOct) oct15Millis else nov12Millis + (idx % 10) * 60_000L,
            reportedBalanceAfterPaise = 2_500_000L,
        )
    }

    private fun buildBenchmarkSmsRecord(idx: Int): PassbookSmsRecord =
        PassbookSmsRecord(
            smsId = "SMS-BENCH-$idx",
            senderAddress = if (idx % 3 == 0) "AX-ICICIB" else "AD-HDFCBK",
            body = "Synthetic benchmark txn $idx",
            timestampEpochMillis = if (idx % 2 == 0) oct15Millis else nov12Millis + (idx % 10) * 60_000L,
        )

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
                    onSetAccountNickname = vm::setAccountNickname,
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
                        "ICICI Bank Acct XX5678 debited for Rs 400.00 on 15-Nov-26; ZOMATO credited. UPI:631500001111. Avl Bal Rs 18,400.00",
                    timestampEpochMillis = nov15Millis,
                ),
            )
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = nov20Millis,
                financeAuthSessionManager = FinanceAuthSessionManager(),
                localMetadataStore = localStore,
                categoryOverrideStore = categoryOverrideStore,
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            )
        runBlocking { vm.ingestMessages(messages) }
        return vm
    }

    private class CountingPassbookLedgerEngine : PassbookLedgerEngine() {
        val persistedBuildCount = AtomicInteger(0)

        override fun buildSummaryFromPersistedRows(
            transactions: List<FinancialTransaction>,
            accounts: List<FinancialAccountRef>,
            reminders: List<SmartReminderItem>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
        ): MonthlyPassbookSummary {
            persistedBuildCount.incrementAndGet()
            return super.buildSummaryFromPersistedRows(
                transactions = transactions,
                accounts = accounts,
                reminders = reminders,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
            )
        }
    }
}
