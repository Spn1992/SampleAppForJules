package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SqlCipherTelephonySmsBatchIngestorTest {
    private lateinit var passbookDb: PrivateSmsDatabase
    private lateinit var countingDao: CountingPassbookDao
    private lateinit var spyLedgerEngine: RecordingPassbookLedgerEngine
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        passbookDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = CountingPassbookDao(passbookDb.passbookDao())
        spyLedgerEngine = RecordingPassbookLedgerEngine()
        offlinePassbookRepository = OfflinePassbookRepository(countingDao)
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository =
                    ScopedInboxRepository(
                        database = passbookDb,
                        passbookRepository = offlinePassbookRepository,
                    ),
                offlinePassbookRepository = offlinePassbookRepository,
                ledgerEngine = spyLedgerEngine,
            )
    }

    @After
    fun tearDown() {
        passbookDb.close()
    }

    @Test
    fun `ingestBatch upserts sms_message_meta once per batch with simSlot and finalizePassbookSnapshot gates financial-eligible rows`() =
        runTest {
            val nowMs = 1_763_100_000_000L

            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:fin-1",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        timestampEpochMs = nowMs - 10_000L,
                        formattedTime = "Now",
                        simSlot = 1,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:personal-1",
                        threadId = 21L,
                        senderAddress = "+919876543210",
                        body = "See you at dinner tonight!",
                        timestampEpochMs = nowMs - 20_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:phish-1",
                        threadId = 22L,
                        senderAddress = "JD-FAKEBK-P",
                        body = "URGENT: Your bank KYC expired! Verify at bit.ly/kyc-now or INR 5000 debited.",
                        timestampEpochMs = nowMs - 30_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )

            // Single sms_message_meta upsert for the entire batch (no duplicate upsertSmsMessages call)
            assertEquals(1, countingDao.smsMetaBatchWriteCount.get())
            assertEquals(1, offlinePassbookRepository.getSmsById("sms:fin-1")?.simSlot)
            assertEquals(0, offlinePassbookRepository.getSmsById("sms:personal-1")?.simSlot)

            ingestor.finalizePassbookSnapshot()

            // finalizePassbookSnapshot writes zero sms_message_meta rows and invokes processCorpus
            // with alreadyGated = true on only the financial-eligible row.
            assertEquals(1, countingDao.smsMetaBatchWriteCount.get())
            assertEquals(1, spyLedgerEngine.calls.size)
            val call = spyLedgerEngine.calls.single()
            assertTrue("finalizePassbookSnapshot must call processCorpus with alreadyGated = true", call.alreadyGated)
            assertEquals(listOf("sms:fin-1"), call.messageIds)
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
        }

    @Test
    fun `non-financial SMS skips Passbook recomputation while financial SMS and financial deletions recompute derived tables`() =
        runTest {
            val nowMs = 1_763_100_000_000L

            // 1. Ingest personal non-financial SMS -> finalizePassbookSnapshot should skip recompute
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:1",
                        threadId = 10L,
                        senderAddress = "+919876543210",
                        body = "Hey, are we still on for lunch?",
                        timestampEpochMs = nowMs - 20_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, offlinePassbookRepository.getAllMessagesSnapshot().size)
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())

            // 2. Ingest financial SMS -> marks Passbook dirty and populates transactions + accounts
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:2",
                        threadId = 20L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 1,450.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011223344. Avl Bal: INR 42,810.50.",
                        timestampEpochMs = nowMs - 10_000L,
                        formattedTime = "Now",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
            assertEquals(1, passbookDb.passbookDao().getAccountsSnapshot().size)

            // 3. Reconcile external deletion of sms:2 -> clears transactions & orphaned accounts
            val pruned =
                ingestor.reconcileDeletedTelephonyIds(pageSize = 250) { chunk ->
                    chunk.filter { it == "sms:1" }.toSet()
                }
            assertEquals(1, pruned)
            ingestor.finalizePassbookSnapshot()

            assertEquals(listOf("sms:1"), offlinePassbookRepository.getAllMessagesSnapshot().map { it.smsId })
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getRemindersSnapshot().isEmpty())
        }

    private data class ProcessCorpusInvocation(
        val messageIds: List<String>,
        val alreadyGated: Boolean,
    )

    private class RecordingPassbookLedgerEngine : PassbookLedgerEngine() {
        val calls = mutableListOf<ProcessCorpusInvocation>()

        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
        ): MonthlyPassbookSummary {
            calls.add(
                ProcessCorpusInvocation(
                    messageIds = messages.map { it.smsId },
                    alreadyGated = alreadyGated,
                ),
            )
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
            )
        }
    }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val smsMetaBatchWriteCount = AtomicInteger(0)

        override suspend fun upsertSmsMessages(messages: List<SmsMessageMetaEntity>) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.upsertSmsMessages(messages)
        }

        override suspend fun replaceDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
        ) {
            if (messages.isNotEmpty()) {
                smsMetaBatchWriteCount.incrementAndGet()
            }
            delegate.replaceDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
            )
        }
    }
}
