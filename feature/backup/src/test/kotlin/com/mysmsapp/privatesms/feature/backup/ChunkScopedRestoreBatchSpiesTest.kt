package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideDao
import com.mysmsapp.privatesms.core.database.PassbookCategoryOverrideEntity
import com.mysmsapp.privatesms.core.database.PassbookCsvImportDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PassbookIouDao
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookIouSettlementLinkEntity
import com.mysmsapp.privatesms.core.database.PassbookManualAccountEntity
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetDao
import com.mysmsapp.privatesms.core.database.PassbookMonthlyBudgetEntity
import com.mysmsapp.privatesms.core.database.PassbookNetWorthDao
import com.mysmsapp.privatesms.core.database.PassbookNetWorthSnapshotEntity
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentDao
import com.mysmsapp.privatesms.core.database.PassbookRecurringCommitmentEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalContributionEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalDao
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportDao
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderDao
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChunkScopedRestoreBatchSpiesTest {
    private lateinit var application: Application
    private lateinit var realDb: PrivateSmsDatabase
    private lateinit var spiedDb: PrivateSmsDatabase
    private lateinit var store: PersistentSmsRestoreStore

    private lateinit var passbookSpy: SpyPassbookDao
    private lateinit var categorySpy: SpyPassbookCategoryOverrideDao
    private lateinit var trustedSpy: SpyTrustedSenderDao
    private lateinit var traiSpy: SpyTrai1909ReportDao
    private lateinit var budgetSpy: SpyPassbookMonthlyBudgetDao
    private lateinit var recurringSpy: SpyPassbookRecurringCommitmentDao
    private lateinit var goalSpy: SpyPassbookSavingsGoalDao
    private lateinit var iouSpy: SpyPassbookIouDao
    private lateinit var netWorthSpy: SpyPassbookNetWorthDao
    private lateinit var csvImportSpy: SpyPassbookCsvImportDao

    private val nowMillis = 1_765_000_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        realDb =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        passbookSpy = SpyPassbookDao(realDb.passbookDao())
        categorySpy = SpyPassbookCategoryOverrideDao(realDb.passbookCategoryOverrideDao())
        trustedSpy = SpyTrustedSenderDao(realDb.trustedSenderDao())
        traiSpy = SpyTrai1909ReportDao(realDb.trai1909ReportDao())
        budgetSpy = SpyPassbookMonthlyBudgetDao(realDb.passbookMonthlyBudgetDao())
        recurringSpy = SpyPassbookRecurringCommitmentDao(realDb.passbookRecurringCommitmentDao())
        goalSpy = SpyPassbookSavingsGoalDao(realDb.passbookSavingsGoalDao())
        iouSpy = SpyPassbookIouDao(realDb.passbookIouDao())
        netWorthSpy = SpyPassbookNetWorthDao(realDb.passbookNetWorthDao())
        csvImportSpy = SpyPassbookCsvImportDao(realDb.passbookCsvImportDao())

        spiedDb = spyk(realDb)
        every { spiedDb.passbookDao() } returns passbookSpy
        every { spiedDb.passbookCategoryOverrideDao() } returns categorySpy
        every { spiedDb.trustedSenderDao() } returns trustedSpy
        every { spiedDb.trai1909ReportDao() } returns traiSpy
        every { spiedDb.passbookMonthlyBudgetDao() } returns budgetSpy
        every { spiedDb.passbookRecurringCommitmentDao() } returns recurringSpy
        every { spiedDb.passbookSavingsGoalDao() } returns goalSpy
        every { spiedDb.passbookIouDao() } returns iouSpy
        every { spiedDb.passbookNetWorthDao() } returns netWorthSpy
        every { spiedDb.passbookCsvImportDao() } returns csvImportSpy

        store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { spiedDb },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
    }

    @After
    fun tearDown() {
        if (realDb.isOpen) realDb.close()
    }

    @Test
    fun `overrides and trusted senders trigger zero full-table reads across 600 records`() =
        runTest {
            val total = 600
            val chunkSize = 200
            val expectedChunks = total / chunkSize

            (1..total)
                .map { idx ->
                    PassbookTransactionOverrideBackupRecord(
                        transactionId = "tx-$idx",
                        overriddenState = "POSTED_EXPENSE",
                        overriddenMerchantName = "Merchant-$idx",
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookTransactionOverridesBatch(chunk) { null }) }
            assertEquals(0, passbookSpy.getOverridesSnapshotCalls.get())
            assertEquals(expectedChunks, passbookSpy.getOverridesByTransactionIdsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookCategoryOverrideBackupRecord(
                        transactionId = "tx-$idx",
                        categoryName = "FOOD",
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookCategoryOverridesBatch(chunk) { null }) }
            assertEquals(0, categorySpy.getAllSnapshotCalls.get())
            assertEquals(expectedChunks, categorySpy.getByTransactionIdsCalls.get())

            (1..total)
                .map { idx ->
                    val addr = "+9198000${idx.toString().padStart(5, '0')}"
                    TrustedSenderBackupRecord(
                        trustedId = "ts-$idx",
                        displayAddress = addr,
                        normalizedAddress = addr,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restoreTrustedSendersBatch(chunk)) }
            assertEquals(0, trustedSpy.getAllCalls.get())
            assertEquals(expectedChunks, trustedSpy.getByNormalizedAddressesCalls.get())
        }

    @Test
    fun `trai reports budgets and recurring commitments trigger zero full-table reads across 600 records`() =
        runTest {
            val total = 600
            val chunkSize = 200
            val expectedChunks = total / chunkSize

            (1..total)
                .map { idx ->
                    Trai1909ReportBackupRecord(
                        reportId = "rep-$idx",
                        senderAddress = "AD-SPAM$idx",
                        normalizedSender = "ad-spam$idx",
                        complaintExcerpt = "Spam $idx",
                        dispatchedPayload = "Payload $idx",
                        status = "QUEUED",
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restoreTrai1909ReportsBatch(chunk)) }
            assertEquals(0, traiSpy.getAllCalls.get())
            assertEquals(expectedChunks, traiSpy.getByIdsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookMonthlyBudgetBackupRecord(
                        scopeKey = "MERCHANT:shop-$idx",
                        yearMonth = "2026-01",
                        limitPaise = 200_000L,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookMonthlyBudgetsBatch(chunk)) }
            assertEquals(0, budgetSpy.getAllSnapshotCalls.get())
            assertEquals(expectedChunks, budgetSpy.getByScopeKeysAndYearMonthsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookRecurringCommitmentBackupRecord(
                        merchantKey = "merchant-$idx",
                        lifecycleState = "ACTIVE",
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookRecurringCommitmentsBatch(chunk)) }
            assertEquals(0, recurringSpy.getAllSnapshotCalls.get())
            assertEquals(expectedChunks, recurringSpy.getByMerchantKeysCalls.get())
        }

    @Test
    fun `savings goals and contributions trigger zero full-table reads across 600 records`() =
        runTest {
            val total = 600
            val chunkSize = 200
            val expectedChunks = total / chunkSize

            (1..total)
                .map { idx ->
                    PassbookSavingsGoalBackupRecord(
                        goalId = "goal-$idx",
                        name = "Vacation $idx",
                        targetAmountPaise = 100_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookSavingsGoalsBatch(chunk)) }
            assertEquals(0, goalSpy.getAllGoalsSnapshotCalls.get())
            assertEquals(expectedChunks, goalSpy.getGoalsByIdsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookSavingsGoalContributionBackupRecord(
                        contributionId = "contrib-$idx",
                        goalId = "goal-$idx",
                        amountPaise = 5_000L,
                        occurredAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookSavingsGoalContributionsBatch(chunk)) }
            assertEquals(0, goalSpy.getAllGoalsSnapshotCalls.get())
            assertEquals(0, goalSpy.getAllContributionsSnapshotCalls.get())
            assertEquals(expectedChunks, goalSpy.getExistingGoalIdsCalls.get())
            assertEquals(expectedChunks, goalSpy.getContributionsByIdsCalls.get())
        }

    @Test
    fun `IOUs settlements and smart reminders trigger zero full-table reads across 600 records`() =
        runTest {
            val total = 600
            val chunkSize = 200
            val expectedChunks = total / chunkSize

            (1..total)
                .map { idx ->
                    PassbookIouEntryBackupRecord(
                        iouId = "iou-$idx",
                        counterpartyName = "Alex $idx",
                        normalizedCounterpartyKey = "alex $idx",
                        direction = "LENT",
                        principalAmountPaise = 50_000L,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookIouEntriesBatch(chunk)) }
            assertEquals(0, iouSpy.getAllEntriesSnapshotCalls.get())
            assertEquals(expectedChunks, iouSpy.getEntriesByIdsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookIouSettlementLinkBackupRecord(
                        settlementId = "settle-$idx",
                        iouId = "iou-$idx",
                        amountPaise = 10_000L,
                        settledAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookIouSettlementLinksBatch(chunk)) }
            assertEquals(0, iouSpy.getAllEntriesSnapshotCalls.get())
            assertEquals(0, iouSpy.getAllSettlementLinksSnapshotCalls.get())
            assertEquals(expectedChunks, iouSpy.getExistingEntryIdsCalls.get())
            assertEquals(expectedChunks, iouSpy.getSettlementLinksByIdsCalls.get())

            (1..total)
                .map { idx ->
                    PassbookSmartReminderBackupRecord(
                        reminderId = "rem-$idx",
                        sourceSmsId = "sms:$idx",
                        linkedTransactionId = "tx-$idx",
                        title = "Bill $idx",
                        provider = "Provider",
                        amountPaise = 10_000L,
                        dueAtEpochMillis = nowMillis + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "1234",
                        state = ReminderLifecycleState.ACTIVE.name,
                        createdAt = nowMillis,
                        updatedAt = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookSmartRemindersBatch(chunk) { null }) }
            assertEquals(0, passbookSpy.getRemindersSnapshotCalls.get())
            assertEquals(expectedChunks, passbookSpy.getRemindersByIdsOrLinkedTxCalls.get())
        }

    @Test
    fun `net worth manual accounts and snapshots trigger zero full-table reads across 600 records`() =
        runTest {
            val total = 600
            val chunkSize = 200
            val expectedChunks = total / chunkSize

            (1..total)
                .map { idx ->
                    PassbookManualAccountBackupRecord(
                        accountId = "acct-$idx",
                        name = "Account $idx",
                        side = "ASSET",
                        category = "FIXED_DEPOSIT",
                        currentBalancePaise = 100_000L + idx,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookManualAccountsBatch(chunk)) }
            assertEquals(0, netWorthSpy.getAllManualAccountsSnapshotCalls.get())
            assertEquals(expectedChunks, netWorthSpy.getManualAccountsByIdsCalls.get())

            (1..total)
                .map { idx ->
                    val year = 1970 + ((idx - 1) / 12)
                    val month = ((idx - 1) % 12) + 1
                    PassbookNetWorthSnapshotBackupRecord(
                        snapshotId = "snap-$idx",
                        monthKey = "%04d-%02d".format(year, month),
                        liquidAssetsPaise = 50_000L,
                        manualAssetsPaise = 100_000L,
                        cardDuesPaise = 10_000L,
                        manualLiabilitiesPaise = 20_000L,
                        netWorthPaise = 120_000L + idx,
                        capturedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookNetWorthSnapshotsBatch(chunk)) }
            assertEquals(0, netWorthSpy.getAllSnapshotsSnapshotCalls.get())
            assertEquals(expectedChunks, netWorthSpy.getSnapshotsByIdsOrMonthKeysCalls.get())
            assertEquals(total, realDb.passbookNetWorthDao().getAllManualAccountsSnapshot().size)
            assertEquals(total, realDb.passbookNetWorthDao().getAllSnapshotsSnapshot().size)
        }

    @Test
    fun `csv import batches and 4000 transactions scale linearly with zero full-table reads`() =
        runTest {
            val batchTotal = 600
            val txTotal = 4_000
            val chunkSize = 200
            val expectedBatchChunks = batchTotal / chunkSize
            val expectedTxChunks = txTotal / chunkSize

            (1..batchTotal)
                .map { idx ->
                    PassbookCsvImportBatchBackupRecord(
                        batchId = "batch-$idx",
                        fileName = "statement_$idx.csv",
                        sourcePreset = "HDFC_BANK",
                        totalRows = 10,
                        importedCount = 10,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookCsvImportBatchesBatch(chunk)) }
            assertEquals(0, csvImportSpy.getAllBatchesSnapshotCalls.get())
            assertEquals(expectedBatchChunks, csvImportSpy.getBatchesByIdsCalls.get())

            (1..txTotal)
                .map { idx ->
                    val batchIndex = ((idx - 1) % batchTotal) + 1
                    PassbookCsvImportedTransactionBackupRecord(
                        id = "csv_import:batch-$batchIndex:$idx",
                        batchId = "batch-$batchIndex",
                        rowNumber = idx,
                        accountId = "csv_hdfc_1234",
                        institution = "HDFC Bank",
                        accountKind = "BANK_ACCOUNT",
                        last4 = "1234",
                        state = "POSTED_EXPENSE",
                        merchantRaw = "SWIGGY $idx",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 25_000L + idx,
                        occurredAtEpochMillis = nowMillis + idx,
                        paymentRail = "UPI",
                        direction = "DEBIT",
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis + idx,
                    )
                }.chunked(chunkSize)
                .forEach { chunk -> assertEquals(chunkSize, store.restorePassbookCsvImportedTransactionsBatch(chunk)) }
            assertEquals(0, csvImportSpy.getAllBatchesSnapshotCalls.get())
            assertEquals(0, csvImportSpy.getAllTransactionsSnapshotCalls.get())
            assertEquals(expectedTxChunks, csvImportSpy.getExistingBatchIdsCalls.get())
            assertEquals(expectedTxChunks, csvImportSpy.getTransactionsByIdsCalls.get())
            assertEquals(batchTotal, realDb.passbookCsvImportDao().getAllBatchesSnapshot().size)
            assertEquals(txTotal, realDb.passbookCsvImportDao().getAllTransactionsSnapshot().size)
        }

    @Test
    fun `missing parents skip child lookups and invalid-only chunks return early with zero DAO calls`() =
        runTest {
            val missingGoalContribs =
                listOf(
                    PassbookSavingsGoalContributionBackupRecord(
                        contributionId = "orphan-c-1",
                        goalId = "missing-goal",
                        amountPaise = 1_000L,
                        occurredAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            assertEquals(0, store.restorePassbookSavingsGoalContributionsBatch(missingGoalContribs))
            assertEquals(1, goalSpy.getExistingGoalIdsCalls.get())
            assertEquals(0, goalSpy.getContributionsByIdsCalls.get())

            val missingIouLinks =
                listOf(
                    PassbookIouSettlementLinkBackupRecord(
                        settlementId = "orphan-s-1",
                        iouId = "missing-iou",
                        amountPaise = 1_000L,
                        settledAtEpochMillis = nowMillis,
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            assertEquals(0, store.restorePassbookIouSettlementLinksBatch(missingIouLinks))
            assertEquals(1, iouSpy.getExistingEntryIdsCalls.get())
            assertEquals(0, iouSpy.getSettlementLinksByIdsCalls.get())

            assertEquals(
                0,
                store.restorePassbookCategoryOverridesBatch(
                    listOf(PassbookCategoryOverrideBackupRecord("tx-1", "   ", nowMillis)),
                ) { null },
            )
            assertEquals(0, categorySpy.getByTransactionIdsCalls.get())

            assertEquals(
                0,
                store.restoreTrustedSendersBatch(
                    listOf(TrustedSenderBackupRecord(" ", " ", " ", null, nowMillis, nowMillis)),
                ),
            )
            assertEquals(0, trustedSpy.getByNormalizedAddressesCalls.get())

            assertEquals(
                0,
                store.restoreTrai1909ReportsBatch(
                    listOf(Trai1909ReportBackupRecord(" ", " ", "", "", "", "QUEUED", null, null, nowMillis, nowMillis, null)),
                ),
            )
            assertEquals(0, traiSpy.getByIdsCalls.get())

            assertEquals(
                0,
                store.restorePassbookMonthlyBudgetsBatch(
                    listOf(PassbookMonthlyBudgetBackupRecord("OVERALL", "2026-01", 0L, null, nowMillis)),
                ),
            )
            assertEquals(0, budgetSpy.getByScopeKeysAndYearMonthsCalls.get())
        }

    @Test
    fun `missing csv parent batches skip transaction lookups with zero full-table reads`() =
        runTest {
            val missingBatchTxs =
                listOf(
                    PassbookCsvImportedTransactionBackupRecord(
                        id = "csv_import:missing:1",
                        batchId = "missing-batch",
                        rowNumber = 1,
                        accountId = "csv_hdfc_1234",
                        institution = "HDFC Bank",
                        accountKind = "BANK_ACCOUNT",
                        last4 = "1234",
                        state = "POSTED_EXPENSE",
                        merchantRaw = "SWIGGY",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        amountPaise = 10_000L,
                        occurredAtEpochMillis = nowMillis,
                        paymentRail = "UPI",
                        direction = "DEBIT",
                        createdAtEpochMillis = nowMillis,
                        updatedAtEpochMillis = nowMillis,
                    ),
                )
            assertEquals(0, store.restorePassbookCsvImportedTransactionsBatch(missingBatchTxs))
            assertEquals(1, csvImportSpy.getExistingBatchIdsCalls.get())
            assertEquals(0, csvImportSpy.getTransactionsByIdsCalls.get())
            assertEquals(0, csvImportSpy.getAllBatchesSnapshotCalls.get())
            assertEquals(0, csvImportSpy.getAllTransactionsSnapshotCalls.get())
        }

    @Test
    fun `invalid-only net worth and csv batch chunks return early with zero DAO calls`() =
        runTest {
            assertEquals(
                0,
                store.restorePassbookManualAccountsBatch(
                    listOf(
                        PassbookManualAccountBackupRecord(
                            accountId = "   ",
                            name = "Blank Id",
                            side = "ASSET",
                            category = "FIXED_DEPOSIT",
                            currentBalancePaise = 1_000L,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
                ),
            )
            assertEquals(0, netWorthSpy.getManualAccountsByIdsCalls.get())

            assertEquals(
                0,
                store.restorePassbookNetWorthSnapshotsBatch(
                    listOf(
                        PassbookNetWorthSnapshotBackupRecord(
                            snapshotId = "snap-bad-month",
                            monthKey = "not-a-month",
                            liquidAssetsPaise = 0L,
                            manualAssetsPaise = 0L,
                            cardDuesPaise = 0L,
                            manualLiabilitiesPaise = 0L,
                            netWorthPaise = 0L,
                            capturedAtEpochMillis = nowMillis,
                        ),
                    ),
                ),
            )
            assertEquals(0, netWorthSpy.getSnapshotsByIdsOrMonthKeysCalls.get())

            assertEquals(
                0,
                store.restorePassbookCsvImportBatchesBatch(
                    listOf(
                        PassbookCsvImportBatchBackupRecord(
                            batchId = "  ",
                            fileName = "stmt.csv",
                            sourcePreset = "GENERIC",
                            totalRows = 1,
                            importedCount = 1,
                            duplicateSkippedCount = 0,
                            errorCount = 0,
                            importedAtEpochMillis = nowMillis,
                        ),
                    ),
                ),
            )
            assertEquals(0, csvImportSpy.getBatchesByIdsCalls.get())
        }

    private class SpyPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val getOverridesSnapshotCalls = AtomicInteger()
        val getOverridesByTransactionIdsCalls = AtomicInteger()
        val getRemindersSnapshotCalls = AtomicInteger()
        val getRemindersByIdsOrLinkedTxCalls = AtomicInteger()

        override suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity> {
            getOverridesSnapshotCalls.incrementAndGet()
            return delegate.getOverridesSnapshot()
        }

        override suspend fun getOverridesByTransactionIds(transactionIds: List<String>): List<UserTransactionOverrideEntity> {
            getOverridesByTransactionIdsCalls.incrementAndGet()
            return delegate.getOverridesByTransactionIds(transactionIds)
        }

        override suspend fun getRemindersSnapshot(): List<SmartReminderEntity> {
            getRemindersSnapshotCalls.incrementAndGet()
            return delegate.getRemindersSnapshot()
        }

        override suspend fun getRemindersByIdsOrLinkedTransactionIds(
            reminderIds: List<String>,
            linkedTransactionIds: List<String>,
        ): List<SmartReminderEntity> {
            getRemindersByIdsOrLinkedTxCalls.incrementAndGet()
            return delegate.getRemindersByIdsOrLinkedTransactionIds(reminderIds, linkedTransactionIds)
        }
    }

    private class SpyPassbookCategoryOverrideDao(
        private val delegate: PassbookCategoryOverrideDao,
    ) : PassbookCategoryOverrideDao by delegate {
        val getAllSnapshotCalls = AtomicInteger()
        val getByTransactionIdsCalls = AtomicInteger()

        override suspend fun getAllSnapshot(): List<PassbookCategoryOverrideEntity> {
            getAllSnapshotCalls.incrementAndGet()
            return delegate.getAllSnapshot()
        }

        override suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookCategoryOverrideEntity> {
            getByTransactionIdsCalls.incrementAndGet()
            return delegate.getByTransactionIds(transactionIds)
        }
    }

    private class SpyTrustedSenderDao(
        private val delegate: TrustedSenderDao,
    ) : TrustedSenderDao by delegate {
        val getAllCalls = AtomicInteger()
        val getByNormalizedAddressesCalls = AtomicInteger()

        override suspend fun getAll(): List<TrustedSenderEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByNormalizedAddresses(normalizedAddresses: List<String>): List<TrustedSenderEntity> {
            getByNormalizedAddressesCalls.incrementAndGet()
            return delegate.getByNormalizedAddresses(normalizedAddresses)
        }
    }

    private class SpyTrai1909ReportDao(
        private val delegate: Trai1909ReportDao,
    ) : Trai1909ReportDao by delegate {
        val getAllCalls = AtomicInteger()
        val getByIdsCalls = AtomicInteger()

        override suspend fun getAll(): List<Trai1909ReportEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByIds(reportIds: List<String>): List<Trai1909ReportEntity> {
            getByIdsCalls.incrementAndGet()
            return delegate.getByIds(reportIds)
        }
    }

    private class SpyPassbookMonthlyBudgetDao(
        private val delegate: PassbookMonthlyBudgetDao,
    ) : PassbookMonthlyBudgetDao by delegate {
        val getAllSnapshotCalls = AtomicInteger()
        val getByScopeKeysAndYearMonthsCalls = AtomicInteger()

        override suspend fun getAllSnapshot(): List<PassbookMonthlyBudgetEntity> {
            getAllSnapshotCalls.incrementAndGet()
            return delegate.getAllSnapshot()
        }

        override suspend fun getByScopeKeysAndYearMonths(
            scopeKeys: List<String>,
            yearMonths: List<String>,
        ): List<PassbookMonthlyBudgetEntity> {
            getByScopeKeysAndYearMonthsCalls.incrementAndGet()
            return delegate.getByScopeKeysAndYearMonths(scopeKeys, yearMonths)
        }
    }

    private class SpyPassbookRecurringCommitmentDao(
        private val delegate: PassbookRecurringCommitmentDao,
    ) : PassbookRecurringCommitmentDao by delegate {
        val getAllSnapshotCalls = AtomicInteger()
        val getByMerchantKeysCalls = AtomicInteger()

        override suspend fun getAllSnapshot(): List<PassbookRecurringCommitmentEntity> {
            getAllSnapshotCalls.incrementAndGet()
            return delegate.getAllSnapshot()
        }

        override suspend fun getByMerchantKeys(merchantKeys: List<String>): List<PassbookRecurringCommitmentEntity> {
            getByMerchantKeysCalls.incrementAndGet()
            return delegate.getByMerchantKeys(merchantKeys)
        }
    }

    private class SpyPassbookSavingsGoalDao(
        private val delegate: PassbookSavingsGoalDao,
    ) : PassbookSavingsGoalDao by delegate {
        val getAllGoalsSnapshotCalls = AtomicInteger()
        val getAllContributionsSnapshotCalls = AtomicInteger()
        val getGoalsByIdsCalls = AtomicInteger()
        val getExistingGoalIdsCalls = AtomicInteger()
        val getContributionsByIdsCalls = AtomicInteger()

        override suspend fun getAllGoalsSnapshot(): List<PassbookSavingsGoalEntity> {
            getAllGoalsSnapshotCalls.incrementAndGet()
            return delegate.getAllGoalsSnapshot()
        }

        override suspend fun getAllContributionsSnapshot(): List<PassbookSavingsGoalContributionEntity> {
            getAllContributionsSnapshotCalls.incrementAndGet()
            return delegate.getAllContributionsSnapshot()
        }

        override suspend fun getGoalsByIds(goalIds: List<String>): List<PassbookSavingsGoalEntity> {
            getGoalsByIdsCalls.incrementAndGet()
            return delegate.getGoalsByIds(goalIds)
        }

        override suspend fun getExistingGoalIds(goalIds: List<String>): List<String> {
            getExistingGoalIdsCalls.incrementAndGet()
            return delegate.getExistingGoalIds(goalIds)
        }

        override suspend fun getContributionsByIds(contributionIds: List<String>): List<PassbookSavingsGoalContributionEntity> {
            getContributionsByIdsCalls.incrementAndGet()
            return delegate.getContributionsByIds(contributionIds)
        }
    }

    private class SpyPassbookIouDao(
        private val delegate: PassbookIouDao,
    ) : PassbookIouDao by delegate {
        val getAllEntriesSnapshotCalls = AtomicInteger()
        val getAllSettlementLinksSnapshotCalls = AtomicInteger()
        val getEntriesByIdsCalls = AtomicInteger()
        val getExistingEntryIdsCalls = AtomicInteger()
        val getSettlementLinksByIdsCalls = AtomicInteger()

        override suspend fun getAllEntriesSnapshot(): List<PassbookIouEntryEntity> {
            getAllEntriesSnapshotCalls.incrementAndGet()
            return delegate.getAllEntriesSnapshot()
        }

        override suspend fun getAllSettlementLinksSnapshot(): List<PassbookIouSettlementLinkEntity> {
            getAllSettlementLinksSnapshotCalls.incrementAndGet()
            return delegate.getAllSettlementLinksSnapshot()
        }

        override suspend fun getEntriesByIds(iouIds: List<String>): List<PassbookIouEntryEntity> {
            getEntriesByIdsCalls.incrementAndGet()
            return delegate.getEntriesByIds(iouIds)
        }

        override suspend fun getExistingEntryIds(iouIds: List<String>): List<String> {
            getExistingEntryIdsCalls.incrementAndGet()
            return delegate.getExistingEntryIds(iouIds)
        }

        override suspend fun getSettlementLinksByIds(settlementIds: List<String>): List<PassbookIouSettlementLinkEntity> {
            getSettlementLinksByIdsCalls.incrementAndGet()
            return delegate.getSettlementLinksByIds(settlementIds)
        }
    }

    private class SpyPassbookNetWorthDao(
        private val delegate: PassbookNetWorthDao,
    ) : PassbookNetWorthDao by delegate {
        val getAllManualAccountsSnapshotCalls = AtomicInteger()
        val getAllSnapshotsSnapshotCalls = AtomicInteger()
        val getManualAccountsByIdsCalls = AtomicInteger()
        val getSnapshotsByIdsOrMonthKeysCalls = AtomicInteger()

        override suspend fun getAllManualAccountsSnapshot(): List<PassbookManualAccountEntity> {
            getAllManualAccountsSnapshotCalls.incrementAndGet()
            return delegate.getAllManualAccountsSnapshot()
        }

        override suspend fun getAllSnapshotsSnapshot(): List<PassbookNetWorthSnapshotEntity> {
            getAllSnapshotsSnapshotCalls.incrementAndGet()
            return delegate.getAllSnapshotsSnapshot()
        }

        override suspend fun getManualAccountsByIds(accountIds: List<String>): List<PassbookManualAccountEntity> {
            getManualAccountsByIdsCalls.incrementAndGet()
            return delegate.getManualAccountsByIds(accountIds)
        }

        override suspend fun getSnapshotsByIdsOrMonthKeys(
            snapshotIds: List<String>,
            monthKeys: List<String>,
        ): List<PassbookNetWorthSnapshotEntity> {
            getSnapshotsByIdsOrMonthKeysCalls.incrementAndGet()
            return delegate.getSnapshotsByIdsOrMonthKeys(snapshotIds, monthKeys)
        }
    }

    private class SpyPassbookCsvImportDao(
        private val delegate: PassbookCsvImportDao,
    ) : PassbookCsvImportDao by delegate {
        val getAllBatchesSnapshotCalls = AtomicInteger()
        val getAllTransactionsSnapshotCalls = AtomicInteger()
        val getBatchesByIdsCalls = AtomicInteger()
        val getExistingBatchIdsCalls = AtomicInteger()
        val getTransactionsByIdsCalls = AtomicInteger()

        override suspend fun getAllBatchesSnapshot(): List<ImportedStatementBatchEntity> {
            getAllBatchesSnapshotCalls.incrementAndGet()
            return delegate.getAllBatchesSnapshot()
        }

        override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> {
            getAllTransactionsSnapshotCalls.incrementAndGet()
            return delegate.getAllTransactionsSnapshot()
        }

        override suspend fun getBatchesByIds(batchIds: List<String>): List<ImportedStatementBatchEntity> {
            getBatchesByIdsCalls.incrementAndGet()
            return delegate.getBatchesByIds(batchIds)
        }

        override suspend fun getExistingBatchIds(batchIds: List<String>): List<String> {
            getExistingBatchIdsCalls.incrementAndGet()
            return delegate.getExistingBatchIds(batchIds)
        }

        override suspend fun getTransactionsByIds(transactionIds: List<String>): List<ImportedFinancialTransactionEntity> {
            getTransactionsByIdsCalls.incrementAndGet()
            return delegate.getTransactionsByIds(transactionIds)
        }
    }
}
