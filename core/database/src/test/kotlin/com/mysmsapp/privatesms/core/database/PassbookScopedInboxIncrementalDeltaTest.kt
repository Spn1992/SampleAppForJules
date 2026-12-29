package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.Dispatchers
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
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassbookScopedInboxIncrementalDeltaTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var countingDao: CountingPassbookDao
    private lateinit var passbookRepository: OfflinePassbookRepository
    private lateinit var repository: ScopedInboxRepository

    private val baseTime = 1_793_700_000_000L
    private val minuteMs = 60_000L
    private val hourMs = 60L * minuteMs

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        countingDao = CountingPassbookDao(db.passbookDao())
        passbookRepository = OfflinePassbookRepository(countingDao)
        repository =
            ScopedInboxRepository(
                database = db,
                passbookRepository = passbookRepository,
                ioDispatcher = Dispatchers.Unconfined,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `5000-message corpus routine single and small-batch moves use incremental delta with exact parity`() =
        runTest {
            val corpusSize = 5_000
            val corpus = (1..corpusSize).map { idx -> buildDebitSms(idx) }
            val lastTs = corpus.last().timestampEpochMs
            repository.evaluateAndPersistBatch(
                messages = corpus,
                nowEpochMs = lastTs,
                persistDerivedLedger = true,
            )
            assertEquals(corpusSize, db.passbookDao().getTransactionsSnapshot().size)

            val fullRebuildMs = measureFullRebuildMillis(lastTs + minuteMs)
            val newDebit = buildDebitSms(corpusSize + 1)
            val moveInMs = measureSingleMove(newDebit, SmsCategory.TRANSACTIONS, newDebit.timestampEpochMs)
            val moveOutMs =
                measureSingleMove(corpus[corpusSize - 10], SmsCategory.PERSONAL, newDebit.timestampEpochMs + minuteMs)
            val rescueEvaluated =
                repository
                    .evaluateAndPersistBatch(
                        messages = listOf(corpus[corpusSize - 20]),
                        nowEpochMs = newDebit.timestampEpochMs + 2 * minuteMs,
                        persistDerivedLedger = false,
                    ).single()
            val rescueMs =
                measureIncrementalStep(newDebit.timestampEpochMs + 2 * minuteMs) {
                    repository.persistNotSpamMessageRescues(
                        rescuedMessages = listOf(rescueEvaluated),
                        nowEpochMs = newDebit.timestampEpochMs + 2 * minuteMs,
                    )
                }
            val smallBatch = (1..5).map { offset -> corpus[corpusSize - 30 - offset] }
            val batchMoveMs =
                measureIncrementalStep(newDebit.timestampEpochMs + 3 * minuteMs) {
                    repository.applyMoveDecisions(
                        anchorMessages = smallBatch,
                        targetCategory = SmsCategory.PROMOTIONS,
                        scope = RuleScope.JUST_THIS_MESSAGE,
                        nowEpochMs = newDebit.timestampEpochMs + 3 * minuteMs,
                    )
                }
            println(
                "Passbook 5000-SMS benchmark: fullRebuild=${fullRebuildMs}ms " +
                    "moveIn=${moveInMs}ms moveOut=${moveOutMs}ms rescue=${rescueMs}ms batch5=${batchMoveMs}ms",
            )
            assertTrue("Expected fullRebuild timing >= 0", fullRebuildMs >= 0L)
        }

    @Test
    fun `targeted folder deletion rematerialization uses incremental delta while over-threshold batch falls back`() =
        runTest {
            val baseMessages = (1..120).map { idx -> buildDebitSms(idx) }
            val lastTs = baseMessages.last().timestampEpochMs
            repository.evaluateAndPersistBatch(
                messages = baseMessages,
                nowEpochMs = lastTs,
                persistDerivedLedger = true,
            )

            // Move 2 debits into a custom folder (PERSONAL), then delete the folder -> targeted rematerialization uses delta
            val folder =
                CustomFolderEntity(
                    folderId = "folder-inc-1",
                    displayName = "HoldIncremental",
                    normalizedName = "holdincremental",
                    createdAtEpochMillis = lastTs + minuteMs,
                    updatedAtEpochMillis = lastTs + minuteMs,
                )
            db.customFolderDao().upsertFolder(folder)
            val folderTargets = listOf(baseMessages[118], baseMessages[119])
            repository.applyMoveDecisions(
                anchorMessages = folderTargets,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = folder.displayName,
                nowEpochMs = lastTs + minuteMs,
            )
            countingDao.reset()
            repository.deleteCustomFolderAndRules(
                folderId = folder.folderId,
                folderDisplayName = folder.displayName,
                nowEpochMs = lastTs + 2 * minuteMs,
            )
            assertIncrementalDeltaOnly(expectedDeltaCalls = 1)
            assertLedgerMatchesFullRebuild(lastTs + 2 * minuteMs)

            // Over-threshold move (> 100 SMS) -> falls back to full rebuild
            val bulkTargets = baseMessages.take(PassbookIncrementalDeltaCoordinator.MAX_INCREMENTAL_DELTA_SMS + 1)
            countingDao.reset()
            repository.applyMoveDecisions(
                anchorMessages = bulkTargets,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = lastTs + 3 * minuteMs,
            )
            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertLedgerMatchesFullRebuild(lastTs + 3 * minuteMs)
        }

    @Test
    fun `removing paired RRN duplicate or superseded mandate debit falls back to full rebuild with exact parity`() =
        runTest {
            val fixtures = buildLinkedChainFixtures()
            repository.evaluateAndPersistBatch(
                messages = fixtures.allMessages,
                nowEpochMs = baseTime + 28 * hourMs,
                persistDerivedLedger = true,
            )

            // 1. Demote settled debit -> falls back to full rebuild and restores OPEN mandate + ACTIVE reminder
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = fixtures.settledDebitSms,
                targetCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 29 * hourMs,
            )
            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            val restoredMandate =
                db.passbookDao().getTransactionsSnapshot().first { it.sourceSmsId == fixtures.mandateSms.messageId }
            assertEquals(MandateLifecycleStatus.OPEN, restoredMandate.mandateStatus)
            assertEquals(
                ReminderLifecycleState.ACTIVE,
                db
                    .passbookDao()
                    .getRemindersSnapshot()
                    .single()
                    .state,
            )
            assertLedgerMatchesFullRebuild(baseTime + 29 * hourMs)

            // 2. Demote one half of RRN-merged duplicate -> falls back to full rebuild, surviving SMS remains
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = fixtures.dupSms1,
                targetCategory = SmsCategory.PERSONAL,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = baseTime + 30 * hourMs,
            )
            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertLedgerMatchesFullRebuild(baseTime + 30 * hourMs)
        }

    @Test
    fun `adding out-of-order historical mandate falls back to full rebuild with exact parity`() =
        runTest {
            val debit1 = buildDebitSms(1)
            val debit2 = buildDebitSms(2)
            repository.evaluateAndPersistBatch(
                messages = listOf(debit1, debit2),
                nowEpochMs = debit2.timestampEpochMs,
                persistDerivedLedger = true,
            )
            val olderMandate =
                IncomingSms(
                    messageId = "sms:old-mandate",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 01-Nov-2026 " +
                            "for Spotify AutoPay mandate. UMN: sp4821@hdfcbank.",
                    timestampEpochMs = baseTime,
                )
            countingDao.reset()
            repository.applyMoveDecision(
                anchorSms = olderMandate,
                targetCategory = SmsCategory.TRANSACTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = debit2.timestampEpochMs + minuteMs,
            )
            assertEquals(1, countingDao.fullSnapshotCalls.get())
            assertEquals(1, countingDao.syncDerivedSnapshotCalls.get())
            assertLedgerMatchesFullRebuild(debit2.timestampEpochMs + minuteMs)
        }

    private suspend fun measureSingleMove(
        sms: IncomingSms,
        targetCategory: SmsCategory,
        nowEpochMs: Long,
    ): Long =
        measureIncrementalStep(nowEpochMs) {
            repository.applyMoveDecision(
                anchorSms = sms,
                targetCategory = targetCategory,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = nowEpochMs,
            )
        }

    private suspend fun measureIncrementalStep(
        nowEpochMs: Long,
        action: suspend () -> Unit,
    ): Long {
        countingDao.reset()
        val elapsedMs = measureTimeMillis { action() }
        assertIncrementalDeltaOnly(expectedDeltaCalls = 1)
        assertLedgerMatchesFullRebuild(nowEpochMs)
        return elapsedMs
    }

    private data class LinkedChainFixtures(
        val mandateSms: IncomingSms,
        val settledDebitSms: IncomingSms,
        val dupSms1: IncomingSms,
        val allMessages: List<IncomingSms>,
    )

    private fun buildLinkedChainFixtures(): LinkedChainFixtures {
        val baseline = buildDebitSms(1)
        val mandateSms =
            IncomingSms(
                messageId = "sms:mandate-chain",
                sender = "AX-HDFCBK-S",
                body =
                    "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 04-Nov-2026 " +
                        "for Netflix AutoPay mandate. UMN: nf4821@hdfcbank.",
                timestampEpochMs = baseTime + 2 * hourMs,
            )
        val settledDebitSms =
            IncomingSms(
                messageId = "sms:debit-chain",
                sender = "AX-HDFCBK-S",
                body =
                    "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI. " +
                        "UPI Ref 634011229301. Avl Bal: INR 41,500.00.",
                timestampEpochMs = baseTime + 26 * hourMs,
            )
        val dupSms1 =
            IncomingSms(
                messageId = "sms:rrn-dup-1",
                sender = "AX-HDFCBK-S",
                body = "INR 250.00 debited from HDFC Bank A/c XX4821 to Cafe via UPI. UPI Ref 777000111222.",
                timestampEpochMs = baseTime + 27 * hourMs,
            )
        val dupSms2 =
            IncomingSms(
                messageId = "sms:rrn-dup-2",
                sender = "AX-HDFCBK-S",
                body =
                    "INR 250.00 debited from HDFC Bank A/c XX4821 to Cafe via UPI. " +
                        "UPI Ref 777000111222. Avl Bal: INR 41,250.00.",
                timestampEpochMs = baseTime + 27 * hourMs + 5_000L,
            )
        return LinkedChainFixtures(
            mandateSms = mandateSms,
            settledDebitSms = settledDebitSms,
            dupSms1 = dupSms1,
            allMessages = listOf(baseline, mandateSms, settledDebitSms, dupSms1, dupSms2),
        )
    }

    private fun buildDebitSms(
        idx: Int,
        sender: String = "AX-HDFCBK-S",
        accountLast4: String = (4821 + (idx % 5)).toString(),
        merchant: String = "Merchant${idx % 10}",
    ): IncomingSms {
        val amountRupees = 100 + (idx % 900)
        val balanceRupees = 100_000 - (idx % 5_000)
        val rrn = (634_000_000_000L + idx).toString()
        return IncomingSms(
            messageId = "sms:bench-$idx",
            sender = sender,
            body =
                "INR $amountRupees.00 debited from HDFC Bank A/c XX$accountLast4 to $merchant via UPI. " +
                    "UPI Ref $rrn. Avl Bal: INR $balanceRupees.00.",
            timestampEpochMs = baseTime + idx * minuteMs,
        )
    }

    private suspend fun measureFullRebuildMillis(nowEpochMs: Long): Long {
        val engine = PassbookLedgerEngine()
        return measureTimeMillis {
            val messages = passbookRepository.getFinancialEligibleMessagesSnapshot()
            val overrides = passbookRepository.getUserOverridesSnapshot()
            val accounts = passbookRepository.getAccountsSnapshot()
            val refTime = messages.maxOfOrNull { it.timestampEpochMillis } ?: nowEpochMs
            val summary =
                engine.processCorpus(
                    messages = messages,
                    userOverrides = overrides,
                    referenceTimeEpochMillis = refTime,
                    alreadyGated = true,
                    persistedAccounts = accounts,
                )
            passbookRepository.persistDerivedLedgerOnly(
                summary = summary,
                nowMillis = nowEpochMs,
                clearExistingDerived = true,
                pruneHiddenSuppressed = false,
            )
        }
    }

    private fun assertIncrementalDeltaOnly(expectedDeltaCalls: Int) {
        assertEquals(0, countingDao.fullSnapshotCalls.get())
        assertEquals(0, countingDao.syncDerivedSnapshotCalls.get())
        assertEquals(expectedDeltaCalls, countingDao.syncDerivedDeltaCalls.get())
    }

    private suspend fun assertLedgerMatchesFullRebuild(nowEpochMs: Long) {
        val rawDao = db.passbookDao()
        val actualTxns = rawDao.getTransactionsSnapshot().map { it.toDomain() }.sortedBy { it.id }
        val actualAccounts = rawDao.getAccountsSnapshot().map { it.toDomain() }.sortedBy { it.accountId }
        val actualReminders = rawDao.getRemindersSnapshot().map { it.toDomain() }.sortedBy { it.reminderId }

        val rawRepo = OfflinePassbookRepository(rawDao)
        val messages = rawRepo.getFinancialEligibleMessagesSnapshot()
        val overrides = rawRepo.getUserOverridesSnapshot()
        val refTime = messages.maxOfOrNull { it.timestampEpochMillis } ?: nowEpochMs
        val expectedSummary =
            PassbookLedgerEngine().processCorpus(
                messages = messages,
                userOverrides = overrides,
                referenceTimeEpochMillis = refTime,
                alreadyGated = true,
                persistedAccounts = actualAccounts,
            )
        val expectedTxns: List<FinancialTransaction> = expectedSummary.allTransactions.sortedBy { it.id }
        val expectedAccounts: List<FinancialAccountRef> = expectedSummary.accounts.sortedBy { it.accountId }
        val expectedReminders: List<SmartReminderItem> = expectedSummary.syncedReminders.sortedBy { it.reminderId }

        assertEquals(expectedTxns, actualTxns)
        assertEquals(expectedAccounts, actualAccounts)
        assertEquals(expectedReminders, actualReminders)
    }

    private class CountingPassbookDao(
        private val delegate: PassbookDao,
    ) : PassbookDao by delegate {
        val fullSnapshotCalls = AtomicInteger(0)
        val syncDerivedSnapshotCalls = AtomicInteger(0)
        val syncDerivedDeltaCalls = AtomicInteger(0)

        fun reset() {
            fullSnapshotCalls.set(0)
            syncDerivedSnapshotCalls.set(0)
            syncDerivedDeltaCalls.set(0)
        }

        override suspend fun getFinancialEligibleMessagesSnapshot(): List<SmsMessageMetaEntity> {
            fullSnapshotCalls.incrementAndGet()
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
