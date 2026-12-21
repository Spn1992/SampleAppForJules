package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN18BulkInboxAndReminderDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `InboxThreadSummaryDao updateUnreadCounts updates all targets in one transaction`() =
        runTest {
            val now = 1_765_500_000_000L
            val entities =
                (1..15).map { idx ->
                    InboxThreadSummaryEntity(
                        threadKey = "thread:$idx",
                        threadId = idx.toLong(),
                        latestMessageRowId = idx.toLong(),
                        latestMessageIsMms = false,
                        senderAddress = "+919800000${String.format(java.util.Locale.ROOT, "%03d", idx)}",
                        snippet = "Message #$idx",
                        timestampEpochMs = now - idx * 1_000L,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = MmsDownloadState.NOT_APPLICABLE.name,
                        unreadCount = 3,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = SmsCategory.PERSONAL.name,
                        updatedAtEpochMs = now - 10_000L,
                        customFolderName = null,
                    )
                }
            db.inboxThreadSummaryDao().upsertAll(entities)

            val updates = (1..10).map { idx -> "thread:$idx" to 0 }
            db.inboxThreadSummaryDao().updateUnreadCounts(updates, updatedAtEpochMs = now)

            val byKey = db.inboxThreadSummaryDao().getAll().associateBy { it.threadKey }
            for (idx in 1..10) {
                assertEquals(0, byKey.getValue("thread:$idx").unreadCount)
                assertEquals(true, byKey.getValue("thread:$idx").latestMessageIsRead)
                assertEquals(now, byKey.getValue("thread:$idx").updatedAtEpochMs)
            }
            for (idx in 11..15) {
                assertEquals(3, byKey.getValue("thread:$idx").unreadCount)
            }
        }

    @Test
    fun `ScopedInboxRepository applyMoveDecisions persists bulk JUST_THIS_MESSAGE and SIMILAR_MESSAGES atomically`() =
        runTest {
            val now = 1_765_500_000_000L
            val messages =
                (1..25).map { idx ->
                    IncomingSms(
                        messageId = "sms:bulk-$idx",
                        sender = "VM-PROMO$idx-P",
                        body = "Special discount #$idx on order above Rs. 500",
                        timestampEpochMs = now + idx * 1_000L,
                    )
                }

            val justThisRules =
                repository.applyMoveDecisions(
                    anchorMessages = messages,
                    targetCategory = SmsCategory.PROMOTIONS,
                    scope = RuleScope.JUST_THIS_MESSAGE,
                    nowEpochMs = now,
                )
            assertTrue(justThisRules.isEmpty())
            assertEquals(
                25,
                db.singleMessageOverrideDao().getByMessageIds(messages.map { it.messageId }).size,
            )

            // Now apply scoped move for all 25 messages -> should upsert rules and clear old single-message overrides
            val scopedRules =
                repository.applyMoveDecisions(
                    anchorMessages = messages,
                    targetCategory = SmsCategory.CUSTOM_FOLDER,
                    scope = RuleScope.SIMILAR_MESSAGES,
                    customFolderName = "Shopping",
                    nowEpochMs = now + 5_000L,
                )
            assertEquals(25, scopedRules.size)
            assertEquals(25, db.scopedMoveRuleDao().getAllRules().size)
            assertTrue(
                db.singleMessageOverrideDao().getByMessageIds(messages.map { it.messageId }).isEmpty(),
            )
        }

    @Test
    fun `ReminderScheduleDao chunks lookup and deletion above SQLite 999 bind variable limit`() =
        runTest {
            val now = 1_765_500_000_000L
            val totalCount = 1_200
            val sourceIds = (1L..totalCount.toLong()).toList()
            for (srcId in sourceIds) {
                db.reminderScheduleDao().upsertReminder(
                    ReminderEntity(
                        reminderId = "rem-$srcId",
                        sourceMessageId = srcId,
                        reminderType = ReminderType.BILL.name,
                        title = "Reminder #$srcId",
                        eventEpochMillis = now + srcId * 60_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            }

            val fetched = db.reminderScheduleDao().getRemindersWithSchedulesBySourceMessageIds(sourceIds)
            assertEquals(totalCount, fetched.size)

            db.reminderScheduleDao().deleteRemindersBySourceMessageIds(sourceIds)
            val remaining = db.reminderScheduleDao().getRemindersWithSchedulesBySourceMessageIds(sourceIds)
            assertTrue(remaining.isEmpty())
        }

    @Test
    fun `default persistDerivedLedger false preserves reconciled SUPERSEDED mandates while enriching in-memory`() =
        runTest {
            val baseTime = 1_764_940_000_000L
            val hourMs = 60L * 60L * 1000L
            val mandateSms =
                IncomingSms(
                    messageId = "sms:recon-mandate-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 will be debited from HDFC Bank A/c XX4821 on 10-Dec-2026 " +
                            "for Netflix AutoPay mandate. UMN: nf4821@hdfcbank.",
                    timestampEpochMs = baseTime,
                )
            val settledDebitSms =
                IncomingSms(
                    messageId = "sms:recon-debit-1",
                    sender = "AX-HDFCBK-S",
                    body =
                        "INR 499.00 debited from HDFC Bank A/c XX4821 to Netflix via UPI on 10-Dec-2026. " +
                            "UPI Ref 634011229955. Avl Bal: INR 49,501.00.",
                    timestampEpochMs = baseTime + 6 * hourMs,
                )
            repository.evaluateAndPersistBatch(
                messages = listOf(mandateSms, settledDebitSms),
                nowEpochMs = baseTime + 6 * hourMs,
                persistDerivedLedger = true,
            )
            val beforeTxns = db.passbookDao().getTransactionsSnapshot().associateBy { it.sourceSmsId }
            assertEquals(
                MandateLifecycleStatus.SUPERSEDED,
                beforeTxns.getValue("sms:recon-mandate-1").mandateStatus,
            )
            val beforeReminders = db.passbookDao().getRemindersSnapshot()

            val threadViewEvaluated =
                repository.evaluateAndPersistBatch(
                    messages = listOf(mandateSms),
                    nowEpochMs = baseTime + 12 * hourMs,
                    extractInMemoryTransactions = true,
                )
            assertNotNull(threadViewEvaluated.single().financialTransaction)

            val afterTxns = db.passbookDao().getTransactionsSnapshot().associateBy { it.sourceSmsId }
            assertEquals(
                MandateLifecycleStatus.SUPERSEDED,
                afterTxns.getValue("sms:recon-mandate-1").mandateStatus,
            )
            assertEquals(beforeReminders, db.passbookDao().getRemindersSnapshot())
        }
}
