package com.mysmsapp.privatesms.feature.finance

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN497BudgetAlertQueryScopingTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `evaluateCurrentMonthSummary scopes DAO reads and batches metadata across multi-year history`() =
        runBlocking {
            val zone = ZoneId.of("Asia/Kolkata")
            val activeYm = YearMonth.of(2026, 12)
            val bounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(activeYm, zone)
            val nowMs = bounds.first + 3_600_000L

            seedMultiYearHistory(nowMs)

            val countingBudgetDao = CountingBudgetDao(database.passbookMonthlyBudgetDao())
            val countingOverrideDao = CountingOverrideDao(database.passbookCategoryOverrideDao())
            val countingMetadataDao = CountingMetadataDao(database.appMetadataDao())

            val monthTxns =
                listOf(
                    sampleDebitTxn("txn_cur_1", "Local Vendor", 250_000L, nowMs),
                    sampleDebitTxn("txn_cur_hidden", "Swiggy", 900_000L, nowMs + 1_000L).copy(accountId = "acct_hidden"),
                    sampleDebitTxn("txn_cur_usd", "Swiggy", 900_000L, nowMs + 2_000L).copy(currencyCode = "USD"),
                    sampleDebitTxn("txn_cur_pet", "Happy Paws Clinic", 220_000L, nowMs + 3_000L),
                )

            val summary =
                PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                    yearMonth = activeYm,
                    monthTransactions = monthTxns,
                    daos =
                        PassbookBudgetEvaluationDaos(
                            budgetDao = countingBudgetDao,
                            categoryOverrideDao = countingOverrideDao,
                            appMetadataDao = countingMetadataDao,
                        ),
                    monthBounds = bounds,
                )

            assertEquals(0, countingBudgetDao.getAllSnapshotCalls)
            assertEquals(1, countingBudgetDao.getForYearMonthCalls)
            assertEquals(3, countingBudgetDao.lastRowsReturned)

            assertEquals(0, countingOverrideDao.getAllSnapshotCalls)
            assertEquals(1, countingOverrideDao.getByTransactionIdsCalls)
            assertEquals(setOf("txn_cur_1", "txn_cur_pet", "cash_cur_1"), countingOverrideDao.requestedIds.toSet())
            assertEquals(2, countingOverrideDao.lastRowsReturned)

            assertEquals(0, countingMetadataDao.getByKeyCalls)
            assertEquals(1, countingMetadataDao.getByKeysCalls)
            val requestedKeys = countingMetadataDao.requestedKeyBatches.single().toSet()
            assertFalse(RoomPassbookLocalMetadataStore.METADATA_KEY_ACCOUNT_NICKNAMES in requestedKeys)
            assertFalse(RoomPassbookLocalMetadataStore.METADATA_KEY_CASH_WALLET_OPENING_BALANCE in requestedKeys)
            assertFalse(RoomPassbookLocalMetadataStore.METADATA_KEY_FINANCIAL_MONTH_START_DAY in requestedKeys)

            // Expected spend: txn_cur_1 (250_000 TRAVEL) + txn_cur_pet (220_000 Pet Care) + cash_cur_1 (50_000 GROCERIES) = 520_000
            assertEquals(520_000L, summary.overallProgress?.spentPaise)
            assertEquals(600_000L, summary.overallProgress?.limitPaise)
            assertEquals(BudgetAlertLevel.WARNING_80, summary.overallProgress?.alertLevel)
            assertTrue(summary.activeAlerts.any { it.scopeKey == PassbookMonthlyBudgetEntity.SCOPE_OVERALL })
            assertTrue(summary.activeAlerts.any { it.categoryLabel == "Pet Care" && it.alertLevel == BudgetAlertLevel.EXCEEDED_100 })
            assertTrue(summary.activeAlerts.none { it.category == PassbookExpenseCategory.TRAVEL })
        }

    @Test
    fun `evaluateCurrentMonthSummary exits early when only historical budgets exist or zero eligible transactions`() =
        runBlocking {
            val zone = ZoneId.of("Asia/Kolkata")
            val activeYm = YearMonth.of(2026, 12)
            val bounds = PassbookBudgetAlertEvaluationSupport.monthEpochBounds(activeYm, zone)
            val nowMs = bounds.first + 1_000L

            // Only past-month budgets exist -> 0 metadata & 0 override queries
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2024-06",
                    limitPaise = 500_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = nowMs,
                ),
            )
            val budgetDao = CountingBudgetDao(database.passbookMonthlyBudgetDao())
            val overrideDao = CountingOverrideDao(database.passbookCategoryOverrideDao())
            val metadataDao = CountingMetadataDao(database.appMetadataDao())

            val emptySummary =
                PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                    yearMonth = activeYm,
                    monthTransactions = listOf(sampleDebitTxn("txn_1", "Swiggy", 100_000L, nowMs)),
                    daos = PassbookBudgetEvaluationDaos(budgetDao, overrideDao, metadataDao),
                    monthBounds = bounds,
                )
            assertTrue(emptySummary.activeAlerts.isEmpty())
            assertEquals(0, metadataDao.getByKeysCalls)
            assertEquals(0, metadataDao.getByKeyCalls)
            assertEquals(0, overrideDao.getByTransactionIdsCalls)

            // Add current-month budget, pass 0 eligible transactions -> 0 override queries
            database.passbookMonthlyBudgetDao().upsert(
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "2026-12",
                    limitPaise = 500_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = nowMs,
                ),
            )
            PassbookBudgetAlertEvaluationSupport.evaluateCurrentMonthSummary(
                yearMonth = activeYm,
                monthTransactions = emptyList(),
                daos = PassbookBudgetEvaluationDaos(budgetDao, overrideDao, metadataDao),
                monthBounds = bounds,
            )
            assertEquals(1, metadataDao.getByKeysCalls)
            assertEquals(0, overrideDao.getByTransactionIdsCalls)
            assertEquals(0, overrideDao.getAllSnapshotCalls)
        }

    @Test
    fun `custom category and local metadata codecs batch readSnapshot into one getByKeys call`() =
        runBlocking {
            val countingMetadataDao = CountingMetadataDao(database.appMetadataDao())
            PassbookCustomCategoryCodec.readSnapshot(countingMetadataDao)
            assertEquals(0, countingMetadataDao.getByKeyCalls)
            assertEquals(1, countingMetadataDao.getByKeysCalls)

            PassbookLocalMetadataCodec.readSnapshot(countingMetadataDao)
            assertEquals(0, countingMetadataDao.getByKeyCalls)
            assertEquals(2, countingMetadataDao.getByKeysCalls)
        }

    private suspend fun seedMultiYearHistory(nowMs: Long) {
        val petKey = seedMetadataHistory(nowMs)
        seedBudgetAndOverrideHistory(nowMs, petKey)
    }

    private suspend fun seedMetadataHistory(nowMs: Long): PassbookCategoryKey {
        val customStore =
            RoomPassbookCustomCategoryStore(
                appMetadataDao = database.appMetadataDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        val created = customStore.addCustomCategory("Pet Care") as PassbookCustomCategoryCreateResult.Created
        val petKey = created.category.key
        customStore.setMerchantCategoryRule("happy paws clinic", petKey)

        val localStore =
            RoomPassbookLocalMetadataStore(
                context = app,
                appMetadataDao = database.appMetadataDao(),
                ioDispatcher = Dispatchers.Unconfined,
            )
        localStore.setAccountHidden("acct_hidden", hidden = true)
        localStore.setAccountNickname("acct_1", "Salary Account")
        localStore.setCashWalletOpeningBalance(100_000L, nowMs - 86_400_000L)
        localStore.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_cur_1",
                merchantName = "Local Mart",
                amountPaise = 50_000L,
                category = PassbookExpenseCategory.OTHER,
                occurredAtEpochMillis = nowMs + 4_000L,
            ),
        )
        localStore.upsertManualCashExpense(
            ManualCashExpense(
                id = "cash_old_1",
                merchantName = "Old Mart",
                amountPaise = 50_000L,
                category = PassbookExpenseCategory.FOOD_AND_DINING,
                occurredAtEpochMillis = nowMs - 400L * 86_400_000L,
            ),
        )
        return petKey
    }

    private suspend fun seedBudgetAndOverrideHistory(
        nowMs: Long,
        petKey: PassbookCategoryKey,
    ) {
        val historicalBudgets =
            (1..24).map { monthIndex ->
                val year = 2024 + (monthIndex - 1) / 12
                val month = ((monthIndex - 1) % 12) + 1
                PassbookMonthlyBudgetEntity(
                    scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                    yearMonth = "%04d-%02d".format(year, month),
                    limitPaise = 800_000L,
                    dismissedAlertLevel = null,
                    updatedAtEpochMillis = nowMs - monthIndex * 1_000L,
                )
            }
        database.passbookMonthlyBudgetDao().upsertAll(
            historicalBudgets +
                listOf(
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.SCOPE_OVERALL,
                        yearMonth = "2026-12",
                        limitPaise = 600_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = nowMs,
                    ),
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(petKey.rawKey),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 200_000L,
                        dismissedAlertLevel = null,
                        updatedAtEpochMillis = nowMs,
                    ),
                    PassbookMonthlyBudgetEntity(
                        scopeKey = PassbookMonthlyBudgetEntity.categoryScopeKey(PassbookExpenseCategory.TRAVEL.name),
                        yearMonth = PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH,
                        limitPaise = 300_000L,
                        dismissedAlertLevel = BudgetAlertLevel.WARNING_80.name,
                        updatedAtEpochMillis = nowMs,
                        dismissedYearMonth = "2026-12",
                    ),
                ),
        )

        val historicalOverrides =
            (1..200).map { i ->
                PassbookCategoryOverrideEntity(
                    transactionId = "txn_old_$i",
                    categoryName = PassbookExpenseCategory.SHOPPING.name,
                    updatedAtEpochMillis = nowMs - i * 1_000L,
                )
            }
        database.passbookCategoryOverrideDao().upsertAll(
            historicalOverrides +
                listOf(
                    PassbookCategoryOverrideEntity("txn_cur_1", PassbookExpenseCategory.TRAVEL.name, nowMs),
                    PassbookCategoryOverrideEntity("cash_cur_1", PassbookExpenseCategory.FOOD_AND_DINING.name, nowMs),
                ),
        )
    }

    private fun sampleDebitTxn(
        id: String,
        merchant: String,
        amountPaise: Long,
        occurredAtMs: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms:$id",
            accountId = "acct_1",
            institution = "HDFC",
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
}

