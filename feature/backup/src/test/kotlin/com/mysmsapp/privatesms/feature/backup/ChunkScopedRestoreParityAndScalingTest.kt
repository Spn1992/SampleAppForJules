package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.database.Cursor
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PassbookIouEntryEntity
import com.mysmsapp.privatesms.core.database.PassbookSavingsGoalEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmartReminderEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportEntity
import com.mysmsapp.privatesms.core.database.Trai1909ReportStatus
import com.mysmsapp.privatesms.core.database.UserTransactionOverrideEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChunkScopedRestoreParityAndScalingTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var readCounter: RowReadCounter
    private lateinit var store: PersistentSmsRestoreStore
    private val nowMillis = 1_765_000_000_000L

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        readCounter = RowReadCounter()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .openHelperFactory(RowCountingOpenHelperFactory(FrameworkSQLiteOpenHelperFactory(), readCounter))
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
        store =
            PersistentSmsRestoreStore(
                context = application,
                databaseProvider = Provider { database },
                smsRoleController = AlwaysDefaultSmsRoleController,
                logger = PrivacySafeLogger(),
                dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            )
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
    }

    @Test
    fun `newer-local-wins timestamps and within-chunk and cross-chunk duplicate keys preserve parity`() =
        runTest {
            database.passbookDao().upsertUserOverrides(
                listOf(
                    UserTransactionOverrideEntity(
                        transactionId = "tx-local-newer",
                        overriddenState = FinancialTransactionState.INTERNAL_TRANSFER,
                        overriddenMerchantName = "LocalNewer",
                        updatedAtEpochMillis = nowMillis + 50_000L,
                    ),
                ),
            )
            val chunk1 =
                listOf(
                    PassbookTransactionOverrideBackupRecord("tx-local-newer", "POSTED_EXPENSE", "StaleBackup", nowMillis + 10_000L),
                    PassbookTransactionOverrideBackupRecord("tx-dup", "POSTED_EXPENSE", "NewerInChunk", nowMillis + 30_000L),
                    PassbookTransactionOverrideBackupRecord("tx-dup", "POSTED_EXPENSE", "OlderInChunk", nowMillis + 20_000L),
                )
            val chunk2 =
                listOf(
                    PassbookTransactionOverrideBackupRecord("tx-dup", "POSTED_EXPENSE", "StaleCrossChunk", nowMillis + 25_000L),
                    PassbookTransactionOverrideBackupRecord("tx-dup", "POSTED_EXPENSE", "NewerCrossChunk", nowMillis + 40_000L),
                )

            assertEquals(1, store.restorePassbookTransactionOverridesBatch(chunk1) { null })
            assertEquals(1, store.restorePassbookTransactionOverridesBatch(chunk2) { null })

            val byId = database.passbookDao().getOverridesSnapshot().associateBy { it.transactionId }
            assertEquals("LocalNewer", byId["tx-local-newer"]?.overriddenMerchantName)
            assertEquals("NewerCrossChunk", byId["tx-dup"]?.overriddenMerchantName)
        }

    @Test
    fun `trai 1909 acknowledged protection preserves parity`() =
        runTest {
            database.trai1909ReportDao().upsert(
                Trai1909ReportEntity(
                    reportId = "rep-ack",
                    senderAddress = "AD-SPAM",
                    normalizedSender = "ad-spam",
                    complaintExcerpt = "Spam",
                    dispatchedPayload = "Payload",
                    status = Trai1909ReportStatus.ACKNOWLEDGED.name,
                    carrierReferenceId = "CARRIER-999",
                    createdAtEpochMillis = nowMillis - 10_000L,
                    updatedAtEpochMillis = nowMillis,
                    acknowledgedAtEpochMillis = nowMillis,
                ),
            )
            val traiRestored =
                store.restoreTrai1909ReportsBatch(
                    listOf(
                        Trai1909ReportBackupRecord(
                            reportId = "rep-ack",
                            senderAddress = "AD-SPAM",
                            normalizedSender = "ad-spam",
                            complaintExcerpt = "Downgrade attempt",
                            dispatchedPayload = "Payload",
                            status = Trai1909ReportStatus.QUEUED.name,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis + 99_000L,
                        ),
                    ),
                )
            assertEquals(0, traiRestored)
            assertEquals(Trai1909ReportStatus.ACKNOWLEDGED.name, database.trai1909ReportDao().getById("rep-ack")?.status)
        }

    @Test
    fun `smart reminder linkedTransactionId remapping preserves dual-key deduplication parity`() =
        runTest {
            val persistedLinkedTxId =
                CanonicalMessageIdCodec.formatTransactionIdForProtocol(
                    originalTransactionId = "txn:sms:999",
                    protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                    newProviderId = 100L,
                )
            database.passbookDao().upsertReminders(
                listOf(
                    SmartReminderEntity(
                        reminderId = "persisted-rem-1",
                        sourceSmsId = "sms:100",
                        linkedTransactionId = persistedLinkedTxId,
                        title = "Old Title",
                        provider = "Netflix",
                        amountPaise = 49_900L,
                        dueAtEpochMillis = nowMillis + 86_400_000L,
                        umnOrMandateRef = null,
                        accountLast4 = "1234",
                        state = ReminderLifecycleState.ACTIVE,
                        createdAt = nowMillis - 5_000L,
                        updatedAt = nowMillis,
                    ),
                ),
            )
            val remRestored =
                store.restorePassbookSmartRemindersBatch(
                    listOf(
                        PassbookSmartReminderBackupRecord(
                            reminderId = "backup-rem-relink",
                            sourceSmsId = "sms:999",
                            linkedTransactionId = "txn:sms:999",
                            title = "Updated Title",
                            provider = "Netflix",
                            amountPaise = 49_900L,
                            dueAtEpochMillis = nowMillis + 86_400_000L,
                            umnOrMandateRef = null,
                            accountLast4 = "1234",
                            state = ReminderLifecycleState.ACTIVE.name,
                            createdAt = nowMillis - 5_000L,
                            updatedAt = nowMillis + 5_000L,
                            sourceMessageFingerprint = "fp-100",
                            protocol = CanonicalMessageIdCodec.PROTOCOL_SMS,
                        ),
                    ),
                ) { fp -> if (fp == "fp-100") 100L else null }
            assertEquals(1, remRestored)
            val allReminders = database.passbookDao().getRemindersSnapshot()
            assertEquals(1, allReminders.size)
            assertEquals("persisted-rem-1", allReminders.first().reminderId)
            assertEquals("Updated Title", allReminders.first().title)
        }

    @Test
    fun `savings goals and IOU redaction and missing parent filtering preserve parity`() =
        runTest {
            val goalRestored =
                store.restorePassbookSavingsGoalsBatch(
                    listOf(
                        PassbookSavingsGoalBackupRecord(
                            goalId = "goal-valid",
                            name = "Emergency Fund 123456789012",
                            targetAmountPaise = 500_000L,
                            createdAtEpochMillis = nowMillis,
                            updatedAtEpochMillis = nowMillis,
                        ),
                    ),
                )
            assertEquals(1, goalRestored)
            val savedGoal = database.passbookSavingsGoalDao().getGoalsByIds(listOf("goal-valid")).single()
            assertFalse(savedGoal.name.contains("123456789012"))

            val contribRestored =
                store.restorePassbookSavingsGoalContributionsBatch(
                    listOf(
                        PassbookSavingsGoalContributionBackupRecord("c-ok", "goal-valid", 5_000L, null, nowMillis, nowMillis, nowMillis),
                        PassbookSavingsGoalContributionBackupRecord(
                            "c-orphan",
                            "goal-missing",
                            5_000L,
                            null,
                            nowMillis,
                            nowMillis,
                            nowMillis,
                        ),
                    ),
                )
            assertEquals(1, contribRestored)
            assertNotNull(database.passbookSavingsGoalDao().getContributionsByIds(listOf("c-ok")).singleOrNull())
            assertNull(database.passbookSavingsGoalDao().getContributionsByIds(listOf("c-orphan")).singleOrNull())
        }

    @Test
    fun `IOU settlement links missing parent filtering preserves parity`() =
        runTest {
            database.passbookIouDao().upsertEntry(
                PassbookIouEntryEntity(
                    iouId = "iou-valid",
                    counterpartyName = "Sam",
                    normalizedCounterpartyKey = "sam",
                    direction = "LENT",
                    principalAmountPaise = 100_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                ),
            )
            val linksRestored =
                store.restorePassbookIouSettlementLinksBatch(
                    listOf(
                        PassbookIouSettlementLinkBackupRecord("s-ok", "iou-valid", null, 20_000L, null, nowMillis, nowMillis, nowMillis),
                        PassbookIouSettlementLinkBackupRecord(
                            "s-orphan",
                            "iou-missing",
                            null,
                            20_000L,
                            null,
                            nowMillis,
                            nowMillis,
                            nowMillis,
                        ),
                    ),
                )
            assertEquals(1, linksRestored)
            assertNotNull(database.passbookIouDao().getSettlementLinksByIds(listOf("s-ok")).singleOrNull())
            assertNull(database.passbookIouDao().getSettlementLinksByIds(listOf("s-orphan")).singleOrNull())
        }

    @Test
    fun `multi-chunk restore scales linearly in rows read as table size grows from 200 to 600 to 1200`() =
        runTest {
            val chunkSize = 200
            val rowsAt200 = measureChunkedRestoreRowsRead(totalRecords = 200, chunkSize = chunkSize)
            database.clearAllTables()
            val rowsAt600 = measureChunkedRestoreRowsRead(totalRecords = 600, chunkSize = chunkSize)
            database.clearAllTables()
            val rowsAt1200 = measureChunkedRestoreRowsRead(totalRecords = 1_200, chunkSize = chunkSize)

            // Under quadratic full-table reloads, restoring 1200 existing records in 6 chunks of 200
            // would read 6 * 1200 = 7200 rows; under chunk-scoped lookups, it reads exactly 1200 rows.
            assertEquals(200, rowsAt200)
            assertEquals(600, rowsAt600)
            assertEquals(1_200, rowsAt1200)
            assertTrue("Expected linear scaling from 600 to 1200 records", rowsAt1200 == rowsAt600 * 2)
        }

    private suspend fun measureChunkedRestoreRowsRead(
        totalRecords: Int,
        chunkSize: Int,
    ): Int {
        database.passbookSavingsGoalDao().upsertGoals(
            (1..totalRecords).map { idx ->
                PassbookSavingsGoalEntity(
                    goalId = "bench-goal-$idx",
                    name = "Goal $idx",
                    targetAmountPaise = 100_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis,
                )
            },
        )
        val incoming =
            (1..totalRecords).map { idx ->
                PassbookSavingsGoalBackupRecord(
                    goalId = "bench-goal-$idx",
                    name = "Goal Updated $idx",
                    targetAmountPaise = 150_000L,
                    createdAtEpochMillis = nowMillis,
                    updatedAtEpochMillis = nowMillis + 10_000L,
                )
            }
        readCounter.reset()
        for (chunk in incoming.chunked(chunkSize)) {
            store.restorePassbookSavingsGoalsBatch(chunk)
        }
        return readCounter.selectRowsRead.get()
    }

    private class RowReadCounter {
        val selectRowsRead = AtomicInteger()

        fun reset() {
            selectRowsRead.set(0)
        }
    }

    private class RowCountingOpenHelperFactory(
        private val delegate: SupportSQLiteOpenHelper.Factory,
        private val counter: RowReadCounter,
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            RowCountingOpenHelper(delegate.create(configuration), counter)
    }

    private class RowCountingOpenHelper(
        private val delegate: SupportSQLiteOpenHelper,
        private val counter: RowReadCounter,
    ) : SupportSQLiteOpenHelper by delegate {
        override val writableDatabase: SupportSQLiteDatabase
            get() = RowCountingDatabase(delegate.writableDatabase, counter)

        override val readableDatabase: SupportSQLiteDatabase
            get() = RowCountingDatabase(delegate.readableDatabase, counter)
    }

    private class RowCountingDatabase(
        private val delegate: SupportSQLiteDatabase,
        private val counter: RowReadCounter,
    ) : SupportSQLiteDatabase by delegate {
        override fun query(query: SupportSQLiteQuery): Cursor {
            val cursor = delegate.query(query)
            if (query.sql.trimStart().startsWith("SELECT", ignoreCase = true) &&
                query.sql.contains("passbook_savings_goals", ignoreCase = true)
            ) {
                counter.selectRowsRead.addAndGet(cursor.count)
            }
            return cursor
        }
    }
}
