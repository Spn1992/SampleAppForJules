package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class RoomV31SecondaryDaoQueryOptimizationTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `EXPLAIN QUERY PLAN on schema v31 reports zero USE TEMP B-TREE across all eight secondary DAO queries`() =
        runTest {
            seedRepresentativeData(db)
            val sqliteDb = db.openHelper.readableDatabase

            // 1a. BoundedMessageQueryDao.getInboxThreadSummariesFirstPage
            val firstPagePlan =
                queryPlanLines(
                    sqliteDb,
                    """
                    SELECT * FROM inbox_thread_summaries
                    ORDER BY timestamp_epoch_ms DESC, thread_key ASC
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf(32),
                )
            assertZeroTempBTree("getInboxThreadSummariesFirstPage", firstPagePlan)
            assertPlanContains(
                "getInboxThreadSummariesFirstPage",
                firstPagePlan,
                "index_inbox_thread_summaries_timestamp_epoch_ms_thread_key",
            )

            // 1b. BoundedMessageQueryDao.getInboxThreadSummariesPageAfterCursor
            val cursorPagePlan =
                queryPlanLines(
                    sqliteDb,
                    """
                    SELECT * FROM inbox_thread_summaries
                    WHERE timestamp_epoch_ms <= ?
                      AND (timestamp_epoch_ms < ? OR thread_key > ?)
                    ORDER BY timestamp_epoch_ms DESC, thread_key ASC
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf(1_760_000_000_000L, 1_760_000_000_000L, "thread_001", 32),
                )
            assertZeroTempBTree("getInboxThreadSummariesPageAfterCursor", cursorPagePlan)
            assertTrue(
                "Expected SEARCH inbox_thread_summaries USING INDEX for cursor page, got:\n${cursorPagePlan.joinToString("\n")}",
                cursorPagePlan.any {
                    it.contains("SEARCH", ignoreCase = true) &&
                        it.contains("inbox_thread_summaries", ignoreCase = true) &&
                        it.contains("USING INDEX index_inbox_thread_summaries_timestamp_epoch_ms_thread_key", ignoreCase = true)
                },
            )

            // 2. PassbookDao.getTransactionsByRrns
            val rrnPlan =
                queryPlanLines(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE rrn IN (?, ?, ?)",
                    arrayOf("RRN001", "RRN002", "RRN003"),
                )
            assertZeroTempBTree("getTransactionsByRrns", rrnPlan)
            assertPlanContains("getTransactionsByRrns", rrnPlan, "index_financial_transactions_rrn")

            // 3. PassbookDao.getTransactionsByAccountIds
            val accountPlan =
                queryPlanLines(
                    sqliteDb,
                    "SELECT * FROM financial_transactions WHERE accountId IN (?, ?)",
                    arrayOf("acct_1", "acct_2"),
                )
            assertZeroTempBTree("getTransactionsByAccountIds", accountPlan)
            assertPlanContains("getTransactionsByAccountIds", accountPlan, "index_financial_transactions_accountId")

            // 4. PassbookDao.getOpenUpcomingMandates
            val openMandatesPlan =
                queryPlanLines(
                    sqliteDb,
                    """
                    SELECT * FROM financial_transactions
                    WHERE state = 'UPCOMING_MANDATE'
                      AND mandateStatus = 'OPEN'
                    ORDER BY occurredAtEpochMillis ASC
                    """.trimIndent(),
                )
            assertZeroTempBTree("getOpenUpcomingMandates", openMandatesPlan)
            assertPlanContains(
                "getOpenUpcomingMandates",
                openMandatesPlan,
                "index_financial_transactions_state_mandateStatus_occurredAtEpochMillis",
            )

            // 5. PassbookDao.getReconcilableUpcomingMandates
            val reconcilableMandatesPlan =
                queryPlanLines(
                    sqliteDb,
                    """
                    SELECT * FROM financial_transactions
                    WHERE state = 'UPCOMING_MANDATE'
                      AND mandateStatus = 'OPEN'
                    UNION ALL
                    SELECT * FROM financial_transactions
                    WHERE state = 'UPCOMING_MANDATE'
                      AND mandateStatus = 'EXPIRED'
                      AND supersededByTransactionId IS NULL
                    ORDER BY occurredAtEpochMillis ASC
                    """.trimIndent(),
                )
            assertZeroTempBTree("getReconcilableUpcomingMandates", reconcilableMandatesPlan)
            assertPlanContains(
                "getReconcilableUpcomingMandates",
                reconcilableMandatesPlan,
                "index_financial_transactions_state_mandateStatus_occurredAtEpochMillis",
            )

            // 6. ReminderScheduleDao.observeNonDismissedRemindersWithSchedules
            val nonDismissedRemindersPlan = queryPlanLines(sqliteDb, OBSERVE_NON_DISMISSED_REMINDERS_SQL)
            assertZeroTempBTree("observeNonDismissedRemindersWithSchedules", nonDismissedRemindersPlan)
            assertPlanContains("observeNonDismissedRemindersWithSchedules", nonDismissedRemindersPlan, "idx_rem_status_time")

            // 7. ReminderScheduleDao.getOpenBillRemindersWithSchedules
            val openBillsPlan = queryPlanLines(sqliteDb, OPEN_BILL_REMINDERS_SQL)
            assertZeroTempBTree("getOpenBillRemindersWithSchedules", openBillsPlan)
            assertPlanContains("getOpenBillRemindersWithSchedules", openBillsPlan, "idx_rem_status_time")

            // 8. VaultTrashDao.getHiddenMessageMetasPage
            val hiddenMetasPlan =
                queryPlanLines(
                    sqliteDb,
                    """
                    SELECT * FROM message_meta
                    WHERE storage_state = 'VAULT_OWNED'
                      AND message_meta_id > ?
                    UNION ALL
                    SELECT * FROM message_meta
                    WHERE storage_state = 'TRASH_OWNED'
                      AND message_meta_id > ?
                    ORDER BY message_meta_id ASC
                    LIMIT ?
                    """.trimIndent(),
                    arrayOf(0L, 0L, 100),
                )
            assertZeroTempBTree("getHiddenMessageMetasPage", hiddenMetasPlan)
            assertPlanContains(
                "getHiddenMessageMetasPage",
                hiddenMetasPlan,
                "index_message_meta_storage_state_message_meta_id",
            )
            assertPlanContains("getHiddenMessageMetasPage", hiddenMetasPlan, "MERGE (UNION ALL)")
        }

    @Test
    fun `getInboxThreadSummariesPage returns identical rows across equal-timestamp tie-breakers`() =
        runTest {
            val sharedTimestamp = 1_760_000_000_000L
            val seeded =
                listOf(
                    threadSummary("thread_newest", threadId = 1L, timestampMs = sharedTimestamp + 5_000L),
                    threadSummary("thread_c", threadId = 4L, timestampMs = sharedTimestamp),
                    threadSummary("thread_a", threadId = 2L, timestampMs = sharedTimestamp),
                    threadSummary("thread_d", threadId = 5L, timestampMs = sharedTimestamp),
                    threadSummary("thread_b", threadId = 3L, timestampMs = sharedTimestamp),
                    threadSummary("thread_oldest_b", threadId = 7L, timestampMs = sharedTimestamp - 5_000L),
                    threadSummary("thread_oldest_a", threadId = 6L, timestampMs = sharedTimestamp - 5_000L),
                )
            db.inboxThreadSummaryDao().upsertAll(seeded)

            val expectedOrder =
                listOf(
                    "thread_newest",
                    "thread_a",
                    "thread_b",
                    "thread_c",
                    "thread_d",
                    "thread_oldest_a",
                    "thread_oldest_b",
                )

            val collected = mutableListOf<String>()
            var cursorTs: Long? = null
            var cursorKey = ""
            while (true) {
                val page =
                    db.boundedMessageQueryDao().getInboxThreadSummariesPage(
                        cursorTimestampEpochMs = cursorTs,
                        cursorThreadKey = cursorKey,
                        limit = 2,
                    )
                if (page.isEmpty()) break
                collected += page.map { it.threadKey }
                val last = page.last()
                cursorTs = last.timestampEpochMs
                cursorKey = last.threadKey
            }

            assertEquals(expectedOrder, collected)
        }

    @Test
    fun `rewritten UNION ALL DAO queries preserve exact ordering, filtering, and suppression semantics`() =
        runTest {
            seedRepresentativeData(db)

            val reconcilableIds = db.passbookDao().getReconcilableUpcomingMandates().map { it.id }
            assertEquals(listOf("txn_mandate_expired_open", "txn_mandate_open"), reconcilableIds)

            val observed = db.reminderScheduleDao().observeNonDismissedRemindersWithSchedules().first()
            assertEquals(
                listOf("rem_bill_suggested", "rem_bill_active", "rem_completed"),
                observed.map { it.reminder.reminderId },
            )
            assertEquals(1, observed.first { it.reminder.reminderId == "rem_bill_active" }.schedules.size)

            val openBills = db.reminderScheduleDao().getOpenBillRemindersWithSchedules()
            assertEquals(
                listOf("rem_bill_suggested", "rem_bill_active"),
                openBills.map { it.reminder.reminderId },
            )

            val page1 = db.vaultTrashDao().getHiddenMessageMetasPage(afterMessageMetaId = 0L, limit = 2)
            assertEquals(2, page1.size)
            assertTrue(page1[0].messageMetaId < page1[1].messageMetaId)
            val page2 = db.vaultTrashDao().getHiddenMessageMetasPage(afterMessageMetaId = page1.last().messageMetaId, limit = 2)
            assertEquals(2, page2.size)
            assertTrue(page1.last().messageMetaId < page2.first().messageMetaId)
            val allHidden = page1 + page2
            assertTrue(
                allHidden.all {
                    it.storageState == MessageStorageState.VAULT_OWNED || it.storageState == MessageStorageState.TRASH_OWNED
                },
            )
            assertEquals(allHidden.map { it.messageMetaId }.sorted(), allHidden.map { it.messageMetaId })
        }

    private suspend fun seedRepresentativeData(database: PrivateSmsDatabase) {
        val baseTime = 1_760_000_000_000L
        database.inboxThreadSummaryDao().upsertAll(
            listOf(
                threadSummary("thread_001", 1L, baseTime + 2_000L),
                threadSummary("thread_002", 2L, baseTime + 1_000L),
            ),
        )
        seedPassbookRows(database, baseTime)
        seedVaultAndSuppressionRows(database, baseTime)
        seedReminderRows(database, baseTime)
    }

    private suspend fun seedPassbookRows(
        database: PrivateSmsDatabase,
        baseTime: Long,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity("sms:1", "VM-HDFC", "msg1", baseTime, 0, "FINANCIAL", baseTime, baseTime),
                SmsMessageMetaEntity("sms:2", "VM-HDFC", "msg2", baseTime + 1_000L, 0, "FINANCIAL", baseTime, baseTime),
                SmsMessageMetaEntity("sms:3", "VM-HDFC", "msg3", baseTime + 2_000L, 0, "FINANCIAL", baseTime, baseTime),
                SmsMessageMetaEntity("sms:4", "VM-HDFC", "msg4", baseTime + 3_000L, 0, "FINANCIAL", baseTime, baseTime),
            ),
        )
        database.passbookDao().upsertTransactions(
            listOf(
                sampleTxn(
                    TxnSpec(
                        "txn_mandate_open",
                        "sms:1",
                        FinancialTransactionState.UPCOMING_MANDATE,
                        MandateLifecycleStatus.OPEN,
                        baseTime + 20_000L,
                        "RRN001",
                    ),
                ),
                sampleTxn(
                    TxnSpec(
                        "txn_mandate_expired_open",
                        "sms:2",
                        FinancialTransactionState.UPCOMING_MANDATE,
                        MandateLifecycleStatus.EXPIRED,
                        baseTime + 10_000L,
                        "RRN002",
                    ),
                ),
                sampleTxn(
                    TxnSpec(
                        "txn_mandate_expired_superseded",
                        "sms:3",
                        FinancialTransactionState.UPCOMING_MANDATE,
                        MandateLifecycleStatus.EXPIRED,
                        baseTime + 5_000L,
                        "RRN003",
                        "txn_posted",
                    ),
                ),
                sampleTxn(
                    TxnSpec(
                        "txn_posted",
                        "sms:4",
                        FinancialTransactionState.POSTED_EXPENSE,
                        MandateLifecycleStatus.NONE,
                        baseTime + 30_000L,
                        "RRN004",
                    ),
                ),
            ),
        )
    }

    private suspend fun seedVaultAndSuppressionRows(
        database: PrivateSmsDatabase,
        baseTime: Long,
    ) {
        val entries =
            listOf(
                Triple(90L, 9001L, MessageStorageState.VAULT_OWNED),
                Triple(91L, 9002L, MessageStorageState.TRASH_OWNED),
                Triple(92L, 9003L, MessageStorageState.VAULT_OWNED),
                Triple(93L, 9004L, MessageStorageState.TRASH_OWNED),
                Triple(94L, 9005L, MessageStorageState.PROVIDER_BACKED),
            )
        var suppressedMetaId = 0L
        entries.forEachIndexed { idx, (threadId, providerId, state) ->
            val insertedId =
                database.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = threadId,
                        address = "VM-MSG-$idx",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = providerId,
                        storageState = state,
                        timestampMillis = baseTime + idx * 1_000L,
                        isRead = true,
                        displayTitle = "Msg $idx",
                        previewSummary = "Preview $idx",
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        createdAtMillis = baseTime,
                        updatedAtMillis = baseTime,
                    ),
                )
            if (providerId == 9001L) suppressedMetaId = insertedId
        }
        database.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = suppressedMetaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = 9001L,
                suppressedProviderUri = "content://sms/9001",
                envelopeFingerprint = "fp-9001",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = baseTime,
            ),
        )
    }

    private suspend fun seedReminderRows(
        database: PrivateSmsDatabase,
        baseTime: Long,
    ) {
        database.reminderScheduleDao().upsertReminders(
            listOf(
                sampleReminder("rem_bill_suggested", null, baseTime + 1_000L, "SUGGESTED", 25_000L),
                sampleReminder("rem_bill_active", 9005L, baseTime + 2_000L, "ACTIVE", 50_000L),
                sampleReminder("rem_completed", null, baseTime + 3_000L, "COMPLETED", 10_000L),
                sampleReminder("rem_dismissed", null, baseTime + 500L, "DISMISSED", 10_000L),
                sampleReminder("rem_suppressed_bill", 9001L, baseTime + 1_500L, "ACTIVE", 99_000L),
            ),
        )
        database.reminderScheduleDao().upsertSchedule(
            ReminderScheduleEntity(
                scheduleId = "sched_active_1",
                reminderId = "rem_bill_active",
                triggerEpochMillis = baseTime + 2_000L,
                exactAlarmGranted = true,
                createdAtEpochMillis = baseTime,
                updatedAtEpochMillis = baseTime,
            ),
        )
    }

    private fun sampleReminder(
        id: String,
        sourceMessageId: Long?,
        eventEpochMillis: Long,
        status: String,
        amountPaise: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = sourceMessageId,
            reminderType = "BILL",
            title = "Reminder $id",
            eventEpochMillis = eventEpochMillis,
            amountPaise = amountPaise,
            status = status,
            createdAtEpochMillis = eventEpochMillis,
            updatedAtEpochMillis = eventEpochMillis,
        )

    private fun threadSummary(
        threadKey: String,
        threadId: Long,
        timestampMs: Long,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = threadKey,
            threadId = threadId,
            latestMessageRowId = threadId * 10L,
            latestMessageIsMms = false,
            senderAddress = "+919820100001",
            snippet = "Snippet $threadKey",
            timestampEpochMs = timestampMs,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NONE",
            unreadCount = 0,
            isOtp = false,
            hasAutoPayNotice = false,
            category = "PERSONAL",
            updatedAtEpochMs = timestampMs,
        )

    private data class TxnSpec(
        val id: String,
        val sourceSmsId: String,
        val state: FinancialTransactionState,
        val mandateStatus: MandateLifecycleStatus,
        val occurredAt: Long,
        val rrn: String,
        val supersededBy: String? = null,
    )

    private fun sampleTxn(spec: TxnSpec): FinancialTransactionEntity =
        FinancialTransactionEntity(
            id = spec.id,
            sourceSmsId = spec.sourceSmsId,
            pairedSourceSmsId = null,
            accountId = "acct_1",
            counterpartyAccountId = null,
            institution = "HDFC",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            counterpartyLast4 = null,
            state = spec.state,
            mandateStatus = spec.mandateStatus,
            supersededByTransactionId = spec.supersededBy,
            matchedMandateId = null,
            umnOrMandateRef = null,
            rrn = spec.rrn,
            merchantRaw = "Merchant",
            merchantNormalized = "merchant",
            merchantDisplayName = "Merchant",
            amountPaise = 50_000L,
            maxMandateCapPaise = null,
            scheduledDebitEpochMillis = null,
            occurredAtEpochMillis = spec.occurredAt,
            paymentRail = PaymentRail.UPI,
            direction = TransactionDirection.DEBIT,
            reportedBalanceAfterPaise = null,
            availableLimitAfterPaise = null,
            confidence = 0.95f,
            userOverridden = false,
            createdAt = spec.occurredAt,
            updatedAt = spec.occurredAt,
        )

    private fun queryPlanLines(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        bindArgs: Array<Any> = emptyArray(),
    ): List<String> {
        val lines = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql", bindArgs).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail").takeIf { it >= 0 } ?: (cursor.columnCount - 1)
            while (cursor.moveToNext()) {
                lines += cursor.getString(detailIdx)
            }
        }
        return lines
    }

    private fun assertZeroTempBTree(
        queryName: String,
        planLines: List<String>,
    ) {
        assertFalse(
            "Expected zero USE TEMP B-TREE for $queryName, got:\n${planLines.joinToString("\n")}",
            planLines.any { it.contains("USE TEMP B-TREE", ignoreCase = true) },
        )
    }

    private fun assertPlanContains(
        queryName: String,
        planLines: List<String>,
        expectedToken: String,
    ) {
        assertTrue(
            "Expected '$expectedToken' in plan for $queryName, got:\n${planLines.joinToString("\n")}",
            planLines.any { it.contains(expectedToken, ignoreCase = true) },
        )
    }

    companion object {
        private const val REMINDER_NOT_SUPPRESSED_SQL =
            """
            (
                r.source_message_id IS NULL
                OR (
                    NOT EXISTS (
                        SELECT 1 FROM suppression_tombstone st
                        WHERE st.protocol = 'SMS'
                          AND st.suppressed_provider_id = r.source_message_id
                          AND st.ownership_state IN ('VAULT_OWNED', 'TRASH_OWNED')
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM message_meta mm
                        WHERE mm.protocol = 'SMS'
                          AND mm.provider_message_id = r.source_message_id
                          AND mm.storage_state != 'PROVIDER_BACKED'
                    )
                )
            )
            """

        private val OBSERVE_NON_DISMISSED_REMINDERS_SQL =
            """
            SELECT r.* FROM reminders r WHERE r.status = 'SUGGESTED' AND $REMINDER_NOT_SUPPRESSED_SQL
            UNION ALL
            SELECT r.* FROM reminders r WHERE r.status = 'ACTIVE' AND $REMINDER_NOT_SUPPRESSED_SQL
            UNION ALL
            SELECT r.* FROM reminders r WHERE r.status = 'COMPLETED' AND $REMINDER_NOT_SUPPRESSED_SQL
            ORDER BY event_epoch_millis ASC
            """.trimIndent()

        private val OPEN_BILL_REMINDERS_SQL =
            """
            SELECT r.* FROM reminders r
            WHERE r.status = 'ACTIVE' AND r.reminder_type = 'BILL'
              AND r.amount_paise IS NOT NULL AND r.amount_paise > 0
              AND $REMINDER_NOT_SUPPRESSED_SQL
            UNION ALL
            SELECT r.* FROM reminders r
            WHERE r.status = 'SUGGESTED' AND r.reminder_type = 'BILL'
              AND r.amount_paise IS NOT NULL AND r.amount_paise > 0
              AND $REMINDER_NOT_SUPPRESSED_SQL
            ORDER BY event_epoch_millis ASC
            """.trimIndent()
    }
}