private class CountingBudgetDao(
    private val delegate: PassbookMonthlyBudgetDao,
) : PassbookMonthlyBudgetDao by delegate {
    var getAllSnapshotCalls: Int = 0
        private set
    var getForYearMonthCalls: Int = 0
        private set
    var lastRowsReturned: Int = 0
        private set

    override suspend fun getAllSnapshot(): List<PassbookMonthlyBudgetEntity> {
        getAllSnapshotCalls += 1
        error("getAllSnapshot() must not be called on the budget alert path")
    }

    override suspend fun getForYearMonthAndRecurring(yearMonth: String): List<PassbookMonthlyBudgetEntity> {
        getForYearMonthCalls += 1
        return delegate.getForYearMonthAndRecurring(yearMonth).also { lastRowsReturned = it.size }
    }
}

private class CountingOverrideDao(
    private val delegate: PassbookCategoryOverrideDao,
) : PassbookCategoryOverrideDao by delegate {
    var getAllSnapshotCalls: Int = 0
        private set
    var getByTransactionIdsCalls: Int = 0
        private set
    var lastRowsReturned: Int = 0
        private set
    val requestedIds: MutableList<String> = mutableListOf()

    override suspend fun getAllSnapshot(): List<PassbookCategoryOverrideEntity> {
        getAllSnapshotCalls += 1
        error("getAllSnapshot() must not be called on the budget alert path")
    }

    override suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookCategoryOverrideEntity> {
        getByTransactionIdsCalls += 1
        requestedIds.addAll(transactionIds)
        return delegate.getByTransactionIds(transactionIds).also { lastRowsReturned = it.size }
    }
}

private class CountingMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    var getByKeyCalls: Int = 0
        private set
    var getByKeysCalls: Int = 0
        private set
    val requestedKeyBatches: MutableList<List<String>> = mutableListOf()

    override suspend fun getByKey(key: String): AppMetadataEntity? {
        getByKeyCalls += 1
        return delegate.getByKey(key)
    }

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
        getByKeysCalls += 1
        requestedKeyBatches.add(keys)
        return delegate.getByKeys(keys)
    }
}
