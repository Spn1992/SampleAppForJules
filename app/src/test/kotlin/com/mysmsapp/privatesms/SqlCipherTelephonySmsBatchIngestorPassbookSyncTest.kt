package com.mysmsapp.privatesms

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionSmsIdPairProjection
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MonthlyPassbookSummary
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TransactionDirection
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
@Suppress("LargeClass")
class SqlCipherTelephonySmsBatchIngestorPassbookSyncTest {
    private lateinit var passbookDb: PrivateSmsDatabase
    private lateinit var countingDao: SyncCountingPassbookDao
    private lateinit var countingTriageDao: CountingThreadTriageStateDao
    private lateinit var spyLedgerEngine: SyncRecordingPassbookLedgerEngine
    private lateinit var offlinePassbookRepository: OfflinePassbookRepository
    private lateinit var scopedInboxRepository: ScopedInboxRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        passbookDb = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = SyncCountingPassbookDao(passbookDb.passbookDao())
        countingTriageDao = CountingThreadTriageStateDao(passbookDb.threadTriageStateDao())
        spyLedgerEngine = SyncRecordingPassbookLedgerEngine()
        offlinePassbookRepository = OfflinePassbookRepository(countingDao)
        scopedInboxRepository =
            ScopedInboxRepository(
                database = passbookDb,
                passbookLedgerEngine = spyLedgerEngine,
                passbookRepository = offlinePassbookRepository,
            )
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepository,
                offlinePassbookRepository = offlinePassbookRepository,
                ledgerEngine = spyLedgerEngine,
                threadTriageStateDao = countingTriageDao,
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

    @Test
    @Suppress("LongMethod")
    fun `demotion detects pairedSourceSmsId smart_reminders and sms_message_meta category without full-table scans`() =
        runTest {
            val baseTime = 1_793_800_000_000L
            val rawDao = passbookDb.passbookDao()
            rawDao.upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:pair-src",
                        senderAddress = "AX-HDFCBK-S",
                        previewBody = "Primary debit",
                        timestampEpochMillis = baseTime,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:pair-dst",
                        senderAddress = "+919876543210",
                        previewBody = "Paired receipt",
                        timestampEpochMillis = baseTime + 1_000L,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:rem-only",
                        senderAddress = "+919876543210",
                        previewBody = "Reminder only",
                        timestampEpochMillis = baseTime + 2_000L,
                        simSlot = 0,
                        category = SmsCategory.PERSONAL.name,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                    SmsMessageMetaEntity(
                        smsId = "sms:meta-only",
                        senderAddress = "+919876543210",
                        previewBody = "Meta transactions only",
                        timestampEpochMillis = baseTime + 3_000L,
                        simSlot = 0,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                ),
            )
            rawDao.upsertTransactions(
                listOf(
                    FinancialTransactionEntity(
                        id = "txn_pair",
                        sourceSmsId = "sms:pair-src",
                        pairedSourceSmsId = "sms:pair-dst",
                        accountId = "bank_hdfc_4821",
                        counterpartyAccountId = null,
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = "634011229999",
                        merchantRaw = "HDFC Card",
                        merchantNormalized = "hdfccard",
                        merchantDisplayName = "HDFC Card",
                        amountPaise = 500_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = baseTime,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.95f,
                        userOverridden = false,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                ),
            )
            // 1. Demotion via pairedSourceSmsId
            countingDao.resetSyncCounters()
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:pair-dst",
                        threadId = 601L,
                        senderAddress = "+919876543210",
                        body = "See you for coffee later",
                        timestampEpochMs = baseTime + 10_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertEquals(0, countingDao.observeTransactionsCalls.get())
            assertEquals(0, countingDao.observeRemindersCalls.get())
            assertEquals(0, countingDao.getSmsByIdCalls.get())
            ingestor.finalizePassbookSnapshot()
            assertEquals("Demotion of sms:pair-dst must trigger full rebuild", 1, countingDao.fullFinancialSnapshotCalls.get())

            // 2. Demotion via smart_reminders.sourceSmsId (re-seed after previous full rebuild cleared derived rows)
            rawDao.upsertReminders(
                listOf(
                    SmartReminderEntity(
                        reminderId = "rem_only",
                        sourceSmsId = "sms:rem-only",
                        linkedTransactionId = "txn_other",
                        title = "AutoPay",
                        provider = "HDFC Bank",
                        amountPaise = 49_900L,
                        dueAtEpochMillis = baseTime + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "4821",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    ),
                ),
            )
            countingDao.resetSyncCounters()
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:rem-only",
                        threadId = 601L,
                        senderAddress = "+919876543210",
                        body = "See you for coffee later",
                        timestampEpochMs = baseTime + 11_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertEquals(0, countingDao.observeTransactionsCalls.get())
            assertEquals(0, countingDao.observeRemindersCalls.get())
            assertEquals(0, countingDao.getSmsByIdCalls.get())
            ingestor.finalizePassbookSnapshot()
            assertEquals("Demotion of sms:rem-only must trigger full rebuild", 1, countingDao.fullFinancialSnapshotCalls.get())

            // 3. Demotion via sms_message_meta TRANSACTIONS category
            countingDao.resetSyncCounters()
            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:meta-only",
                        threadId = 601L,
                        senderAddress = "+919876543210",
                        body = "See you for coffee later",
                        timestampEpochMs = baseTime + 12_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertEquals(0, countingDao.observeTransactionsCalls.get())
            assertEquals(0, countingDao.observeRemindersCalls.get())
            assertEquals(0, countingDao.getSmsByIdCalls.get())
            ingestor.finalizePassbookSnapshot()
            assertEquals("Demotion of sms:meta-only must trigger full rebuild", 1, countingDao.fullFinancialSnapshotCalls.get())
        }

