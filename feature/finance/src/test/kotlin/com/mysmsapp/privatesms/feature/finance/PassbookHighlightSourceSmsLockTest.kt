package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import com.mysmsapp.privatesms.intelligence.extractors.SamplePassbookCorpus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PassbookHighlightSourceSmsLockTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository
    private val bgExecutor = Executors.newSingleThreadExecutor { Thread(it, "passbook-lock-test-bg") }
    private val bgDispatcher = bgExecutor.asCoroutineDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        database.close()
        bgDispatcher.close()
        bgExecutor.shutdownNow()
    }

    @Test
    fun `highlightSourceSms blocks loading while Finance Passbook Lock is locked and works after unlock`() =
        runBlocking {
            val refTime = seedFinanceSms()
            val authSession =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                    lockSession()
                }
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = repository,
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )

            assertTrue(viewModel.uiState.value.isFinanceLocked)
            viewModel.highlightSourceSms("sms-fin-1")
            assertNull(viewModel.uiState.value.highlightedSmsId)
            assertTrue(
                viewModel.uiState.value.messages
                    .isEmpty(),
            )

            authSession.unlockWithBiometricSuccess()
            withTimeout(5_000L) { viewModel.uiState.first { !it.isFinanceLocked } }

            viewModel.highlightSourceSms("sms-fin-1")
            val loadedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.highlightedSmsId == "sms-fin-1" && it.messages.isNotEmpty() }
                }
            assertFalse(loadedState.isFinanceLocked)
            assertEquals("sms-fin-1", loadedState.messages.single().smsId)
        }

    @Test
    fun `lockSession clears highlightedSmsId, messages, and loadedSelectedSourceSms`() =
        runBlocking {
            val refTime = seedFinanceSms()
            val authSession =
                FinanceAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureFinancePin("2468".toCharArray())
                    setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
                }
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = repository,
                    financeAuthSessionManager = authSession,
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                )

            val readyState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isFinanceLocked && it.summary.allTransactions.isNotEmpty() }
                }
            val txnId =
                readyState.summary.allTransactions
                    .first()
                    .id
            viewModel.selectTransaction(txnId)
            withTimeout(5_000L) { viewModel.uiState.first { it.loadedSelectedSourceSms != null } }
            assertNotNull(viewModel.uiState.value.loadedSelectedSourceSms)

            viewModel.highlightSourceSms("sms-fin-1")
            withTimeout(5_000L) {
                viewModel.uiState.first { it.highlightedSmsId == "sms-fin-1" && it.messages.isNotEmpty() }
            }

            authSession.lockSession()
            val lockedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.isFinanceLocked }
                }
            assertNull(lockedState.highlightedSmsId)
            assertNull(lockedState.selectedTransactionId)
            assertNull(lockedState.loadedSelectedSourceSms)
            assertTrue(lockedState.messages.isEmpty())
        }

    private suspend fun seedFinanceSms(): Long {
        val refTime = SamplePassbookCorpus.istEpochMillis(2026, 12, 15, 18, 0)
        val sms =
            PassbookSmsRecord(
                smsId = "sms-fin-1",
                senderAddress = "AD-HDFCBK-T",
                body =
                    "INR 1,350.00 debited from HDFC Bank A/c XX1234 to Swiggy via UPI. " +
                        "UPI Ref 634011223344. Avl Bal: INR 46,650.00.",
                timestampEpochMillis = SamplePassbookCorpus.istEpochMillis(2026, 12, 5, 13, 0),
            )
        val summary =
            PassbookLedgerEngine().processCorpus(
                messages = listOf(sms),
                referenceTimeEpochMillis = refTime,
            )
        repository.persistComputedLedger(
            messages = listOf(sms),
            summary = summary,
            nowMillis = refTime,
            clearExistingDerived = true,
        )
        return refTime
    }
}
