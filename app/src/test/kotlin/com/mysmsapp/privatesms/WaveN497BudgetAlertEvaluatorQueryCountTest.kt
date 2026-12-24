package com.mysmsapp.privatesms

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookLocalMetadataJsonCodec
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.notifications.AppMetadataNotificationPreviewPreferencesStore
import com.mysmsapp.privatesms.core.notifications.BudgetAlertNotificationHelper
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertEvaluationSupport
import com.mysmsapp.privatesms.feature.finance.PassbookBudgetAlertKeys
import com.mysmsapp.privatesms.feature.finance.PassbookExpenseCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN497BudgetAlertEvaluatorQueryCountTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager
    private lateinit var helper: BudgetAlertNotificationHelper
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)
        notificationManager.cancelAll()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        val vaultAuth = VaultAuthSessionManager().apply { setAppLockEnabled(false) }
        val previewStore = AppMetadataNotificationPreviewPreferencesStore(database.appMetadataDao())
        helper = BudgetAlertNotificationHelper(app, vaultAuth, previewStore)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `evaluateAndNotifyForUpdatedDebits runs at most 2 batched metadata reads and zero full-table scans before dispatch`() =
        runTest {
            val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 12), zone)
            val nowMs = decBounds.first + 86_400_000L

            // Seed multi-year historical budgets and overrides alongside current cycle
            val oldBudgets =
                (1..12).map { m ->
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = "2025-%02d".format(m),
                        limitPaise = 500_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = nowMs - m * 1_000L,
                    )
                }
            database.passbookMonthlyBudgetDao().upsertAll(
                oldBudgets +
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 1_000_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = nowMs,
                    ),
            )
            database.passbookCategoryOverrideDao().upsertAll(
                (1..50).map { i ->
                    PassbookCategoryOverrideEntity(
                        transactionId = "txn_old_$i",
                        categoryName = PassbookExpenseCategory.TRAVEL.name,
                        updatedAtEpochMillis = nowMs - i * 1_000L,
                    )
                },
            )

            val passbookRepo = OfflinePassbookRepository(database.passbookDao())
            val txn =
                FinancialTransaction(
                    id = "txn_cur_8500",
                    sourceSmsId = "sms:9001",
                    accountId = "acct_1",
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "Swiggy",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 850_000L,
                    occurredAtEpochMillis = nowMs,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                )
            passbookRepo.upsertSmsMessages(
                listOf(
                    PassbookSmsRecord(
                        smsId = "sms:9001",
                        senderAddress = "HDFCBK",
                        body = "Rs.8500.00 debited from A/c XX1234 via UPI to Swiggy",
                        timestampEpochMillis = nowMs,
                    ),
                ),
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
                            lastSmsId = "sms:9001",
                        ),
                    ),
                transactions = listOf(txn),
                nowMillis = nowMs,
                pruneHiddenSuppressed = false,
            )

            val budgetDao = RecordingBudgetDao(database.passbookMonthlyBudgetDao())
            val overrideDao = RecordingOverrideDao(database.passbookCategoryOverrideDao())
            val metadataDao = RecordingMetadataDao(database.appMetadataDao())

            val evaluator =
                PassbookBudgetAlertEvaluator(
                    offlinePassbookRepository = passbookRepo,
                    passbookMonthlyBudgetDao = budgetDao,
                    passbookCategoryOverrideDao = overrideDao,
                    appMetadataDao = metadataDao,
                    budgetAlertNotificationHelper = helper,
                    zoneId = zone,
                )

            val posted =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = nowMs,
                    updatedTransactions = listOf(txn),
                    dirtySmsIds = setOf("sms:9001"),
                )

            assertEquals(1, posted)
            assertEquals(0, budgetDao.getAllSnapshotCalls)
            assertEquals(1, budgetDao.getForYearMonthCalls)
            assertEquals(0, overrideDao.getAllSnapshotCalls)
            assertEquals(1, overrideDao.getByTransactionIdsCalls)

            // Exactly 2 batched getByKeys calls before alert dispatch (1 in evaluator, 1 in evaluation support)
            assertEquals(2, metadataDao.getByKeysBatches.size)
            assertEquals(
                setOf(
                    PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY,
                    PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED,
                ),
                metadataDao.getByKeysBatches[0].toSet(),
            )
            val supportBatch = metadataDao.getByKeysBatches[1].toSet()
            assertFalse("passbook_local_account_nicknames_json" in supportBatch)
            assertFalse(PassbookLocalMetadataJsonCodec.METADATA_KEY_CASH_WALLET_OPENING_BALANCE in supportBatch)
            assertFalse(PassbookLocalMetadataJsonCodec.METADATA_KEY_FINANCIAL_MONTH_START_DAY in supportBatch)
            val expectedNotifiedKey =
                PassbookBudgetAlertKeys.notifiedLevelKey(
                    yearMonth = "2026-12",
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                )
            // getByKey is only used in dispatchAlertIfNeeded (notifiedKey check)
            assertTrue(
                "Unexpected getByKey calls: ${metadataDao.getByKeyKeys}",
                metadataDao.getByKeyKeys.all { it == expectedNotifiedKey },
            )
        }

    @Test
    fun `evaluateAndNotifyForUpdatedDebits exits after 1 batched metadata read when notifications are disabled`() =
        runTest {
            val decBounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(YearMonth.of(2026, 12), zone)
            val nowMs = decBounds.first + 86_400_000L
            database.appMetadataDao().upsertValue(PassbookBudgetAlertKeys.NOTIFICATIONS_ENABLED, "false", nowMs)

            val passbookRepo = OfflinePassbookRepository(database.passbookDao())
            val budgetDao = RecordingBudgetDao(database.passbookMonthlyBudgetDao())
            val overrideDao = RecordingOverrideDao(database.passbookCategoryOverrideDao())
            val metadataDao = RecordingMetadataDao(database.appMetadataDao())

            val evaluator =
                PassbookBudgetAlertEvaluator(
                    offlinePassbookRepository = passbookRepo,
                    passbookMonthlyBudgetDao = budgetDao,
                    passbookCategoryOverrideDao = overrideDao,
                    appMetadataDao = metadataDao,
                    budgetAlertNotificationHelper = helper,
                    zoneId = zone,
                )

            val txn =
                FinancialTransaction(
                    id = "txn_disabled",
                    sourceSmsId = "sms:9002",
                    accountId = "acct_1",
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    state = FinancialTransactionState.POSTED_EXPENSE,
                    merchantRaw = "Swiggy",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    amountPaise = 900_000L,
                    occurredAtEpochMillis = nowMs,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                )
            val posted =
                evaluator.evaluateAndNotifyForUpdatedDebits(
                    nowEpochMillis = nowMs,
                    updatedTransactions = listOf(txn),
                    dirtySmsIds = setOf("sms:9002"),
                )

            assertEquals(0, posted)
            assertEquals(1, metadataDao.getByKeysBatches.size)
            assertEquals(0, metadataDao.getByKeyKeys.size)
            assertEquals(0, budgetDao.getForYearMonthCalls)
            assertEquals(0, overrideDao.getByTransactionIdsCalls)
        }
}