    @Test
    fun `autoUnarchiveThreadsForNewMessages uses scoped getByThreadKeysMap without full-table getAll scan`() =
        runTest {
            val baseTime = 1_793_900_000_000L
            passbookDb.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(
                        threadKey = "thread:701",
                        isArchived = true,
                        updatedAtMillis = baseTime,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:702",
                        isArchived = true,
                        updatedAtMillis = baseTime + 10_000L,
                    ),
                    ThreadTriageStateEntity(
                        threadKey = "thread:703",
                        isArchived = false,
                        updatedAtMillis = baseTime,
                    ),
                ),
            )
            countingTriageDao.resetCounters()

            ingestor.ingestBatch(emptyList())
            assertEquals(0, countingTriageDao.getAllCalls.get())
            assertEquals(0, countingTriageDao.getByThreadKeysMapCalls.get())

            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:unarchive-701",
                        threadId = 701L,
                        senderAddress = "+919876543210",
                        body = "New message after archive",
                        timestampEpochMs = baseTime + 5_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:keep-archived-702",
                        threadId = 702L,
                        senderAddress = "+919876543211",
                        body = "Message at archive timestamp",
                        timestampEpochMs = baseTime + 10_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )

            assertEquals(0, countingTriageDao.getAllCalls.get())
            assertEquals(1, countingTriageDao.getByThreadKeysMapCalls.get())
            assertFalse(passbookDb.threadTriageStateDao().getByThreadKey("thread:701")!!.isArchived)
            assertTrue(passbookDb.threadTriageStateDao().getByThreadKey("thread:702")!!.isArchived)
        }

    @Test
    fun `autoUnarchiveThreadsForNewMessages keeps thread archived when keepArchivedChatsArchived is enabled`() =
        runTest {
            val baseTime = 1_793_950_000_000L
            val metadataDao = passbookDb.appMetadataDao()
            val ingestorWithMetadata =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedInboxRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    ledgerEngine = spyLedgerEngine,
                    threadTriageStateDao = countingTriageDao,
                    appMetadataDao = metadataDao,
                )

            passbookDb.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:711",
                    isArchived = true,
                    updatedAtMillis = baseTime,
                ),
            )
            metadataDao.upsertValue(
                key = KEY_KEEP_ARCHIVED_CHATS_ARCHIVED,
                value = "true",
                nowMillis = baseTime,
            )
            countingTriageDao.resetCounters()

            ingestorWithMetadata.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:keep-archived-711",
                        threadId = 711L,
                        senderAddress = "+919876543212",
                        body = "New message while keep archived is enabled",
                        timestampEpochMs = baseTime + 5_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertEquals(0, countingTriageDao.getByThreadKeysMapCalls.get())
            assertTrue(passbookDb.threadTriageStateDao().getByThreadKey("thread:711")!!.isArchived)
        }

    @Test
    fun `autoUnarchiveThreadsForNewMessages unarchives when keepArchivedChatsArchived is disabled or malformed`() =
        runTest {
            val baseTime = 1_793_960_000_000L
            val metadataDao = passbookDb.appMetadataDao()
            val ingestorWithMetadata =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = scopedInboxRepository,
                    offlinePassbookRepository = offlinePassbookRepository,
                    ledgerEngine = spyLedgerEngine,
                    threadTriageStateDao = countingTriageDao,
                    appMetadataDao = metadataDao,
                )

            passbookDb.threadTriageStateDao().upsertAll(
                listOf(
                    ThreadTriageStateEntity(threadKey = "thread:711", isArchived = true, updatedAtMillis = baseTime),
                    ThreadTriageStateEntity(threadKey = "thread:712", isArchived = true, updatedAtMillis = baseTime),
                ),
            )
            countingTriageDao.resetCounters()

            metadataDao.upsertValue(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, "unexpected", nowMillis = baseTime + 1_000L)
            ingestorWithMetadata.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:unarchive-711-malformed",
                        threadId = 711L,
                        senderAddress = "+919876543212",
                        body = "New message with malformed pref",
                        timestampEpochMs = baseTime + 5_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertFalse(passbookDb.threadTriageStateDao().getByThreadKey("thread:711")!!.isArchived)

            metadataDao.upsertValue(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, "false", nowMillis = baseTime + 6_000L)
            ingestorWithMetadata.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:unarchive-712-false",
                        threadId = 712L,
                        senderAddress = "+919876543213",
                        body = "New message with disabled pref",
                        timestampEpochMs = baseTime + 9_000L,
                        formattedTime = "5 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            assertFalse(passbookDb.threadTriageStateDao().getByThreadKey("thread:712")!!.isArchived)
        }

    @Test
    @Suppress("LongMethod")
    fun `multi-batch backfill over 1000 historical rows avoids full-table scans and scales with batch size`() =
        runTest {
            val baseTime = 1_794_000_000_000L
            val historicalCount = 1_050
            val rawDao = passbookDb.passbookDao()
            val historicalMessages =
                (0 until historicalCount).map { idx ->
                    SmsMessageMetaEntity(
                        smsId = "sms:hist-$idx",
                        senderAddress = "AX-HDFCBK-S",
                        previewBody = "Historical message #$idx",
                        timestampEpochMillis = baseTime + idx,
                        simSlot = 0,
                        category = SmsCategory.TRANSACTIONS.name,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    )
                }
            val historicalTransactions =
                (0 until historicalCount).map { idx ->
                    FinancialTransactionEntity(
                        id = "txn_hist_$idx",
                        sourceSmsId = "sms:hist-$idx",
                        pairedSourceSmsId = null,
                        accountId = "bank_hdfc_4821",
                        counterpartyAccountId = null,
                        institution = "HDFC Bank",
                        accountKind = AccountKind.BANK_ACCOUNT,
                        last4 = "4821",
                        counterpartyLast4 = null,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                        mandateStatus = MandateLifecycleStatus.NONE,
                        supersededByTransactionId = null,
                        matchedMandateId = null,
                        umnOrMandateRef = null,
                        rrn = null,
                        merchantRaw = "Merchant $idx",
                        merchantNormalized = "merchant$idx",
                        merchantDisplayName = "Merchant $idx",
                        amountPaise = 10_000L,
                        maxMandateCapPaise = null,
                        scheduledDebitEpochMillis = null,
                        occurredAtEpochMillis = baseTime + idx,
                        paymentRail = PaymentRail.UPI,
                        direction = TransactionDirection.DEBIT,
                        reportedBalanceAfterPaise = null,
                        availableLimitAfterPaise = null,
                        confidence = 0.9f,
                        userOverridden = false,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    )
                }
            val historicalReminders =
                (0 until historicalCount).map { idx ->
                    SmartReminderEntity(
                        reminderId = "rem_hist_$idx",
                        sourceSmsId = "sms:hist-$idx",
                        linkedTransactionId = "txn_hist_$idx",
                        title = "Reminder $idx",
                        provider = "HDFC Bank",
                        amountPaise = 10_000L,
                        dueAtEpochMillis = baseTime + idx + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "4821",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = baseTime,
                        updatedAt = baseTime,
                    )
                }
            val historicalTriage =
                (0 until historicalCount).map { idx ->
                    ThreadTriageStateEntity(
                        threadKey = "thread:${10_000 + idx}",
                        isArchived = idx % 2 == 0,
                        updatedAtMillis = baseTime,
                    )
                }
            rawDao.upsertSmsMessages(historicalMessages)
            rawDao.upsertTransactions(historicalTransactions)
            rawDao.upsertReminders(historicalReminders)
            passbookDb.threadTriageStateDao().upsertAll(historicalTriage)

            countingDao.resetSyncCounters()
            countingTriageDao.resetCounters()

            val batchCount = 10
            val batchSize = 50
            val startNanos = System.nanoTime()
            for (batchIndex in 0 until batchCount) {
                val batch =
                    (0 until batchSize).map { offset ->
                        val seq = batchIndex * batchSize + offset
                        IngestedTelephonyMessage(
                            smsId = "sms:backfill-$seq",
                            threadId = 20_000L + seq,
                            senderAddress = "+91987654${String.format(java.util.Locale.ROOT, "%04d", seq)}",
                            body = "Backfill message #$seq",
                            timestampEpochMs = baseTime + 100_000L + seq,
                            formattedTime = "6 Nov",
                            simSlot = 0,
                            isMms = false,
                        )
                    }
                ingestor.ingestBatch(batch)
            }
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

            assertEquals("ingestBatch must never call observeTransactions()", 0, countingDao.observeTransactionsCalls.get())
            assertEquals("ingestBatch must never call observeReminders()", 0, countingDao.observeRemindersCalls.get())
            assertEquals("ingestBatch must never call per-ID getSmsById()", 0, countingDao.getSmsByIdCalls.get())
            assertEquals("autoUnarchiveThreadsForNewMessages must never call getAll()", 0, countingTriageDao.getAllCalls.get())
            assertEquals(batchCount, countingDao.txnPairsLookupCalls.get())
            assertEquals(batchCount, countingDao.reminderIdsLookupCalls.get())
            assertEquals(batchCount, countingDao.smsIdsByCategoryLookupCalls.get())
            assertEquals(batchCount, countingTriageDao.getByThreadKeysMapCalls.get())
            assertTrue("Multi-batch backfill took ${elapsedMs}ms", elapsedMs < 30_000L)
        }

    @Test
    fun `ingestBatch skips Passbook extraction and finalizePassbookSnapshot extracts once with warm cache reuse`() =
        runTest {
            val baseTime = 1_794_100_000_000L
            val page1 =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:defer-1",
                        threadId = 801L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 750.00 debited from HDFC Bank A/c XX4821 to Zomato via UPI. " +
                                "UPI Ref 634011229801. Avl Bal: INR 42,000.00.",
                        timestampEpochMs = baseTime,
                        formattedTime = "7 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )
            val page2 =
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:defer-2",
                        threadId = 802L,
                        senderAddress = "AX-HDFCBK-S",
                        body =
                            "INR 320.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                                "UPI Ref 634011229802. Avl Bal: INR 41,680.00.",
                        timestampEpochMs = baseTime + 60_000L,
                        formattedTime = "7 Nov",
                        simSlot = 0,
                        isMms = false,
                    ),
                )

            spyLedgerEngine.resetCounters()
            ingestor.ingestBatch(page1)
            ingestor.ingestBatch(page2)

            assertEquals(
                "ingestBatch must trigger zero processClassifiedBatch calls",
                0,
                spyLedgerEngine.classifiedBatchCalls.get(),
            )
            assertEquals(
                "ingestBatch must trigger zero Passbook extractions",
                emptyList<String>(),
                spyLedgerEngine.uncachedExtractionIds,
            )

            // Finalization extracts each financial SMS once
            ingestor.finalizePassbookSnapshot()
            assertEquals(0, spyLedgerEngine.classifiedBatchCalls.get())
            assertEquals(listOf("sms:defer-1", "sms:defer-2"), spyLedgerEngine.uncachedExtractionIds)
            assertEquals(2, passbookDb.passbookDao().getTransactionsSnapshot().size)

            // Subsequent warm rebuild hits extractionCache with zero re-extractions
            spyLedgerEngine.uncachedExtractionIds.clear()
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            assertEquals(
                "Warm shared PassbookLedgerEngine must reuse extractionCache without re-extracting",
                emptyList<String>(),
                spyLedgerEngine.uncachedExtractionIds,
            )
        }

    @Test
    fun `reconcilePassbookForSmsIds incrementally reconciles moved bank SMS into Passbook`() =
        runTest {
            val baseTime = 1_794_200_000_000L
            val smsId = "sms:move-to-txn-1"
            val bankSms =
                IncomingSms(
                    messageId = smsId,
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 1,850.00 debited from HDFC Bank A/c XX4821 to Swiggy via UPI. " +
                            "UPI Ref 634011229999. Avl Bal: INR 40,150.00.",
                    timestampEpochMs = baseTime,
                )
            // Persist metadata with persistDerivedLedger=false (simulating conversation re-evaluation after move)
            scopedInboxRepository.evaluateAndPersistBatch(
                messages = listOf(bankSms),
                nowEpochMs = baseTime,
                persistDerivedLedger = false,
                extractInMemoryTransactions = true,
            )
            assertTrue(passbookDb.passbookDao().getTransactionsSnapshot().isEmpty())

            // Reconcile affected SMS IDs via incremental Passbook sync
            ingestor.reconcilePassbookForSmsIds(listOf(smsId))

            val txns = passbookDb.passbookDao().getTransactionsSnapshot()
            assertEquals(1, txns.size)
            assertEquals(smsId, txns.single().sourceSmsId)
            assertEquals(185_000L, txns.single().amountPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun `runFullPassbookRebuild preserves saved credit card config across forced rebuild and hidden pruning`() =
        runTest {
            val march18 =
                java.time.ZonedDateTime
                    .of(2026, 3, 18, 12, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()
            val april05 =
                java.time.ZonedDateTime
                    .of(2026, 4, 5, 16, 0, 0, 0, java.time.ZoneId.of("Asia/Kolkata"))
                    .toInstant()
                    .toEpochMilli()

            ingestor.ingestBatch(
                listOf(
                    IngestedTelephonyMessage(
                        smsId = "sms:cc-rebuild-march",
                        threadId = 901L,
                        senderAddress = "AX-HDFCBK-T",
                        body =
                            "INR 5,000.00 spent on HDFC Visa Credit Card XX4821 at Amazon. " +
                                "Avl Limit: INR 1,45,000.00.",
                        timestampEpochMs = march18,
                        formattedTime = "18 Mar",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:cc-rebuild-april",
                        threadId = 901L,
                        senderAddress = "AX-HDFCBK-T",
                        body =
                            "INR 3,000.00 spent on HDFC Visa Credit Card XX4821 at Flipkart. " +
                                "Avl Limit: INR 1,42,000.00.",
                        timestampEpochMs = april05,
                        formattedTime = "5 Apr",
                        simSlot = 0,
                        isMms = false,
                    ),
                    IngestedTelephonyMessage(
                        smsId = "sms:9002",
                        threadId = 902L,
                        senderAddress = "BZ-ICICIB-T",
                        body =
                            "Rs.1,500.00 spent on ICICI Mastercard Credit Card XX2290 at Croma. " +
                                "Available Credit Limit: INR 88,500.00.",
                        timestampEpochMs = april05 - 3_600_000L,
                        formattedTime = "5 Apr",
                        simSlot = 0,
                        isMms = false,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val hdfcCard = offlinePassbookRepository.getAccountsSnapshot().single { it.last4 == "4821" }
            val iciciCard = offlinePassbookRepository.getAccountsSnapshot().single { it.last4 == "2290" }

            // User saves manual credit limit and billing cycle day 15 on HDFC card
            offlinePassbookRepository.updateAccountCreditCardConfig(
                accountId = hdfcCard.accountId,
                totalCreditLimitPaise = 22_500_000L,
                billingCycleDay = 15,
                nowMillis = april05 + 1_000L,
            )

            // 1. Forced full rebuild preserves saved config and computes custom cycle spend (5,000 + 3,000 = 8,000)
            ingestor.finalizePassbookSnapshot(forceFullRebuild = true)
            val afterForcedRebuild = offlinePassbookRepository.getAccountsSnapshot().single { it.accountId == hdfcCard.accountId }
            assertEquals(22_500_000L, afterForcedRebuild.totalCreditLimitPaise)
            assertEquals(15, afterForcedRebuild.billingCycleDay)
            assertEquals(800_000L, afterForcedRebuild.cycleTotalSpendPaise)
            assertEquals(14_200_000L, afterForcedRebuild.availableCreditLimitPaise)

            // 2. Hiding the ICICI card's only message triggers hidden-message pruning + full rebuild:
            // ICICI account is deleted while HDFC card's config and custom cycle spend remain intact.
            val vaultedMetaId =
                passbookDb.vaultTrashDao().insertMessageMeta(
                    com.mysmsapp.privatesms.core.database.MessageMetaEntity(
                        threadId = 902L,
                        address = "BZ-ICICIB-T",
                        protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = com.mysmsapp.privatesms.core.model.MessageStorageState.VAULT_OWNED,
                        timestampMillis = april05 - 3_600_000L,
                        isRead = true,
                        displayTitle = "BZ-ICICIB-T",
                        previewSummary = "Private message",
                        createdAtMillis = april05 + 2_000L,
                        updatedAtMillis = april05 + 2_000L,
                    ),
                )
            passbookDb.vaultTrashDao().upsertSuppressionTombstone(
                com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity(
                    messageMetaId = vaultedMetaId,
                    protocol = com.mysmsapp.privatesms.core.model.MessageProtocol.SMS,
                    suppressedProviderId = 9002L,
                    suppressedProviderUri = "content://sms/9002",
                    envelopeFingerprint = "fp_9002",
                    ownershipState = com.mysmsapp.privatesms.core.model.MessageStorageState.VAULT_OWNED,
                    createdAtMillis = april05 + 2_000L,
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val remainingAccounts = offlinePassbookRepository.getAccountsSnapshot()
            assertEquals(1, remainingAccounts.size)
            assertTrue(remainingAccounts.none { it.accountId == iciciCard.accountId })
            val remainingHdfc = remainingAccounts.single()
            assertEquals(hdfcCard.accountId, remainingHdfc.accountId)
            assertEquals(22_500_000L, remainingHdfc.totalCreditLimitPaise)
            assertEquals(15, remainingHdfc.billingCycleDay)
            assertEquals(800_000L, remainingHdfc.cycleTotalSpendPaise)
        }

    @Test
    fun `hasPairedBankTransferConflict detects matching different-account paired transfer and ignores same-account`() {
        val incoming =
            listOf(
                sampleBankTransferTxn(
                    id = "incoming_1",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 250_000L,
                    currencyCode = "INR",
                    pairedSourceSmsId = null,
                ),
            )
        val differentAccountPaired =
            listOf(
                sampleBankTransferTxn(
                    id = "existing_diff",
                    accountId = "bank_icici_2290",
                    amountPaise = 250_000L,
                    currencyCode = "INR",
                    pairedSourceSmsId = "sms:paired-1",
                ),
            )
        val sameAccountPaired =
            listOf(
                sampleBankTransferTxn(
                    id = "existing_same",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 250_000L,
                    currencyCode = "INR",
                    pairedSourceSmsId = "sms:paired-2",
                ),
            )

        assertTrue(hasPairedBankTransferConflict(incoming, differentAccountPaired))
        assertFalse(hasPairedBankTransferConflict(incoming, sameAccountPaired))
    }

    @Test
    fun `hasPairedBankTransferConflict normalizes mixed-case currency codes with Locale ROOT`() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val incoming =
                listOf(
                    sampleBankTransferTxn(
                        id = "incoming_inr",
                        accountId = "bank_hdfc_4821",
                        amountPaise = 100_000L,
                        currencyCode = "inr",
                    ),
                )
            val existing =
                listOf(
                    sampleBankTransferTxn(
                        id = "existing_inr",
                        accountId = "bank_sbi_9012",
                        amountPaise = 100_000L,
                        currencyCode = "INR",
                        pairedSourceSmsId = "sms:paired-tr",
                    ),
                )

            assertTrue(hasPairedBankTransferConflict(incoming, existing))

            val incomingUsd =
                listOf(
                    sampleBankTransferTxn(
                        id = "incoming_usd",
                        accountId = "bank_hdfc_4821",
                        amountPaise = 100_000L,
                        currencyCode = "uSd",
                    ),
                )
            assertFalse(hasPairedBankTransferConflict(incomingUsd, existing))
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `hasPairedBankTransferConflict ignores existing transfers with null pairedSourceSmsId`() {
        val incoming =
            listOf(
                sampleBankTransferTxn(
                    id = "incoming_1",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 500_000L,
                    currencyCode = "INR",
                ),
            )
        val unpairedExisting =
            listOf(
                sampleBankTransferTxn(
                    id = "existing_unpaired",
                    accountId = "bank_icici_2290",
                    amountPaise = 500_000L,
                    currencyCode = "INR",
                    pairedSourceSmsId = null,
                ),
            )

        assertFalse(hasPairedBankTransferConflict(incoming, unpairedExisting))
    }

    @Test
    fun `hasPairedBankTransferConflict handles multiple distinct accounts per key and distinguishes missing keys`() {
        val existingMultiAccount =
            listOf(
                sampleBankTransferTxn(
                    id = "existing_a",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 300_000L,
                    currencyCode = "INR",
                    pairedSourceSmsId = "sms:paired-a",
                ),
                sampleBankTransferTxn(
                    id = "existing_b",
                    accountId = "bank_icici_2290",
                    amountPaise = 300_000L,
                    currencyCode = "inr",
                    pairedSourceSmsId = "sms:paired-b",
                ),
            )

        // Incoming matching either existing account or a third account must report conflict via null sentinel
        for (accountId in listOf("bank_hdfc_4821", "bank_icici_2290", "bank_sbi_9012")) {
            val incoming =
                listOf(
                    sampleBankTransferTxn(
                        id = "incoming_$accountId",
                        accountId = accountId,
                        amountPaise = 300_000L,
                        currencyCode = "INR",
                    ),
                )
            assertTrue(hasPairedBankTransferConflict(incoming, existingMultiAccount))
        }

        // Missing key must not be confused with the null multi-account sentinel
        val missingKeyIncoming =
            listOf(
                sampleBankTransferTxn(
                    id = "incoming_missing",
                    accountId = "bank_sbi_9012",
                    amountPaise = 999_999L,
                    currencyCode = "INR",
                ),
            )
        assertFalse(hasPairedBankTransferConflict(missingKeyIncoming, existingMultiAccount))
    }

    @Test
    fun `hasPairedBankTransferConflict scales linearly on large non-conflict inputs`() {
        val count = 5_000
        val existing =
            (0 until count).map { idx ->
                sampleBankTransferTxn(
                    id = "existing_$idx",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 100_000L + idx,
                    currencyCode = if (idx % 2 == 0) "INR" else "inr",
                    pairedSourceSmsId = "sms:paired-$idx",
                )
            }
        val unpairedNonConflict =
            (0 until count).map { idx ->
                sampleBankTransferTxn(
                    id = "incoming_$idx",
                    accountId = "bank_hdfc_4821",
                    amountPaise = 100_000L + idx,
                    currencyCode = "INR",
                )
            }

        val startNanos = System.nanoTime()
        val conflict = hasPairedBankTransferConflict(unpairedNonConflict, existing)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertFalse(conflict)
        assertTrue("Expected linear-time conflict check, took ${elapsedMs}ms", elapsedMs < 2_000L)

        // Verify conflict at the very end of a large list is still detected
        val unpairedWithTailConflict =
            unpairedNonConflict +
                sampleBankTransferTxn(
                    id = "incoming_tail_conflict",
                    accountId = "bank_icici_2290",
                    amountPaise = 100_000L + (count - 1),
                    currencyCode = "Inr",
                )
        assertTrue(hasPairedBankTransferConflict(unpairedWithTailConflict, existing))
    }

    private fun sampleBankTransferTxn(
        id: String,
        accountId: String,
        amountPaise: Long,
        currencyCode: String = "INR",
        pairedSourceSmsId: String? = null,
    ): FinancialTransaction =
        FinancialTransaction(
            id = id,
            sourceSmsId = "sms:$id",
            pairedSourceSmsId = pairedSourceSmsId,
            accountId = accountId,
            institution = "Test Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "4821",
            state =
                if (pairedSourceSmsId != null) {
                    FinancialTransactionState.INTERNAL_TRANSFER
                } else {
                    FinancialTransactionState.POSTED_EXPENSE
                },
            merchantRaw = "Transfer",
            merchantNormalized = "transfer",
            merchantDisplayName = "Transfer",
            amountPaise = amountPaise,
            occurredAtEpochMillis = 1_794_000_000_000L,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            currencyCode = currencyCode,
        )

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
        val classifiedBatchCalls = AtomicInteger(0)
        val uncachedExtractionIds = mutableListOf<String>()

        fun resetCounters() {
            calls.clear()
            classifiedBatchCalls.set(0)
            uncachedExtractionIds.clear()
        }

        override fun onUncachedExtraction(sms: PassbookSmsRecord) {
            uncachedExtractionIds.add(sms.smsId)
        }

        override fun processClassifiedBatch(
            items: List<Pair<IncomingSms, ClassificationDecision>>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
        ): MonthlyPassbookSummary {
            classifiedBatchCalls.incrementAndGet()
            return super.processClassifiedBatch(
                items = items,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
            )
        }

        @Suppress("LongParameterList")
        override fun processCorpus(
            messages: List<PassbookSmsRecord>,
            userOverrides: Map<String, UserTransactionOverride>,
            referenceTimeEpochMillis: Long?,
            monthLabelOverride: String?,
            alreadyGated: Boolean,
            persistedAccounts: List<FinancialAccountRef>?,
        ): MonthlyPassbookSummary {
            calls.add(messages.map { it.smsId })
            return super.processCorpus(
                messages = messages,
                userOverrides = userOverrides,
                referenceTimeEpochMillis = referenceTimeEpochMillis,
                monthLabelOverride = monthLabelOverride,
                alreadyGated = alreadyGated,
                persistedAccounts = persistedAccounts,
            )
        }
    }

    private class SyncCountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val fullFinancialSnapshotCalls = AtomicInteger(0)
        val syncDerivedSnapshotCalls = AtomicInteger(0)
        val syncDerivedDeltaCalls = AtomicInteger(0)
        val observeTransactionsCalls = AtomicInteger(0)
        val observeRemindersCalls = AtomicInteger(0)
        val getSmsByIdCalls = AtomicInteger(0)
        val txnPairsLookupCalls = AtomicInteger(0)
        val reminderIdsLookupCalls = AtomicInteger(0)
        val smsIdsByCategoryLookupCalls = AtomicInteger(0)

        fun resetSyncCounters() {
            fullFinancialSnapshotCalls.set(0)
            syncDerivedSnapshotCalls.set(0)
            syncDerivedDeltaCalls.set(0)
            observeTransactionsCalls.set(0)
            observeRemindersCalls.set(0)
            getSmsByIdCalls.set(0)
            txnPairsLookupCalls.set(0)
            reminderIdsLookupCalls.set(0)
            smsIdsByCategoryLookupCalls.set(0)
        }

        override fun observeTransactions(): Flow<List<FinancialTransactionEntity>> {
            observeTransactionsCalls.incrementAndGet()
            return delegate.observeTransactions()
        }

        override fun observeReminders(): Flow<List<SmartReminderEntity>> {
            observeRemindersCalls.incrementAndGet()
            return delegate.observeReminders()
        }

        override suspend fun getSmsById(smsId: String): SmsMessageMetaEntity? {
            getSmsByIdCalls.incrementAndGet()
            return delegate.getSmsById(smsId)
        }

        override suspend fun getTransactionSourceSmsIdPairsBySmsIds(smsIds: List<String>): List<FinancialTransactionSmsIdPairProjection> {
            txnPairsLookupCalls.incrementAndGet()
            return delegate.getTransactionSourceSmsIdPairsBySmsIds(smsIds)
        }

        override suspend fun getReminderSourceSmsIdsBySmsIds(smsIds: List<String>): List<String> {
            reminderIdsLookupCalls.incrementAndGet()
            return delegate.getReminderSourceSmsIdsBySmsIds(smsIds)
        }

        override suspend fun getSmsIdsByIdsAndCategory(
            smsIds: List<String>,
            category: String,
        ): List<String> {
            smsIdsByCategoryLookupCalls.incrementAndGet()
            return delegate.getSmsIdsByIdsAndCategory(smsIds, category)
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

    private class CountingThreadTriageStateDao(
        private val delegate: ThreadTriageStateDao,
    ) : ThreadTriageStateDao by delegate {
        val getAllCalls = AtomicInteger(0)
        val getByThreadKeysMapCalls = AtomicInteger(0)

        fun resetCounters() {
            getAllCalls.set(0)
            getByThreadKeysMapCalls.set(0)
        }

        override suspend fun getAll(): List<ThreadTriageStateEntity> {
            getAllCalls.incrementAndGet()
            return delegate.getAll()
        }

        override suspend fun getByThreadKeysMap(threadKeys: List<String>): Map<String, ThreadTriageStateEntity> {
            getByThreadKeysMapCalls.incrementAndGet()
            return delegate.getByThreadKeysMap(threadKeys)
        }
    }
}
