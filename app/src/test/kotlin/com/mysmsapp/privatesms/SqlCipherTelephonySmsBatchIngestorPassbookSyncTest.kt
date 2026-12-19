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
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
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
class SqlCipherTelephonySmsBatchIngestorPassbookSyncTest {
    private lateinit var passbookDb: PrivateSmsDatabase
    private lateinit var countingDao: SyncCountingPassbookDao
    private lateinit var spyLedgerEngine: SyncRecordingPassbookLedgerEngine
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        passbookDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = SyncCountingPassbookDao(passbookDb.passbookDao())
        spyLedgerEngine = SyncRecordingPassbookLedgerEngine()
        offlinePassbookRepository = OfflinePassbookRepository(countingDao)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = passbookDb,
                passbookRepository = offlinePassbookRepository,
            )
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                ledgerEngine = spyLedgerEngine,
            )
    }

    @After
    fun tearDown() {
        passbookDb.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `out-of-order historical delta triggers full rebuild with exact parity and ingestBatch leaves derived tables untouched`() =
        runTest {
            val baseTime = 1_793_500_000_000L // Nov 2026
            val hourMs = 60L * 60L * 1000L

            // 1. Ingest a newer settled Netflix debit first
            val newerBatch =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:ooo-newer-debit",
                        threadId = 202L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI. " +
                                "UPI Ref 634011229101. Avl Bal: INR 44,200.00.",
                        timestampEpochMs = baseTime + 10 * hourMs,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )
            ingestor.ingestBatch(newerBatch)
            // Single-writer guarantee: ingestBatch must not write derived Passbook tables before finalization
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())

            ingestor.finalizePassbookSnapshot()
            val accountsBeforeRestore = passbookDb.passbookDao().getAccountsSnapshot()
            val txnsBeforeRestore = passbookDb.passbookDao().getTransactionsSnapshot()
            assertEquals(1, txnsBeforeRestore.size)

            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()

            // 2. Restore an older out-of-order upcoming mandate matching the already-persisted newer debit
            val olderMandate =
                IngestedTelephonyMessage(
                    smsId = "sms:ooo-older-mandate",
                    threadId = 203L,
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                            "for Netflix AutoPay mandate. UMN: nf111@hdfcbank.",
                    timestampEpochMs = baseTime + 2 * hourMs,
                    formattedTime = "1 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            ingestor.ingestBatch(listOf(olderMandate))

            // Single-writer guarantee: existing derived rows and account timestamps must remain untouched before finalization
            assertEquals(accountsBeforeRestore, passbookDb.passbookDao().getAccountsSnapshot())
            assertEquals(txnsBeforeRestore, passbookDb.passbookDao().getTransactionsSnapshot())

            ingestor.finalizePassbookSnapshot()

            // Out-of-order historical mandate must trigger a full Passbook rebuild and supersede against the newer debit
            assertEquals(1, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedDeltaCalls.get())
            assertEquals(1, spyLedgerEngine.calls.size)

            val restoredMandate =
                passbookDb
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .first { it.sourceSmsId == "sms:ooo-older-mandate" }
            assertEquals(MandateLifecycleStatus.SUPERSEDED, restoredMandate.mandateStatus)

            assertDerivedParityWithFullCorpus()
        }

    @Test
    fun `duplicate UPI debit across separate batches merges incrementally with zero phantom accounts`() =
        runTest {
            val baseTime = 1_793_600_000_000L
            val hourMs = 60L * 60L * 1000L

            // Batch 1: Bank debit SMS
            val bankDebit =
                IngestedTelephonyMessage(
                    smsId = "sms:dup-bank",
                    threadId = 301L,
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "INR 1,200.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                            "UPI Ref 634011229201. Avl Bal: INR 48,800.00.",
                    timestampEpochMs = baseTime,
                    formattedTime = "2 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            ingestor.ingestBatch(listOf(bankDebit))
            ingestor.finalizePassbookSnapshot()
            assertEquals(1, passbookDb.passbookDao().getTransactionsSnapshot().size)
            assertEquals(1, passbookDb.passbookDao().getAccountsSnapshot().size)

            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()

            // Batch 2: Duplicate UPI app alert with same 12-digit RRN and no bank account last4
            val upiDuplicate =
                IngestedTelephonyMessage(
                    smsId = "sms:dup-upi",
                    threadId = 302L,
                    senderAddress = "VM-GPAY-S",
                    body = "Paid INR 1,200.00 to Swiggy via UPI. UPI Ref 634011229201.",
                    timestampEpochMs = baseTime + hourMs,
                    formattedTime = "2 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            ingestor.ingestBatch(listOf(upiDuplicate))
            // Single-writer guarantee: ingestBatch must not insert a phantom UPI account
            assertEquals(1, passbookDb.passbookDao().getAccountsSnapshot().size)

            ingestor.finalizePassbookSnapshot()

            // Incremental delta sync runs without full rebuild
            assertEquals(0, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, spyLedgerEngine.calls.size)

            val persistedTxns = passbookDb.passbookDao().getTransactionsSnapshot()
            val persistedAccounts = passbookDb.passbookDao().getAccountsSnapshot()
            assertEquals(1, persistedTxns.size)
            assertEquals(1, persistedAccounts.size)
            assertEquals("4821", persistedAccounts.single().last4)

            assertDerivedParityWithFullCorpus()
        }

    @Test
    @Suppress("LongMethod")
    fun `non-financial demotion marks passbook dirty and cleans up stale transactions reminders and accounts on finalization`() =
        runTest {
            val baseTime = 1_793_700_000_000L
            val hourMs = 60L * 60L * 1000L

            val mandateMsg =
                IngestedTelephonyMessage(
                    smsId = "sms:demote-mandate",
                    threadId = 401L,
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 04-Nov-2026 " +
                            "for Netflix AutoPay mandate. UMN: nf4821@hdfcbank.",
                    timestampEpochMs = baseTime,
                    formattedTime = "3 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            val settledDebitMsg =
                IngestedTelephonyMessage(
                    smsId = "sms:demote-debit",
                    threadId = 402L,
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI. " +
                            "UPI Ref 634011229301. Avl Bal: INR 41,500.00.",
                    timestampEpochMs = baseTime + 24 * hourMs,
                    formattedTime = "4 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            ingestor.ingestBatch(listOf(mandateMsg, settledDebitMsg))
            ingestor.finalizePassbookSnapshot()

            val txnsAfterInitial = passbookDb.passbookDao().getTransactionsSnapshot()
            assertEquals(2, txnsAfterInitial.size)
            assertEquals(
                MandateLifecycleStatus.SUPERSEDED,
                txnsAfterInitial.first { it.sourceSmsId == mandateMsg.smsId }.mandateStatus,
            )
            assertEquals(
                ReminderLifecycleState.COMPLETED,
                passbookDb
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )

            // 1. Demote the settled debit via SingleMessageOverride -> must mark dirty, rebuild, and restore OPEN mandate + reminder
            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()
            scopedInboxRepository.applyMoveDecision(
                anchorSms =
                    IncomingSms(
                        messageId = settledDebitMsg.smsId,
                        sender = settledDebitMsg.senderAddress,
                        body = settledDebitMsg.body,
                        timestampEpochMs = settledDebitMsg.timestampEpochMs,
                    ),
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 25 * hourMs,
            )
            ingestor.ingestBatch(listOf(settledDebitMsg))
            ingestor.finalizePassbookSnapshot()

            assertEquals(1, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            val txnsAfterDebitDemotion = passbookDb.passbookDao().getTransactionsSnapshot()
            assertEquals(listOf(mandateMsg.smsId), txnsAfterDebitDemotion.map { it.sourceSmsId })
            assertEquals(MandateLifecycleStatus.OPEN, txnsAfterDebitDemotion.single().mandateStatus)
            assertEquals(
                ReminderLifecycleState.ACTIVE,
                passbookDb
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )

            // 2. Demote the remaining mandate SMS -> must remove stale transaction, reminder, and orphaned account
            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()
            scopedInboxRepository.applyMoveDecision(
                anchorSms =
                    IncomingSms(
                        messageId = mandateMsg.smsId,
                        sender = mandateMsg.senderAddress,
                        body = mandateMsg.body,
                        timestampEpochMs = mandateMsg.timestampEpochMs,
                    ),
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 26 * hourMs,
            )
            ingestor.ingestBatch(listOf(mandateMsg))
            ingestor.finalizePassbookSnapshot()

            assertEquals(1, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getRemindersSnapshot().isEmpty())
            assertTrue(passbookDb.passbookDao().getAccountsSnapshot().isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `settled debit within 48h window supersedes unsuperseded expired mandate during incremental delta sync`() =
        runTest {
            val baseTime = 1_793_500_000_000L // Nov 2026
            val hourMs = 60L * 60L * 1000L

            // 1. Ingest Netflix mandate + later unrelated debit (>48h after scheduled debit) so mandate expires unsuperseded
            val initialBatch =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:exp-mandate",
                        threadId = 501L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 02-Nov-2026 " +
                                "for Netflix AutoPay mandate. UMN: nf999@hdfcbank.",
                        timestampEpochMs = baseTime,
                        formattedTime = "1 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:exp-later-debit",
                        threadId = 502L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 350.00 debited from HDFC Bank A/c XX4821 to Zomato via UPI. " +
                                "UPI Ref 634011229401. Avl Bal: INR 44,451.00.",
                        timestampEpochMs = baseTime + 120 * hourMs,
                        formattedTime = "6 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )
            ingestor.ingestBatch(initialBatch)
            ingestor.finalizePassbookSnapshot()

            val expiredMandateBefore =
                passbookDb
                    .passbookDao()
                    .getTransactionsSnapshot()
                    .first { it.sourceSmsId == "sms:exp-mandate" }
            assertEquals(FinancialTransactionState.UPCOMING_MANDATE, expiredMandateBefore.state)
            assertEquals(MandateLifecycleStatus.EXPIRED, expiredMandateBefore.mandateStatus)
            assertEquals(null, expiredMandateBefore.supersededByTransactionId)

            countingDao.resetSyncCounters()
            spyLedgerEngine.calls.clear()

            // 2. Settled debit arrives within 48h of the mandate's scheduled debit date
            val settledDebit =
                IngestedTelephonyMessage(
                    smsId = "sms:exp-settled-debit",
                    threadId = 503L,
                    senderAddress = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI. " +
                            "UPI Ref 634011229402. Avl Bal: INR 44,801.00.",
                    timestampEpochMs = baseTime + 26 * hourMs,
                    formattedTime = "2 Nov",
                    simSlot = 0,
                    isMms = false,
                )
            ingestor.ingestBatch(listOf(settledDebit))
            ingestor.finalizePassbookSnapshot()

            // Incremental delta sync loads unsuperseded EXPIRED mandate via getReconcilableUpcomingMandates()
            assertEquals(0, countingDao.fullFinancialSnapshotCalls.get())
            assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
            assertEquals(0, spyLedgerEngine.calls.size)
            assertEquals(1, countingDao.syncDerivedDeltaCalls.get())

            val persistedTxns = passbookDb.passbookDao().getTransactionsSnapshot()
            val mandateAfter = persistedTxns.first { it.sourceSmsId == "sms:exp-mandate" }
            val settledAfter = persistedTxns.first { it.sourceSmsId == "sms:exp-settled-debit" }
            assertEquals(MandateLifecycleStatus.SUPERSEDED, mandateAfter.mandateStatus)
            assertEquals(settledAfter.id, mandateAfter.supersededByTransactionId)
            assertEquals(
                ReminderLifecycleState.COMPLETED,
                passbookDb
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )

            assertDerivedParityWithFullCorpus()
        }

    private suspend fun assertDerivedParityWithFullCorpus() {
        val persistedTransactions = passbookDb.passbookDao().getTransactionsSnapshot().map { it.toDomain() }
        val persistedAccounts = passbookDb.passbookDao().getAccountsSnapshot().map { it.toDomain() }
        val persistedReminders = passbookDb.passbookDao().getRemindersSnapshot().map { it.toDomain() }

        val fullMessages = passbookDb.passbookDao().getFinancialEligibleMessagesSnapshot().map { it.toDomain() }
        val fullSummary =
            PassbookLedgerEngine().processCorpus(
                messages = fullMessages,
                referenceTimeEpochMillis = fullMessages.maxOf { it.timestampEpochMillis },
                alreadyGated = true,
            )

        assertEquals(
            fullSummary.allTransactions.associateBy { it.id },
            persistedTransactions.associateBy { it.id },
        )
        assertEquals(
            fullSummary.accounts.associateBy { it.accountId },
            persistedAccounts.associateBy { it.accountId },
        )
        assertEquals(
            fullSummary.syncedReminders.associateBy { it.reminderId },
            persistedReminders.associateBy { it.reminderId },
        )
    }

    private class SyncRecordingPassbookLedgerEngine : PassbookLedgerEngine() {
        val calls = mutableListOf<List<String>>()

        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
        ): MonthlyPassbookSummary {
            calls.add(messages.map { it.smsId })
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
            )
        }
    }

    private class SyncCountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val fullFinancialSnapshotCalls = AtomicInteger(0)
        val syncDerivedSnapshotCalls = AtomicInteger(0)
        val syncDerivedDeltaCalls = AtomicInteger(0)

        fun resetSyncCounters() {
            fullFinancialSnapshotCalls.set(0)
            syncDerivedSnapshotCalls.set(0)
            syncDerivedDeltaCalls.set(0)
        }

        override suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity> {
            fullFinancialSnapshotCalls.incrementAndGet()
            return delegate.getFinancialEligibleMessagesSnapshot()
        }

        override suspend fun syncDerivedSnapshot(
            messages: List<SmsMessageMetaEntity>,
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            clearExistingDerived: Boolean,
            pruneHiddenSuppressed: Boolean,
        ) {
            syncDerivedSnapshotCalls.incrementAndGet()
            delegate.syncDerivedSnapshot(
                messages = messages,
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                clearExistingDerived = clearExistingDerived,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }

        override suspend fun syncDerivedDelta(
            accounts: List<FinancialAccountEntity>,
            transactions: List<FinancialTransactionEntity>,
            reminders: List<SmartReminderEntity>,
            deletedTransactionIds: List<String>,
            deletedAccountIds: List<String>,
            deletedReminderIds: List<String>,
            obsoleteReminderLinkedTransactionIds: List<String>,
            pruneHiddenSuppressed: Boolean,
        ) {
            syncDerivedDeltaCalls.incrementAndGet()
            delegate.syncDerivedDelta(
                accounts = accounts,
                transactions = transactions,
                reminders = reminders,
                deletedTransactionIds = deletedTransactionIds,
                deletedAccountIds = deletedAccountIds,
                deletedReminderIds = deletedReminderIds,
                obsoleteReminderLinkedTransactionIds = obsoleteReminderLinkedTransactionIds,
                pruneHiddenSuppressed = pruneHiddenSuppressed,
            )
        }
    }
}
