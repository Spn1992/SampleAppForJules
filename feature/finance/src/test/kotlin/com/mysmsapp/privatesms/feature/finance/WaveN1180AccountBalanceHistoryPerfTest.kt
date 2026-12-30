package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCsvImportDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1180AccountBalanceHistoryPerfTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private val referenceTimeMillis = 1_770_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadAccountBalanceHistoryTransactions_avoidsFullTableSnapshotsAndPreservesDescendingOrderWithOverrides() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val viewModel =
                try {
                    seedMultiAccountFixtures(db)
                    val guardingPassbookDao =
                        object : PassbookDao by db.passbookDao() {
                            override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> =
                                throw AssertionError("loadAccountBalanceHistoryTransactions must not call getTransactionsSnapshot()")

                            override suspend fun getOverridesSnapshot(): List<UserTransactionOverrideEntity> =
                                throw AssertionError("loadAccountBalanceHistoryTransactions must not call getOverridesSnapshot()")
                        }
                    val guardingCsvDao =
                        object : PassbookCsvImportDao by db.passbookCsvImportDao() {
                            override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> =
                                throw AssertionError("loadAccountBalanceHistoryTransactions must not call getAllTransactionsSnapshot()")
                        }
                    val repo = OfflinePassbookRepository(guardingPassbookDao)
                    val csvStore = RoomPassbookCsvImportStore(dao = guardingCsvDao, ioDispatcher = testDispatcher)
                    val vm =
                        PassbookViewModel(
                            initialReferenceTimeMillis = referenceTimeMillis,
                            repository = repo,
                            defaultDispatcher = testDispatcher,
                            ioDispatcher = testDispatcher,
                            csvImportStore = csvStore,
                        )
                    val targetSettled = vm.loadAccountBalanceHistoryTransactions("acct-target")
                    assertEquals(listOf("sms-t3", "csv-t2", "sms-t1"), targetSettled.map { it.id })
                    assertTrue(targetSettled.all { it.accountId == "acct-target" })
                    assertEquals("Renamed Coffee", targetSettled.first { it.id == "sms-t3" }.merchantDisplayName)

                    // Also verify SMS-only account (empty CSV) stays sorted descending despite ascending DAO repo helper.
                    val smsOnlySettled = vm.loadAccountBalanceHistoryTransactions("acct-sms-only")
                    assertEquals(listOf("sms-only-new", "sms-only-old"), smsOnlySettled.map { it.id })
                    vm
                } finally {
                    // ViewModel scope cancelled below before closing DB.
                }
            viewModel.viewModelScope.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            db.close()
        }

    @Test
    fun balanceHistorySheet_virtualizesOffScreenCheckpointsInLazyColumn() {
        val bankAccount = sampleBankAccount("hdfc-1234")
        val totalCheckpoints = 120
        val transactions =
            (1..totalCheckpoints).map { index ->
                sampleTransaction(
                    id = "txn-$index",
                    accountId = bankAccount.accountId,
                    merchant = "Merchant $index",
                    occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis((totalCheckpoints - index).toLong()),
                    reportedBalanceAfterPaise = 1_000_000L + index * 10_000L,
                )
            }
        var selectedId: String? = null

        composeRule.setContent {
            MySmsTheme {
                PassbookAccountBalanceHistorySheet(
                    account = bankAccount,
                    accountDisplayLabel = "HDFC Savings ··1234",
                    transactions = transactions,
                    hideBalances = false,
                    referenceTimeMillis = referenceTimeMillis,
                    onSelectTransaction = { selectedId = it },
                    onDismiss = {},
                    initialRange = AccountBalanceHistoryRange.ALL_TIME,
                )
            }
        }
        composeRule.waitForIdle()

        // Newest checkpoint is near the top; oldest checkpoint (txn-1) must NOT be composed eagerly off-screen.
        composeRule.onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-$totalCheckpoints")).assertIsDisplayed()
        composeRule.onAllNodesWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-1")).assertCountEquals(0)

        // Scrolling the LazyColumn brings the oldest checkpoint into composition and preserves click selection.
        composeRule
            .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.LIST)
            .performScrollToNode(hasTestTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-1")))
        composeRule
            .onNodeWithTag(PassbookAccountBalanceHistoryTestTags.checkpointRow("txn-1"))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals("txn-1", selectedId)
    }

    @Test
    fun chartGeometry_capsMarkersForDenseSeriesWhilePreservingTapSelection() {
        val sparseCheckpoints = buildCheckpoints(count = CHART_MARKER_DENSE_THRESHOLD)
        val sparseGeometry =
            buildAccountBalanceChartGeometry(
                checkpoints = sparseCheckpoints,
                minPaise = 1_000_000L,
                maxPaise = 2_000_000L,
                canvasSize = Size(360f, 148f),
                paddingPx = 12f,
            )
        assertEquals(CHART_MARKER_DENSE_THRESHOLD, sparseGeometry.points.size)
        assertEquals(CHART_MARKER_DENSE_THRESHOLD, sparseGeometry.markerPoints.size)
        assertNotNull(sparseGeometry.linePath)
        assertNotNull(sparseGeometry.fillPath)

        val denseCount = 150
        val denseCheckpoints = buildCheckpoints(count = denseCount)
        val denseGeometry =
            buildAccountBalanceChartGeometry(
                checkpoints = denseCheckpoints,
                minPaise = 1_000_000L,
                maxPaise = 2_500_000L,
                canvasSize = Size(360f, 148f),
                paddingPx = 12f,
            )
        assertEquals(denseCount, denseGeometry.points.size)
        assertEquals(2, denseGeometry.markerPoints.size)
        assertEquals(denseGeometry.points.first(), denseGeometry.markerPoints.first())
        assertEquals(denseGeometry.points.last(), denseGeometry.markerPoints.last())
        assertNotNull(denseGeometry.linePath)
        assertNotNull(denseGeometry.fillPath)

        // Tap-to-checkpoint selection still resolves intermediate checkpoints across the dense series.
        val middleIdx = resolveChartTapCheckpointIndex(tapX = 180f, canvasWidth = 360f, checkpointCount = denseCount)
        assertTrue("Expected middle checkpoint index around 74..75, got $middleIdx", middleIdx in 74..75)
    }

    private suspend fun seedMultiAccountFixtures(db: PrivateSmsDatabase) {
        val dao = db.passbookDao()
        val smsTxns =
            listOf(
                makeSmsTxn("sms-t1", "acct-target", referenceTimeMillis - TimeUnit.DAYS.toMillis(5), 4_000_000L),
                makeSmsTxn("sms-t3", "acct-target", referenceTimeMillis - TimeUnit.DAYS.toMillis(1), 4_500_000L),
                makeSmsTxn("sms-other", "acct-other", referenceTimeMillis - TimeUnit.DAYS.toMillis(2), 9_000_000L),
                makeSmsTxn("sms-only-old", "acct-sms-only", referenceTimeMillis - TimeUnit.DAYS.toMillis(8), 2_000_000L),
                makeSmsTxn("sms-only-new", "acct-sms-only", referenceTimeMillis - TimeUnit.DAYS.toMillis(3), 2_500_000L),
            )
        dao.upsertSmsMessages(
            smsTxns.map { txn ->
                SmsMessageMetaEntity(
                    smsId = txn.sourceSmsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "Alert ${txn.id}",
                    timestampEpochMillis = txn.occurredAtEpochMillis,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = txn.occurredAtEpochMillis,
                    updatedAt = txn.occurredAtEpochMillis,
                )
            },
        )
        dao.upsertTransactions(smsTxns)
        dao.upsertUserOverrides(
            listOf(
                UserTransactionOverrideEntity(
                    transactionId = "sms-t3",
                    overriddenState = FinancialTransactionState.POSTED_EXPENSE,
                    overriddenMerchantName = "Renamed Coffee",
                    updatedAtEpochMillis = referenceTimeMillis,
                ),
                UserTransactionOverrideEntity(
                    transactionId = "sms-other",
                    overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                    overriddenMerchantName = "Should Not Load",
                    updatedAtEpochMillis = referenceTimeMillis,
                ),
            ),
        )
        seedCsvFixtures(db, referenceTimeMillis)
    }

    private fun makeSmsTxn(
        id: String,
        accountId: String,
        occurredAt: Long,
        reportedBalancePaise: Long,
    ): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = id,
            sourceSmsId = "sms_$id",
            pairedSourceSmsId = null,
            accountId = accountId,
            counterpartyAccountId = null,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = FinancialTransactionState.POSTED_EXPENSE,
            mandateStatus = MandateLifecycleStatus.NONE,
            supersededByTransactionId = null,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = "rrn_$id",
            merchantRaw = "MERCHANT $id",
            merchantNormalized = "merchant-$id",
            merchantDisplayName = "Merchant $id",
            amountPaise = 25_000L,
            currencyCode = "INR",
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = reportedBalancePaise,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = occurredAt,
            updatedAt = occurredAt,
        )

    private fun buildCheckpoints(count: Int): List<AccountBalanceCheckpoint> =
        (0 until count).map { idx ->
            AccountBalanceCheckpoint(
                transactionId = "cp-$idx",
                sourceSmsId = "sms-cp-$idx",
                occurredAtEpochMillis = referenceTimeMillis - TimeUnit.DAYS.toMillis((count - idx).toLong()),
                merchantDisplayName = "Merchant $idx",
                direction = TransactionDirection.DEBIT,
                transactionAmountPaise = 10_000L,
                transactionCurrencyCode = "INR",
                balancePaise = 1_000_000L + idx * 10_000L,
                balanceKind = PostTransactionBalanceKind.REPORTED_BALANCE,
                deltaFromPreviousPaise = if (idx == 0) null else 10_000L,
            )
        }

    private fun sampleBankAccount(accountId: String): FinancialAccountRef =
        FinancialAccountRef(
            accountId = accountId,
            institution = "HDFC Bank",
            displayName = "HDFC Savings",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            reportedBalancePaise = 2_200_000L,
            availableCreditLimitPaise = null,
            lastSmsTimestampMillis = referenceTimeMillis,
            lastSmsId = "sms-last",
        )

    private fun sampleTransaction(
        id: String,
        accountId: String,
        merchant: String,
        occurredAtEpochMillis: Long,
        reportedBalanceAfterPaise: Long,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms-$id",
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            state = FinancialTransactionState.POSTED_EXPENSE,
            merchantRaw = merchant,
            merchantNormalized = merchant.lowercase(),
            merchantDisplayName = merchant,
            amountPaise = 50_000L,
            occurredAtEpochMillis = occurredAtEpochMillis,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = reportedBalanceAfterPaise,
            availableLimitAfterPaise = null,
        )
}

