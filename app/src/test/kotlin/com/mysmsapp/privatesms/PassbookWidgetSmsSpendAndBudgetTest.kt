package com.mysmsapp.privatesms

import android.appwidget.AppWidgetManager
import android.content.Context
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PassbookPrivacyPreferencesStore
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.BudgetAlertLevel
import com.mysmsapp.privatesms.feature.finance.BudgetRolloverPolicy
import com.mysmsapp.privatesms.feature.finance.MANUAL_CASH_ACCOUNT_ID
import com.mysmsapp.privatesms.feature.finance.ManualCashExpense
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetConfig
import com.mysmsapp.privatesms.feature.finance.RoomPassbookBudgetStore
import com.mysmsapp.privatesms.feature.finance.RoomPassbookCustomCategoryStore
import com.mysmsapp.privatesms.feature.finance.RoomPassbookLocalMetadataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookWidgetSmsSpendAndBudgetTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private lateinit var localMetadataStore: RoomPassbookLocalMetadataStore
    private lateinit var customCategoryStore: RoomPassbookCustomCategoryStore
    private lateinit var budgetStore: RoomPassbookBudgetStore

    private val zoneId: ZoneId = ZoneId.of("Asia/Kolkata")
    private val nowEpochMs: Long =
        ZonedDateTime.parse("2026-11-20T12:00:00+05:30").toInstant().toEpochMilli()
    private val inCycleNov18Ms: Long =
        ZonedDateTime.parse("2026-11-18T10:00:00+05:30").toInstant().toEpochMilli()
    private val prevMonthOct15Ms: Long =
        ZonedDateTime.parse("2026-10-15T10:00:00+05:30").toInstant().toEpochMilli()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository = OfflinePassbookRepository(db.passbookDao())
        localMetadataStore = RoomPassbookLocalMetadataStore(context, db.appMetadataDao(), Dispatchers.Unconfined)
        customCategoryStore = RoomPassbookCustomCategoryStore(db.appMetadataDao(), Dispatchers.Unconfined)
        budgetStore =
            RoomPassbookBudgetStore(
                dao = db.passbookMonthlyBudgetDao(),
                ioDispatcher = Dispatchers.Unconfined,
                appMetadataDao = db.appMetadataDao(),
            )
    }

    @After
    fun tearDown() {
        PassbookQuickAddWidgetProvider.testStateLoader = null
        db.close()
    }

    @Test
    fun smsOnlySpendShowsUnifiedContentInsteadOfEmptyState() =
        runBlocking {
            seedSmsLedger(
                accounts = listOf(bankAccount("bank_hdfc_1234", "HDFC Bank", "1234")),
                transactions =
                    listOf(
                        smsDebit("sms_upi_1", "bank_hdfc_1234", "Swiggy", 65_000L, inCycleNov18Ms),
                        smsDebit("sms_upi_2", "bank_hdfc_1234", "Uber", 35_000L, nowEpochMs - 3_600_000L),
                        smsDebit(
                            id = "sms_transfer_excluded",
                            accountId = "bank_hdfc_1234",
                            merchant = "CC Bill",
                            amountPaise = 500_000L,
                            occurredAtMs = nowEpochMs - 1_800_000L,
                        ).copy(
                            state = FinancialTransactionState.INTERNAL_TRANSFER,
                            direction = TransactionDirection.NEUTRAL,
                        ),
                        smsDebit("sms_prior_month", "bank_hdfc_1234", "Old Bill", 90_000L, prevMonthOct15Ms),
                    ),
            )

            val state = loadWidgetState()
            assertEquals(
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 100_000L,
                    smsSpendPaise = 100_000L,
                    smsEntryCount = 2,
                    monthCashSpendPaise = 0L,
                    monthCashEntryCount = 0,
                    budgetStatus = null,
                ),
                state,
            )

            val inflated = inflateWidget(state)
            assertEquals(View.VISIBLE, inflated.findViewById<View>(R.id.widget_passbook_content_container).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_empty_container).visibility)
            assertEquals(
                InrCurrencyFormatter.formatRupeesFromPaise(100_000L),
                inflated.findViewById<TextView>(R.id.widget_passbook_spend_amount).text.toString(),
            )
            assertEquals(
                context.resources.getQuantityString(R.plurals.widget_passbook_sms_entries_count, 2, 2),
                inflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString(),
            )
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_budget_status).visibility)
            assertEquals(View.GONE, inflated.findViewById<View>(R.id.widget_passbook_budget_progress_normal).visibility)
        }

    @Test
    fun mixedSmsAndCashSpendAppliesRefundsDuplicatesAndDisplaysBreakdownWhenNoBudget() =
        runBlocking {
            seedSmsLedger(
                accounts =
                    listOf(
                        bankAccount("bank_hdfc_1234", "HDFC Bank", "1234"),
                        bankAccount("card_icici_5678", "ICICI Card", "5678", AccountKind.CREDIT_CARD),
                    ),
                transactions =
                    listOf(
                        smsDebit("sms_1", "bank_hdfc_1234", "Zomato", 80_000L, inCycleNov18Ms),
                        smsDebit(
                            id = "sms_cc_1",
                            accountId = "card_icici_5678",
                            merchant = "Amazon",
                            amountPaise = 120_000L,
                            occurredAtMs = inCycleNov18Ms + 1_000L,
                        ).copy(state = FinancialTransactionState.CREDIT_CARD_UPI_SPEND),
                        smsDebit("sms_dup_drop", "bank_hdfc_1234", "Zomato", 80_000L, inCycleNov18Ms + 2_000L),
                    ),
            )
            localMetadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "cash_1",
                    merchantName = "Vegetable Market",
                    amountPaise = 30_000L,
                    occurredAtEpochMillis = nowEpochMs - 1_000L,
                ),
            )
            localMetadataStore.recordMergedDuplicateLink("sms_1", "sms_dup_drop")
            localMetadataStore.linkRefund("ref_1", "sms_cc_1", 20_000L)
            localMetadataStore.awaitHydration()

            // Total = 80_000 + (120_000 - 20_000) + 30_000 = 210_000 paise (2 SMS, 1 cash)
            val state = loadWidgetState()
            assertEquals(
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 210_000L,
                    smsSpendPaise = 180_000L,
                    smsEntryCount = 2,
                    monthCashSpendPaise = 30_000L,
                    monthCashEntryCount = 1,
                    budgetStatus = null,
                ),
                state,
            )

            val inflated = inflateWidget(state)
            assertEquals(
                context.getString(R.string.widget_passbook_mixed_entries_count, 2, 1),
                inflated.findViewById<TextView>(R.id.widget_passbook_entry_count).text.toString(),
            )
        }

    @Test
    fun overallMonthlyBudgetRendersNormalWarningExceededAndRolloverStatesAccurately() =
        runBlocking {
            seedSmsLedger(
                accounts = listOf(bankAccount("bank_hdfc_1234", "HDFC Bank", "1234")),
                transactions =
                    listOf(
                        // Prior month (Oct 2026) spend = ₹6,000 against ₹10,000 limit => ₹4,000 surplus carryover
                        smsDebit("sms_oct_1", "bank_hdfc_1234", "Groceries", 600_000L, prevMonthOct15Ms),
                        // Current month (Nov 2026) spend = ₹8,500
                        smsDebit("sms_nov_1", "bank_hdfc_1234", "Rent & Bills", 850_000L, inCycleNov18Ms),
                    ),
            )
            // 1) Normal state with rollover: base ₹10,000 + ₹4,000 carryover = ₹14,000 effective limit
            //    ₹8,500 / ₹14,000 = 60% (NORMAL), remaining ₹5,500
            budgetStore.setBudget(
                PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                "",
                1_000_000L,
                BudgetRolloverPolicy.SURPLUS_ONLY,
                "2026-10",
            )
            val normalState = loadWidgetState() as PassbookQuickAddWidgetState.Content
            val normalBudget = normalState.budgetStatus!!
            assertEquals(850_000L, normalState.totalSpendPaise)
            assertEquals(1_400_000L, normalBudget.effectiveLimitPaise)
            assertEquals(550_000L, normalBudget.remainingPaise)
            assertEquals(60, normalBudget.utilizationPercent)
            assertEquals(BudgetAlertLevel.NORMAL, normalBudget.alertLevel)

            val normalView = inflateWidget(normalState)
            assertBudgetProgressBar(normalView, R.id.widget_passbook_budget_progress_normal, expectedProgress = 60)
            assertEquals(View.GONE, normalView.findViewById<View>(R.id.widget_passbook_entry_count).visibility)
            val normalStatusView = normalView.findViewById<TextView>(R.id.widget_passbook_budget_status)
            assertTrue(normalStatusView.text.toString().contains("60%"))
            assertTrue(normalStatusView.contentDescription.toString().contains("remaining"))

            // 2) Warning state (85%): non-rollover limit ₹10,000, spent ₹8,500 => WARNING_80
            budgetStore.setBudget(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 1_000_000L, BudgetRolloverPolicy.NONE)
            val warningState = loadWidgetState() as PassbookQuickAddWidgetState.Content
            assertEquals(BudgetAlertLevel.WARNING_80, warningState.budgetStatus!!.alertLevel)
            val warningView = inflateWidget(warningState)
            assertBudgetProgressBar(warningView, R.id.widget_passbook_budget_progress_warning, expectedProgress = 85)
            val warningStatusView = warningView.findViewById<TextView>(R.id.widget_passbook_budget_status)
            assertEquals(ContextCompat.getColor(context, R.color.widget_warning_text), warningStatusView.currentTextColor)
            assertTrue(warningStatusView.contentDescription.toString().contains("Budget warning"))

            // 3) Exceeded state (106%): limit ₹8,000, spent ₹8,500 => EXCEEDED_100, over by ₹500
            budgetStore.setBudget(PassbookMonthlyBudgetEntity.SCOPE_OVERALL, "", 800_000L, BudgetRolloverPolicy.NONE)
            val exceededState = loadWidgetState() as PassbookQuickAddWidgetState.Content
            assertEquals(BudgetAlertLevel.EXCEEDED_100, exceededState.budgetStatus!!.alertLevel)
            assertEquals(50_000L, exceededState.budgetStatus.overspentPaise)
            val exceededView = inflateWidget(exceededState)
            assertBudgetProgressBar(exceededView, R.id.widget_passbook_budget_progress_exceeded, expectedProgress = 100)
            val exceededStatusView = exceededView.findViewById<TextView>(R.id.widget_passbook_budget_status)
            assertEquals(ContextCompat.getColor(context, R.color.widget_overdue_text), exceededStatusView.currentTextColor)
            assertTrue(exceededStatusView.text.toString().contains("Over by"))
            assertTrue(exceededStatusView.contentDescription.toString().contains("Budget exceeded"))
        }

    private fun assertBudgetProgressBar(
        view: View,
        expectedVisibleId: Int,
        expectedProgress: Int,
    ) {
        val barIds =
            listOf(
                R.id.widget_passbook_budget_progress_normal,
                R.id.widget_passbook_budget_progress_warning,
                R.id.widget_passbook_budget_progress_exceeded,
            )
        for (id in barIds) {
            val bar = view.findViewById<ProgressBar>(id)
            if (id == expectedVisibleId) {
                assertEquals(View.VISIBLE, bar.visibility)
                assertEquals(expectedProgress, bar.progress)
            } else {
                assertEquals(View.GONE, bar.visibility)
            }
        }
    }

    @Test
    fun hiddenAccountsExcludeHiddenBankKeepSmsWhenOnlyCashWalletHiddenAndShowAllHiddenWhenEveryAccountHidden() =
        runBlocking {
            seedSmsLedger(
                accounts =
                    listOf(
                        bankAccount("bank_hdfc_1234", "HDFC Bank", "1234"),
                        bankAccount("card_icici_5678", "ICICI Card", "5678", AccountKind.CREDIT_CARD),
                    ),
                transactions =
                    listOf(
                        smsDebit("sms_hdfc", "bank_hdfc_1234", "Swiggy", 40_000L, inCycleNov18Ms),
                        smsDebit("sms_icici", "card_icici_5678", "Flight", 100_000L, inCycleNov18Ms),
                    ),
            )
            localMetadataStore.upsertManualCashExpense(
                ManualCashExpense("cash_1", "Auto", 15_000L, occurredAtEpochMillis = inCycleNov18Ms),
            )

            // Hide only Cash Wallet -> SMS debits remain visible!
            localMetadataStore.setAccountHidden(MANUAL_CASH_ACCOUNT_ID, hidden = true)
            localMetadataStore.awaitHydration()
            val cashHiddenState = loadWidgetState() as PassbookQuickAddWidgetState.Content
            assertEquals(140_000L, cashHiddenState.totalSpendPaise)
            assertEquals(2, cashHiddenState.smsEntryCount)
            assertEquals(0, cashHiddenState.monthCashEntryCount)

            // Also hide ICICI card -> only HDFC Bank remains visible
            localMetadataStore.setAccountHidden("card_icici_5678", hidden = true)
            localMetadataStore.awaitHydration()
            val oneBankVisibleState = loadWidgetState() as PassbookQuickAddWidgetState.Content
            assertEquals(40_000L, oneBankVisibleState.totalSpendPaise)
            assertEquals(1, oneBankVisibleState.smsEntryCount)

            // Hide HDFC Bank too -> every Passbook account is hidden => AllAccountsHidden
            localMetadataStore.setAccountHidden("bank_hdfc_1234", hidden = true)
            localMetadataStore.awaitHydration()
            assertEquals(PassbookQuickAddWidgetState.AllAccountsHidden, loadWidgetState())
        }

    @Test
    fun lockAndPrivacyRedactionClearsAllBudgetSlotsAndPerformsZeroDbReads() =
        runBlocking {
            val closedDb =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val closedRepo = OfflinePassbookRepository(closedDb.passbookDao())
            val closedBudgetDao = closedDb.passbookMonthlyBudgetDao()
            val closedOverrideDao = closedDb.passbookCategoryOverrideDao()
            val closedMetadataDao = closedDb.appMetadataDao()
            closedDb.close() // Any query to these DAOs/repo would throw IllegalStateException!

            fun lockedDeps(
                appLock: Boolean = false,
                financeLock: Boolean = false,
                previewMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                hideBalances: Boolean = false,
            ) = PassbookQuickAddWidgetDependencies(
                vaultAuthSessionManager = newVaultAuth(appLock),
                financeAuthSessionManager = newFinanceAuth(financeLock),
                previewPreferencesStore = fixedPreviewStore(previewMode),
                offlinePassbookRepository = closedRepo,
                passbookMonthlyBudgetDao = closedBudgetDao,
                passbookCategoryOverrideDao = closedOverrideDao,
                appMetadataDao = closedMetadataDao,
                hideBalancesOverride = { hideBalances },
                nowEpochMs = nowEpochMs,
                zoneId = zoneId,
            )

            assertEquals(PassbookQuickAddWidgetState.Locked, loadPassbookQuickAddWidgetState(false, lockedDeps()))
            assertEquals(PassbookQuickAddWidgetState.Locked, loadPassbookQuickAddWidgetState(true, lockedDeps(appLock = true)))
            assertEquals(PassbookQuickAddWidgetState.Locked, loadPassbookQuickAddWidgetState(true, lockedDeps(financeLock = true)))
            assertEquals(
                PassbookQuickAddWidgetState.PreviewsHidden,
                loadPassbookQuickAddWidgetState(
                    true,
                    lockedDeps(previewMode = NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY),
                ),
            )
            assertEquals(
                PassbookQuickAddWidgetState.BalancesHidden,
                loadPassbookQuickAddWidgetState(true, lockedDeps(hideBalances = true)),
            )

            for (redacted in listOf(
                PassbookQuickAddWidgetState.Locked,
                PassbookQuickAddWidgetState.PreviewsHidden,
                PassbookQuickAddWidgetState.BalancesHidden,
                PassbookQuickAddWidgetState.AllAccountsHidden,
                PassbookQuickAddWidgetState.LoadError,
            )) {
                val view = inflateWidget(redacted)
                assertEquals(View.VISIBLE, view.findViewById<View>(R.id.widget_passbook_redacted_container).visibility)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_passbook_content_container).visibility)
                assertEquals("", view.findViewById<TextView>(R.id.widget_passbook_spend_amount).text.toString())
                assertNull(view.findViewById<TextView>(R.id.widget_passbook_spend_amount).contentDescription)
                assertEquals("", view.findViewById<TextView>(R.id.widget_passbook_budget_status).text.toString())
                assertNull(view.findViewById<TextView>(R.id.widget_passbook_budget_status).contentDescription)
                assertEquals(View.GONE, view.findViewById<View>(R.id.widget_passbook_budget_status).visibility)
                assertEquals(0, view.findViewById<ProgressBar>(R.id.widget_passbook_budget_progress_normal).progress)
                assertEquals(0, view.findViewById<ProgressBar>(R.id.widget_passbook_budget_progress_warning).progress)
                assertEquals(0, view.findViewById<ProgressBar>(R.id.widget_passbook_budget_progress_exceeded).progress)
            }
        }

    @Test
    fun dataErasureCleanupClearsBudgetAndSpendViewsToEmpty() =
        runBlocking {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val shadowWidgetManager = Shadows.shadowOf(appWidgetManager)
            PassbookQuickAddWidgetProvider.testStateLoader = {
                PassbookQuickAddWidgetState.Content(
                    totalSpendPaise = 900_000L,
                    smsSpendPaise = 900_000L,
                    smsEntryCount = 3,
                    budgetStatus =
                        PassbookWidgetBudgetStatus(
                            spentPaise = 900_000L,
                            effectiveLimitPaise = 1_000_000L,
                            remainingPaise = 100_000L,
                            overspentPaise = 0L,
                            utilizationPercent = 90,
                            alertLevel = BudgetAlertLevel.WARNING_80,
                        ),
                )
            }
            val widgetId =
                shadowWidgetManager.createWidget(
                    PassbookQuickAddWidgetProvider::class.java,
                    R.layout.widget_passbook_quick_add,
                )
            withTimeout(5_000L) {
                PassbookQuickAddWidgetProvider.activeUpdateJobForTesting?.join()
            }

            PassbookQuickAddWidgetProvider.clearWidgetsForErasure(context)
            val clearedView = shadowWidgetManager.getViewFor(widgetId)
            assertEquals(View.VISIBLE, clearedView.findViewById<View>(R.id.widget_passbook_empty_container).visibility)
            assertEquals(View.GONE, clearedView.findViewById<View>(R.id.widget_passbook_content_container).visibility)
            assertEquals("", clearedView.findViewById<TextView>(R.id.widget_passbook_spend_amount).text.toString())
            assertEquals("", clearedView.findViewById<TextView>(R.id.widget_passbook_budget_status).text.toString())
            assertEquals(0, clearedView.findViewById<ProgressBar>(R.id.widget_passbook_budget_progress_warning).progress)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun smsCollectorCoalescesRapidDebitArrivalsIntoSingleDebouncedRefresh() =
        runTest {
            val smsFlow = MutableStateFlow<List<FinancialTransaction>>(emptyList())
            val smsRefreshes = AtomicInteger(0)
            val smsJob =
                launch {
                    collectPassbookSmsTransactionsWidgetRefreshes(
                        transactionsFlow = smsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { smsRefreshes.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, smsRefreshes.get())

            smsFlow.value = listOf(smsDebit("sms_1", "bank_hdfc_1234", "Swiggy", 10_000L, nowEpochMs))
            advanceTimeBy(50L)
            smsFlow.value =
                listOf(
                    smsDebit("sms_1", "bank_hdfc_1234", "Swiggy", 10_000L, nowEpochMs),
                    smsDebit("sms_2", "bank_hdfc_1234", "Uber", 20_000L, nowEpochMs),
                )
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(1, smsRefreshes.get())
            smsJob.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun budgetCollectorIgnoresCategoryOnlyEditsAndRefreshesOnOverallOrThresholdChanges() =
        runTest {
            val budgetsFlow = MutableStateFlow<List<PassbookBudgetConfig>>(emptyList())
            val thresholdsFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
            val budgetRefreshes = AtomicInteger(0)
            val budgetJob =
                launch {
                    collectPassbookBudgetsWidgetRefreshes(
                        budgetsFlow = budgetsFlow,
                        warningThresholdsFlow = thresholdsFlow,
                        debounceMs = WIDGET_THREADS_DEBOUNCE_MS,
                        onRefresh = { budgetRefreshes.incrementAndGet() },
                    )
                }
            runCurrent()
            assertEquals(0, budgetRefreshes.get())

            budgetsFlow.value =
                listOf(
                    PassbookBudgetConfig(
                        scopeKey = "${PassbookMonthlyBudgetEntity.CATEGORY_SCOPE_PREFIX}FOOD",
                        yearMonth = "",
                        limitPaise = 200_000L,
                    ),
                )
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(0, budgetRefreshes.get())

            budgetsFlow.value =
                budgetsFlow.value +
                PassbookBudgetConfig(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "",
                    limitPaise = 1_000_000L,
                )
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(1, budgetRefreshes.get())

            thresholdsFlow.value = mapOf(PassbookMonthlyBudgetEntity.SCOPE_OVERALL to 70)
            advanceTimeBy(WIDGET_THREADS_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals(2, budgetRefreshes.get())
            budgetJob.cancel()
        }

    private suspend fun loadWidgetState(): PassbookQuickAddWidgetState =
        loadPassbookQuickAddWidgetState(
            isUserUnlocked = true,
            dependencies =
                PassbookQuickAddWidgetDependencies(
                    vaultAuthSessionManager = newVaultAuth(false),
                    financeAuthSessionManager = newFinanceAuth(false),
                    passbookPrivacyPreferencesStore = PassbookPrivacyPreferencesStore(db.appMetadataDao()),
                    passbookLocalMetadataStore = localMetadataStore,
                    passbookCustomCategoryStore = customCategoryStore,
                    offlinePassbookRepository = repository,
                    passbookMonthlyBudgetDao = db.passbookMonthlyBudgetDao(),
                    passbookCategoryOverrideDao = db.passbookCategoryOverrideDao(),
                    appMetadataDao = db.appMetadataDao(),
                    nowEpochMs = nowEpochMs,
                    zoneId = zoneId,
                ),
        )

    private fun inflateWidget(state: PassbookQuickAddWidgetState): View =
        PassbookQuickAddWidgetRenderer
            .buildRemoteViews(context, state)
            .apply(context, FrameLayout(context))

    private suspend fun seedSmsLedger(
        accounts: List<FinancialAccountRef>,
        transactions: List<FinancialTransaction>,
    ) {
        val smsIds =
            (accounts.map { it.lastSmsId } + transactions.map { it.sourceSmsId })
                .distinct()
                .map { smsId ->
                    PassbookSmsRecord(
                        smsId = smsId,
                        senderAddress = "AD-HDFCBK-T",
                        body = "Transaction alert $smsId",
                        timestampEpochMillis = nowEpochMs,
                        category = "TRANSACTIONS",
                    )
                }
        if (smsIds.isNotEmpty()) {
            repository.upsertSmsMessages(smsIds, nowMillis = nowEpochMs)
        }
        repository.persistDerivedLedgerOnly(
            summary =
                MonthlyPassbookSummary(
                    monthLabel = "April 2026",
                    netSpendPaise = transactions.filter { it.countsTowardMonthlySpend }.sumOf { it.amountPaise },
                    settledExpenseCount = transactions.count { it.countsTowardMonthlySpend },
                    excludedInternalTransferPaise = 0L,
                    excludedMandateCapPaise = 0L,
                    accounts = accounts,
                    openUpcomingMandates = emptyList(),
                    expiredMandates = emptyList(),
                    mandateRegistrations = emptyList(),
                    settledActivity = transactions,
                    allTransactions = transactions,
                    syncedReminders = emptyList(),
                    spendChartBuckets = emptyList(),
                ),
            nowMillis = nowEpochMs,
        )
    }

    private fun bankAccount(
        accountId: String,
        institution: String,
        last4: String,
        kind: AccountKind = AccountKind.BANK_ACCOUNT,
    ): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = institution,
            displayName = "$institution ••$last4",
            accountKind = kind,
            last4 = last4,
            reportedBalancePaise = 2_500_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = nowEpochMs,
            lastSmsId = "sms_acct_$accountId",
        )

    private fun smsDebit(
        id: String,
        accountId: String,
        merchant: String,
        amountPaise: Long,
        occurredAtMs: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms_src_$id",
            accountId = accountId,
            institution = "Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtMs,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )

    private fun fixedPreviewStore(mode: NotificationPreviewPrivacyMode): NotificationPreviewPreferencesStore =
        object : NotificationPreviewPreferencesStore {
            override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(mode)

            override suspend fun getMode(): NotificationPreviewPrivacyMode = mode
        }

    private fun newVaultAuth(appLockEnabled: Boolean): VaultAuthSessionManager =
        VaultAuthSessionManager(
            pinStore = InMemoryVaultPinStore(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply { setAppLockEnabled(appLockEnabled) }

    private fun newFinanceAuth(financeLockEnabled: Boolean): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = InMemoryFinancePinStore(),
            ioDispatcher = Dispatchers.Unconfined,
        ).apply { setFinanceLockEnabled(financeLockEnabled) }
}
