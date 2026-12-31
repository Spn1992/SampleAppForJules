package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1241StatementImportBoundedQueryTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun boundedWindowAndChunkedRrnQueries_returnExactMatchesAcrossBothTables() =
        runTest {
            val baseMillis = 1_760_000_000_000L
            val dayMillis = 24L * 60L * 60L * 1000L

            db.passbookDao().upsertAccounts(listOf(sampleAccount("acct-1")))
            db.passbookDao().upsertSmsMessages(
                listOf(
                    sampleSms("sms-old", baseMillis - 120 * dayMillis),
                    sampleSms("sms-in-1", baseMillis + 1 * dayMillis),
                    sampleSms("sms-in-2", baseMillis + 2 * dayMillis),
                    sampleSms("sms-edge-end", baseMillis + 5 * dayMillis),
                ),
            )
            db.passbookDao().upsertTransactions(
                listOf(
                    sampleSmsTransaction("txn-old-rrn", "sms-old", baseMillis - 120 * dayMillis, rrn = "RRN_OLD_SMS_1"),
                    sampleSmsTransaction("txn-in-1", "sms-in-1", baseMillis + 1 * dayMillis, rrn = "RRN_IN_WINDOW"),
                    sampleSmsTransaction("txn-in-2", "sms-in-2", baseMillis + 2 * dayMillis, rrn = null),
                    sampleSmsTransaction("txn-edge-end", "sms-edge-end", baseMillis + 5 * dayMillis, rrn = "RRN_EDGE"),
                ),
            )

            val csvDao = db.passbookCsvImportDao()
            csvDao.commitBatch(
                batch =
                    ImportedStatementBatchEntity(
                        batchId = "batch-1",
                        fileName = "history.csv",
                        sourcePreset = "CUSTOM_CSV",
                        totalRows = 4,
                        importedCount = 4,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = baseMillis,
                    ),
                transactions =
                    listOf(
                        sampleImportedEntity("imp-old-rrn", "batch-1", 1, baseMillis - 90 * dayMillis, rrn = "RRN_OLD_IMP_1"),
                        sampleImportedEntity("imp-in-1", "batch-1", 2, baseMillis + 1 * dayMillis, rrn = "RRN_IN_IMP"),
                        sampleImportedEntity("imp-in-2", "batch-1", 3, baseMillis + 3 * dayMillis, rrn = null),
                        sampleImportedEntity("imp-edge-end", "batch-1", 4, baseMillis + 5 * dayMillis, rrn = "RRN_EDGE_IMP"),
                    ),
            )

            // Window [baseMillis, baseMillis + 5 days): includes in-1 & in-2, excludes old and exclusive end.
            val smsWindow = repository.getTransactionsInWindowSnapshot(baseMillis, baseMillis + 5 * dayMillis)
            assertEquals(listOf("txn-in-2", "txn-in-1"), smsWindow.map { it.id })
            assertTrue(repository.getTransactionsInWindowSnapshot(baseMillis, baseMillis).isEmpty())

            val csvWindow = csvDao.getTransactionsInWindowSnapshot(baseMillis, baseMillis + 5 * dayMillis)
            assertEquals(listOf("imp-in-2", "imp-in-1"), csvWindow.map { it.id })

            // Chunked RRN lookup with > 500 RRNs (620 distinct + blanks + padding spaces) stays safely under SQLite bind limit.
            val largeRrnQuery =
                buildList {
                    add("  RRN_OLD_SMS_1  ")
                    add("  RRN_OLD_IMP_1  ")
                    add("   ")
                    add("")
                    repeat(620) { idx -> add("RRN_NOISE_$idx") }
                }
            val smsByRrn = repository.getTransactionsByRrns(largeRrnQuery)
            assertEquals(listOf("txn-old-rrn"), smsByRrn.map { it.id })

            val csvByRrn = csvDao.getTransactionsByRrns(largeRrnQuery)
            assertEquals(listOf("imp-old-rrn"), csvByRrn.map { it.id })
        }

    @Test
    fun explainQueryPlan_usesExistingTimestampAndRrnIndexesWithoutSchemaChanges() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase

            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM financial_transactions " +
                        "WHERE occurredAtEpochMillis >= 1700000000000 AND occurredAtEpochMillis < 1760000000000 " +
                        "ORDER BY occurredAtEpochMillis DESC",
                expectedIndex = "index_financial_transactions_occurredAtEpochMillis",
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = "SELECT * FROM financial_transactions WHERE rrn IN ('123456789012', '987654321098')",
                expectedIndex = "index_financial_transactions_rrn",
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM imported_financial_transactions " +
                        "WHERE occurred_at_epoch_millis >= 1700000000000 AND occurred_at_epoch_millis < 1760000000000 " +
                        "ORDER BY occurred_at_epoch_millis DESC, id DESC",
                expectedIndex = "index_imported_financial_transactions_occurred_at_epoch_millis_id",
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM imported_financial_transactions " +
                        "WHERE rrn IN ('123456789012', '987654321098') " +
                        "ORDER BY occurred_at_epoch_millis DESC, id DESC",
                expectedIndex = "index_imported_financial_transactions_rrn",
            )
        }

    private fun assertQueryPlanUsesIndex(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        expectedIndex: String,
    ) {
        val details = mutableListOf<String>()
        sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                details.add(if (detailIdx >= 0) cursor.getString(detailIdx) else cursor.getString(cursor.columnCount - 1))
            }
        }
        val joined = details.joinToString("\n")
        assertTrue("Expected query plan to use $expectedIndex, got:\n$joined", joined.contains(expectedIndex))
    }

    private fun sampleAccount(accountId: String) =
        FinancialAccountEntity(
            accountId = accountId,
            institution = "HDFC Bank",
            accountKind = AccountKind.BANK_ACCOUNT,
            last4 = "1234",
            displayName = "HDFC Bank ··1234",
            reportedBalancePaise = null,
            availableCreditLimitPaise = null,
            cycleUpiSpendPaise = 0L,
            lastSmsTimestampMillis = 1L,
            lastSmsId = "",
            createdAt = 1L,
            updatedAt = 1L,
        )

    private fun sampleSms(
        smsId: String,
        timestampMillis: Long,
    ) = SmsMessageMetaEntity(
        smsId = smsId,
        senderAddress = "HDFCBK",
        previewBody = "Rs 500 debited",
        timestampEpochMillis = timestampMillis,
        simSlot = 0,
        category = "FINANCE",
        createdAt = timestampMillis,
        updatedAt = timestampMillis,
    )

    private fun sampleSmsTransaction(
        id: String,
        smsId: String,
        occurredAtMillis: Long,
        rrn: String?,
    ) = FinancialTransactionEntity(
        id = id,
        sourceSmsId = smsId,
        pairedSourceSmsId = null,
        accountId = "acct-1",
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
        rrn = rrn,
        merchantRaw = "Swiggy",
        merchantNormalized = "swiggy",
        merchantDisplayName = "Swiggy",
        amountPaise = 450_00L,
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = null,
        occurredAtEpochMillis = occurredAtMillis,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 1.0f,
        userOverridden = false,
        createdAt = occurredAtMillis,
        updatedAt = occurredAtMillis,
    )

    private fun sampleImportedEntity(
        id: String,
        batchId: String,
        rowNumber: Int,
        occurredAtMillis: Long,
        rrn: String?,
    ) = ImportedFinancialTransactionEntity(
        id = id,
        batchId = batchId,
        rowNumber = rowNumber,
        accountId = "acct-1",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        rrn = rrn,
        merchantRaw = "Blue Tokai",
        merchantNormalized = "blue tokai",
        merchantDisplayName = "Blue Tokai",
        amountPaise = 320_00L,
        occurredAtEpochMillis = occurredAtMillis,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        createdAtEpochMillis = occurredAtMillis,
        updatedAtEpochMillis = occurredAtMillis,
    )
}
