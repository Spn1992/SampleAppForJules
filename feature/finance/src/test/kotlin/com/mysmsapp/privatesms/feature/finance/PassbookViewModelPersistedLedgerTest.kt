package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PassbookViewModelPersistedLedgerTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val mainExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "passbook-test-main")
        }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val bgExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "passbook-bg-worker")
        }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
        mainDispatcher.close()
        mainExecutor.shutdownNow()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    @Test
    fun `persisted derived tables produce identical MonthlyPassbookSummary off Dispatchers Main without processCorpus`() =
        runBlocking {
            val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
            val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
            val baselineEngine = PassbookLedgerEngine()
            val expectedSummary =
                baselineEngine.processCorpus(
                    messages = corpus,
                    userOverrides = emptyMap(),
                    referenceTimeEpochMillis = refTime,
                    monthLabelOverride = "Nov 2026",
                )

            repository.persistComputedLedger(
                messages = corpus,
                summary = expectedSummary,
                nowMillis = refTime,
                clearExistingDerived = true,
            )

            val recordedThreads = CopyOnWriteArrayList<String>()
            val spyEngine = SpyPassbookLedgerEngine(recordedThreads)
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    engine = spyEngine,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )
            viewModel.setReferenceTime(refTime, monthLabelOverride = "Nov 2026")

            val loadedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.summary.allTransactions.size == expectedSummary.allTransactions.size &&
                            state.summary.monthLabel == "Nov 2026"
                    }
                }

            assertEquals(expectedSummary, loadedState.summary)
            assertEquals(
                "PassbookViewModel must perform zero processCorpus calls when reading persisted tables",
                0,
                spyEngine.processCorpusCalls.get(),
            )
            assertTrue(
                "All summary work must run off Dispatchers.Main (observed=$recordedThreads)",
                recordedThreads.isNotEmpty() && recordedThreads.all { it.startsWith("passbook-bg-worker") },
            )
            assertTrue(
                "PassbookViewModel must not preload all sms_message_meta rows before AllMessagesScreen opens",
                loadedState.messages.isEmpty(),
            )

            // Verify selectTransaction loads source SMS on demand and applyTransactionOverride updates summary + DB
            val targetTxn = loadedState.summary.allTransactions.first { it.sourceSmsId == "SMS-11" }
            verifyOnDemandSourceSmsAndOverride(viewModel, targetTxn.id, spyEngine)
        }

    private suspend fun verifyOnDemandSourceSmsAndOverride(
        viewModel: PassbookViewModel,
        targetTxnId: String,
        spyEngine: SpyPassbookLedgerEngine,
    ) {
        viewModel.selectTransaction(targetTxnId)
        val selectedState =
            withTimeout(5_000L) {
                viewModel.uiState.first { it.selectedSourceSms?.smsId == "SMS-11" }
            }
        assertNotNull(selectedState.selectedSourceSms)
        assertEquals("SMS-11", selectedState.selectedSourceSms?.smsId)

        viewModel.applyTransactionOverride(
            transactionId = targetTxnId,
            newState = FinancialTransactionState.POSTED_EXPENSE,
            newMerchantName = "Paytm Groceries",
        )
        val overriddenState =
            withTimeout(5_000L) {
                viewModel.uiState.first { it.summary.netSpendPaise == 1_349_900L }
            }
        assertEquals("Paytm Groceries", overriddenState.userOverrides[targetTxnId]?.overriddenMerchantName)
        assertEquals(0, spyEngine.processCorpusCalls.get())
    }

    @Test
    fun `persisted multi-month ledger sums only displayed month Net Spend and updates when reference month changes`() =
        runBlocking {
            val decRefTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 18, 0)
            val novRefTime = SamplePassbookCorpus.istEpochMillis(2026, 11, 30, 18, 0)
            val multiMonthMessages =
                listOf(
                    PassbookSmsRecord(
                        smsId = "VM-NOV-1",
                        senderAddress = "AD-HDFCBK-T",
                        body =
                            "INR 2,200.00 debited from HDFC Bank A/c XX1234 to DMart via UPI. " +
                                "UPI Ref 631011223344. Avl Bal: INR 48,000.00.",
                        timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 11, 10, 11, 0),
                    ),
                    PassbookSmsRecord(
                        smsId = "VM-DEC-1",
                        senderAddress = "AD-HDFCBK-T",
                        body =
                            "INR 1,350.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. " +
                                "UPI Ref 634011223344. Avl Bal: INR 46,650.00.",
                        timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 13, 0),
                    ),
                )
            val baselineEngine = PassbookLedgerEngine()
            val persistedSummary =
                baselineEngine.processCorpus(
                    messages = multiMonthMessages,
                    referenceTimeEpochMillis = decRefTime,
                )
            repository.persistComputedLedger(
                messages = multiMonthMessages,
                summary = persistedSummary,
                nowMillis = decRefTime,
                clearExistingDerived = true,
            )

            val viewModel =
                PassbookViewModel(
                    engine = baselineEngine,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )

            val decState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.summary.allTransactions.size == 2 && it.summary.monthLabel == "Dec 2026" }
                }
            assertEquals(135_000L, decState.summary.netSpendPaise)
            assertEquals(1, decState.summary.settledExpenseCount)

            viewModel.setReferenceTime(novRefTime)
            val novState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.summary.monthLabel == "Nov 2026" }
                }
            assertEquals(220_000L, novState.summary.netSpendPaise)
            assertEquals(1, novState.summary.settledExpenseCount)
        }

    private class SpyPassbookLedgerEngine(
        private val recordedThreads: CopyOnWriteArrayList<String>,
    ) : PassbookLedgerEngine() {
        val processCorpusCalls = AtomicInteger(0)

        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
        ): MonthlyPassbookSummary {
            processCorpusCalls.incrementAndGet()
            recordedThreads.add(Thread.currentThread().name)
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
            )
        }

        override fun buildSummaryFromPersistedRows(
            transactions: List<FinancialTransaction>,
            accounts: List<FinancialAccountRef>,
            reminders: List<SmartReminderItem>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
        ): MonthlyPassbookSummary {
            recordedThreads.add(Thread.currentThread().name)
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
