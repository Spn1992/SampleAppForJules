package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1075PassbookExportDedupTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val istZone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    private fun epochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int = 12,
    ): Long =
        LocalDate
            .of(year, month, day)
            .atTime(hour, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    private fun createFixture(
        onSnapshot: (() -> Unit)? = null,
        authManager: FinanceAuthSessionManager = FinanceAuthSessionManager(),
        metadataStore: InMemoryPassbookLocalMetadataStore = InMemoryPassbookLocalMetadataStore(),
    ): ExportTestFixture {
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        val countingDao = ExportCountingPassbookDao(db.passbookDao(), onSnapshot)
        val countingEngine = ExportCountingLedgerEngine()
        seedMonths(db.passbookDao(), monthsBack = 10, txnsPerMonth = 2, anchor = YearMonth.of(2025, 11))
        val vm =
            PassbookViewModel(
                initialReferenceTimeMillis = epochMillis(2025, 11, 20),
                engine = countingEngine,
                repository = OfflinePassbookRepository(countingDao),
                financeAuthSessionManager = authManager,
                localMetadataStore = metadataStore,
                categoryOverrideStore = InMemoryPassbookCategoryOverrideStore(),
                budgetStore = InMemoryPassbookBudgetStore(),
                defaultDispatcher = Dispatchers.Unconfined,
                ioDispatcher = Dispatchers.Unconfined,
            ).also(viewModelTeardown::track)
        ShadowLooper.idleMainLooper()
        return ExportTestFixture(db, countingDao, countingEngine, vm, authManager, metadataStore)
    }

    @Test
    fun openDialogDismissAndExportFullSettledCsv_reusesSnapshotOnceWithoutSummaryRebuild() {
        val fx = createFixture()
        try {
            val summaryBuildsBefore = fx.engine.summaryBuildCalls.get()
            val settledBuildsBefore = fx.engine.settledBuildCalls.get()

            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(20, fx.vm.uiState.value.fullSettledExportCount)
            assertEquals(1, fx.dao.snapshotCalls.get())
            assertEquals(0, fx.engine.summaryBuildCalls.get() - summaryBuildsBefore)
            assertEquals(1, fx.engine.settledBuildCalls.get() - settledBuildsBefore)

            // Mirrors PassbookScreen onConfirm calling dismissExportCsvDialog before SAF launcher.
            fx.vm.dismissExportCsvDialog()
            val out = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { out }
            ShadowLooper.idleMainLooper()

            assertEquals(1, fx.dao.snapshotCalls.get())
            assertEquals(0, fx.engine.summaryBuildCalls.get() - summaryBuildsBefore)
            assertEquals(1, fx.engine.settledBuildCalls.get() - settledBuildsBefore)
            assertEquals(
                21,
                out
                    .toString(Charsets.UTF_8)
                    .trim()
                    .lines()
                    .size,
            )
            assertEquals(
                PassbookCsvExportFeedback.Success(20, PassbookCsvExportScope.FULL_SETTLED, PassbookExportFormat.CSV),
                fx.vm.uiState.value.csvExportFeedback,
            )

            // Cache is cleared after export completion so a second full export reloads fresh.
            val secondOut = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { secondOut }
            ShadowLooper.idleMainLooper()
            assertEquals(2, fx.dao.snapshotCalls.get())
            assertEquals(0, fx.engine.summaryBuildCalls.get() - summaryBuildsBefore)
            assertEquals(2, fx.engine.settledBuildCalls.get() - settledBuildsBefore)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun openDialogDismissAndExportFullSettledPdf_reusesSnapshotOnceWithoutSummaryRebuild() {
        val fx = createFixture()
        try {
            val summaryBuildsBefore = fx.engine.summaryBuildCalls.get()
            val settledBuildsBefore = fx.engine.settledBuildCalls.get()

            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            fx.vm.dismissExportCsvDialog()

            val pdfOut = ByteArrayOutputStream()
            fx.vm.exportPdfToStream(PassbookCsvExportScope.FULL_SETTLED) { pdfOut }
            ShadowLooper.idleMainLooper()

            assertEquals(1, fx.dao.snapshotCalls.get())
            assertEquals(0, fx.engine.summaryBuildCalls.get() - summaryBuildsBefore)
            assertEquals(1, fx.engine.settledBuildCalls.get() - settledBuildsBefore)
            assertTrue(pdfOut.toByteArray().decodeToString().startsWith("%PDF-"))
            assertEquals(
                PassbookCsvExportFeedback.Success(20, PassbookCsvExportScope.FULL_SETTLED, PassbookExportFormat.PDF),
                fx.vm.uiState.value.csvExportFeedback,
            )
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun exportSnapshotCache_invalidatesOnManualCashHiddenAccountAndTtlExpiry() {
        val fx = createFixture()
        try {
            val clock = AtomicLong(1_000_000L)
            fx.vm.exportSnapshotClockNanos = { clock.get() }

            // 1. Manual cash mutation invalidates cached snapshot.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(1, fx.dao.snapshotCalls.get())
            fx.metadataStore.upsertManualCashExpense(
                ManualCashExpense(
                    id = "manual_new_1",
                    merchantName = "FreshCashShop",
                    amountPaise = 25_000L,
                    occurredAtEpochMillis = epochMillis(2025, 3, 10),
                ),
            )
            val outAfterManual = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { outAfterManual }
            ShadowLooper.idleMainLooper()
            assertEquals(2, fx.dao.snapshotCalls.get())
            assertTrue(outAfterManual.toString(Charsets.UTF_8).contains("FreshCashShop"))

            // 2. Hidden account mutation invalidates cached snapshot.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(3, fx.dao.snapshotCalls.get())
            fx.metadataStore.setAccountHidden("bank_hdfc_1234", hidden = true)
            val outAfterHide = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { outAfterHide }
            ShadowLooper.idleMainLooper()
            assertEquals(4, fx.dao.snapshotCalls.get())
            assertEquals(
                2,
                outAfterHide
                    .toString(Charsets.UTF_8)
                    .trim()
                    .lines()
                    .size,
            )

            // 3. TTL expiry invalidates cached snapshot.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(5, fx.dao.snapshotCalls.get())
            clock.addAndGet(PassbookViewModel.FULL_SETTLED_EXPORT_CACHE_TTL_NANOS + 1L)
            val outAfterTtl = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { outAfterTtl }
            ShadowLooper.idleMainLooper()
            assertEquals(6, fx.dao.snapshotCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun exportSnapshotCache_clearsOnFinanceLockAndActiveFilteredExport() {
        val fx = createFixture()
        try {
            // 1. Finance lock clears cached snapshot so unlock reloads fresh.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(1, fx.dao.snapshotCalls.get())

            fx.authManager.setFinanceLockEnabled(true)
            fx.authManager.lockSession()
            ShadowLooper.idleMainLooper()
            assertTrue(fx.vm.uiState.value.isFinanceLocked)

            fx.authManager.unlockWithBiometricSuccess()
            ShadowLooper.idleMainLooper()
            assertFalse(fx.vm.uiState.value.isFinanceLocked)

            val outAfterUnlock = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { outAfterUnlock }
            ShadowLooper.idleMainLooper()
            assertEquals(2, fx.dao.snapshotCalls.get())

            // 2. ACTIVE_FILTERED export clears cached full-settled snapshot.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(3, fx.dao.snapshotCalls.get())

            val filteredOut = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.ACTIVE_FILTERED) { filteredOut }
            ShadowLooper.idleMainLooper()

            val fullOut = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { fullOut }
            ShadowLooper.idleMainLooper()
            assertEquals(4, fx.dao.snapshotCalls.get())
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    @Test
    fun openDialogFailure_keepsFallbackCountAndExportRetriesCleanly() {
        val shouldFail = AtomicInteger(1)
        val fx =
            createFixture(
                onSnapshot = {
                    if (shouldFail.getAndDecrement() > 0) {
                        throw IOException("simulated snapshot read error")
                    }
                },
            )
        try {
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertNull(fx.vm.uiState.value.fullSettledExportCount)
            assertEquals(1, fx.dao.snapshotCalls.get())

            // Subsequent full export retries cleanly and succeeds.
            val out = ByteArrayOutputStream()
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { out }
            ShadowLooper.idleMainLooper()
            assertEquals(2, fx.dao.snapshotCalls.get())
            assertEquals(
                PassbookCsvExportFeedback.Success(20, PassbookCsvExportScope.FULL_SETTLED, PassbookExportFormat.CSV),
                fx.vm.uiState.value.csvExportFeedback,
            )

            // Write stream failure clears state and reports failure.
            fx.vm.openExportCsvDialog()
            ShadowLooper.idleMainLooper()
            assertEquals(3, fx.dao.snapshotCalls.get())
            fx.vm.exportCsvToStream(PassbookCsvExportScope.FULL_SETTLED) { throw IOException("disk full") }
            ShadowLooper.idleMainLooper()
            assertEquals(PassbookCsvExportFeedback.Failed, fx.vm.uiState.value.csvExportFeedback)
            assertFalse(fx.vm.uiState.value.isExportingCsv)
        } finally {
            viewModelTeardown.cancelAndJoinAll()
            fx.db.close()
        }
    }

    private fun seedMonths(
        dao: PassbookDao,
        monthsBack: Int,
        txnsPerMonth: Int,
        anchor: YearMonth,
    ) = runBlocking {
        val smsList = mutableListOf<SmsMessageMetaEntity>()
        val txnList = mutableListOf<FinancialTransactionEntity>()
        val accountTs = epochMillis(anchor.year, anchor.monthValue, 15)
        for (offset in 0 until monthsBack) {
            val ym = anchor.minusMonths(offset.toLong())
            for (idx in 0 until txnsPerMonth) {
                val ts = epochMillis(ym.year, ym.monthValue, 5 + idx)
                val id = "txn_${ym}_$idx"
                smsList +=
                    SmsMessageMetaEntity(
                        smsId = "sms_$id",
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "INR 500 debited at Merchant_${ym}_$idx",
                        timestampEpochMillis = ts,
                        simSlot = 0,
                        category = "Transactions",
                        createdAt = ts,
                        updatedAt = ts,
                    )
                txnList += buildExportSeedTxnEntity(id = id, ym = ym, idx = idx, ts = ts)
            }
        }
        dao.upsertSmsMessages(smsList)
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank 1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 1_000_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = accountTs,
                    lastSmsId = smsList.first().smsId,
                    createdAt = accountTs,
                    updatedAt = accountTs,
                ),
            ),
        )
        dao.upsertTransactions(txnList)
    }
}

private fun buildExportSeedTxnEntity(
    id: String,
    ym: YearMonth,
    idx: Int,
    ts: Long,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = "sms_$id",
        pairedSourceSmsId = null,
        accountId = "bank_hdfc_1234",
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
        merchantRaw = "MERCHANT_${ym}_$idx",
        merchantNormalized = "merchant_${ym}_$idx",
        merchantDisplayName = "Merchant_${ym}_$idx",
        amountPaise = 50_000L,
        currencyCode = "INR",
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = ts,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = ts,
        updatedAt = ts,
    )

private data class ExportTestFixture(
    val db: PrivateSmsDatabase,
    val dao: ExportCountingPassbookDao,
    val engine: ExportCountingLedgerEngine,
    val vm: PassbookViewModel,
    val authManager: FinanceAuthSessionManager,
    val metadataStore: InMemoryPassbookLocalMetadataStore,
)

private class ExportCountingPassbookDao(
    private val delegate: PassbookDao,
    private val onGetTransactionsSnapshot: (() -> Unit)? = null,
) : PassbookDao by delegate {
    val snapshotCalls = AtomicInteger(0)

    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
        snapshotCalls.incrementAndGet()
        onGetTransactionsSnapshot?.invoke()
        return delegate.getTransactionsSnapshot()
    }
}

private class ExportCountingLedgerEngine : PassbookLedgerEngine() {
    val summaryBuildCalls = AtomicInteger(0)
    val settledBuildCalls = AtomicInteger(0)

    override fun buildSummaryFromPersistedRows(
        transactions: List<FinancialTransaction>,
        accounts: List<FinancialAccountRef>,
        reminders: List<SmartReminderItem>,
        userOverrides: Map<String, UserTransactionOverride>,
        referenceTimeEpochMillis: Long?,
        monthLabelOverride: String?,
    ): MonthlyPassbookSummary {
        summaryBuildCalls.incrementAndGet()
        return super.buildSummaryFromPersistedRows(
            transactions = transactions,
            accounts = accounts,
            reminders = reminders,
            userOverrides = userOverrides,
            referenceTimeEpochMillis = referenceTimeEpochMillis,
            monthLabelOverride = monthLabelOverride,
        )
    }

    override fun buildSettledActivityFromPersistedRows(
        transactions: List<FinancialTransaction>,
        userOverrides: Map<String, UserTransactionOverride>,
    ): List<FinancialTransaction> {
        settledBuildCalls.incrementAndGet()
        return super.buildSettledActivityFromPersistedRows(
            transactions = transactions,
            userOverrides = userOverrides,
        )
    }
}
