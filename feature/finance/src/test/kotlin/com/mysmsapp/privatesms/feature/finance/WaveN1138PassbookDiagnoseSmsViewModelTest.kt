package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionRejectionReason
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.security.GeneralSecurityException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class WaveN1138PassbookDiagnoseSmsViewModelTest {
    private val mainDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `diagnoseSms runs off caller thread on defaultDispatcher and preserves exact extraction`() =
        runBlocking {
            val recordingDispatcher = RecordingBackgroundDispatcher(Dispatchers.Default)
            val engine = PassbookLedgerEngine()
            val viewModel =
                PassbookViewModel(
                    engine = engine,
                    defaultDispatcher = recordingDispatcher,
                    ioDispatcher = mainDispatcher,
                )
            val callerThread = Thread.currentThread().name
            val sender = "VM-HDFCBK-S"
            val body = "A/c xx9012 debited Rs 850.00 at Local Mart"

            val actual = viewModel.diagnoseSms(sender = sender, body = body)
            val expected =
                engine.diagnoseSms(
                    sms =
                        PassbookSmsRecord(
                            smsId = "tester_preview",
                            senderAddress = sender,
                            body = body,
                            timestampEpochMillis = 1_700_000_000_000L,
                        ),
                )

            assertTrue(recordingDispatcher.dispatchCount.get() >= 1)
            assertTrue(recordingDispatcher.workerThreads.isNotEmpty())
            assertNotEquals(callerThread, recordingDispatcher.workerThreads.last())
            assertTrue(actual.isCaptured)
            assertEquals(expected.matchSource, actual.matchSource)
            assertEquals(expected.transaction?.amountPaise, actual.transaction?.amountPaise)
            assertEquals("tester_preview", actual.transaction?.sourceSmsId)
        }

    @Test
    fun `diagnoseSms preserves locked tester fallback on defaultDispatcher when finance is locked`() =
        runBlocking {
            val recordingDispatcher = RecordingBackgroundDispatcher(Dispatchers.Default)
            val failingPinStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = throw GeneralSecurityException("locked")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val lockedAuth =
                FinanceAuthSessionManager(
                    pinStore = failingPinStore,
                    pbkdf2Iterations = 10_000,
                )
            val viewModel =
                PassbookViewModel(
                    financeAuthSessionManager = lockedAuth,
                    defaultDispatcher = recordingDispatcher,
                    ioDispatcher = mainDispatcher,
                )

            val result =
                viewModel.diagnoseSms(
                    sender = "VM-HDFCBK-S",
                    body = "A/c xx9012 debited Rs 850.00 at Local Mart",
                )

            assertTrue(recordingDispatcher.dispatchCount.get() >= 1)
            assertFalse(result.isCaptured)
            assertNull(result.transaction)
            assertEquals(ExtractionMatchSource.NONE, result.matchSource)
            assertEquals(SmsExtractionRejectionReason.EMPTY_BODY, result.rejectionReason)
        }

    private class RecordingBackgroundDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatchCount = AtomicInteger(0)
        val workerThreads = CopyOnWriteArrayList<String>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatchCount.incrementAndGet()
            delegate.dispatch(
                context,
                Runnable {
                    workerThreads.add(Thread.currentThread().name)
                    block.run()
                },
            )
        }
    }
}
