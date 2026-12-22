package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.MmsBatchQueryHelper
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN104BackupPreEstimatorBatchTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        CountingSqliteTelephonyProvider.resetDatabase()
        Robolectric.buildContentProvider(CountingSqliteTelephonyProvider::class.java).create("sms")
        Robolectric.buildContentProvider(CountingSqliteTelephonyProvider::class.java).create("mms")
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
        CountingSqliteTelephonyProvider.closeDatabase()
    }

    @Test
    fun unfilteredEstimate_1000MmsAnd5000Sms_batchesPartQueriesInto5CallsAndMatchesExactTotals() =
        runTest {
            val nowMs = 1_760_000_000_000L
            val attachmentFile = tempFolder.newFile("mms_batch_photo.jpg").apply { writeBytes(ByteArray(2048) { 7 }) }
            val expectedBytes = populateLargeFixture(nowMs = nowMs, smsCount = 5_000, mmsCount = 1_000, attachmentFile = attachmentFile)
            val estimator = createEstimator(StandardTestDispatcher(testScheduler))

            CountingSqliteTelephonyProvider.resetCounters()
            val estimate = estimator.estimateBackup(BackupContentSelection(), nowMs)

            assertEquals(5_000, estimate.smsCount)
            assertEquals(1_000, estimate.mmsCount)
            assertEquals(1_000, estimate.mmsAttachmentCount)
            assertEquals(expectedBytes, estimate.estimatedAttachmentBytes)
            assertEquals(1, CountingSqliteTelephonyProvider.smsTableQueryCount.get())
            assertEquals(1, CountingSqliteTelephonyProvider.mmsTableQueryCount.get())
            assertEquals(5, CountingSqliteTelephonyProvider.batchPartQueryCount.get())
            assertEquals(0, CountingSqliteTelephonyProvider.singlePartQueryCount.get())
            assertEquals(7, CountingSqliteTelephonyProvider.totalQueryCount())
        }

    @Test
    fun partBatchFallback_matchesExactCountsAndBytesWhenProviderRejectsCollectionOrOmitsMid() =
        runTest {
            val nowMs = 1_760_000_000_000L
            val attachmentFile = tempFolder.newFile("mms_fallback.jpg").apply { writeBytes(ByteArray(3072) { 3 }) }
            populateLargeFixture(nowMs = nowMs, smsCount = 50, mmsCount = 250, attachmentFile = attachmentFile)
            val estimator = createEstimator(StandardTestDispatcher(testScheduler))

            CountingSqliteTelephonyProvider.resetCounters()
            val expected = estimator.estimateBackup(BackupContentSelection(), nowMs)
            assertEquals(2, CountingSqliteTelephonyProvider.batchPartQueryCount.get())
            assertEquals(0, CountingSqliteTelephonyProvider.singlePartQueryCount.get())

            val failureModes =
                listOf(
                    PartBatchFailureMode.RETURN_NULL,
                    PartBatchFailureMode.OMIT_MSG_ID_COLUMN,
                    PartBatchFailureMode.THROW_SECURITY_EXCEPTION,
                    PartBatchFailureMode.THROW_ILLEGAL_ARGUMENT_EXCEPTION,
                )
            for (mode in failureModes) {
                CountingSqliteTelephonyProvider.resetCounters()
                CountingSqliteTelephonyProvider.partBatchFailureMode = mode
                val fallbackEstimate = estimator.estimateBackup(BackupContentSelection(), nowMs)
                assertEquals("Estimate mismatch for failure mode $mode", expected, fallbackEstimate)
                assertEquals(
                    "Should only attempt batch once before sticky fallback for $mode",
                    1,
                    CountingSqliteTelephonyProvider.batchPartQueryCount.get(),
                )
                assertEquals(
                    "Expected per-message fallback queries for $mode",
                    250,
                    CountingSqliteTelephonyProvider.singlePartQueryCount.get(),
                )
            }
        }

    @Test
    fun predicatePushdown_handlesSmsDateSentFallbackAndLegacyMmsMillisWithParameterizedSelection() =
        runTest {
            val nowMs = 1_760_000_000_000L
            val windowStartMs = nowMs - 10L * DAY_MS
            val windowEndMs = nowMs - 1L * DAY_MS
            val insideMs = nowMs - 5L * DAY_MS
            val tooOldMs = nowMs - 30L * DAY_MS
            val attachmentFile = tempFolder.newFile("scoped_photo.jpg").apply { writeBytes(ByteArray(1500) { 1 }) }

            CountingSqliteTelephonyProvider.runInTransaction {
                // SMS 1: standard DATE inside window, matching thread 10
                CountingSqliteTelephonyProvider.insertSms(id = 1L, threadId = 10L, date = insideMs, dateSent = 0L)
                // SMS 2: DATE = 0 fallback to DATE_SENT inside window, matching thread 10
                CountingSqliteTelephonyProvider.insertSms(id = 2L, threadId = 10L, date = 0L, dateSent = insideMs)
                // SMS 3: outside date window, matching thread 10
                CountingSqliteTelephonyProvider.insertSms(id = 3L, threadId = 10L, date = tooOldMs, dateSent = tooOldMs)
                // SMS 4: inside window, non-matching thread 20
                CountingSqliteTelephonyProvider.insertSms(id = 4L, threadId = 20L, date = insideMs, dateSent = insideMs)

                // MMS 1: standard epoch seconds inside window, thread 10
                CountingSqliteTelephonyProvider.insertMms(id = 101L, threadId = 10L, date = insideMs / 1000L, msgSize = 4000L)
                CountingSqliteTelephonyProvider.insertPart(
                    id = 1L,
                    mmsId = 101L,
                    contentType = "image/jpeg",
                    dataPath = attachmentFile.absolutePath,
                )
                // MMS 2: legacy OEM milliseconds (>= 10_000_000_000L) inside window, thread 10, zero file -> pduMessageSize fallback
                CountingSqliteTelephonyProvider.insertMms(id = 102L, threadId = 10L, date = insideMs, msgSize = 6000L)
                CountingSqliteTelephonyProvider.insertPart(id = 2L, mmsId = 102L, contentType = "image/png", dataPath = null)
                // MMS 3: outside date window, thread 10
                CountingSqliteTelephonyProvider.insertMms(id = 103L, threadId = 10L, date = tooOldMs / 1000L, msgSize = 9000L)
                CountingSqliteTelephonyProvider.insertPart(id = 3L, mmsId = 103L, contentType = "image/jpeg", dataPath = null)
                // MMS 4: inside window, non-matching thread 20
                CountingSqliteTelephonyProvider.insertMms(id = 104L, threadId = 20L, date = insideMs / 1000L, msgSize = 9000L)
                CountingSqliteTelephonyProvider.insertPart(id = 4L, mmsId = 104L, contentType = "image/jpeg", dataPath = null)
            }

            val estimator = createEstimator(StandardTestDispatcher(testScheduler))
            val selection =
                BackupContentSelection(
                    includeMmsAttachments = true,
                    dateRangePreset = BackupDateRangePreset.CUSTOM,
                    customDateRangeStartEpochMs = windowStartMs,
                    customDateRangeEndEpochMs = windowEndMs,
                    includedThreadIds = setOf(10L),
                )

            CountingSqliteTelephonyProvider.resetCounters()
            val estimate = estimator.estimateBackup(selection, nowMs)

            assertEquals(2, estimate.smsCount)
            assertEquals(2, estimate.mmsCount)
            assertEquals(2, estimate.mmsAttachmentCount)
            assertEquals(1500L + 6000L, estimate.estimatedAttachmentBytes)
            assertEquals(1, CountingSqliteTelephonyProvider.batchPartQueryCount.get())
            assertEquals(0, CountingSqliteTelephonyProvider.singlePartQueryCount.get())

            val smsQuery = CountingSqliteTelephonyProvider.recordedSmsSelections.single()
            assertNotNull("Expected non-null SQL selection on scoped SMS query", smsQuery.first)
            assertEquals(3, smsQuery.second.size)
            val mmsQuery = CountingSqliteTelephonyProvider.recordedMmsSelections.single()
            assertNotNull("Expected non-null SQL selection on scoped MMS query", mmsQuery.first)
            assertEquals(3, mmsQuery.second.size)
        }

    @Test
    fun predicatePushdown_chunksOver200ThreadIdsAndFallsBackCleanlyOnSelectionExceptions() =
        runTest {
            val nowMs = 1_760_000_000_000L
            val recentMs = nowMs - 2L * DAY_MS
            CountingSqliteTelephonyProvider.runInTransaction {
                for (i in 1..300) {
                    val threadId = i.toLong()
                    CountingSqliteTelephonyProvider.insertSms(id = i.toLong(), threadId = threadId, date = recentMs, dateSent = recentMs)
                    CountingSqliteTelephonyProvider.insertMms(
                        id = i.toLong(),
                        threadId = threadId,
                        date = recentMs / 1000L,
                        msgSize = 1000L,
                    )
                    CountingSqliteTelephonyProvider.insertPart(
                        id = i.toLong(),
                        mmsId = i.toLong(),
                        contentType = "image/jpeg",
                        dataPath = null,
                    )
                }
            }
            val selectedThreads = (1L..250L).toSet()
            val selection =
                BackupContentSelection(
                    includeMmsAttachments = true,
                    dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                    includedThreadIds = selectedThreads,
                )
            val estimator = createEstimator(StandardTestDispatcher(testScheduler))

            // 1. Happy path: 250 thread IDs -> 2 chunks (200 + 50), each within bind limits
            CountingSqliteTelephonyProvider.resetCounters()
            val expected = estimator.estimateBackup(selection, nowMs)
            assertEquals(250, expected.smsCount)
            assertEquals(250, expected.mmsCount)
            assertEquals(250, expected.mmsAttachmentCount)
            assertEquals(250_000L, expected.estimatedAttachmentBytes)
            assertEquals(2, CountingSqliteTelephonyProvider.smsTableQueryCount.get())
            assertEquals(2, CountingSqliteTelephonyProvider.mmsTableQueryCount.get())
            assertEquals(2, CountingSqliteTelephonyProvider.batchPartQueryCount.get())
            assertEquals(0, CountingSqliteTelephonyProvider.singlePartQueryCount.get())
            assertTrue(
                CountingSqliteTelephonyProvider.recordedSmsSelections.all { (_, args) ->
                    args.size <= MmsBatchQueryHelper.MMS_IN_CLAUSE_CHUNK_SIZE + 2
                },
            )

            // 2. Provider ignores selection, or throws IllegalArgumentException / SQLiteException -> exact counts, zero double-counting
            val modes =
                listOf(
                    SelectionFailureMode.IGNORE_SELECTION,
                    SelectionFailureMode.THROW_ILLEGAL_ARGUMENT,
                    SelectionFailureMode.THROW_SQLITE_EXCEPTION,
                )
            for (mode in modes) {
                CountingSqliteTelephonyProvider.resetCounters()
                CountingSqliteTelephonyProvider.selectionFailureMode = mode
                val fallbackEstimate = estimator.estimateBackup(selection, nowMs)
                assertEquals("Scoped fallback mismatch for mode $mode", expected, fallbackEstimate)
            }
        }

    @Test
    fun benchmark_1000MmsAnd5000Sms_comparesOptimizedVsUnbatchedQueryCountsAndRuntime() =
        runTest {
            val nowMs = 1_760_000_000_000L
            val attachmentFile = tempFolder.newFile("bench_photo.jpg").apply { writeBytes(ByteArray(4096) { 9 }) }
            populateLargeFixture(nowMs = nowMs, smsCount = 5_000, mmsCount = 1_000, attachmentFile = attachmentFile)
            val estimator = createEstimator(StandardTestDispatcher(testScheduler))
            val scopedSelection =
                BackupContentSelection(
                    includeMmsAttachments = true,
                    dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                    includedThreadIds = (1L..10L).toSet(),
                )

            val optUnfiltered = measureRun(estimator, BackupContentSelection(), nowMs, simulateLegacy = false)
            val optScoped = measureRun(estimator, scopedSelection, nowMs, simulateLegacy = false)
            val legacyUnfiltered = measureRun(estimator, BackupContentSelection(), nowMs, simulateLegacy = true)
            val legacyScoped = measureRun(estimator, scopedSelection, nowMs, simulateLegacy = true)

            println(
                "WAVE_N104_BENCHMARK: unfiltered optimized=${optUnfiltered.totalQueries} queries " +
                    "(batchPart=${optUnfiltered.batchParts}, singlePart=${optUnfiltered.singleParts}) in " +
                    "${"%.2f".format(optUnfiltered.elapsedMs)}ms | legacy singlePart=${legacyUnfiltered.singleParts} in " +
                    "${"%.2f".format(legacyUnfiltered.elapsedMs)}ms",
            )
            println(
                "WAVE_N104_BENCHMARK: scoped optimized=${optScoped.totalQueries} queries " +
                    "(batchPart=${optScoped.batchParts}, singlePart=${optScoped.singleParts}) in " +
                    "${"%.2f".format(optScoped.elapsedMs)}ms | legacy singlePart=${legacyScoped.singleParts} in " +
                    "${"%.2f".format(legacyScoped.elapsedMs)}ms",
            )

            assertEquals(legacyUnfiltered.estimate, optUnfiltered.estimate)
            assertEquals(legacyScoped.estimate, optScoped.estimate)
            assertTrue("Expected <= 5 batch part queries, got ${optUnfiltered.batchParts}", optUnfiltered.batchParts in 1..5)
            assertEquals(0, optUnfiltered.singleParts)
            assertEquals(7, optUnfiltered.totalQueries)
            assertEquals(0, optScoped.singleParts)
            assertNotNull(optScoped.firstSmsSelection)
            assertNotNull(optScoped.firstMmsSelection)
        }

    private data class BenchmarkRunResult(
        val estimate: com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate,
        val elapsedMs: Double,
        val totalQueries: Int,
        val batchParts: Int,
        val singleParts: Int,
        val firstSmsSelection: String?,
        val firstMmsSelection: String?,
    )

    private suspend fun measureRun(
        estimator: DeviceBackupPreEstimator,
        selection: BackupContentSelection,
        nowMs: Long,
        simulateLegacy: Boolean,
    ): BenchmarkRunResult {
        CountingSqliteTelephonyProvider.resetCounters()
        if (simulateLegacy) {
            CountingSqliteTelephonyProvider.partBatchFailureMode = PartBatchFailureMode.RETURN_NULL
            CountingSqliteTelephonyProvider.selectionFailureMode = SelectionFailureMode.IGNORE_SELECTION
        }
        val startNs = System.nanoTime()
        val estimate = estimator.estimateBackup(selection, nowMs)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        return BenchmarkRunResult(
            estimate = estimate,
            elapsedMs = elapsedMs,
            totalQueries = CountingSqliteTelephonyProvider.totalQueryCount(),
            batchParts = CountingSqliteTelephonyProvider.batchPartQueryCount.get(),
            singleParts = CountingSqliteTelephonyProvider.singlePartQueryCount.get(),
            firstSmsSelection = CountingSqliteTelephonyProvider.recordedSmsSelections.firstOrNull()?.first,
            firstMmsSelection = CountingSqliteTelephonyProvider.recordedMmsSelections.firstOrNull()?.first,
        )
    }

    private fun createEstimator(dispatcher: CoroutineDispatcher): DeviceBackupPreEstimator {
        val dispatchers =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = dispatcher
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
            }
        return DeviceBackupPreEstimator(
            context = context,
            databaseProvider = Provider { database },
            dispatcherProvider = dispatchers,
            storageSpaceProvider = { 500L * 1024L * 1024L },
            requireReadSmsPermissionCheck = false,
        )
    }

    private fun populateLargeFixture(
        nowMs: Long,
        smsCount: Int,
        mmsCount: Int,
        attachmentFile: File,
    ): Long {
        var expectedAttachmentBytes = 0L
        val fileLen = attachmentFile.length()
        CountingSqliteTelephonyProvider.runInTransaction {
            for (i in 1..smsCount) {
                val threadId = ((i - 1) % 50 + 1).toLong()
                val ageDays = if (i % 4 == 0) 60L else (i % 25).toLong()
                val ts = nowMs - ageDays * DAY_MS
                CountingSqliteTelephonyProvider.insertSms(id = i.toLong(), threadId = threadId, date = ts, dateSent = ts)
            }
            for (i in 1..mmsCount) {
                val mmsId = i.toLong()
                val threadId = ((i - 1) % 50 + 1).toLong()
                val ageDays = if (i % 4 == 0) 60L else (i % 25).toLong()
                val ts = nowMs - ageDays * DAY_MS
                val pduSize = 4096L + (i % 5) * 1024L
                CountingSqliteTelephonyProvider.insertMms(id = mmsId, threadId = threadId, date = ts / 1000L, msgSize = pduSize)
                CountingSqliteTelephonyProvider.insertPart(
                    id = mmsId * 2L - 1L,
                    mmsId = mmsId,
                    contentType = "text/plain",
                    dataPath = null,
                    text = "Caption $i",
                )
                val useFile = i % 2 == 0
                CountingSqliteTelephonyProvider.insertPart(
                    id = mmsId * 2L,
                    mmsId = mmsId,
                    contentType = "image/jpeg",
                    dataPath = if (useFile) attachmentFile.absolutePath else null,
                    text = null,
                )
                expectedAttachmentBytes += if (useFile) fileLen else pduSize
            }
        }
        return expectedAttachmentBytes
    }

    enum class PartBatchFailureMode {
        NONE,
        RETURN_NULL,
        OMIT_MSG_ID_COLUMN,
        THROW_SECURITY_EXCEPTION,
        THROW_ILLEGAL_ARGUMENT_EXCEPTION,
    }

    enum class SelectionFailureMode {
        NONE,
        IGNORE_SELECTION,
        THROW_ILLEGAL_ARGUMENT,
        THROW_SQLITE_EXCEPTION,
    }

    internal class CountingSqliteTelephonyProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            val uriText = uri.toString()
            val segments = uri.pathSegments
            return when {
                uriText.startsWith("content://sms") -> querySms(projection, selection, selectionArgs)
                segments.size == 1 && segments[0] == "part" -> queryBatchParts(projection, selection, selectionArgs, sortOrder)
                segments.size == 2 && segments[1] == "part" -> querySinglePart(segments[0].toLong(), projection)
                uriText.startsWith("content://mms") -> queryMms(projection, selection, selectionArgs)
                else -> MatrixCursor(emptyArray())
            }
        }

        private fun querySms(
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            smsTableQueryCount.incrementAndGet()
            recordedSmsSelections.add(selection to selectionArgs?.toList().orEmpty())
            val (effectiveSelection, effectiveArgs) = applySelectionMode(selection, selectionArgs)
            return db.query("sms", projection, effectiveSelection, effectiveArgs, null, null, null)
        }

        private fun queryMms(
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Cursor {
            mmsTableQueryCount.incrementAndGet()
            recordedMmsSelections.add(selection to selectionArgs?.toList().orEmpty())
            val (effectiveSelection, effectiveArgs) = applySelectionMode(selection, selectionArgs)
            return db.query("mms", projection, effectiveSelection, effectiveArgs, null, null, null)
        }

        private fun queryBatchParts(
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? {
            batchPartQueryCount.incrementAndGet()
            return when (partBatchFailureMode) {
                PartBatchFailureMode.RETURN_NULL -> null
                PartBatchFailureMode.THROW_SECURITY_EXCEPTION -> throw SecurityException("Collection part URI blocked")
                PartBatchFailureMode.THROW_ILLEGAL_ARGUMENT_EXCEPTION -> throw IllegalArgumentException("Unsupported part selection")
                PartBatchFailureMode.OMIT_MSG_ID_COLUMN ->
                    MatrixCursor(
                        arrayOf(
                            Telephony.Mms.Part._ID,
                            Telephony.Mms.Part.CONTENT_TYPE,
                            Telephony.Mms.Part._DATA,
                            Telephony.Mms.Part.TEXT,
                        ),
                    )
                PartBatchFailureMode.NONE ->
                    db.query("part", projection, selection, selectionArgs, null, null, sortOrder)
            }
        }

        private fun querySinglePart(
            mmsId: Long,
            projection: Array<out String>?,
        ): Cursor {
            singlePartQueryCount.incrementAndGet()
            return db.query(
                "part",
                projection,
                "${Telephony.Mms.Part.MSG_ID} = ?",
                arrayOf(mmsId.toString()),
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC",
            )
        }

        private fun applySelectionMode(
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Pair<String?, Array<out String>?> {
            if (selection == null) return null to null
            return when (selectionFailureMode) {
                SelectionFailureMode.NONE -> selection to selectionArgs
                SelectionFailureMode.IGNORE_SELECTION -> null to null
                SelectionFailureMode.THROW_ILLEGAL_ARGUMENT -> throw IllegalArgumentException("Selection rejected by OEM")
                SelectionFailureMode.THROW_SQLITE_EXCEPTION -> throw SQLiteException("Unsupported SQL expression")
            }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        companion object {
            private var backingDb: SQLiteDatabase? = null
            private val db: SQLiteDatabase
                get() = checkNotNull(backingDb) { "SQLiteDatabase not initialized" }

            val smsTableQueryCount = AtomicInteger(0)
            val mmsTableQueryCount = AtomicInteger(0)
            val batchPartQueryCount = AtomicInteger(0)
            val singlePartQueryCount = AtomicInteger(0)
            val recordedSmsSelections = mutableListOf<Pair<String?, List<String>>>()
            val recordedMmsSelections = mutableListOf<Pair<String?, List<String>>>()
            var partBatchFailureMode: PartBatchFailureMode = PartBatchFailureMode.NONE
            var selectionFailureMode: SelectionFailureMode = SelectionFailureMode.NONE

            fun totalQueryCount(): Int =
                smsTableQueryCount.get() +
                    mmsTableQueryCount.get() +
                    batchPartQueryCount.get() +
                    singlePartQueryCount.get()

            fun resetCounters() {
                smsTableQueryCount.set(0)
                mmsTableQueryCount.set(0)
                batchPartQueryCount.set(0)
                singlePartQueryCount.set(0)
                recordedSmsSelections.clear()
                recordedMmsSelections.clear()
                partBatchFailureMode = PartBatchFailureMode.NONE
                selectionFailureMode = SelectionFailureMode.NONE
            }

            fun resetDatabase() {
                closeDatabase()
                resetCounters()
                backingDb =
                    SQLiteDatabase.create(null).apply {
                        execSQL(
                            "CREATE TABLE sms (" +
                                "${Telephony.Sms._ID} INTEGER PRIMARY KEY, " +
                                "${Telephony.Sms.THREAD_ID} INTEGER, " +
                                "${Telephony.Sms.ADDRESS} TEXT, " +
                                "${Telephony.Sms.DATE} INTEGER, " +
                                "${Telephony.Sms.DATE_SENT} INTEGER)",
                        )
                        execSQL(
                            "CREATE TABLE mms (" +
                                "${Telephony.Mms._ID} INTEGER PRIMARY KEY, " +
                                "${Telephony.Mms.THREAD_ID} INTEGER, " +
                                "${Telephony.Mms.DATE} INTEGER, " +
                                "${Telephony.Mms.MESSAGE_SIZE} INTEGER)",
                        )
                        execSQL(
                            "CREATE TABLE part (" +
                                "${Telephony.Mms.Part._ID} INTEGER PRIMARY KEY, " +
                                "${Telephony.Mms.Part.MSG_ID} INTEGER, " +
                                "${Telephony.Mms.Part.SEQ} INTEGER, " +
                                "${Telephony.Mms.Part.CONTENT_TYPE} TEXT, " +
                                "${Telephony.Mms.Part._DATA} TEXT, " +
                                "${Telephony.Mms.Part.TEXT} TEXT)",
                        )
                    }
            }

            fun closeDatabase() {
                backingDb?.close()
                backingDb = null
            }

            fun runInTransaction(block: () -> Unit) {
                db.beginTransaction()
                try {
                    block()
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }

            fun insertSms(
                id: Long,
                threadId: Long,
                date: Long,
                dateSent: Long,
            ) {
                val values =
                    ContentValues().apply {
                        put(Telephony.Sms._ID, id)
                        put(Telephony.Sms.THREAD_ID, threadId)
                        put(Telephony.Sms.ADDRESS, "+1555000$threadId")
                        put(Telephony.Sms.DATE, date)
                        put(Telephony.Sms.DATE_SENT, dateSent)
                    }
                db.insertOrThrow("sms", null, values)
            }

            fun insertMms(
                id: Long,
                threadId: Long,
                date: Long,
                msgSize: Long,
            ) {
                val values =
                    ContentValues().apply {
                        put(Telephony.Mms._ID, id)
                        put(Telephony.Mms.THREAD_ID, threadId)
                        put(Telephony.Mms.DATE, date)
                        put(Telephony.Mms.MESSAGE_SIZE, msgSize)
                    }
                db.insertOrThrow("mms", null, values)
            }

            fun insertPart(
                id: Long,
                mmsId: Long,
                contentType: String,
                dataPath: String?,
                text: String? = null,
            ) {
                val values =
                    ContentValues().apply {
                        put(Telephony.Mms.Part._ID, id)
                        put(Telephony.Mms.Part.MSG_ID, mmsId)
                        put(Telephony.Mms.Part.SEQ, 0)
                        put(Telephony.Mms.Part.CONTENT_TYPE, contentType)
                        put(Telephony.Mms.Part._DATA, dataPath)
                        put(Telephony.Mms.Part.TEXT, text)
                    }
                db.insertOrThrow("part", null, values)
            }
        }
    }

    companion object {
        private const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    }
}
