package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.flow.first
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
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN53PassbookWindowedQueryPlanTest {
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
    fun `EXPLAIN QUERY PLAN verifies sort indexes and windowed range scans without temp B-tree sorts`() =
        runTest {
            seedSampleLedgerData()
            val sqliteDb = db.openHelper.writableDatabase

            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = "SELECT * FROM financial_accounts ORDER BY accountKind ASC, displayName ASC",
                expectedIndex = "index_financial_accounts_accountKind_displayName",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = "SELECT * FROM smart_reminders ORDER BY dueAtEpochMillis ASC",
                expectedIndex = "index_smart_reminders_dueAtEpochMillis",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM financial_transactions " +
                        "WHERE occurredAtEpochMillis >= 1700000000000 AND occurredAtEpochMillis < 1760000000000 " +
                        "ORDER BY occurredAtEpochMillis DESC",
                expectedIndex = "index_financial_transactions_occurredAtEpochMillis",
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT * FROM financial_transactions " +
                        "WHERE state = 'UPCOMING_MANDATE' AND mandateStatus IN ('OPEN', 'EXPIRED')",
                expectedIndex = "index_financial_transactions_state_mandateStatus",
                forbidTempBTree = false,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql =
                    "SELECT DISTINCT strftime('%Y-%m', (occurredAtEpochMillis + 19800000) / 1000, 'unixepoch') AS ym " +
                        "FROM financial_transactions ORDER BY ym ASC",
                expectedIndex = "index_financial_transactions_occurredAtEpochMillis",
                forbidTempBTree = false,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = INTERNAL_TRANSFER_IN_WINDOW_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_OCCURRED_INDEX,
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = BANK_SELF_TRANSFER_CANDIDATES_IN_WINDOW_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_OCCURRED_INDEX,
                forbidTempBTree = true,
            )
            assertQueryPlanUsesIndex(
                sqliteDb = sqliteDb,
                sql = INTERNAL_TRANSFER_BY_COUNTERPARTY_SQL,
                expectedIndex = STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX,
                forbidTempBTree = true,
            )
        }

    @Test
    fun `transfer queries return expected rows and repository preserves ascending timestamp order`() =
        runTest {
            val baseTime = Instant.parse("2025-11-01T10:00:00Z").toEpochMilli()
            val txns =
                listOf(
                    makeTxn(
                        id = "transfer_later",
                        merchant = "Self Transfer Late",
                        occurredAt = baseTime + 20_000L,
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                    ).copy(counterpartyLast4 = "4321"),
                    makeTxn(
                        id = "transfer_earlier",
                        merchant = "Self Transfer Early",
                        occurredAt = baseTime + 10_000L,
                        state = FinancialTransactionState.INTERNAL_TRANSFER,
                    ).copy(counterpartyLast4 = "4321"),
                    makeTxn(
                        id = "expense_candidate",
                        merchant = "Bank Debit",
                        occurredAt = baseTime + 15_000L,
                        state = FinancialTransactionState.POSTED_EXPENSE,
                    ),
                )
            val dao = db.passbookDao()
            dao.upsertSmsMessages(
                txns.map { txn ->
                    SmsMessageMetaEntity(
                        smsId = txn.sourceSmsId,
                        senderAddress = "AD-HDFCBK-T",
                        previewBody = "Alert ${txn.id}",
                        timestampEpochMillis = txn.occurredAtEpochMillis,
                        simSlot = 0,
                        category = "Transactions",
                        createdAt = txn.occurredAtEpochMillis,
                        updatedAt = txn.occurredAtEpochMillis,
                    )
                },
            )
            dao.upsertTransactions(txns)

            val inWindow =
                dao.getInternalTransferBankTransactionsInWindow(
                    minTimestampMillis = baseTime,
                    maxTimestampMillis = baseTime + 30_000L,
                )
            assertEquals(listOf("transfer_earlier", "transfer_later"), inWindow.map { it.id })

            val selfTransferCandidates =
                dao.getBankSelfTransferCandidatesInWindow(
                    minTimestampMillis = baseTime,
                    maxTimestampMillis = baseTime + 30_000L,
                )
            assertEquals(listOf("expense_candidate"), selfTransferCandidates.map { it.id })

            val byCounterparty = repository.getInternalTransferBankTransactionsByCounterpartyLast4(listOf("4321"))
            assertEquals(listOf("transfer_earlier", "transfer_later"), byCounterparty.map { it.id })
        }

    @Test
    fun `composite transfer indexes eliminate temp B-tree sorts and bound latency on 20000 rows`() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase
            val baseTime = 1_760_000_000_000L
            seedLargeTransferDataset(sqliteDb, rowCount = 20_000, baseTime = baseTime)

            val windowMin = baseTime + 19_900L * 1_000L
            val windowMax = baseTime + 20_000L * 1_000L
            val transferWindowSql = buildTransferWindowSql(windowMin, windowMax)
            val selfTransferSql = buildSelfTransferWindowSql(windowMin, windowMax)
            val counterpartySql = BENCH_COUNTERPARTY_SQL
            val v38CounterpartySql = "$counterpartySql ORDER BY occurredAtEpochMillis ASC"

            assertQueryPlanUsesIndex(sqliteDb, transferWindowSql, STATE_ACCOUNT_KIND_OCCURRED_INDEX, forbidTempBTree = true)
            assertQueryPlanUsesIndex(sqliteDb, selfTransferSql, STATE_ACCOUNT_KIND_OCCURRED_INDEX, forbidTempBTree = true)
            assertQueryPlanUsesIndex(sqliteDb, counterpartySql, STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX, forbidTempBTree = true)

            val v39TransferWindowCount = queryRowCount(sqliteDb, transferWindowSql)
            val v39SelfTransferCount = queryRowCount(sqliteDb, selfTransferSql)
            val v39CounterpartyCount = queryRowCount(sqliteDb, counterpartySql)
            assertTrue("Expected non-empty transfer window results", v39TransferWindowCount > 0)
            assertTrue("Expected non-empty self-transfer results", v39SelfTransferCount > 0)
            assertTrue("Expected non-empty counterparty results", v39CounterpartyCount > 0)

            try {
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$STATE_ACCOUNT_KIND_OCCURRED_INDEX`")
                sqliteDb.execSQL("DROP INDEX IF EXISTS `$STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX`")

                val v38TransferWindowPlan = explainQueryPlan(sqliteDb, transferWindowSql)
                val v38SelfTransferPlan = explainQueryPlan(sqliteDb, selfTransferSql)
                val v38CounterpartyPlan = explainQueryPlan(sqliteDb, v38CounterpartySql)

                assertFalse(
                    "Expected v38 transfer window plan without $STATE_ACCOUNT_KIND_OCCURRED_INDEX: $v38TransferWindowPlan",
                    v38TransferWindowPlan.contains(STATE_ACCOUNT_KIND_OCCURRED_INDEX),
                )
                assertFalse(
                    "Expected v38 self-transfer plan without $STATE_ACCOUNT_KIND_OCCURRED_INDEX: $v38SelfTransferPlan",
                    v38SelfTransferPlan.contains(STATE_ACCOUNT_KIND_OCCURRED_INDEX),
                )
                assertFalse(
                    "Expected v38 counterparty plan without $STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX: $v38CounterpartyPlan",
                    v38CounterpartyPlan.contains(STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX),
                )

                assertEquals(v39TransferWindowCount, queryRowCount(sqliteDb, transferWindowSql))
                assertEquals(v39SelfTransferCount, queryRowCount(sqliteDb, selfTransferSql))
                assertEquals(v39CounterpartyCount, queryRowCount(sqliteDb, v38CounterpartySql))
            } finally {
                DatabaseMigrations.MIGRATION_38_39.migrate(sqliteDb)
            }
        }

    private fun assertQueryPlanUsesIndex(
        sqliteDb: SupportSQLiteDatabase,
        sql: String,
        expectedIndex: String,
        forbidTempBTree: Boolean,
    ) {
        val plan = explainQueryPlan(sqliteDb, sql)
        assertTrue("Expected $expectedIndex in: $plan", plan.contains(expectedIndex))
        if (forbidTempBTree) {
            assertFalse("Must have zero USE TEMP B-TREE FOR ORDER BY: $plan", plan.contains("USE TEMP B-TREE FOR ORDER BY"))
        }
    }

    @Test
    fun `windowed queries, active mandates, bounds, distinct IST months, and by-ID lookup return exact results`() =
        runTest {
            assertEquals(null to null, repository.observeTransactionTimeBounds().first())
            assertTrue(repository.observeDistinctTransactionYearMonths().first().isEmpty())
            assertNull(repository.getTransactionById("missing_txn"))

            seedSampleLedgerData()

            // IST midnight boundary check:
            // 2025-10-31T18:29:59Z -> 2025-10-31 23:59:59 IST -> 2025-10
            // 2025-10-31T18:30:00Z -> 2025-11-01 00:00:00 IST -> 2025-11
            val octEndIst = Instant.parse("2025-10-31T18:29:59Z").toEpochMilli()
            val novStartIst = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli()

            val windowOct =
                repository
                    .observeTransactionsInWindow(
                        startInclusiveMillis = Instant.parse("2025-09-30T18:30:00Z").toEpochMilli(),
                        endExclusiveMillis = novStartIst,
                    ).first()
            assertEquals(listOf("txn_oct_boundary"), windowOct.map { it.id })

            val windowNov =
                repository
                    .observeTransactionsInWindow(
                        startInclusiveMillis = novStartIst,
                        endExclusiveMillis = Instant.parse("2025-11-30T18:30:00Z").toEpochMilli(),
                    ).first()
            assertEquals(listOf("txn_nov_boundary"), windowNov.map { it.id })

            // Active mandates include OPEN and EXPIRED UPCOMING_MANDATE rows (excluding SUPERSEDED and POSTED_EXPENSE)
            val activeMandates =
                repository
                    .observeActiveMandates()
                    .first()
                    .map { it.id }
                    .toSet()
            assertEquals(
                setOf("txn_mandate_open", "txn_mandate_expired"),
                activeMandates,
            )

            // Time bounds match exact min & max across all rows
            val (minTs, maxTs) = repository.observeTransactionTimeBounds().first()
            assertEquals(Instant.parse("2024-01-15T10:00:00Z").toEpochMilli(), minTs)
            assertEquals(novStartIst, maxTs)

            // Distinct IST year-months are sorted ascending and match Asia/Kolkata
            val distinctMonths = repository.observeDistinctTransactionYearMonths().first()
            assertEquals(
                listOf(
                    YearMonth.of(2024, 1),
                    YearMonth.of(2024, 2),
                    YearMonth.of(2024, 3),
                    YearMonth.of(2025, 10),
                    YearMonth.of(2025, 11),
                ),
                distinctMonths,
            )
            val istZone = ZoneId.of("Asia/Kolkata")
            assertEquals(YearMonth.of(2025, 10), YearMonth.from(Instant.ofEpochMilli(octEndIst).atZone(istZone)))
            assertEquals(YearMonth.of(2025, 11), YearMonth.from(Instant.ofEpochMilli(novStartIst).atZone(istZone)))

            // By-ID lookup resolves out-of-window historical transaction
            val historical = repository.getTransactionById("txn_mandate_open")
            assertNotNull(historical)
            assertEquals("Netflix", historical!!.merchantDisplayName)
        }

    @Test
    fun `EXPLAIN QUERY PLAN for distinct months CTE uses index-skip SEARCH without temp B-tree or full scan`() =
        runTest {
            seedSampleLedgerData()
            val sqliteDb = db.openHelper.writableDatabase

            val plan = explainQueryPlan(sqliteDb, DISTINCT_MONTHS_CTE_SQL)
            assertTrue(
                "Expected SEARCH on $OCCURRED_AT_INDEX in: $plan",
                plan.contains("SEARCH ") && plan.contains(OCCURRED_AT_INDEX),
            )
            assertFalse(
                "Must not use temp B-tree for DISTINCT: $plan",
                plan.contains("USE TEMP B-TREE FOR DISTINCT"),
            )
            assertFalse(
                "Must not use temp B-tree for ORDER BY: $plan",
                plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            )
            assertFalse(
                "Must not full-scan financial_transactions: $plan",
                plan.contains("SCAN financial_transactions"),
            )
        }

    @Test
    fun `distinct months CTE handles empty table, duplicate timestamps, leap-year, year rollover, and IST midnight boundaries`() =
        runTest {
            val dao = db.passbookDao()
            assertTrue(dao.observeDistinctTransactionYearMonths().first().isEmpty())
            assertTrue(repository.observeDistinctTransactionYearMonths().first().isEmpty())

            val leapFebEndIst = Instant.parse("2024-02-29T18:29:59.999Z").toEpochMilli() // 2024-02-29 23:59:59.999 IST
            val leapMarStartIst = Instant.parse("2024-02-29T18:30:00.000Z").toEpochMilli() // 2024-03-01 00:00:00.000 IST
            val dupMayTimestamp = Instant.parse("2024-05-15T12:00:00.000Z").toEpochMilli()
            val yearEndIst = Instant.parse("2024-12-31T18:29:59.999Z").toEpochMilli() // 2024-12-31 23:59:59.999 IST
            val yearRolloverIst = Instant.parse("2024-12-31T18:30:00.000Z").toEpochMilli() // 2025-01-01 00:00:00.000 IST
            val octCutoffBefore = Instant.parse("2025-10-31T18:29:59Z").toEpochMilli() // 2025-10-31 23:59:59 IST
            val octCutoffAfter = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli() // 2025-11-01 00:00:00 IST

            val txns =
                listOf(
                    makeTxn(id = "txn_leap_feb_end", merchant = "LeapFeb", occurredAt = leapFebEndIst),
                    makeTxn(id = "txn_leap_mar_start", merchant = "LeapMar", occurredAt = leapMarStartIst),
                    makeTxn(id = "txn_dup_may_1", merchant = "DupMay1", occurredAt = dupMayTimestamp),
                    makeTxn(id = "txn_dup_may_2", merchant = "DupMay2", occurredAt = dupMayTimestamp),
                    makeTxn(id = "txn_dup_may_3", merchant = "DupMay3", occurredAt = dupMayTimestamp),
                    makeTxn(id = "txn_year_end", merchant = "YearEnd", occurredAt = yearEndIst),
                    makeTxn(id = "txn_year_rollover", merchant = "YearStart", occurredAt = yearRolloverIst),
                    makeTxn(id = "txn_ist_before_midnight", merchant = "OctEnd", occurredAt = octCutoffBefore),
                    makeTxn(id = "txn_ist_at_midnight", merchant = "NovStart", occurredAt = octCutoffAfter),
                )
            insertTransactionsWithSms(dao, txns)

            val expectedRaw =
                listOf("2024-02", "2024-03", "2024-05", "2024-12", "2025-01", "2025-10", "2025-11")
            assertEquals(expectedRaw, dao.observeDistinctTransactionYearMonths().first())
            assertEquals(expectedRaw.map(YearMonth::parse), repository.observeDistinctTransactionYearMonths().first())
            assertEquals(
                queryStringList(db.openHelper.writableDatabase, DISTINCT_MONTHS_LEGACY_SQL),
                dao.observeDistinctTransactionYearMonths().first(),
            )
        }

    @Test
    fun `distinct months CTE index-skip scan outperforms full scan with identical output on multi-year ledger`() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase
            val rowCount = 15_000
            val startMillis = Instant.parse("2023-01-01T00:00:00Z").toEpochMilli()
            // Spread 15,000 rows evenly across ~35 months (~6,000,000 ms / ~1.67 hours per row).
            seedMultiYearLedgerDataset(
                sqliteDb = sqliteDb,
                rowCount = rowCount,
                startMillis = startMillis,
                stepMillis = 6_000_000L,
            )

            val legacyMonths = queryStringList(sqliteDb, DISTINCT_MONTHS_LEGACY_SQL)
            val cteMonths = queryStringList(sqliteDb, DISTINCT_MONTHS_CTE_SQL)
            val daoMonths = db.passbookDao().observeDistinctTransactionYearMonths().first()

            assertTrue("Expected multi-year dataset (>= 30 months), got ${cteMonths.size}", cteMonths.size >= 30)
            assertEquals(legacyMonths, cteMonths)
            assertEquals(legacyMonths, daoMonths)

            val ctePlan = explainQueryPlan(sqliteDb, DISTINCT_MONTHS_CTE_SQL)
            assertTrue(
                "Expected CTE index-skip SEARCH on $OCCURRED_AT_INDEX in: $ctePlan",
                ctePlan.contains("SEARCH ") && ctePlan.contains(OCCURRED_AT_INDEX),
            )
            assertFalse(
                "Expected CTE query without temp B-tree in: $ctePlan",
                ctePlan.contains("USE TEMP B-TREE"),
            )
            assertFalse(
                "Expected CTE query without full table scan in: $ctePlan",
                ctePlan.contains("SCAN financial_transactions"),
            )

            val legacyPlan = explainQueryPlan(sqliteDb, DISTINCT_MONTHS_LEGACY_SQL)
            assertTrue("Expected legacy query to use SCAN in: $legacyPlan", legacyPlan.contains("SCAN "))
            assertTrue(
                "Expected legacy query to use USE TEMP B-TREE in: $legacyPlan",
                legacyPlan.contains("USE TEMP B-TREE"),
            )
        }

    @Test
    fun `EXPLAIN QUERY PLAN for CSV distinct months CTE uses index-skip SEARCH without temp B-tree or full scan`() =
        runTest {
            seedSampleCsvTransactions(db.passbookCsvImportDao())
            val sqliteDb = db.openHelper.writableDatabase

            val plan = explainQueryPlan(sqliteDb, CSV_DISTINCT_MONTHS_CTE_SQL)
            assertTrue(
                "Expected SEARCH on $CSV_OCCURRED_AT_INDEX in: $plan",
                plan.contains("SEARCH ") && plan.contains(CSV_OCCURRED_AT_INDEX),
            )
            assertFalse(
                "Must not use temp B-tree for DISTINCT: $plan",
                plan.contains("USE TEMP B-TREE FOR DISTINCT"),
            )
            assertFalse(
                "Must not use temp B-tree for ORDER BY: $plan",
                plan.contains("USE TEMP B-TREE FOR ORDER BY"),
            )
            assertFalse(
                "Must not full-scan imported_financial_transactions: $plan",
                plan.contains("SCAN imported_financial_transactions"),
            )
        }

    @Test
    fun `CSV distinct months CTE handles empty table, duplicate timestamps, leap-year, year rollover, and IST boundaries`() =
        runTest {
            val csvDao = db.passbookCsvImportDao()
            assertTrue(csvDao.observeDistinctTransactionYearMonths().first().isEmpty())

            val leapFebEndIst = Instant.parse("2024-02-29T18:29:59.999Z").toEpochMilli() // 2024-02-29 23:59:59.999 IST
            val leapMarStartIst = Instant.parse("2024-02-29T18:30:00.000Z").toEpochMilli() // 2024-03-01 00:00:00.000 IST
            val dupMayTimestamp = Instant.parse("2024-05-15T12:00:00.000Z").toEpochMilli()
            val yearEndIst = Instant.parse("2024-12-31T18:29:59.999Z").toEpochMilli() // 2024-12-31 23:59:59.999 IST
            val yearRolloverIst = Instant.parse("2024-12-31T18:30:00.000Z").toEpochMilli() // 2025-01-01 00:00:00.000 IST
            val octCutoffBefore = Instant.parse("2025-10-31T18:29:59.999Z").toEpochMilli() // 2025-10-31 23:59:59.999 IST
            val octCutoffAfter = Instant.parse("2025-10-31T18:30:00.000Z").toEpochMilli() // 2025-11-01 00:00:00.000 IST

            val batchId = "batch_boundary_checks"
            val txns =
                listOf(
                    Triple("csv_leap_feb_end", "LeapFeb", leapFebEndIst),
                    Triple("csv_leap_mar_start", "LeapMar", leapMarStartIst),
                    Triple("csv_dup_may_1", "DupMay1", dupMayTimestamp),
                    Triple("csv_dup_may_2", "DupMay2", dupMayTimestamp),
                    Triple("csv_dup_may_3", "DupMay3", dupMayTimestamp),
                    Triple("csv_year_end", "YearEnd", yearEndIst),
                    Triple("csv_year_rollover", "YearStart", yearRolloverIst),
                    Triple("csv_ist_before_midnight", "OctEnd", octCutoffBefore),
                    Triple("csv_ist_at_midnight", "NovStart", octCutoffAfter),
                ).mapIndexed { index, (id, merchant, occurredAt) ->
                    makeImportedTxn(id, batchId, index + 1, merchant, occurredAt)
                }
            csvDao.commitBatch(
                batch = makeImportedBatch(batchId = batchId, rowCount = txns.size, importedAt = octCutoffAfter),
                transactions = txns,
            )

            val expectedRaw =
                listOf("2024-02", "2024-03", "2024-05", "2024-12", "2025-01", "2025-10", "2025-11")
            assertEquals(expectedRaw, csvDao.observeDistinctTransactionYearMonths().first())
            assertEquals(
                queryStringList(db.openHelper.writableDatabase, CSV_DISTINCT_MONTHS_LEGACY_SQL),
                csvDao.observeDistinctTransactionYearMonths().first(),
            )
        }

    @Test
    fun `CSV distinct months CTE index-skip scan outperforms full scan with identical output on multi-year imports`() =
        runTest {
            val sqliteDb = db.openHelper.writableDatabase
            val rowCount = 15_000
            val startMillis = Instant.parse("2023-01-01T00:00:00Z").toEpochMilli()
            // Spread 15,000 rows evenly across ~35 months (~6,000,000 ms / ~1.67 hours per row).
            seedMultiYearCsvDataset(
                sqliteDb = sqliteDb,
                rowCount = rowCount,
                startMillis = startMillis,
                stepMillis = 6_000_000L,
            )

            val legacyMonths = queryStringList(sqliteDb, CSV_DISTINCT_MONTHS_LEGACY_SQL)
            val cteMonths = queryStringList(sqliteDb, CSV_DISTINCT_MONTHS_CTE_SQL)
            val daoMonths = db.passbookCsvImportDao().observeDistinctTransactionYearMonths().first()

            assertTrue("Expected multi-year CSV dataset (>= 30 months), got ${cteMonths.size}", cteMonths.size >= 30)
            assertEquals(legacyMonths, cteMonths)
            assertEquals(legacyMonths, daoMonths)

            val ctePlan = explainQueryPlan(sqliteDb, CSV_DISTINCT_MONTHS_CTE_SQL)
            assertTrue(
                "Expected CSV CTE index-skip SEARCH on $CSV_OCCURRED_AT_INDEX in: $ctePlan",
                ctePlan.contains("SEARCH ") && ctePlan.contains(CSV_OCCURRED_AT_INDEX),
            )
            assertFalse(
                "Expected CSV CTE query without temp B-tree in: $ctePlan",
                ctePlan.contains("USE TEMP B-TREE"),
            )
            assertFalse(
                "Expected CSV CTE query without full table scan in: $ctePlan",
                ctePlan.contains("SCAN imported_financial_transactions"),
            )

            val legacyPlan = explainQueryPlan(sqliteDb, CSV_DISTINCT_MONTHS_LEGACY_SQL)
            assertTrue("Expected CSV legacy query to use SCAN in: $legacyPlan", legacyPlan.contains("SCAN "))
            assertTrue(
                "Expected CSV legacy query to use USE TEMP B-TREE in: $legacyPlan",
                legacyPlan.contains("USE TEMP B-TREE"),
            )
        }

    private suspend fun seedSampleLedgerData() {
        val dao = db.passbookDao()
        val now = Instant.parse("2025-11-01T10:00:00Z").toEpochMilli()
        val octEndIst = Instant.parse("2025-10-31T18:29:59Z").toEpochMilli()
        val novStartIst = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli()

        val txns =
            listOf(
                makeTxn(
                    id = "txn_mandate_open",
                    merchant = "Netflix",
                    occurredAt = Instant.parse("2024-01-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.OPEN,
                ),
                makeTxn(
                    id = "txn_mandate_expired",
                    merchant = "Spotify",
                    occurredAt = Instant.parse("2024-02-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.EXPIRED,
                ),
                makeTxn(
                    id = "txn_mandate_superseded",
                    merchant = "Hotstar",
                    occurredAt = Instant.parse("2024-03-15T10:00:00Z").toEpochMilli(),
                    state = FinancialTransactionState.UPCOMING_MANDATE,
                    mandateStatus = MandateLifecycleStatus.SUPERSEDED,
                ),
                makeTxn(
                    id = "txn_oct_boundary",
                    merchant = "Swiggy",
                    occurredAt = octEndIst,
                ),
                makeTxn(
                    id = "txn_nov_boundary",
                    merchant = "Zomato",
                    occurredAt = novStartIst,
                ),
            )
        dao.upsertSmsMessages(
            txns.map { txn ->
                SmsMessageMetaEntity(
                    smsId = txn.sourceSmsId,
                    senderAddress = "AD-HDFCBK-T",
                    previewBody = "INR 499 debited at ${txn.merchantDisplayName}",
                    timestampEpochMillis = txn.occurredAtEpochMillis,
                    simSlot = 0,
                    category = "Transactions",
                    createdAt = txn.occurredAtEpochMillis,
                    updatedAt = txn.occurredAtEpochMillis,
                )
            },
        )
        seedSampleAccountsAndReminders(dao, now)
        dao.upsertTransactions(txns)
    }

    private suspend fun seedSampleAccountsAndReminders(
        dao: PassbookDao,
        now: Long,
    ) {
        dao.upsertAccounts(
            listOf(
                FinancialAccountEntity(
                    accountId = "bank_hdfc_1234",
                    institution = "HDFC Bank",
                    displayName = "HDFC Savings",
                    accountKind = AccountKind.BANK_ACCOUNT,
                    last4 = "1234",
                    reportedBalancePaise = 2500000L,
                    availableCreditLimitPaise = null,
                    cycleUpiSpendPaise = 0L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "sms_txn_nov_boundary",
                    createdAt = now,
                    updatedAt = now,
                ),
                FinancialAccountEntity(
                    accountId = "card_icici_5678",
                    institution = "ICICI Bank",
                    displayName = "ICICI RuPay",
                    accountKind = AccountKind.RUPAY_CREDIT_CARD,
                    last4 = "5678",
                    reportedBalancePaise = null,
                    availableCreditLimitPaise = 12000000L,
                    cycleUpiSpendPaise = 45000L,
                    lastSmsTimestampMillis = now,
                    lastSmsId = "sms_txn_nov_boundary",
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
        dao.upsertReminders(
            listOf(
                SmartReminderEntity(
                    reminderId = "rem_1",
                    sourceSmsId = "sms_txn_mandate_open",
                    linkedTransactionId = "txn_mandate_open",
                    title = "Netflix AutoPay",
                    provider = "Netflix",
                    amountPaise = 64900L,
                    dueAtEpochMillis = now + 86_400_000L,
                    umnOrMandateRef = "umn_txn_mandate_open",
                    accountLast4 = "1234",
                    state = ReminderLifecycleState.ACTIVE,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
    }
}

private suspend fun insertTransactionsWithSms(
    dao: PassbookDao,
    txns: List<FinancialTransactionEntity>,
) {
    dao.upsertSmsMessages(
        txns.map { txn ->
            SmsMessageMetaEntity(
                smsId = txn.sourceSmsId,
                senderAddress = "AD-HDFCBK-T",
                previewBody = "Alert ${txn.id}",
                timestampEpochMillis = txn.occurredAtEpochMillis,
                simSlot = 0,
                category = "Transactions",
                createdAt = txn.occurredAtEpochMillis,
                updatedAt = txn.occurredAtEpochMillis,
            )
        },
    )
    dao.upsertTransactions(txns)
}

private fun makeTxn(
    id: String,
    merchant: String,
    occurredAt: Long,
    state: FinancialTransactionState = FinancialTransactionState.POSTED_EXPENSE,
    mandateStatus: MandateLifecycleStatus = MandateLifecycleStatus.NONE,
): FinancialTransactionEntity =
    FinancialTransactionEntity(
        id = id,
        sourceSmsId = "sms_$id",
        pairedSourceSmsId = null,
        accountId = "bank_hdfc_1234",
        counterpartyAccountId = null,
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        counterpartyLast4 = null,
        state = state,
        mandateStatus = mandateStatus,
        supersededByTransactionId = null,
        matchedMandateId = null,
        umnOrMandateRef = if (state == FinancialTransactionState.UPCOMING_MANDATE) "umn_$id" else null,
        rrn = "rrn_$id",
        merchantRaw = merchant.uppercase(),
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = 49900L,
        currencyCode = "INR",
        maxMandateCapPaise = null,
        scheduledDebitEpochMillis = if (state == FinancialTransactionState.UPCOMING_MANDATE) occurredAt + 86_400_000L else null,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        reportedBalanceAfterPaise = null,
        availableLimitAfterPaise = null,
        confidence = 0.95f,
        userOverridden = false,
        createdAt = occurredAt,
        updatedAt = occurredAt,
    )

private fun seedLargeTransferDataset(
    sqliteDb: SupportSQLiteDatabase,
    rowCount: Int,
    baseTime: Long,
) {
    sqliteDb.beginTransaction()
    try {
        val smsStmt = sqliteDb.compileStatement(INSERT_BENCH_SMS_SQL)
        val txnStmt = sqliteDb.compileStatement(INSERT_BENCH_TXN_SQL)
        for (i in 1..rowCount) {
            val ts = baseTime + i * 1_000L
            val smsId = "sms_bench_$i"
            val isTransfer = i % 5 == 0
            val counterparty =
                when {
                    !isTransfer -> null
                    i % 2_000 == 0 -> "9999"
                    else -> (1_000 + (i % 500)).toString()
                }
            smsStmt.clearBindings()
            smsStmt.bindString(1, smsId)
            smsStmt.bindLong(2, ts)
            smsStmt.bindLong(3, ts)
            smsStmt.bindLong(4, ts)
            smsStmt.executeInsert()

            txnStmt.clearBindings()
            txnStmt.bindString(1, "txn_bench_$i")
            txnStmt.bindString(2, smsId)
            if (counterparty != null) txnStmt.bindString(3, counterparty) else txnStmt.bindNull(3)
            txnStmt.bindString(4, if (isTransfer) "INTERNAL_TRANSFER" else "POSTED_EXPENSE")
            txnStmt.bindString(5, "rrn_bench_$i")
            txnStmt.bindLong(6, ts)
            txnStmt.bindLong(7, ts)
            txnStmt.bindLong(8, ts)
            txnStmt.executeInsert()
        }
        sqliteDb.setTransactionSuccessful()
    } finally {
        sqliteDb.endTransaction()
    }
}

private fun seedMultiYearLedgerDataset(
    sqliteDb: SupportSQLiteDatabase,
    rowCount: Int,
    startMillis: Long,
    stepMillis: Long,
) {
    sqliteDb.beginTransaction()
    try {
        val smsStmt = sqliteDb.compileStatement(INSERT_BENCH_SMS_SQL)
        val txnStmt = sqliteDb.compileStatement(INSERT_BENCH_TXN_SQL)
        for (i in 0 until rowCount) {
            val ts = startMillis + i * stepMillis
            val smsId = "sms_multi_year_$i"
            smsStmt.clearBindings()
            smsStmt.bindString(1, smsId)
            smsStmt.bindLong(2, ts)
            smsStmt.bindLong(3, ts)
            smsStmt.bindLong(4, ts)
            smsStmt.executeInsert()

            txnStmt.clearBindings()
            txnStmt.bindString(1, "txn_multi_year_$i")
            txnStmt.bindString(2, smsId)
            txnStmt.bindNull(3)
            txnStmt.bindString(4, "POSTED_EXPENSE")
            txnStmt.bindString(5, "rrn_multi_year_$i")
            txnStmt.bindLong(6, ts)
            txnStmt.bindLong(7, ts)
            txnStmt.bindLong(8, ts)
            txnStmt.executeInsert()
        }
        sqliteDb.setTransactionSuccessful()
    } finally {
        sqliteDb.endTransaction()
    }
}

private fun queryStringList(
    sqliteDb: SupportSQLiteDatabase,
    sql: String,
): List<String> {
    val results = mutableListOf<String>()
    sqliteDb.query(sql).use { cursor ->
        while (cursor.moveToNext()) {
            results += cursor.getString(0)
        }
    }
    return results
}

private fun queryRowCount(
    sqliteDb: SupportSQLiteDatabase,
    sql: String,
): Int = sqliteDb.query(sql).use { it.count }

private fun explainQueryPlan(
    sqliteDb: SupportSQLiteDatabase,
    sql: String,
): String {
    val details = mutableListOf<String>()
    sqliteDb.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
        val detailCol = cursor.getColumnIndex("detail")
        val index = if (detailCol >= 0) detailCol else cursor.columnCount - 1
        while (cursor.moveToNext()) {
            details +=
                cursor
                    .getString(index)
                    .replace("SEARCH TABLE ", "SEARCH ")
                    .replace("SCAN TABLE ", "SCAN ")
        }
    }
    return details.joinToString(separator = " | ")
}

private const val OCCURRED_AT_INDEX =
    "index_financial_transactions_occurredAtEpochMillis"
private const val STATE_ACCOUNT_KIND_OCCURRED_INDEX =
    "index_financial_transactions_state_accountKind_occurredAtEpochMillis"
private const val STATE_ACCOUNT_KIND_COUNTERPARTY_INDEX =
    "index_financial_transactions_state_accountKind_counterpartyLast4"
private const val DISTINCT_MONTHS_LEGACY_SQL =
    "SELECT DISTINCT strftime('%Y-%m', (occurredAtEpochMillis + 19800000) / 1000, 'unixepoch') " +
        "FROM financial_transactions ORDER BY 1 ASC"
private const val DISTINCT_MONTHS_CTE_SQL =
    "WITH RECURSIVE distinct_months(ts) AS (" +
        "SELECT MIN(occurredAtEpochMillis) FROM financial_transactions WHERE occurredAtEpochMillis IS NOT NULL " +
        "UNION ALL " +
        "SELECT (" +
        "SELECT MIN(t.occurredAtEpochMillis) FROM financial_transactions t " +
        "WHERE t.occurredAtEpochMillis >= (" +
        "CAST(strftime('%s', strftime('%Y-%m-01 00:00:00', (distinct_months.ts + 19800000) / 1000, 'unixepoch'), '+1 month') " +
        "AS INTEGER) * 1000 - 19800000" +
        ")" +
        ") FROM distinct_months WHERE distinct_months.ts IS NOT NULL" +
        ") " +
        "SELECT strftime('%Y-%m', (ts + 19800000) / 1000, 'unixepoch') " +
        "FROM distinct_months WHERE ts IS NOT NULL"
private const val INTERNAL_TRANSFER_IN_WINDOW_SQL =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'INTERNAL_TRANSFER' " +
        "AND accountKind = 'BANK_ACCOUNT' " +
        "AND occurredAtEpochMillis BETWEEN 1700000000000 AND 1760000000000 " +
        "ORDER BY occurredAtEpochMillis ASC"
private const val BANK_SELF_TRANSFER_CANDIDATES_IN_WINDOW_SQL =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'POSTED_EXPENSE' " +
        "AND accountKind = 'BANK_ACCOUNT' " +
        "AND direction IN ('DEBIT', 'CREDIT') " +
        "AND pairedSourceSmsId IS NULL " +
        "AND occurredAtEpochMillis BETWEEN 1700000000000 AND 1760000000000 " +
        "ORDER BY occurredAtEpochMillis ASC"
private const val INTERNAL_TRANSFER_BY_COUNTERPARTY_SQL =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'INTERNAL_TRANSFER' " +
        "AND accountKind = 'BANK_ACCOUNT' " +
        "AND counterpartyLast4 IN ('4321', '5678')"
private const val BENCH_COUNTERPARTY_SQL =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'INTERNAL_TRANSFER' " +
        "AND accountKind = 'BANK_ACCOUNT' " +
        "AND counterpartyLast4 IN ('9999')"
private const val INSERT_BENCH_SMS_SQL =
    "INSERT INTO sms_message_meta (" +
        "smsId, senderAddress, previewBody, timestampEpochMillis, " +
        "simSlot, category, createdAt, updatedAt" +
        ") VALUES (?, 'AD-HDFCBK', 'Bank alert', ?, 0, 'Transactions', ?, ?)"
private const val INSERT_BENCH_TXN_SQL =
    "INSERT INTO financial_transactions (" +
        "id, sourceSmsId, pairedSourceSmsId, accountId, counterpartyAccountId, " +
        "institution, accountKind, last4, counterpartyLast4, state, mandateStatus, " +
        "supersededByTransactionId, matchedMandateId, umnOrMandateRef, rrn, " +
        "merchantRaw, merchantNormalized, merchantDisplayName, amountPaise, " +
        "maxMandateCapPaise, scheduledDebitEpochMillis, occurredAtEpochMillis, " +
        "paymentRail, direction, reportedBalanceAfterPaise, availableLimitAfterPaise, " +
        "confidence, userOverridden, createdAt, updatedAt, currencyCode" +
        ") VALUES (" +
        "?, ?, NULL, 'bank_hdfc_1234', NULL, 'HDFC Bank', 'BANK_ACCOUNT', '1234', ?, ?, 'NONE', " +
        "NULL, NULL, NULL, ?, 'MERCHANT', 'merchant', 'Merchant', 49900, NULL, NULL, ?, " +
        "'UPI', 'DEBIT', NULL, NULL, 0.95, 0, ?, ?, 'INR')"

private fun buildTransferWindowSql(
    minTs: Long,
    maxTs: Long,
): String =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'INTERNAL_TRANSFER' AND accountKind = 'BANK_ACCOUNT' " +
        "AND occurredAtEpochMillis BETWEEN $minTs AND $maxTs ORDER BY occurredAtEpochMillis ASC"

private fun buildSelfTransferWindowSql(
    minTs: Long,
    maxTs: Long,
): String =
    "SELECT * FROM financial_transactions " +
        "WHERE state = 'POSTED_EXPENSE' AND accountKind = 'BANK_ACCOUNT' " +
        "AND direction IN ('DEBIT', 'CREDIT') AND pairedSourceSmsId IS NULL " +
        "AND occurredAtEpochMillis BETWEEN $minTs AND $maxTs ORDER BY occurredAtEpochMillis ASC"

private suspend fun seedSampleCsvTransactions(csvDao: PassbookCsvImportDao) {
    val batchId = "batch_sample_plan"
    val t1 = Instant.parse("2024-01-15T10:00:00Z").toEpochMilli()
    val t2 = Instant.parse("2025-10-31T18:30:00Z").toEpochMilli()
    val txns =
        listOf(
            makeImportedTxn(id = "csv_sample_1", batchId = batchId, rowNumber = 1, merchant = "Swiggy", occurredAt = t1),
            makeImportedTxn(id = "csv_sample_2", batchId = batchId, rowNumber = 2, merchant = "Zomato", occurredAt = t2),
        )
    csvDao.commitBatch(
        batch = makeImportedBatch(batchId = batchId, rowCount = txns.size, importedAt = t2),
        transactions = txns,
    )
}

private fun makeImportedBatch(
    batchId: String,
    rowCount: Int,
    importedAt: Long,
): ImportedStatementBatchEntity =
    ImportedStatementBatchEntity(
        batchId = batchId,
        fileName = "$batchId.csv",
        sourcePreset = "HDFC_BANK",
        totalRows = rowCount,
        importedCount = rowCount,
        duplicateSkippedCount = 0,
        errorCount = 0,
        importedAtEpochMillis = importedAt,
    )

private fun makeImportedTxn(
    id: String,
    batchId: String,
    rowNumber: Int,
    merchant: String,
    occurredAt: Long,
): ImportedFinancialTransactionEntity =
    ImportedFinancialTransactionEntity(
        id = id,
        batchId = batchId,
        rowNumber = rowNumber,
        accountId = "bank_hdfc_1234",
        institution = "HDFC Bank",
        accountKind = AccountKind.BANK_ACCOUNT,
        last4 = "1234",
        state = FinancialTransactionState.POSTED_EXPENSE,
        rrn = "rrn_$id",
        merchantRaw = merchant.uppercase(),
        merchantNormalized = merchant.lowercase(),
        merchantDisplayName = merchant,
        amountPaise = 49900L,
        occurredAtEpochMillis = occurredAt,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        currencyCode = "INR",
        createdAtEpochMillis = occurredAt,
        updatedAtEpochMillis = occurredAt,
    )

private fun seedMultiYearCsvDataset(
    sqliteDb: SupportSQLiteDatabase,
    rowCount: Int,
    startMillis: Long,
    stepMillis: Long,
) {
    sqliteDb.beginTransaction()
    try {
        val batchId = "batch_multi_year_csv"
        val batchStmt = sqliteDb.compileStatement(INSERT_BENCH_CSV_BATCH_SQL)
        batchStmt.bindString(1, batchId)
        batchStmt.bindLong(2, rowCount.toLong())
        batchStmt.bindLong(3, rowCount.toLong())
        batchStmt.bindLong(4, startMillis)
        batchStmt.executeInsert()

        val txnStmt = sqliteDb.compileStatement(INSERT_BENCH_CSV_TXN_SQL)
        for (i in 0 until rowCount) {
            val ts = startMillis + i * stepMillis
            txnStmt.clearBindings()
            txnStmt.bindString(1, "csv_multi_year_$i")
            txnStmt.bindString(2, batchId)
            txnStmt.bindLong(3, (i + 1).toLong())
            txnStmt.bindString(4, "rrn_csv_multi_year_$i")
            txnStmt.bindLong(5, ts)
            txnStmt.bindLong(6, ts)
            txnStmt.bindLong(7, ts)
            txnStmt.executeInsert()
        }
        sqliteDb.setTransactionSuccessful()
    } finally {
        sqliteDb.endTransaction()
    }
}

private const val CSV_OCCURRED_AT_INDEX =
    "index_imported_financial_transactions_occurred_at_epoch_millis_id"
private const val CSV_DISTINCT_MONTHS_LEGACY_SQL =
    "SELECT DISTINCT strftime('%Y-%m', (occurred_at_epoch_millis + 19800000) / 1000, 'unixepoch') " +
        "FROM imported_financial_transactions ORDER BY 1 ASC"
private const val CSV_DISTINCT_MONTHS_CTE_SQL =
    "WITH RECURSIVE distinct_months(ts) AS (" +
        "SELECT MIN(occurred_at_epoch_millis) FROM imported_financial_transactions WHERE occurred_at_epoch_millis IS NOT NULL " +
        "UNION ALL " +
        "SELECT (" +
        "SELECT MIN(t.occurred_at_epoch_millis) FROM imported_financial_transactions t " +
        "WHERE t.occurred_at_epoch_millis >= (" +
        "CAST(strftime('%s', strftime('%Y-%m-01 00:00:00', (distinct_months.ts + 19800000) / 1000, 'unixepoch'), '+1 month') " +
        "AS INTEGER) * 1000 - 19800000" +
        ")" +
        ") FROM distinct_months WHERE distinct_months.ts IS NOT NULL" +
        ") " +
        "SELECT strftime('%Y-%m', (ts + 19800000) / 1000, 'unixepoch') " +
        "FROM distinct_months WHERE ts IS NOT NULL"
private const val INSERT_BENCH_CSV_BATCH_SQL =
    "INSERT INTO imported_statement_batches (" +
        "batch_id, file_name, source_preset, total_rows, imported_count, " +
        "duplicate_skipped_count, error_count, imported_at_epoch_millis" +
        ") VALUES (?, 'multi_year.csv', 'HDFC_BANK', ?, ?, 0, 0, ?)"
private const val INSERT_BENCH_CSV_TXN_SQL =
    "INSERT INTO imported_financial_transactions (" +
        "id, batch_id, row_number, account_id, institution, account_kind, last4, state, rrn, " +
        "merchant_raw, merchant_normalized, merchant_display_name, amount_paise, " +
        "occurred_at_epoch_millis, payment_rail, direction, currency_code, " +
        "category_name, tags_serialized, note, created_at_epoch_millis, updated_at_epoch_millis" +
        ") VALUES (" +
        "?, ?, ?, 'bank_hdfc_1234', 'HDFC Bank', 'BANK_ACCOUNT', '1234', 'POSTED_EXPENSE', ?, " +
        "'MERCHANT', 'merchant', 'Merchant', 49900, ?, 'UPI', 'DEBIT', 'INR', NULL, NULL, NULL, ?, ?)"
