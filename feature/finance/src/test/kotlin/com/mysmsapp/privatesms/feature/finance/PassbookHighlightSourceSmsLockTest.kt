package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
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
    private val viewModelTeardown = PassbookViewModelTeardownTracker()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(database.passbookDao())
    }

    @After
    fun tearDown() {
        viewModelTeardown.cancelAndJoinAll()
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
                ).also(viewModelTeardown::track)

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
                ).also(viewModelTeardown::track)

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

    @Test
    fun `highlightSourceSms queries only single message by id without scanning all sms_message_meta`() =
        runBlocking {
            val refTime = seedFinanceSms()
            seedUnrelatedSmsRows(refTime)

            val delegate = database.passbookDao()
            var getAllMessagesSnapshotCalls = 0
            val requestedSmsIds = mutableListOf<String>()
            val spyDao =
                object : PassbookDao by delegate {
                    override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> {
                        getAllMessagesSnapshotCalls += 1
                        return delegate.getAllMessagesSnapshot()
                    }

                    override suspend fun getSmsById(smsId: String): SmsMessageMetaEntity? {
                        requestedSmsIds += smsId
                        return delegate.getSmsById(smsId)
                    }
                }
            val viewModel =
                PassbookViewModel(
                    initialReferenceTimeMillis = refTime,
                    repository = OfflinePassbookRepository(spyDao),
                    financeAuthSessionManager = FinanceAuthSessionManager(pbkdf2Iterations = 10_000),
                    defaultDispatcher = bgDispatcher,
                    ioDispatcher = bgDispatcher,
                ).also(viewModelTeardown::track)

            withTimeout(5_000L) { viewModel.uiState.first { it.summary.allTransactions.isNotEmpty() } }
            getAllMessagesSnapshotCalls = 0
            requestedSmsIds.clear()

            viewModel.highlightSourceSms("sms-fin-1")
            val loadedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { it.highlightedSmsId == "sms-fin-1" && it.messages.isNotEmpty() }
                }

            assertEquals("highlightSourceSms must NOT scan all rows in sms_message_meta", 0, getAllMessagesSnapshotCalls)
            assertTrue("Expected getSmsById('sms-fin-1') to be invoked", requestedSmsIds.contains("sms-fin-1"))
            assertEquals(1, loadedState.messages.size)
            assertEquals("sms-fin-1", loadedState.messages.single().smsId)
            assertEquals("AD-HDFCBK-T", loadedState.messages.single().senderAddress)
        }

    private suspend fun seedUnrelatedSmsRows(refTime: Long) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = "sms-other-1",
                    senderAddress = "AD-ICICIB-T",
                    previewBody = "INR 500 debited",
                    timestampEpochMillis = refTime - 10_000L,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = refTime - 10_000L,
                    updatedAt = refTime - 10_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-other-2",
                    senderAddress = "VM-SBIBNK-T",
                    previewBody = "INR 750 debited",
                    timestampEpochMillis = refTime - 20_000L,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = refTime - 20_000L,
                    updatedAt = refTime - 20_000L,
                ),
                SmsMessageMetaEntity(
                    smsId = "sms-other-3",
                    senderAddress = "JD-AXISBK-T",
                    previewBody = "INR 999 debited",
                    timestampEpochMillis = refTime - 30_000L,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = refTime - 30_000L,
                    updatedAt = refTime - 30_000L,
                ),
            ),
        )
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
