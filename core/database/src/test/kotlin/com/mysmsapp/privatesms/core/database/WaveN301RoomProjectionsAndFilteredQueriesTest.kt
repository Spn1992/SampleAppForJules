package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
class WaveN301RoomProjectionsAndFilteredQueriesTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cleanupLegacyFiles()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
        cleanupLegacyFiles()
    }

    @Test
    fun getMessageIdTimestampsByStateAndThreadIds_filtersByStateOrdersAndChunksOver500Threads() =
        runTest {
            val dao = db.vaultTrashDao()
            val totalThreads = 620
            val expectedVault = LinkedHashSet<MessageIdTimestampProjection>(totalThreads / 2)
            val expectedTrash = LinkedHashSet<MessageIdTimestampProjection>(totalThreads / 2)
            repeat(totalThreads) { idx ->
                val threadId = idx + 1L
                val state = if (idx % 2 == 0) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
                // Reverse timestamps so ORDER BY timestamp_millis ASC, message_meta_id ASC is verified.
                val timestampMillis = 1_760_000_000_000L + (totalThreads - idx)
                val insertedId =
                    dao.insertMessageMeta(
                        sampleMessageMeta(threadId = threadId, state = state, timestampMillis = timestampMillis),
                    )
                val projection = MessageIdTimestampProjection(messageMetaId = insertedId, timestampMillis = timestampMillis)
                if (state == MessageStorageState.VAULT_OWNED) expectedVault += projection else expectedTrash += projection
            }
            repeat(10) { idx ->
                dao.insertMessageMeta(
                    sampleMessageMeta(
                        threadId = idx + 1L,
                        state = MessageStorageState.PROVIDER_BACKED,
                        providerMessageId = 9000L + idx,
                        timestampMillis = 1_760_000_100_000L + idx,
                    ),
                )
            }

            assertTrue(dao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.VAULT_OWNED, emptyList()).isEmpty())

            val singleChunkVault = dao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.VAULT_OWNED, listOf(1L, 3L, 5L))
            assertEquals(
                singleChunkVault.sortedWith(compareBy({ it.timestampMillis }, { it.messageMetaId })),
                singleChunkVault,
            )

            val allThreadIds = List(totalThreads) { it + 1L } + listOf(1L, 2L, 3L)
            val vaultRows = dao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.VAULT_OWNED, allThreadIds)
            val trashRows = dao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.TRASH_OWNED, allThreadIds)

            assertEquals(totalThreads / 2, vaultRows.size)
            assertEquals(expectedVault, vaultRows.toSet())
            assertEquals(totalThreads / 2, trashRows.size)
            assertEquals(expectedTrash, trashRows.toSet())
        }

    @Test
    fun getTransactionIdsSnapshot_returnsAllIdsAndSkipsEntityInitValidation() =
        runTest {
            val passbookDao = db.passbookDao()
            seedAccountAndSms(passbookDao, smsCount = 2)
            passbookDao.upsertTransactions(
                listOf(
                    sampleTransaction(id = "txn_valid_1", smsId = "sms_1", occurredAt = 1_760_000_001_000L),
                ),
            )
            // Insert a row with a malformed last4 via raw SQL to prove getTransactionIdsSnapshot
            // skips FinancialTransactionEntity.init (AccountMaskValidator.requireMaskedLast4).
            db.openHelper.writableDatabase.execSQL(
                """
                INSERT INTO financial_transactions (
                    id, sourceSmsId, pairedSourceSmsId, accountId, counterpartyAccountId,
                    institution, accountKind, last4, counterpartyLast4, state, mandateStatus,
                    supersededByTransactionId, matchedMandateId, umnOrMandateRef, rrn,
                    merchantRaw, merchantNormalized, merchantDisplayName, amountPaise,
                    maxMandateCapPaise, scheduledDebitEpochMillis, occurredAtEpochMillis,
                    paymentRail, direction, reportedBalanceAfterPaise, availableLimitAfterPaise,
                    confidence, userOverridden, createdAt, updatedAt, currencyCode
                ) VALUES (
                    'txn_raw_invalid_mask', 'sms_2', NULL, 'acct_1', NULL,
                    'HDFC Bank', 'BANK_ACCOUNT', 'INVALID', NULL, 'POSTED_EXPENSE', 'NONE',
                    NULL, NULL, NULL, NULL, 'MERCHANT', 'merchant', 'Merchant', 10000,
                    NULL, NULL, 1760000002000, 'UPI', 'DEBIT', NULL, NULL, 0.9, 0, 1000, 1000, 'INR'
                )
                """.trimIndent(),
            )

            val ids = passbookDao.getTransactionIdsSnapshot().toSet()
            assertEquals(setOf("txn_valid_1", "txn_raw_invalid_mask"), ids)

            var snapshotThrew = false
            try {
                passbookDao.getTransactionsSnapshot()
            } catch (_: IllegalArgumentException) {
                snapshotThrew = true
            }
            assertTrue("getTransactionsSnapshot must still run FinancialTransactionEntity.init", snapshotThrew)
        }

    @Test
    fun legacyDatabaseImporter_usesTransactionIdsSnapshotInsteadOfFullSnapshot() =
        runTest {
            val rvFile = context.getDatabasePath(LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME)
            seedLegacyRupeeVaultDb(rvFile)

            val realDao = db.passbookDao()
            val idQueryCalls = AtomicInteger(0)
            val fullSnapshotCalls = AtomicInteger(0)
            val countingDao =
                object : PassbookDao by realDao {
                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                        fullSnapshotCalls.incrementAndGet()
                        throw AssertionError("verifyCommittedCountsAndKeys must not call getTransactionsSnapshot()")
                    }

                    override suspend fun getTransactionIdsSnapshot(): List<String> {
                        idQueryCalls.incrementAndGet()
                        return realDao.getTransactionIdsSnapshot()
                    }
                }

            val importer =
                LegacyDatabaseImporter(
                    context = context,
                    targetDatabase = db,
                    opener = hostSqliteOpener(),
                    keyCleanup = {},
                    clockMillis = { 1_765_000_000_000L },
                ).apply {
                    passbookDaoProvider = { countingDao }
                }

            val result = importer.importIfNeeded()
            assertTrue(result is LegacyImportResult.Migrated)
            assertEquals(0, fullSnapshotCalls.get())
            assertEquals(1, idQueryCalls.get())
            assertFalse(rvFile.exists())
        }

    @Test
    fun benchmark_populatedRoomProjectionsAndFilteredQueries_recordBaselineAndPostFixMetrics() =
        runTest {
            val vaultDao = db.vaultTrashDao()
            val passbookDao = db.passbookDao()
            seedHiddenMessagesForBenchmark(vaultDao, threadCount = 100, messagesPerThread = 20)
            seedTransactionsForBenchmark(passbookDao, count = 5_000)

            vaultDao.getMessagesByState(MessageStorageState.TRASH_OWNED)
            vaultDao.getDistinctTrashedThreadAddresses()
            passbookDao.getTransactionsSnapshot()
            passbookDao.getTransactionIdsSnapshot()

            var baselineTrashRows = 0
            val baselineTrashNanos =
                measureNanoTime { baselineTrashRows = vaultDao.getMessagesByState(MessageStorageState.TRASH_OWNED).size }
            var postFixTrashRows = 0
            val postFixTrashNanos = measureNanoTime { postFixTrashRows = vaultDao.getDistinctTrashedThreadAddresses().size }

            var baselineOffboardRows = 0
            val baselineOffboardNanos =
                measureNanoTime {
                    baselineOffboardRows =
                        vaultDao.getMessagesByState(MessageStorageState.VAULT_OWNED).size +
                        vaultDao.getMessagesByState(MessageStorageState.TRASH_OWNED).size
                }
            var postFixOffboardRows = 0
            val postFixOffboardNanos =
                measureNanoTime {
                    postFixOffboardRows =
                        vaultDao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.VAULT_OWNED, listOf(1L, 3L)).size +
                        vaultDao.getMessageIdTimestampsByStateAndThreadIds(MessageStorageState.TRASH_OWNED, listOf(2L)).size
                }

            var baselineTxnIds = emptySet<String>()
            val baselineTxnNanos = measureNanoTime { baselineTxnIds = passbookDao.getTransactionsSnapshot().mapTo(HashSet()) { it.id } }
            var postFixTxnIds = emptySet<String>()
            val postFixTxnNanos = measureNanoTime { postFixTxnIds = passbookDao.getTransactionIdsSnapshot().toHashSet() }

            assertEquals(1_000, baselineTrashRows)
            assertEquals(50, postFixTrashRows)
            assertEquals(2_000, baselineOffboardRows)
            assertEquals(60, postFixOffboardRows)
            assertEquals(5_000, baselineTxnIds.size)
            assertEquals(baselineTxnIds, postFixTxnIds)
            println(
                "WaveN301 Benchmark | shortcutTrash: baseline=${baselineTrashNanos / 1_000}us ($baselineTrashRows rows) " +
                    "postFix=${postFixTrashNanos / 1_000}us ($postFixTrashRows rows) | " +
                    "offboarding: baseline=${baselineOffboardNanos / 1_000}us ($baselineOffboardRows rows) " +
                    "postFix=${postFixOffboardNanos / 1_000}us ($postFixOffboardRows rows) | " +
                    "txnIds(5000): baseline=${baselineTxnNanos / 1_000}us postFix=${postFixTxnNanos / 1_000}us",
            )
        }

    private suspend fun seedHiddenMessagesForBenchmark(
        dao: VaultTrashDao,
        threadCount: Int,
        messagesPerThread: Int,
    ) {
        var seq = 0L
        repeat(threadCount) { threadIdx ->
            val threadId = threadIdx + 1L
            val state = if (threadId % 2L == 1L) MessageStorageState.VAULT_OWNED else MessageStorageState.TRASH_OWNED
            repeat(messagesPerThread) {
                seq++
                dao.insertMessageMeta(
                    sampleMessageMeta(
                        threadId = threadId,
                        state = state,
                        timestampMillis = 1_760_000_000_000L + seq,
                    ),
                )
            }
        }
    }

    private suspend fun seedTransactionsForBenchmark(
        dao: PassbookDao,
        count: Int,
    ) {
        seedAccountAndSms(dao, smsCount = 1)
        val batch = ArrayList<FinancialTransactionEntity>(count)
        repeat(count) { idx ->
            batch +=
                sampleTransaction(
                    id = "txn_bench_$idx",
                    smsId = "sms_1",
                    occurredAt = 1_760_000_000_000L + idx,
                )
        }
        dao.upsertTransactions(batch)
    }

    private suspend fun seedAccountAndSms(
        dao: PassbookDao,
        smsCount: Int,
    ) {
        val smsRows =
            List(smsCount) { idx ->
                SmsMessageMetaEntity(
                    smsId = "sms_${idx + 1}",
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR 500 debited",
                    timestampEpochMillis = 1_760_000_000_000L + idx,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                )
            }
        dao.insertSmsMessagesIgnore(smsRows)
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "acct_1",
                    institution = "HDFC Bank",
                    displayName = "HDFC Bank ··1234",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 100_000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = 1_760_000_000_000L,
                    lastSmsId = "sms_1",
                    createdAt = 1_000L,
                    updatedAt = 1_000L,
                ),
            ),
        )
    }

    private fun hostSqliteOpener(): LegacyDatabaseOpener =
        LegacyDatabaseOpener { file, _ ->
            val config =
                SupportSQLiteOpenHelper.Configuration
                    .builder(context)
                    .name(file.absolutePath)
                    .callback(
                        object : SupportSQLiteOpenHelper.Callback(1) {
                            override fun onCreate(db: SupportSQLiteDatabase) = Unit

                            override fun onUpgrade(
                                db: SupportSQLiteDatabase,
                                oldVersion: Int,
                                newVersion: Int,
                            ) = Unit
                        },
                    ).build()
            FrameworkSQLiteOpenHelperFactory().create(config)
        }

    private fun cleanupLegacyFiles() {
        listOf(
            LegacyDatabaseImporter.LEGACY_RUPEEVAULT_DB_NAME,
            LegacyDatabaseImporter.LEGACY_INTELLIGENCE_DB_NAME,
        ).forEach { name ->
            val file = context.getDatabasePath(name)
            file.delete()
            File("${file.absolutePath}-wal").delete()
            File("${file.absolutePath}-shm").delete()
        }
    }
}

