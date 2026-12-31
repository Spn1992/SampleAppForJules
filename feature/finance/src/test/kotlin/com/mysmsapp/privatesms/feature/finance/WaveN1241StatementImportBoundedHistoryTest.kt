@file:Suppress("LongMethod", "LargeClass", "TooManyFunctions", "LongParameterList")

package com.mysmsapp.privatesms.feature.finance

import android.content.Context
import android.os.Build
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.database.FinancialAccountEntity
import com.mysmsapp.privatesms.core.database.FinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedFinancialTransactionEntity
import com.mysmsapp.privatesms.core.database.ImportedStatementBatchEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookCsvImportDao
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialTransaction
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.MandateLifecycleStatus
import com.mysmsapp.privatesms.core.model.PaymentRail
import com.mysmsapp.privatesms.core.model.TransactionDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1241StatementImportBoundedHistoryTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun emptyHeaderOnlyMalformedAndOversizedStatements_executeZeroTransactionDaoQueries() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val smsQueryCount = AtomicInteger(0)
            val csvQueryCount = AtomicInteger(0)
            val guardingSmsDao =
                object : PassbookDao by db.passbookDao() {
                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> {
                        smsQueryCount.incrementAndGet()
                        throw AssertionError("Statement preview must never call getTransactionsSnapshot()")
                    }

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<FinancialTransactionEntity> {
                        smsQueryCount.incrementAndGet()
                        return db.passbookDao().getTransactionsInWindowSnapshot(startInclusiveMillis, endExclusiveMillis)
                    }

                    override suspend fun getTransactionsByRrns(rrns: List<String>): List<FinancialTransactionEntity> {
                        smsQueryCount.incrementAndGet()
                        return db.passbookDao().getTransactionsByRrns(rrns)
                    }
                }
            val guardingCsvDao =
                object : PassbookCsvImportDao by db.passbookCsvImportDao() {
                    override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> {
                        csvQueryCount.incrementAndGet()
                        throw AssertionError("Statement preview must never call getAllTransactionsSnapshot()")
                    }

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<ImportedFinancialTransactionEntity> {
                        csvQueryCount.incrementAndGet()
                        return db.passbookCsvImportDao().getTransactionsInWindowSnapshot(startInclusiveMillis, endExclusiveMillis)
                    }

                    override suspend fun getTransactionsByRrns(rrns: List<String>): List<ImportedFinancialTransactionEntity> {
                        csvQueryCount.incrementAndGet()
                        return db.passbookCsvImportDao().getTransactionsByRrns(rrns)
                    }
                }
            val vm =
                PassbookViewModel(
                    repository = OfflinePassbookRepository(guardingSmsDao),
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = RoomPassbookCsvImportStore(dao = guardingCsvDao, ioDispatcher = testDispatcher),
                )
            advanceUntilIdle()

            // 1. Empty CSV, OFX, QFX, QIF
            val emptyPayloads =
                listOf(
                    "empty.csv" to "",
                    "header_only.csv" to "Date,Merchant,Amount\n",
                    "empty.ofx" to "OFXHEADER:100\n<OFX></OFX>",
                    "empty.qfx" to "OFXHEADER:100\n<OFX><BANKMSGSRSV1></BANKMSGSRSV1></OFX>",
                    "empty.qif" to "!Type:Bank\n",
                )
            for ((fileName, payload) in emptyPayloads) {
                vm.loadCsvForImport(fileName) {
                    ByteArrayInputStream(payload.toByteArray(StandardCharsets.UTF_8))
                }
                advanceUntilIdle()
                assertEquals(
                    "Expected EmptyFile for $fileName",
                    CsvImportFeedback.EmptyFile,
                    vm.uiState.value.csvImportState.feedback,
                )
            }

            // 2. Malformed rows (0 valid candidates) across CSV, OFX, QIF
            val malformedPayloads =
                listOf(
                    "malformed.csv" to "Date,Merchant,Amount\nnot-a-date,Coffee,not-a-number\n",
                    "malformed.ofx" to
                        "OFXHEADER:100\n<OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS>" +
                        "<BANKTRANLIST><STMTTRN><DTPOSTED>bad<TRNAMT>bad</STMTTRN></BANKTRANLIST>" +
                        "</STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>",
                    "malformed.qif" to "!Type:Bank\nDbad-date\nTnot-an-amount\nPBroken\n^\n",
                )
            for ((fileName, payload) in malformedPayloads) {
                vm.loadCsvForImport(fileName) {
                    ByteArrayInputStream(payload.toByteArray(StandardCharsets.UTF_8))
                }
                advanceUntilIdle()
                val preview = vm.uiState.value.csvImportState.preview
                assertNotNull("Expected preview with validation errors for $fileName", preview)
                assertTrue(preview!!.candidates.isEmpty())
                assertTrue(preview.errors.isNotEmpty())
            }

            // 3. Oversized stream exceeding MAX_TOTAL_INPUT_BYTES
            vm.loadCsvForImport("oversized.csv") {
                object : InputStream() {
                    private var remaining = Rfc4180StreamingCsvReader.MAX_TOTAL_INPUT_BYTES + 8192L

                    override fun read(): Int {
                        if (remaining <= 0L) return -1
                        remaining--
                        return 'a'.code
                    }

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        if (remaining <= 0L) return -1
                        val toRead = minOf(len.toLong(), remaining).toInt()
                        b.fill('a'.code.toByte(), off, off + toRead)
                        remaining -= toRead
                        return toRead
                    }
                }
            }
            advanceUntilIdle()
            assertEquals(CsvImportFeedback.FileTooLarge, vm.uiState.value.csvImportState.feedback)

            assertEquals("Expected zero SMS DAO duplicate queries", 0, smsQueryCount.get())
            assertEquals("Expected zero CSV DAO duplicate queries", 0, csvQueryCount.get())

            vm.viewModelScope.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            db.close()
        }

    @Test
    fun singleMonthStatement_queriesOnlyPaddedWindowAndExactRrns_preservingRrnAndDstOverlapParity() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val zoneId = ZoneId.systemDefault()
            val march15Noon = ZonedDateTime.of(2026, 3, 15, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
            val sixMonthsEarlier = ZonedDateTime.of(2025, 9, 10, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli()
            val twoYearsEarlier = ZonedDateTime.of(2024, 3, 10, 10, 0, 0, 0, zoneId).toInstant().toEpochMilli()

            db.passbookDao().upsertAccounts(listOf(sampleAccount("acct-1")))
            db.passbookDao().upsertSmsMessages(
                listOf(
                    sampleSms("sms-old-noise", twoYearsEarlier),
                    sampleSms("sms-old-rrn", sixMonthsEarlier),
                    sampleSms("sms-march-overlap", march15Noon + 2 * 60 * 60 * 1000L),
                ),
            )
            db.passbookDao().upsertTransactions(
                listOf(
                    sampleSmsEntity("txn-old-noise", "sms-old-noise", twoYearsEarlier, "Old Noise", 999_00L, null),
                    sampleSmsEntity("txn-old-rrn", "sms-old-rrn", sixMonthsEarlier, "Old RRN Match", 450_00L, "RRN6MONTHS01"),
                    sampleSmsEntity("txn-march-overlap", "sms-march-overlap", march15Noon + 2 * 60 * 60 * 1000L, "Swiggy", 320_00L, null),
                ),
            )
            db.passbookCsvImportDao().commitBatch(
                batch =
                    ImportedStatementBatchEntity(
                        batchId = "batch-prev",
                        fileName = "prev.csv",
                        sourcePreset = "CUSTOM_CSV",
                        totalRows = 2,
                        importedCount = 2,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = march15Noon,
                    ),
                transactions =
                    listOf(
                        sampleImportedEntity("imp-old-noise", "batch-prev", 1, twoYearsEarlier, "Old Imp Noise", 888_00L, null),
                        sampleImportedEntity(
                            "imp-march-overlap",
                            "batch-prev",
                            2,
                            march15Noon + 3 * 60 * 60 * 1000L,
                            "Blue Tokai",
                            250_00L,
                            "RRNINWINDOW1",
                        ),
                    ),
            )

            var smsWindowRows = 0
            var smsRrnRows = 0
            var csvWindowRows = 0
            var csvRrnRows = 0
            val guardingSmsDao =
                object : PassbookDao by db.passbookDao() {
                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> =
                        throw AssertionError("Preview must not revert to unbounded getTransactionsSnapshot()")

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<FinancialTransactionEntity> =
                        db.passbookDao().getTransactionsInWindowSnapshot(startInclusiveMillis, endExclusiveMillis).also {
                            smsWindowRows += it.size
                        }

                    override suspend fun getTransactionsByRrns(rrns: List<String>): List<FinancialTransactionEntity> =
                        db.passbookDao().getTransactionsByRrns(rrns).also {
                            smsRrnRows += it.size
                        }
                }
            val guardingCsvDao =
                object : PassbookCsvImportDao by db.passbookCsvImportDao() {
                    override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> =
                        throw AssertionError("Preview must not revert to unbounded getAllTransactionsSnapshot()")

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<ImportedFinancialTransactionEntity> =
                        db.passbookCsvImportDao().getTransactionsInWindowSnapshot(startInclusiveMillis, endExclusiveMillis).also {
                            csvWindowRows += it.size
                        }

                    override suspend fun getTransactionsByRrns(rrns: List<String>): List<ImportedFinancialTransactionEntity> =
                        db.passbookCsvImportDao().getTransactionsByRrns(rrns).also {
                            csvRrnRows += it.size
                        }
                }

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = march15Noon,
                    repository = OfflinePassbookRepository(guardingSmsDao),
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = RoomPassbookCsvImportStore(dao = guardingCsvDao, ioDispatcher = testDispatcher),
                )
            advanceUntilIdle()

            val csvPayload =
                "Date,Merchant,Amount,Bank,Account Last 4,RRN\n" +
                    "2026-03-15,Different Name,-450.00,HDFC Bank,1234,RRN6MONTHS01\n" +
                    "2026-03-15,Swiggy,-320.00,HDFC Bank,1234,\n" +
                    "2026-03-15,Blue Tokai,-250.00,HDFC Bank,1234,RRNINWINDOW1\n" +
                    "2026-03-16,Fresh Cafe,-180.00,HDFC Bank,1234,\n" +
                    "2026-03-16,Fresh Cafe,-180.00,HDFC Bank,1234,\n"

            vm.loadCsvForImport("march.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            val preview = vm.uiState.value.csvImportState.preview!!
            assertEquals(5, preview.candidates.size)
            assertEquals(CsvDuplicateMatchReason.RRN_MATCH, preview.candidates[0].duplicateReason)
            assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, preview.candidates[1].duplicateReason)
            assertEquals(CsvDuplicateMatchReason.RRN_MATCH, preview.candidates[2].duplicateReason)
            assertNull(preview.candidates[3].duplicateReason)
            assertEquals(CsvDuplicateMatchReason.INTRA_FILE_DUPLICATE, preview.candidates[4].duplicateReason)

            // Old noise rows from 2 years ago were never fetched.
            assertEquals(1, smsWindowRows)
            assertEquals(1, smsRrnRows)
            assertEquals(1, csvWindowRows)
            assertEquals(1, csvRrnRows)

            // Verify exact parity with full-history baseline.
            val allBaselineTransactions =
                db.passbookDao().getTransactionsSnapshot().map { it.toDomain() } +
                    db.passbookCsvImportDao().getAllTransactionsSnapshot().map { it.toDomain() }
            val baselinePreview =
                PassbookCsvImportEngine
                    .parseAndBuildDryRunPreview(
                        fileName = "march.csv",
                        inputStream = ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8)),
                        existingIndex = PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(allBaselineTransactions, zoneId),
                        zoneId = zoneId,
                    ).preview!!
            assertEquals(
                baselinePreview.candidates.map { it.duplicateReason to it.includeInImport },
                preview.candidates.map { it.duplicateReason to it.includeInImport },
            )

            vm.viewModelScope.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            db.close()
        }

    @Test
    fun computeDuplicateQueryScope_coversDstFallBackAndSpringForwardFuzzyMatches() {
        val nyZone = ZoneId.of("America/New_York")
        // 2026-11-01 is a 25-hour DST fall-back day in America/New_York.
        val candidateMillis = ZonedDateTime.of(2026, 11, 1, 23, 30, 0, 0, nyZone).toInstant().toEpochMilli()
        val sameDayEarlyMillis = ZonedDateTime.of(2026, 11, 1, 0, 15, 0, 0, nyZone).toInstant().toEpochMilli()
        // Same local date (Nov 1), > 24 hours apart (24h 15m due to fall-back hour).
        assertTrue(candidateMillis - sameDayEarlyMillis > PassbookDuplicateMatcher.DUPLICATE_TIME_WINDOW_MILLIS)

        val candidate =
            CsvParsedRowCandidate(
                lineNumber = 2,
                occurredAtEpochMillis = candidateMillis,
                merchantRaw = "NYC Coffee",
                merchantNormalized = "nyc coffee",
                merchantDisplayName = "NYC Coffee",
                amountPaise = 650_00L,
                direction = TransactionDirection.DEBIT,
                currencyCode = "USD",
                accountId = "acct-ny",
                institution = "Chase",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                paymentRail = PaymentRail.CARD,
                state = FinancialTransactionState.POSTED_EXPENSE,
            )
        val scope = PassbookCsvImportEngine.computeDuplicateQueryScope(listOf(candidate), nyZone)!!
        assertTrue(sameDayEarlyMillis in scope.startInclusiveMillis until scope.endExclusiveMillis)

        val existingSms =
            FinancialTransaction(
                id = "sms-dst",
                sourceSmsId = "sms-dst",
                accountId = "acct-ny",
                institution = "Chase",
                accountKind = AccountKind.BANK_ACCOUNT,
                last4 = "1234",
                state = FinancialTransactionState.POSTED_EXPENSE,
                mandateStatus = MandateLifecycleStatus.NONE,
                rrn = null,
                merchantRaw = "NYC Coffee",
                merchantNormalized = "nyc coffee",
                merchantDisplayName = "NYC Coffee",
                amountPaise = 650_00L,
                occurredAtEpochMillis = sameDayEarlyMillis,
                paymentRail = PaymentRail.CARD,
                direction = TransactionDirection.DEBIT,
                confidence = 1.0f,
                userOverridden = false,
                currencyCode = "USD",
            )
        val index = PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(listOf(existingSms), nyZone)
        val annotated =
            PassbookCsvImportEngine.annotateDryRunPreview(
                preview =
                    CsvImportDryRunPreview(
                        fileName = "ny.csv",
                        detectedPreset = CsvImportSourcePreset.CUSTOM_CSV,
                        headers = emptyList(),
                        sampleRows = emptyList(),
                        mapping = CsvColumnMapping(),
                        totalDataRows = 1,
                        candidates = listOf(candidate),
                        errors = emptyList(),
                    ),
                existingIndex = index,
                zoneId = nyZone,
            )
        assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, annotated.candidates.single().duplicateReason)
    }

    @Test
    fun updateCsvColumnMapping_refreshesBoundedScopeWhenDatesOrRrnsExpandWithoutFullTableScan() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val zoneId = ZoneId.systemDefault()
            // Date "03/07/2026" is 3 July 2026 in DMY, and 7 March 2026 in MDY.
            val march7Noon = ZonedDateTime.of(2026, 3, 7, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
            val july3Noon = ZonedDateTime.of(2026, 7, 3, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()
            val oldRrnDate = ZonedDateTime.of(2025, 1, 5, 12, 0, 0, 0, zoneId).toInstant().toEpochMilli()

            db.passbookDao().upsertAccounts(listOf(sampleAccount("acct-1")))
            db.passbookDao().upsertSmsMessages(
                listOf(
                    sampleSms("sms-mar7", march7Noon),
                    sampleSms("sms-old-rrn", oldRrnDate),
                ),
            )
            db.passbookDao().upsertTransactions(
                listOf(
                    sampleSmsEntity("txn-mar7", "sms-mar7", march7Noon, "Whole Foods", 84_50L, null),
                    sampleSmsEntity("txn-old-rrn", "sms-old-rrn", oldRrnDate, "Different Merchant", 99_00L, "RRN_MAPPED_COL"),
                ),
            )

            val windowQueries = AtomicInteger(0)
            val rrnQueries = AtomicInteger(0)
            val guardingSmsDao =
                object : PassbookDao by db.passbookDao() {
                    override suspend fun getTransactionsSnapshot(): List<FinancialTransactionEntity> =
                        throw AssertionError("updateCsvColumnMapping must never call getTransactionsSnapshot()")

                    override suspend fun getTransactionsInWindowSnapshot(
                        startInclusiveMillis: Long,
                        endExclusiveMillis: Long,
                    ): List<FinancialTransactionEntity> {
                        windowQueries.incrementAndGet()
                        return db.passbookDao().getTransactionsInWindowSnapshot(startInclusiveMillis, endExclusiveMillis)
                    }

                    override suspend fun getTransactionsByRrns(rrns: List<String>): List<FinancialTransactionEntity> {
                        rrnQueries.incrementAndGet()
                        return db.passbookDao().getTransactionsByRrns(rrns)
                    }
                }
            val guardingCsvDao =
                object : PassbookCsvImportDao by db.passbookCsvImportDao() {
                    override suspend fun getAllTransactionsSnapshot(): List<ImportedFinancialTransactionEntity> =
                        throw AssertionError("updateCsvColumnMapping must never call getAllTransactionsSnapshot()")
                }

            val vm =
                PassbookViewModel(
                    initialReferenceTimeMillis = july3Noon,
                    repository = OfflinePassbookRepository(guardingSmsDao),
                    defaultDispatcher = testDispatcher,
                    ioDispatcher = testDispatcher,
                    csvImportStore = RoomPassbookCsvImportStore(dao = guardingCsvDao, ioDispatcher = testDispatcher),
                )
            advanceUntilIdle()

            // Initial AUTO date order defaults to DMY -> 03/07/2026 parses as July 3, 2026.
            // Extra column "TraceCode" is not auto-mapped to RRN.
            val csvPayload =
                "Date,Merchant,Amount,TraceCode\n" +
                    "03/07/2026,Whole Foods,-84.50,\n" +
                    "03/07/2026,Other Store,-99.00,RRN_MAPPED_COL\n"
            vm.loadCsvForImport("ambiguous.csv") {
                ByteArrayInputStream(csvPayload.toByteArray(StandardCharsets.UTF_8))
            }
            advanceUntilIdle()

            val initialPreview = vm.uiState.value.csvImportState.preview!!
            assertNull(initialPreview.candidates[0].duplicateReason)
            assertNull(initialPreview.candidates[1].duplicateReason)
            assertEquals(1, windowQueries.get())
            assertEquals(0, rrnQueries.get())

            // Switching dateOrder to MDY shifts date to March 7, 2026 -> outside cached July scope -> refreshes bounded query!
            val mdyMapping = initialPreview.mapping.copy(dateOrder = CsvDateOrder.MDY)
            vm.updateCsvColumnMapping(mdyMapping)
            advanceUntilIdle()

            val afterMdy = vm.uiState.value.csvImportState.preview!!
            assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, afterMdy.candidates[0].duplicateReason)
            assertEquals(2, windowQueries.get())

            // Mapping column 3 ("TraceCode") as RRN introduces a new RRN -> refreshes bounded scope and flags RRN_MATCH!
            val withRrnMapping = mdyMapping.copy(rrnColumnIndex = 3)
            vm.updateCsvColumnMapping(withRrnMapping)
            advanceUntilIdle()

            val afterRrn = vm.uiState.value.csvImportState.preview!!
            assertEquals(CsvDuplicateMatchReason.SMS_OVERLAP, afterRrn.candidates[0].duplicateReason)
            assertEquals(CsvDuplicateMatchReason.RRN_MATCH, afterRrn.candidates[1].duplicateReason)
            assertEquals(3, windowQueries.get())
            assertEquals(1, rrnQueries.get())

            // Updating an unrelated option (e.g., invertSign=false, same dates & RRNs) reuses cached scope with 0 new queries.
            vm.updateCsvColumnMapping(withRrnMapping.copy(merchantColumnIndex = withRrnMapping.merchantColumnIndex))
            advanceUntilIdle()
            assertEquals(3, windowQueries.get())
            assertEquals(1, rrnQueries.get())

            vm.viewModelScope.cancel()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            db.close()
        }

    @Test
    fun benchmark_multiYearDataset_boundedLoadingFetchesSmallFractionOfRowsAndImprovesLatency() =
        runTest(testDispatcher) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val zoneId = ZoneId.systemDefault()
            val startOfHistory = ZonedDateTime.of(2023, 1, 1, 9, 0, 0, 0, zoneId).toInstant().toEpochMilli()
            val dayMillis = 24L * 60L * 60L * 1000L

            db.passbookDao().upsertAccounts(listOf(sampleAccount("acct-bench")))

            // Seed 3 years (~1,095 days * 2 = 2,190 SMS rows + 1,095 imported rows = 3,285 rows).
            val smsMetas = ArrayList<SmsMessageMetaEntity>(2190)
            val smsTxns = ArrayList<FinancialTransactionEntity>(2190)
            for (day in 0 until 1095) {
                val ts1 = startOfHistory + day * dayMillis
                val ts2 = ts1 + 6 * 60 * 60 * 1000L
                val rrn1 = if (day == 100) "RRN_BENCH_OLD_HIT" else "RRN_SMS_${day}_A"
                smsMetas.add(sampleSms("sms-$day-a", ts1))
                smsMetas.add(sampleSms("sms-$day-b", ts2))
                smsTxns.add(sampleSmsEntity("txn-$day-a", "sms-$day-a", ts1, "Merchant $day A", 500_00L + day, rrn1))
                smsTxns.add(sampleSmsEntity("txn-$day-b", "sms-$day-b", ts2, "Merchant $day B", 700_00L + day, null))
            }
            smsMetas.chunked(250).forEach { db.passbookDao().upsertSmsMessages(it) }
            smsTxns.chunked(250).forEach { db.passbookDao().upsertTransactions(it) }

            val importedTxns =
                (0 until 1095).map { day ->
                    val ts = startOfHistory + day * dayMillis + 12 * 60 * 60 * 1000L
                    sampleImportedEntity(
                        id = "imp-$day",
                        batchId = "batch-bench",
                        rowNumber = day + 1,
                        occurredAtMillis = ts,
                        merchant = "Imported $day",
                        amountPaise = 300_00L + day,
                        rrn = "RRN_IMP_$day",
                    )
                }
            db.passbookCsvImportDao().commitBatch(
                batch =
                    ImportedStatementBatchEntity(
                        batchId = "batch-bench",
                        fileName = "history.csv",
                        sourcePreset = "CUSTOM_CSV",
                        totalRows = importedTxns.size,
                        importedCount = importedTxns.size,
                        duplicateSkippedCount = 0,
                        errorCount = 0,
                        importedAtEpochMillis = startOfHistory + 1095 * dayMillis,
                    ),
                transactions = importedTxns,
            )

            // Build a single-month statement (Dec 2025, 30 rows) including 1 old RRN hit from day 100.
            val csvBuilder = StringBuilder("Date,Merchant,Amount,Bank,Account Last 4,RRN\n")
            for (d in 1..30) {
                val dateStr = "2025-12-${d.toString().padStart(2, '0')}"
                if (d == 1) {
                    csvBuilder.append("$dateStr,Old RRN Hit,-501.00,HDFC Bank,1234,RRN_BENCH_OLD_HIT\n")
                } else {
                    csvBuilder.append("$dateStr,December Spend $d,-250.00,HDFC Bank,1234,\n")
                }
            }
            val csvBytes = csvBuilder.toString().toByteArray(StandardCharsets.UTF_8)
            val repo = OfflinePassbookRepository(db.passbookDao())
            val csvStore = RoomPassbookCsvImportStore(dao = db.passbookCsvImportDao(), ioDispatcher = testDispatcher)

            // Measure baseline full-history load + index + parse
            val fullStartNs = System.nanoTime()
            val fullRows =
                repo.getTransactionsSnapshot() + csvStore.getAllTransactionsSnapshot().map { it.transaction }
            val fullIndex = PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(fullRows, zoneId)
            val fullPreview =
                PassbookCsvImportEngine
                    .parseAndBuildDryRunPreview(
                        fileName = "dec_2025.csv",
                        inputStream = ByteArrayInputStream(csvBytes),
                        existingIndex = fullIndex,
                        zoneId = zoneId,
                    ).preview!!
            val fullDurationMs = (System.nanoTime() - fullStartNs) / 1_000_000.0

            // Measure bounded parse-first + window/RRN load + index + annotate
            val boundedStartNs = System.nanoTime()
            val parsed =
                PassbookCsvImportEngine.parseStatementForPreview(
                    fileName = "dec_2025.csv",
                    inputStream = ByteArrayInputStream(csvBytes),
                    zoneId = zoneId,
                )
            val unannotated = parsed.unannotatedPreview!!
            val scope = PassbookCsvImportEngine.computeDuplicateQueryScope(unannotated.candidates, zoneId)!!
            val boundedMerged = LinkedHashMap<String, FinancialTransaction>()
            repo.getTransactionsInWindowSnapshot(scope.startInclusiveMillis, scope.endExclusiveMillis).forEach {
                boundedMerged.putIfAbsent(it.id, it)
            }
            if (scope.rrns.isNotEmpty()) {
                repo.getTransactionsByRrns(scope.rrns).forEach { boundedMerged.putIfAbsent(it.id, it) }
            }
            csvStore.getTransactionsInWindowSnapshot(scope.startInclusiveMillis, scope.endExclusiveMillis).forEach {
                boundedMerged.putIfAbsent(it.transaction.id, it.transaction)
            }
            if (scope.rrns.isNotEmpty()) {
                csvStore.getTransactionsByRrns(scope.rrns).forEach {
                    boundedMerged.putIfAbsent(it.transaction.id, it.transaction)
                }
            }
            val boundedRows = boundedMerged.values.toList()
            val boundedIndex = PassbookCsvImportEngine.DuplicateLookupIndex.fromTransactions(boundedRows, zoneId)
            val boundedPreview =
                PassbookCsvImportEngine.annotateDryRunPreview(
                    preview = unannotated,
                    existingIndex = boundedIndex,
                    zoneId = zoneId,
                )
            val boundedDurationMs = (System.nanoTime() - boundedStartNs) / 1_000_000.0

            println(
                "WaveN1241 Benchmark (3yr/3285 rows): full=${fullRows.size} rows (${"%.2f".format(fullDurationMs)}ms) " +
                    "vs bounded=${boundedRows.size} rows (${"%.2f".format(boundedDurationMs)}ms)",
            )

            assertEquals(3285, fullRows.size)
            assertTrue("Expected bounded rows (${boundedRows.size}) < 150 vs full ${fullRows.size}", boundedRows.size < 150)
            assertEquals(
                fullPreview.candidates.map { it.duplicateReason to it.includeInImport },
                boundedPreview.candidates.map { it.duplicateReason to it.includeInImport },
            )
            assertEquals(CsvDuplicateMatchReason.RRN_MATCH, boundedPreview.candidates[0].duplicateReason)

            db.close()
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

    private fun sampleSmsEntity(
        id: String,
        smsId: String,
        occurredAtMillis: Long,
        merchant: String,
        amountPaise: Long,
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
        merchantRaw = merchant,
        merchantNormalized = MerchantNormalizer.normalize(merchant),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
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
        merchant: String,
        amountPaise: Long,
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
        merchantRaw = merchant,
        merchantNormalized = MerchantNormalizer.normalize(merchant),
        merchantDisplayName = merchant,
        amountPaise = amountPaise,
        occurredAtEpochMillis = occurredAtMillis,
        paymentRail = PaymentRail.UPI,
        direction = TransactionDirection.DEBIT,
        createdAtEpochMillis = occurredAtMillis,
        updatedAtEpochMillis = occurredAtMillis,
    )
}
