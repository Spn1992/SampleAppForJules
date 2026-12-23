package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.AccountKind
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
                )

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
                )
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
                )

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
}
