package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.CreditCardUtilizationCalculator
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CreditCardConfigPersistenceAndPrivacyTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val mainExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "cc-config-test-main")
        }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()
    private val bgExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "cc-config-test-bg")
        }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
        Dispatchers.resetMain()
        database.close()
        mainDispatcher.close()
        mainExecutor.shutdownNow()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    private suspend fun seedPersistedCardAccount(refTime: Long): String {
        val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
        val summary =
            PassbookLedgerEngine().processCorpus(
                messages = corpus,
                userOverrides = emptyMap(),
                referenceTimeEpochMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
        repository.persistComputedLedger(
            messages = corpus,
            summary = summary,
            nowMillis = refTime,
            clearExistingDerived = true,
        )
        return summary.accounts.first { it.accountKind.isCreditCard }.accountId
    }

    @Test
    fun `setAccountCreditCardConfig persists and clears via OfflinePassbookRepository and refreshes uiState`() =
        runBlocking {
            val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
            val cardAccountId = seedPersistedCardAccount(refTime)
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)

            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.summary.accounts.any { it.accountId == cardAccountId }
                }
            }

            viewModel.setAccountCreditCardConfig(
                accountId = cardAccountId,
                totalCreditLimitPaise = 25_000_000L,
                billingCycleDay = 18,
            )

            val updatedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val updated = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                        updated?.totalCreditLimitPaise == 25_000_000L && updated.billingCycleDay == 18
                    }
                }
            val persistedAfterSave =
                repository.observeAccounts().first().firstOrNull { it.accountId == cardAccountId }
            assertNotNull(persistedAfterSave)
            assertEquals(25_000_000L, persistedAfterSave?.totalCreditLimitPaise)
            assertEquals(18, persistedAfterSave?.billingCycleDay)
            assertEquals(
                25_000_000L,
                updatedState.summary.accounts
                    .first { it.accountId == cardAccountId }
                    .totalCreditLimitPaise,
            )

            viewModel.setAccountCreditCardConfig(
                accountId = cardAccountId,
                totalCreditLimitPaise = null,
                billingCycleDay = null,
            )

            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    val cleared = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                    cleared != null && cleared.totalCreditLimitPaise == null && cleared.billingCycleDay == null
                }
            }
            val persistedAfterClear =
                repository.observeAccounts().first().firstOrNull { it.accountId == cardAccountId }
            assertNull(persistedAfterClear?.totalCreditLimitPaise)
            assertNull(persistedAfterClear?.billingCycleDay)
        }

    @Test
    fun `setAccountCreditCardConfig updates and clears in-memory account state when repository is null`() =
        runBlocking {
            val corpus = SamplePassbookCorpus.fifteenSmsBenchmarkCorpus()
            val refTime = SamplePassbookCorpus.NOV_30_MONTH_END_MILLIS
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = null,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)
            viewModel.ingestMessages(
                messages = corpus,
                referenceTimeMillis = refTime,
                monthLabelOverride = "Nov 2026",
            )
            val cardAccount =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.summary.accounts.any { it.accountKind.isCreditCard }
                    }
                }.summary.accounts.first { it.accountKind.isCreditCard }

            viewModel.setAccountCreditCardConfig(
                accountId = cardAccount.accountId,
                totalCreditLimitPaise = 18_500_000L,
                billingCycleDay = 12,
            )

            val saved =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccount.accountId }
                        acc?.totalCreditLimitPaise == 18_500_000L && acc.billingCycleDay == 12
                    }
                }.summary.accounts.first { it.accountId == cardAccount.accountId }
            assertEquals(AccountKind.RUPAY_CREDIT_CARD, saved.accountKind)
            assertEquals(18_500_000L, saved.totalCreditLimitPaise)
            assertEquals(12, saved.billingCycleDay)

            viewModel.setAccountCreditCardConfig(
                accountId = cardAccount.accountId,
                totalCreditLimitPaise = null,
                billingCycleDay = null,
            )

            val cleared =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccount.accountId }
                        acc != null && acc.totalCreditLimitPaise == null && acc.billingCycleDay == null
                    }
                }.summary.accounts.first { it.accountId == cardAccount.accountId }
            assertNull(cleared.totalCreditLimitPaise)
            assertNull(cleared.billingCycleDay)
        }

    @Test
    @Suppress("LongMethod")
    fun `ingestMessages preserves persisted credit card config and custom cycle spend across full rebuild`() =
        runBlocking {
            val march18 = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 12, 0)
            val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 16, 0)
            val refTime = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 18, 0)
            val cardMessages =
                listOf(
                    com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                        smsId = "VM-CC-1",
                        senderAddress = "AX-HDFCBK-T",
                        body =
                            "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. " +
                                "Avl Limit: INR 1,45,000.00.",
                        timestampEpochMillis = march18,
                    ),
                    com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                        smsId = "VM-CC-2",
                        senderAddress = "AX-HDFCBK-T",
                        body =
                            "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. " +
                                "Avl Limit: INR 1,42,000.00.",
                        timestampEpochMillis = april05,
                    ),
                )

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)

            viewModel.ingestMessages(
                messages = cardMessages,
                referenceTimeMillis = refTime,
                monthLabelOverride = "Apr 2026",
            )
            val initialCard =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.summary.accounts.any { it.last4 == "4821" }
                    }
                }.summary.accounts.single { it.last4 == "4821" }

            // Save custom credit card config
            viewModel.setAccountCreditCardConfig(
                accountId = initialCard.accountId,
                totalCreditLimitPaise = 24_000_000L,
                billingCycleDay = 15,
            )
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    val acc = state.summary.accounts.firstOrNull { it.accountId == initialCard.accountId }
                    acc?.totalCreditLimitPaise == 24_000_000L && acc.billingCycleDay == 15
                }
            }

            // Re-ingest via ingestMessages (which runs processCorpus + persistComputedLedger(clearExistingDerived = true))
            viewModel.ingestMessages(
                messages = cardMessages,
                referenceTimeMillis = refTime,
                monthLabelOverride = "Apr 2026",
            )

            val persistedAfterReingest =
                repository.getAccountsSnapshot().single { it.accountId == initialCard.accountId }
            assertEquals(24_000_000L, persistedAfterReingest.totalCreditLimitPaise)
            assertEquals(15, persistedAfterReingest.billingCycleDay)
            assertEquals(800_000L, persistedAfterReingest.cycleTotalSpendPaise)

            val uiCardAfterReingest =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == initialCard.accountId }
                        acc?.cycleTotalSpendPaise == 800_000L &&
                            acc.totalCreditLimitPaise == 24_000_000L &&
                            acc.billingCycleDay == 15
                    }
                }.summary.accounts.single { it.accountId == initialCard.accountId }
            assertEquals(24_000_000L, uiCardAfterReingest.totalCreditLimitPaise)
            assertEquals(15, uiCardAfterReingest.billingCycleDay)
            assertEquals(800_000L, uiCardAfterReingest.cycleTotalSpendPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun `overriding transaction in historical month keeps live active cycle spend and does not corrupt persisted spend`() =
        runBlocking {
            val jan10 = SamplePassbookCorpus.istEpochMillis(2026, 1, 10, 10, 0)
            val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 16, 0)
            val april06 = SamplePassbookCorpus.istEpochMillis(2026, 4, 6, 12, 0)
            val messages =
                listOf(
                    PassbookSmsRecord(
                        smsId = "VM-HIST-JAN",
                        senderAddress = "AX-HDFCBK-T",
                        body = "INR 6,000.00 spent on HDFC Visa Credit Card XX4821 at Croma. Avl Limit: INR 1,44,000.00.",
                        timestampEpochMillis = jan10,
                    ),
                    PassbookSmsRecord(
                        smsId = "VM-HIST-APR",
                        senderAddress = "AX-HDFCBK-T",
                        body = "INR 3,500.00 spent on HDFC Visa Credit Card XX4821 at Amazon. Avl Limit: INR 1,46,500.00.",
                        timestampEpochMillis = april05,
                    ),
                )
            val seededSummary =
                PassbookLedgerEngine().processCorpus(
                    messages = messages,
                    referenceTimeEpochMillis = april06,
                    alreadyGated = true,
                )
            repository.persistComputedLedger(
                messages = messages,
                summary = seededSummary,
                nowMillis = april06,
                clearExistingDerived = true,
            )
            val janTxnId = seededSummary.allTransactions.single { it.sourceSmsId == "VM-HIST-JAN" }.id
            val cardAccountId = seededSummary.accounts.single { it.last4 == "4821" }.accountId

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = april06,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)

            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.summary.accounts
                        .firstOrNull { it.accountId == cardAccountId }
                        ?.cycleTotalSpendPaise == 350_000L
                }
            }

            // Switch to historical month Jan 2026 so the UI window excludes April transactions
            viewModel.previousMonth()
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    state.summary.monthLabel == "Jan 2026" &&
                        state.summary.allTransactions.any { it.id == janTxnId }
                }
            }

            // Override the January transaction while viewing Jan 2026
            viewModel.applyTransactionOverride(
                transactionId = janTxnId,
                newState = FinancialTransactionState.INTERNAL_TRANSFER,
                newMerchantName = "Croma Reclassified",
            )

            val stateAfterOverride =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.userOverrides[janTxnId]?.overriddenState == FinancialTransactionState.INTERNAL_TRANSFER &&
                            state.summary.accounts
                                .firstOrNull { it.accountId == cardAccountId }
                                ?.cycleTotalSpendPaise == 350_000L
                    }
                }
            assertEquals(
                350_000L,
                stateAfterOverride.summary.accounts
                    .single { it.accountId == cardAccountId }
                    .cycleTotalSpendPaise,
            )
            // Verify Room persisted account cycle spend was NOT overwritten with 0 from Jan window
            val persistedAccount = repository.getAccountsSnapshot().single { it.accountId == cardAccountId }
            assertEquals(350_000L, persistedAccount.cycleTotalSpendPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun `setAccountCreditCardConfig billingCycleDay edit and cycle rollover immediately recalculate spend and utilization`() =
        runBlocking {
            val march18 = SamplePassbookCorpus.istEpochMillis(2026, 3, 18, 12, 0)
            val april05 = SamplePassbookCorpus.istEpochMillis(2026, 4, 5, 16, 0)
            val april16 = SamplePassbookCorpus.istEpochMillis(2026, 4, 16, 12, 0)
            val messages =
                listOf(
                    PassbookSmsRecord(
                        smsId = "VM-CYC-1",
                        senderAddress = "AX-HDFCBK-T",
                        body = "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon.",
                        timestampEpochMillis = march18,
                    ),
                    PassbookSmsRecord(
                        smsId = "VM-CYC-2",
                        senderAddress = "AX-HDFCBK-T",
                        body = "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart.",
                        timestampEpochMillis = april05,
                    ),
                )
            val seededSummary =
                PassbookLedgerEngine().processCorpus(
                    messages = messages,
                    referenceTimeEpochMillis = april05,
                    alreadyGated = true,
                )
            repository.persistComputedLedger(
                messages = messages,
                summary = seededSummary,
                nowMillis = april05,
                clearExistingDerived = true,
            )
            val cardAccountId = seededSummary.accounts.single { it.last4 == "4821" }.accountId

            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = april05,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)

            // Default calendar month (Apr 2026): only April 5 (3,000 INR) counts
            val initialCard =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        state.summary.accounts
                            .firstOrNull { it.accountId == cardAccountId }
                            ?.cycleTotalSpendPaise == 300_000L
                    }
                }.summary.accounts.single { it.accountId == cardAccountId }
            assertEquals(300_000L, initialCard.cycleTotalSpendPaise)

            // Edit billingCycleDay to 15 and totalCreditLimit to 1,00,000 INR -> active cycle is 15 Mar – 14 Apr (8,000 INR = 8%)
            viewModel.setAccountCreditCardConfig(
                accountId = cardAccountId,
                totalCreditLimitPaise = 10_000_000L,
                billingCycleDay = 15,
            )
            val afterCycle15 =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                        acc?.billingCycleDay == 15 && acc.cycleTotalSpendPaise == 800_000L
                    }
                }.summary.accounts.single { it.accountId == cardAccountId }
            val utilCycle15 =
                CreditCardUtilizationCalculator.compute(
                    totalCreditLimitPaise = afterCycle15.totalCreditLimitPaise,
                    availableCreditLimitPaise = afterCycle15.availableCreditLimitPaise,
                    cycleTotalSpendPaise = afterCycle15.cycleTotalSpendPaise,
                )
            assertNotNull(utilCycle15)
            assertEquals(8, utilCycle15!!.utilizationPercent)

            // Edit billingCycleDay back to 1 (calendar month) -> spend must decrease cleanly to 3,000 INR (3%)
            viewModel.setAccountCreditCardConfig(
                accountId = cardAccountId,
                totalCreditLimitPaise = 10_000_000L,
                billingCycleDay = 1,
            )
            val afterCycle1 =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                        acc?.billingCycleDay == 1 && acc.cycleTotalSpendPaise == 300_000L
                    }
                }.summary.accounts.single { it.accountId == cardAccountId }
            val utilCycle1 =
                CreditCardUtilizationCalculator.compute(
                    totalCreditLimitPaise = afterCycle1.totalCreditLimitPaise,
                    availableCreditLimitPaise = afterCycle1.availableCreditLimitPaise,
                    cycleTotalSpendPaise = afterCycle1.cycleTotalSpendPaise,
                )
            assertNotNull(utilCycle1)
            assertEquals(3, utilCycle1!!.utilizationPercent)

            // Now set cycle day 15 and advance reference date to April 16 (new cycle 15 Apr – 14 May with 0 spend)
            viewModel.setAccountCreditCardConfig(
                accountId = cardAccountId,
                totalCreditLimitPaise = 10_000_000L,
                billingCycleDay = 15,
            )
            withTimeout(5_000L) {
                viewModel.uiState.first { state ->
                    val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                    acc?.billingCycleDay == 15 && acc.cycleTotalSpendPaise == 800_000L
                }
            }
            val rolledOverViewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = april16,
                    repository = repository,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                    ledgerDebounceMillis = 0L,
                ).also(viewModelTeardown::track)
            rolledOverViewModel.setReferenceTime(april16)
            val rolledOverCard =
                withTimeout(5_000L) {
                    rolledOverViewModel.uiState.first { state ->
                        val acc = state.summary.accounts.firstOrNull { it.accountId == cardAccountId }
                        acc != null && acc.billingCycleDay == 15 && acc.cycleTotalSpendPaise == 0L
                    }
                }.summary.accounts.single { it.accountId == cardAccountId }
            assertEquals(0L, rolledOverCard.cycleTotalSpendPaise)
        }
}
