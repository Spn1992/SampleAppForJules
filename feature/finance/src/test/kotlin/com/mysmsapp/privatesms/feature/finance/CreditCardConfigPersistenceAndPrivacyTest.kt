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
}
