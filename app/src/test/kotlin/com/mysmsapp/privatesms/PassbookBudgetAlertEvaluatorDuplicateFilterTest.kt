package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.RoomPassbookLocalMetadataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookBudgetAlertEvaluatorDuplicateFilterTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager
    private lateinit var passbookRepo: OfflinePassbookRepository
    private lateinit var evaluator: PassbookBudgetAlertEvaluator
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        passbookRepo = OfflinePassbookRepository(database.passbookDao())
        val vaultAuth = VaultAuthSessionManager().apply { setAppLockEnabled(false) }
        val previewStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao())
        val helper = BudgetAlertNotificationHelper(app, vaultAuth, previewStore)
        evaluator =
            PassbookBudgetAlertEvaluator(
                offlinePassbookRepository = passbookRepo,
                passbookMonthlyBudgetDao = database.passbookMonthlyBudgetDao(),
                passbookCategoryOverrideDao = database.passbookCategoryOverrideDao(),
                appMetadataDao = database.appMetadataDao(),
                budgetAlertNotificationHelper = helper,
                zoneId = zone,
            )
    }

    @After
    fun tearDown() {
        notificationManager.cancelAll()
        database.close()
    }

    @Test
    fun `evaluateAndNotifyForUpdatedDebits excludes merged duplicates from current month spend`() =
        runTest {
            val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 12), zone)
            val nowMs = decBounds.first + 86_400_000L
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    updatedAtEpochMillis = nowMs,
                ),
            )
            val localStore =
                RoomPassbookLocalMetadataStore(
                    context = app,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            localStore.recordMergedDuplicateLink(keptTransactionId = "txn_dup_kept", droppedTransactionId = "txn_dup_drop")

            // Kept (₹500) + Dropped duplicate (₹500) + New debit (₹200):
            // Deduped spend is ₹700 (70% of ₹1,000 limit) -> 0 alerts (would falsely exceed at ₹1,200 without filter).
            val kept = sampleDebit("txn_dup_kept", "sms:1", 50_000L, nowMs - 2_000L)
            val dropped = sampleDebit("txn_dup_drop", "sms:2", 50_000L, nowMs - 1_000L)
            val fresh = sampleDebit("txn_fresh", "sms:3", 20_000L, nowMs)
            persistTransactions(listOf(kept, dropped, fresh), nowMs)

            val postedWhileUnderLimit =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = nowMs,
                    updatedTransactions = listOf(fresh),
                    dirtySmsIds = setOf("sms:3"),
                )
            assertEquals(0, postedWhileUnderLimit)
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())

            // Another legitimate ₹150 debit -> ₹850 (85%) -> fires WARNING_80 alert.
            val thresholdTxn = sampleDebit("txn_threshold", "sms:4", 15_000L, nowMs + 1_000L)
            persistTransactions(listOf(thresholdTxn), nowMs + 1_000L)
            val postedAtWarning =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = nowMs + 1_000L,
                    updatedTransactions = listOf(thresholdTxn),
                    dirtySmsIds = setOf("sms:4"),
                )
            assertEquals(1, postedAtWarning)
            assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        }

    @Test
    fun `evaluateAndNotifyForUpdatedDebits excludes merged duplicates from historical rollover spend`() =
        runTest {
            val novYm = YearMonth.of(2026, 11)
            val decYm = YearMonth.of(2026, 12)
            val novBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(novYm, zone)
            val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(decYm, zone)
            val novMs = novBounds.first + 86_400_000L
            val decMs = decBounds.first + 86_400_000L

            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                    limitPaise = 100_000L,
                    updatedAtEpochMillis = decMs,
                    rolloverPolicy = PassbookMonthlyBudgetEntity.ROLLOVER_POLICY_SURPLUS_ONLY,
                    rolloverStartYearMonth = novYm.toString(),
                ),
            )
            val localStore =
                RoomPassbookLocalMetadataStore(
                    context = app,
                    appMetadataDao = database.appMetadataDao(),
                    ioDispatcher = Dispatchers.Unconfined,
                )
            localStore.recordMergedDuplicateLink(keptTransactionId = "nov_kept", droppedTransactionId = "nov_drop")

            // Nov: ₹400 kept + ₹400 dropped -> true Nov spend ₹400 -> ₹600 rollover surplus -> Dec limit ₹1,600.
            // Without duplicate filtering, Nov spend would be ₹800 -> ₹200 surplus -> Dec limit ₹1,200 -> ₹1,000 triggers 83% warning.
            val novKept = sampleDebit("nov_kept", "sms:n1", 40_000L, novMs)
            val novDrop = sampleDebit("nov_drop", "sms:n2", 40_000L, novMs + 1_000L)
            val decTxn = sampleDebit("dec_1", "sms:d1", 100_000L, decMs)
            persistTransactions(listOf(novKept, novDrop, decTxn), decMs)

            val posted =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = decMs,
                    updatedTransactions = listOf(decTxn),
                    dirtySmsIds = setOf("sms:d1"),
                )
            assertEquals(0, posted)
            assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        }

    private suspend fun persistTransactions(
        txns: List<FinancialTransaction>,
        nowMs: Long,
    ) {
        passbookRepo.upsertSmsMessages(
            txns.map { txn ->
                PassbookSmsRecord(
                    smsId = txn.sourceSmsId,
                    senderAddress = "HDFCBK",
                    body = "Rs.${txn.amountPaise / 100}.00 debited from A/c XX1234 via UPI to Swiggy",
                    timestampEpochMillis = txn.occurredAtEpochMillis,
                )
            },
        )
        passbookRepo.persistDerivedLedgerDelta(
            accounts =
                listOf(
                    FinancialAccountRef(
                        accountId = "acct_1",
                        institution = "HDFC",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "1234",
                        displayName = "HDFC ••1234",
                        reportedBalancePaise = 4_000_000L,
                        availableCreditLimitPaise = null,
                        lastSmsTimestampMillis = nowMs,
                        lastSmsId = txns.last().sourceSmsId,
                    ),
                ),
            transactions = txns,
            nowMillis = nowMs,
            pruneHiddenSuppressed = false,
        )
    }

    private fun sampleDebit(
        id: String,
        smsId: String,
        amountPaise: Long,
        occurredAtMillis: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = smsId,
            accountId = "acct_1",
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = "Swiggy",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = amountPaise,
            occurredAtEpochMillis = occurredAtMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
        )
}