private class RecordingBudgetDao(
    private val delegate: PassbookMonthlyBudgetDao,
) : PassbookMonthlyBudgetDao by delegate {
    var getAllSnapshotCalls: Int = 0
        private set
    var getForYearMonthCalls: Int = 0
        private set

    override suspend fun getAllSnapshot(): List<PassbookMonthlyBudgetEntity> {
        getAllSnapshotCalls += 1
        error("getAllSnapshot() must not be called on the budget alert path")
    }

    override suspend fun getForYearMonthAndRecurring(yearMonth: String): List<PassbookMonthlyBudgetEntity> {
        getForYearMonthCalls += 1
        return delegate.getForYearMonthAndRecurring(yearMonth)
    }
}

private class RecordingOverrideDao(
    private val delegate: PassbookCategoryOverrideDao,
) : PassbookCategoryOverrideDao by delegate {
    var getAllSnapshotCalls: Int = 0
        private set
    var getByTransactionIdsCalls: Int = 0
        private set

    override suspend fun getAllSnapshot(): List<PassbookCategoryOverrideEntity> {
        getAllSnapshotCalls += 1
        error("getAllSnapshot() must not be called on the budget alert path")
    }

    override suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookCategoryOverrideEntity> {
        getByTransactionIdsCalls += 1
        return delegate.getByTransactionIds(transactionIds)
    }
}

private class RecordingMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    val getByKeyKeys: MutableList<String> = mutableListOf()
    val getByKeysBatches: MutableList<List<String>> = mutableListOf()

    override suspend fun getByKey(key: String): AppMetadataEntity? {
        getByKeyKeys.add(key)
        return delegate.getByKey(key)
    }

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        getByKeysBatches.add(keys)
        return delegate.getByKeys(keys)
    }
}