private suspend fun seedCsvFixtures(
    db: PrivateSmsDatabase,
    referenceTimeMillis: Long,
) {
    db.passbookCsvImportDao().commitBatch(
        batch =
            ImportedStatementBatchEntity(
                batchId = "batch-1",
                fileName = "statement.csv",
                sourcePreset = "GENERIC",
                totalRows = 2,
                importedCount = 2,
                duplicateSkippedCount = 0,
                errorCount = 0,
                importedAtEpochMillis = referenceTimeMillis,
            ),
        transactions =
            listOf(
                makeImportedTxn("csv-t2", "acct-target", 1, referenceTimeMillis - TimeUnit.DAYS.toMillis(3)),
                makeImportedTxn("csv-other", "acct-other", 2, referenceTimeMillis - TimeUnit.DAYS.toMillis(1)),
            ),
    )
}

private fun makeImportedTxn(
    id: String,
    accountId: String,
    rowNumber: Int,
    occurredAt: Long,
): ImportedFinancialTransactionEntity =
    ImportedFinancialTransactionEntity(
        id = id,
        batchId = "batch-1",
        rowNumber = rowNumber,
        accountId = accountId,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        rrn = null,
        merchantRaw = "CSV $id",
        merchantNormalized = "csv-$id",
        merchantDisplayName = "CSV $id",
        amountPaise = 15_000L,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        currencyCode = "INR",
        categoryName = null,
        tagsSerialized = null,
        note = null,
        createdAtEpochMillis = occurredAt,
        updatedAtEpochMillis = occurredAt,
    )
