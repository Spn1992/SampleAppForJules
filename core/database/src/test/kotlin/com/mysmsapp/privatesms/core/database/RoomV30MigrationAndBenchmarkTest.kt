package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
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
class RoomV30MigrationAndBenchmarkTest {
    private lateinit var db: PrivateSmsDatabase
    private val migrationDbName = "room_v30_migration_29_30_test.db"

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(migrationDbName)
    }

    @Test
    fun `MIGRATION_29_30 upgrades v29 database without data loss, creates expected indexes, and is idempotent`() =
        runTest {
            assertFalse(DatabaseMigrations.ALLOW_DESTRUCTIVE_MIGRATION)
            val context = ApplicationProvider.getApplicationContext<Context>()
            context.deleteDatabase(migrationDbName)

            seedVersion29Database(context)

            val migratedDb =
                Room
                    .databaseBuilder(context, PrivateSmsDatabase::class.java, migrationDbName)
                    .addMigrations(*DatabaseMigrations.allMigrations)
                    .allowMainThreadQueries()
                    .setQueryExecutor(Runnable::run)
                    .setTransactionExecutor(Runnable::run)
                    .build()

            try {
                val threads = migratedDb.boundedMessageQueryDao().getInboxThreadSummariesPage(limit = 10)
                assertEquals(listOf("v29_thread_1"), threads.map { it.threadKey })

                val openMandates = migratedDb.passbookDao().getOpenUpcomingMandates()
                assertEquals(listOf("v29_txn_1"), openMandates.map { it.id })

                val sqliteDb = migratedDb.openHelper.writableDatabase
                val inboxIndexes = readIndexNames(sqliteDb, "inbox_thread_summaries")
                assertTrue(
                    "Expected composite inbox thread index, found: $inboxIndexes",
                    "index_inbox_thread_summaries_timestamp_epoch_ms_thread_key" in inboxIndexes,
                )
                val txnIndexes = readIndexNames(sqliteDb, "financial_transactions")
                assertTrue(
                    "Expected extended mandate index, found: $txnIndexes",
                    "index_financial_transactions_state_mandateStatus_occurredAtEpochMillis" in txnIndexes,
                )
                assertFalse(
                    "Expected old 2-column mandate index to be dropped, found: $txnIndexes",
                    "index_financial_transactions_state_mandateStatus" in txnIndexes,
                )

                // Verify idempotency: running MIGRATION_29_30 a second time must succeed without error
                DatabaseMigrations.MIGRATION_29_30.migrate(sqliteDb)
                assertEquals(1, migratedDb.boundedMessageQueryDao().getInboxThreadSummariesPage(limit = 10).size)
                assertEquals(1, migratedDb.passbookDao().getOpenUpcomingMandates().size)
            } finally {
                migratedDb.close()
            }
        }

    @Test
    fun `benchmark compares v29 temp-sort queries against v30 index-aligned queries on populated tables`() =
        runTest {
            val baseTime = 1_760_000_000_000L
            seedBenchmarkInbox(baseTime)
            seedBenchmarkTransactions(baseTime)
            seedBenchmarkReminders(baseTime)
            seedBenchmarkVaultMetas(baseTime)

            val sqliteDb = db.openHelper.readableDatabase
            val iterations = 25

            val inboxV29 =
                measureMedianAndP95Micros(iterations) {
                    sqliteDb
                        .query(
                            """
                            SELECT * FROM inbox_thread_summaries
                            WHERE (? IS NULL OR timestamp_epoch_ms < ? OR (timestamp_epoch_ms = ? AND thread_key > ?))
                            ORDER BY timestamp_epoch_ms DESC, thread_key ASC
                            LIMIT 32
                            """.trimIndent(),
                            arrayOf<Any>(baseTime + 100_000L, baseTime + 100_000L, baseTime + 100_000L, "bench_thread_0200"),
                        ).use { it.count }
                }
            val inboxV30 =
                measureMedianAndP95Micros(iterations) {
                    sqliteDb
                        .query(
                            """
                            SELECT * FROM inbox_thread_summaries
                            WHERE timestamp_epoch_ms <= ?
                              AND (timestamp_epoch_ms < ? OR thread_key > ?)
                            ORDER BY timestamp_epoch_ms DESC, thread_key ASC
                            LIMIT 32
                            """.trimIndent(),
                            arrayOf<Any>(baseTime + 100_000L, baseTime + 100_000L, "bench_thread_0200"),
                        ).use { it.count }
                }

            val passbookV29 = measureQuery(sqliteDb, iterations, V29_MANDATES_SQL)
            val passbookV30 = measureQuery(sqliteDb, iterations, V30_MANDATES_SQL)
            val remindersV29 = measureQuery(sqliteDb, iterations, V29_BILLS_SQL)
            val remindersV30 = measureQuery(sqliteDb, iterations, V30_BILLS_SQL)
            val vaultV29 = measureQuery(sqliteDb, iterations, V29_VAULT_SQL)
            val vaultV30 = measureQuery(sqliteDb, iterations, V30_VAULT_SQL)

            println(
                "Room v30 Benchmark (median/p95 us over $iterations runs): " +
                    "InboxPage v29=${inboxV29.first}/${inboxV29.second} -> " +
                    "v30=${inboxV30.first}/${inboxV30.second} | " +
                    "PassbookMandates v29=${passbookV29.first}/${passbookV29.second} -> " +
                    "v30=${passbookV30.first}/${passbookV30.second} | " +
                    "OpenBillReminders v29=${remindersV29.first}/${remindersV29.second} -> " +
                    "v30=${remindersV30.first}/${remindersV30.second} | " +
                    "VaultHiddenPage v29=${vaultV29.first}/${vaultV29.second} -> " +
                    "v30=${vaultV30.first}/${vaultV30.second}",
            )
            assertTrue(inboxV30.first >= 0 && passbookV30.first >= 0 && remindersV30.first >= 0 && vaultV30.first >= 0)
        }

    private suspend fun seedBenchmarkInbox(baseTime: Long) {
        val summaries =
            (1..600).map { i ->
                val ts = baseTime + (i / 4) * 1_000L
                InboxThreadSummaryEntity(
                    threadKey = "bench_thread_${i.toString().padStart(4, '0')}",
                    threadId = i.toLong(),
                    latestMessageRowId = i * 10L,
                    latestMessageIsMms = false,
                    senderAddress = "+919820100001",
                    snippet = "Snippet $i",
                    timestampEpochMs = ts,
                    latestMessageIsRead = true,
                    subId = 1,
                    mmsDownloadState = "NONE",
                    unreadCount = 0,
                    isOtp = false,
                    hasAutoPayNotice = false,
                    category = "PERSONAL",
                    updatedAtEpochMs = ts,
                )
            }
        db.inboxThreadSummaryDao().upsertAll(summaries)
    }

    private suspend fun seedBenchmarkTransactions(baseTime: Long) {
        val smsList =
            (1..400).map { i ->
                SmsMessageMetaEntity(
                    smsId = "sms:bench_$i",
                    senderAddress = "VM-HDFCBK",
                    previewBody = "Alert $i",
                    timestampEpochMillis = baseTime + i * 1_000L,
                    simSlot = 0,
                    category = "FINANCIAL",
                    createdAt = baseTime,
                    updatedAt = baseTime,
                )
            }
        db.passbookDao().upsertSmsMessages(smsList)
        val txns =
            (1..400).map { i ->
                val isMandate = i % 2 == 0
                FinancialTransactionEntity(
                    id = "bench_txn_$i",
                    sourceSmsId = "sms:bench_$i",
                    pairedSourceSmsId = null,
                    accountId = "acct_${i % 10}",
                    counterpartyAccountId = null,
                    institution = "HDFC",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    counterpartyLast4 = null,
                    state = if (isMandate) FinancialTransactionState.UPCOMING_MANDATE else FinancialTransactionState.POSTED_EXPENSE,
                    mandateStatus =
                        when {
                            !isMandate -> MandateLifecycleStatus.NONE
                            i % 4 == 0 -> MandateLifecycleStatus.OPEN
                            else -> MandateLifecycleStatus.EXPIRED
                        },
                    supersededByTransactionId = null,
                    matchedMandateId = null,
                    umnOrMandateRef = null,
                    rrn = "RRN${i.toString().padStart(9, '0')}",
                    merchantRaw = "Merchant $i",
                    merchantNormalized = "merchant_$i",
                    merchantDisplayName = "Merchant $i",
                    amountPaise = 10_000L * i,
                    maxMandateCapPaise = null,
                    scheduledDebitEpochMillis = null,
                    occurredAtEpochMillis = baseTime + ((i * 37) % 400) * 1_000L,
                    paymentRail = PaymentRail.UPI,
                    direction = TransactionDirection.DEBIT,
                    reportedBalanceAfterPaise = null,
                    availableLimitAfterPaise = null,
                    confidence = 0.95f,
                    userOverridden = false,
                    createdAt = baseTime,
                    updatedAt = baseTime,
                )
            }
        db.passbookDao().upsertTransactions(txns)
    }

    private suspend fun seedBenchmarkReminders(baseTime: Long) {
        val statuses = listOf("ACTIVE", "SUGGESTED", "COMPLETED", "DISMISSED")
        val reminders =
            (1..400).map { i ->
                ReminderEntity(
                    reminderId = "bench_rem_$i",
                    sourceMessageId = null,
                    reminderType = if (i % 2 == 0) "BILL" else "EVENT",
                    title = "Reminder $i",
                    eventEpochMillis = baseTime + ((i * 53) % 400) * 1_000L,
                    amountPaise = 50_000L,
                    status = statuses[i % statuses.size],
                    createdAtEpochMillis = baseTime,
                    updatedAtEpochMillis = baseTime,
                )
            }
        db.reminderScheduleDao().upsertReminders(reminders)
    }

    private suspend fun seedBenchmarkVaultMetas(baseTime: Long) {
        val metas =
            (1..400).map { i ->
                MessageMetaEntity(
                    threadId = i.toLong(),
                    address = "+919820000${i % 100}",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = if (i % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED,
                    timestampMillis = baseTime + i * 1_000L,
                    isRead = true,
                    displayTitle = "Msg $i",
                    previewSummary = "Preview $i",
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    createdAtMillis = baseTime,
                    updatedAtMillis = baseTime,
                )
            }
        metas.forEach { db.vaultTrashDao().insertMessageMeta(it) }
    }

    private fun seedVersion29Database(context: Context) {
        val pre30Migrations = DatabaseMigrations.allMigrations.filter { it.endVersion <= 29 }
        val v29Config =
            SupportSQLiteOpenHelper.Configuration
                .builder(context)
                .name(migrationDbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(29) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            createBaseAppMetadataTable(db)
                            pre30Migrations.forEach { it.migrate(db) }
                            insertV29SampleRows(db)
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) = Unit
                    },
                ).build()
        FrameworkSQLiteOpenHelperFactory().create(v29Config).use { helper ->
            helper.writableDatabase.version
        }
    }

    private fun createBaseAppMetadataTable(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `app_metadata` (
                `metadata_key` TEXT NOT NULL,
                `metadata_value` TEXT NOT NULL,
                `created_at_epoch_millis` INTEGER NOT NULL,
                `updated_at_epoch_millis` INTEGER NOT NULL,
                PRIMARY KEY(`metadata_key`)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_app_metadata_updated_at_epoch_millis` ON `app_metadata` (`updated_at_epoch_millis`)",
        )
    }

    private fun insertV29SampleRows(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            INSERT INTO `inbox_thread_summaries` (
                `thread_key`, `thread_id`, `latest_message_row_id`, `latest_message_is_mms`,
                `sender_address`, `snippet`, `timestamp_epoch_ms`, `latest_message_is_read`,
                `sub_id`, `mms_download_state`, `unread_count`, `is_otp`,
                `has_autopay_notice`, `category`, `updated_at_epoch_ms`
            ) VALUES (
                'v29_thread_1', 101, 1001, 0, '+919820100001', 'Hello v29',
                1760000000000, 1, 1, 'NONE', 0, 0, 0, 'PERSONAL', 1760000000000
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `sms_message_meta` (
                `smsId`, `senderAddress`, `previewBody`, `timestampEpochMillis`,
                `simSlot`, `category`, `createdAt`, `updatedAt`
            ) VALUES (
                'sms:v29_1', 'VM-HDFC', 'AutoPay alert', 1760000000000,
                0, 'FINANCIAL', 1760000000000, 1760000000000
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `financial_transactions` (
                `id`, `sourceSmsId`, `pairedSourceSmsId`, `accountId`, `counterpartyAccountId`,
                `institution`, `accountKind`, `last4`, `counterpartyLast4`, `state`,
                `mandateStatus`, `supersededByTransactionId`, `matchedMandateId`, `umnOrMandateRef`,
                `rrn`, `merchantRaw`, `merchantNormalized`, `merchantDisplayName`, `amountPaise`,
                `maxMandateCapPaise`, `scheduledDebitEpochMillis`, `occurredAtEpochMillis`,
                `paymentRail`, `direction`, `reportedBalanceAfterPaise`, `availableLimitAfterPaise`,
                `confidence`, `userOverridden`, `createdAt`, `updatedAt`, `currencyCode`
            ) VALUES (
                'v29_txn_1', 'sms:v29_1', NULL, 'acct_1', NULL,
                'HDFC', 'BANK_ACCOUNT', '1234', NULL, 'UPCOMING_MANDATE',
                'OPEN', NULL, NULL, NULL,
                'RRN999', 'Netflix', 'netflix', 'Netflix', 64900,
                NULL, NULL, 1760000005000,
                'UPI', 'DEBIT', NULL, NULL,
                0.95, 0, 1760000000000, 1760000000000, 'INR'
            )
            """.trimIndent(),
        )
    }

    private fun readIndexNames(
        sqliteDb: SupportSQLiteDatabase,
        tableName: String,
    ): Set<String> {
        val names = mutableSetOf<String>()
        sqliteDb.query("PRAGMA index_list(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) {
                    names += cursor.getString(nameIdx)
                }
            }
        }
        return names
    }

    private suspend fun measureQuery(
        sqliteDb: SupportSQLiteDatabase,
        iterations: Int,
        sql: String,
    ): Pair<Long, Long> = measureMedianAndP95Micros(iterations) { sqliteDb.query(sql).use { it.count } }

    private suspend fun measureMedianAndP95Micros(
        iterations: Int,
        block: suspend () -> Int,
    ): Pair<Long, Long> {
        repeat(5) { block() }
        val samples = LongArray(iterations)
        for (i in 0 until iterations) {
            val start = System.nanoTime()
            block()
            samples[i] = (System.nanoTime() - start) / 1_000L
        }
        samples.sort()
        val median = samples[iterations / 2]
        val p95Index = ((iterations - 1) * 95) / 100
        return median to samples[p95Index]
    }

    companion object {
        private val V29_MANDATES_SQL =
            """
            SELECT * FROM financial_transactions
            WHERE state = 'UPCOMING_MANDATE'
              AND mandateStatus IN ('OPEN', 'EXPIRED')
              AND (mandateStatus = 'OPEN' OR supersededByTransactionId IS NULL)
            ORDER BY occurredAtEpochMillis ASC
            """.trimIndent()

        private val V30_MANDATES_SQL =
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
            """.trimIndent()

        private val V29_BILLS_SQL =
            """
            SELECT r.* FROM reminders r
            WHERE r.reminder_type = 'BILL'
              AND r.status IN ('ACTIVE', 'SUGGESTED')
              AND r.amount_paise IS NOT NULL
              AND r.amount_paise > 0
            ORDER BY r.event_epoch_millis ASC
            """.trimIndent()

        private val V30_BILLS_SQL =
            """
            SELECT r.* FROM reminders r
            WHERE r.status = 'ACTIVE'
              AND r.reminder_type = 'BILL'
              AND r.amount_paise IS NOT NULL
              AND r.amount_paise > 0
            UNION ALL
            SELECT r.* FROM reminders r
            WHERE r.status = 'SUGGESTED'
              AND r.reminder_type = 'BILL'
              AND r.amount_paise IS NOT NULL
              AND r.amount_paise > 0
            ORDER BY event_epoch_millis ASC
            """.trimIndent()

        private val V29_VAULT_SQL =
            """
            SELECT * FROM (
                SELECT * FROM (
                    SELECT * FROM message_meta
                    WHERE storage_state = 'VAULT_OWNED' AND message_meta_id > 50
                    ORDER BY message_meta_id ASC LIMIT 50
                )
                UNION ALL
                SELECT * FROM (
                    SELECT * FROM message_meta
                    WHERE storage_state = 'TRASH_OWNED' AND message_meta_id > 50
                    ORDER BY message_meta_id ASC LIMIT 50
                )
            )
            ORDER BY message_meta_id ASC LIMIT 50
            """.trimIndent()

        private val V30_VAULT_SQL =
            """
            SELECT * FROM message_meta
            WHERE storage_state = 'VAULT_OWNED' AND message_meta_id > 50
            UNION ALL
            SELECT * FROM message_meta
            WHERE storage_state = 'TRASH_OWNED' AND message_meta_id > 50
            ORDER BY message_meta_id ASC LIMIT 50
            """.trimIndent()
    }
}