private fun sampleMessageMeta(
    threadId: Long,
    state: MessageStorageState,
    timestampMillis: Long,
    providerMessageId: Long? = null,
): MessageMetaEntity =
    MessageMetaEntity(
        threadId = threadId,
        address = "+9198000${threadId.toString().padStart(5, '0')}",
        protocol = MessageProtocol.SMS,
        providerMessageId = providerMessageId,
        storageState = state,
        timestampMillis = timestampMillis,
        isRead = true,
        displayTitle = "Contact $threadId",
        previewSummary = "Preview body for thread $threadId at $timestampMillis",
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
    )

private fun sampleTransaction(
    id: String,
    smsId: String,
    occurredAt: Long,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = smsId,
        pairedSourceSmsId = null,
        accountId = "acct_1",
        counterpartyAccountId = null,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        counterpartyLast4 = null,
        state = FinancialTransactionState.POSTED_EXPENSE,
        mandateStatus = MandateLifecycleStatus.NONE,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = null,
        rrn = null,
        merchantRaw = "SWIGGY",
        merchantNormalized = "swiggy",
        merchantDisplayName = "Swiggy",
        amountPaise = 25_000L,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = 75_000L,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = 1_000L,
        updatedAt = 1_000L,
    )

private val LEGACY_RUPEEVAULT_DDL_AND_SEED =
    listOf(
        "CREATE TABLE sms_message_meta (smsId TEXT PRIMARY KEY NOT NULL, senderAddress TEXT NOT NULL, " +
            "previewBody TEXT NOT NULL, timestampEpochMillis INTEGER NOT NULL, simSlot INTEGER NOT NULL, " +
            "category TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
        "CREATE TABLE financial_accounts (accountId TEXT PRIMARY KEY NOT NULL, institution TEXT NOT NULL, " +
            "displayName TEXT NOT NULL, accountKind TEXT NOT NULL, last4 TEXT NOT NULL, " +
            "reportedBalancePaise INTEGER, availableCreditLimitPaise INTEGER, cycleUpiSpendPaise INTEGER NOT NULL, " +
            "lastSmsTimestampMillis INTEGER NOT NULL, lastSmsId TEXT NOT NULL, " +
            "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
        "CREATE TABLE financial_transactions (id TEXT PRIMARY KEY NOT NULL, sourceSmsId TEXT NOT NULL, " +
            "pairedSourceSmsId TEXT, accountId TEXT NOT NULL, counterpartyAccountId TEXT, " +
            "institution TEXT NOT NULL, accountKind TEXT NOT NULL, last4 TEXT NOT NULL, counterpartyLast4 TEXT, " +
            "state TEXT NOT NULL, mandateStatus TEXT NOT NULL, supersededByTransactionId TEXT, " +
            "matchedMandateId TEXT, umnOrMandateRef TEXT, rrn TEXT, merchantRaw TEXT NOT NULL, " +
            "merchantNormalized TEXT NOT NULL, merchantDisplayName TEXT NOT NULL, amountPaise INTEGER NOT NULL, " +
            "maxMandateCapPaise INTEGER, scheduledDebitEpochMillis INTEGER, occurredAtEpochMillis INTEGER NOT NULL, " +
            "paymentRail TEXT NOT NULL, direction TEXT NOT NULL, reportedBalanceAfterPaise INTEGER, " +
            "availableLimitAfterPaise INTEGER, confidence REAL NOT NULL, userOverridden INTEGER NOT NULL, " +
            "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
        "CREATE TABLE user_transaction_overrides (transactionId TEXT PRIMARY KEY NOT NULL, overriddenState TEXT, " +
            "overriddenMerchantName TEXT, updatedAtEpochMillis INTEGER NOT NULL)",
        "CREATE TABLE smart_reminders (reminderId TEXT PRIMARY KEY NOT NULL, sourceSmsId TEXT NOT NULL, " +
            "linkedTransactionId TEXT NOT NULL, title TEXT NOT NULL, provider TEXT NOT NULL, " +
            "amountPaise INTEGER NOT NULL, dueAtEpochMillis INTEGER NOT NULL, umnOrMandateRef TEXT, " +
            "accountLast4 TEXT NOT NULL, state TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)",
        "INSERT INTO sms_message_meta VALUES " +
            "('sms_legacy_1', 'AD-HDFCBK-T', 'INR 1499 debited', 1763100000000, 0, 'Transactions', 1000, 1000)",
        "INSERT INTO financial_accounts VALUES " +
            "('acct_1', 'HDFC Bank', 'HDFC ··1234', 'BANK_ACCOUNT', '1234', 500000, NULL, 0, 1763100000000, " +
            "'sms_legacy_1', 1000, 1000)",
        "INSERT INTO financial_transactions VALUES ('txn_legacy_1', 'sms_legacy_1', NULL, 'acct_1', NULL, " +
            "'HDFC Bank', 'BANK_ACCOUNT', '1234', NULL, 'POSTED_EXPENSE', 'NONE', NULL, NULL, NULL, " +
            "'432198765432', 'SWIGGY', 'swiggy', 'Swiggy', 149900, NULL, NULL, 1763100000000, 'UPI', 'DEBIT', " +
            "500000, NULL, 0.99, 0, 1000, 1000)",
    )

private fun seedLegacyRupeeVaultDb(dbFile: File) {
    dbFile.parentFile?.mkdirs()
    SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { legacyDb ->
        LEGACY_RUPEEVAULT_DDL_AND_SEED.forEach(legacyDb::execSQL)
    }
}
