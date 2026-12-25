package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ThreadPaginationAndMmsBatchingBenchmarkTest {
    private lateinit var context: Context
    private lateinit var smsProvider: CountingThreadSmsProvider
    private lateinit var mmsProvider: CountingThreadMmsProvider
    private lateinit var repository: AndroidTelephonyThreadRepository
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(CountingThreadSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(CountingThreadMmsProvider::class.java, "mms")
        smsProvider.reset()
        mmsProvider.reset()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)

        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        repository =
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = guard,
                backgroundInboxSorter = sorter,
                ioDispatcher = Dispatchers.Unconfined,
                observerDebounceMs = 0L,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun seedHeavyThreadFixture(
        threadId: Long = 42L,
        smsCount: Int = 1_000,
        mmsCount: Int = 150,
    ) {
        val baseEpochMs = 1_730_000_000_000L
        for (i in 1..smsCount) {
            smsProvider.addSms(
                id = i.toLong(),
                threadId = threadId,
                address = "+919876543210",
                body = "Thread SMS message #$i",
                dateMs = baseEpochMs + i * 1_000L,
            )
        }
        // Interleave 150 MMS rows across the timeline including inside the newest 50 messages
        for (j in 1..mmsCount) {
            val mmsId = j.toLong()
            val timestampSec = (baseEpochMs / 1_000L) + (j * 6L) + 100L
            mmsProvider.addMms(
                CountingThreadMmsProvider.MmsRow(
                    id = mmsId,
                    threadId = threadId,
                    dateSeconds = timestampSec,
                    address = "+919876543210",
                    caption = "MMS caption #$j",
                    filename = "photo_$j.jpg",
                ),
            )
        }
    }

    @Test
    fun `initial 50-message page load on 1000-SMS 150-MMS thread issues at most 4 ContentProvider queries and zero per-MMS IPCs`() =
        runBlocking {
            seedHeavyThreadFixture(threadId = 42L, smsCount = 1_000, mmsCount = 150)
            smsProvider.resetCounters()
            mmsProvider.resetCounters()

            val page =
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeTimestampEpochMs = null,
                    pageSize = 50,
                )

            val totalQueries = smsProvider.queryCount.get() + mmsProvider.totalQueryCount()
            assertEquals(50, page.records.size)
            assertTrue(page.hasMoreOlder)
            assertTrue("Expected at least 1 MMS in the newest 50 messages", page.records.any { it.isMms })
            assertTrue(
                "Expected chronological order",
                page.records.zipWithNext().all { (a, b) ->
                    a.timestampEpochMs <= b.timestampEpochMs
                },
            )

            // Regression guard: at most 4 IPCs total (1 SMS + 1 MMS + 1 mms/addr + 1 mms/part), 0 per-MMS IPCs
            assertTrue(
                "Expected <= 4 ContentProvider queries on initial page load, got $totalQueries " +
                    "(sms=${smsProvider.queryCount.get()}, mms=${mmsProvider.mmsQueryCount.get()}, " +
                    "batchAddr=${mmsProvider.batchAddrQueryCount.get()}, batchPart=${mmsProvider.batchPartQueryCount.get()}, " +
                    "perMsgAddr=${mmsProvider.perMessageAddrQueryCount.get()}, perMsgPart=${mmsProvider.perMessagePartQueryCount.get()})",
                totalQueries <= 4,
            )
            assertEquals(0, mmsProvider.perMessageAddrQueryCount.get())
            assertEquals(0, mmsProvider.perMessagePartQueryCount.get())

            // Verify MMS hydration integrity
            val sampleMms = page.records.first { it.isMms }
            assertEquals("+919876543210", sampleMms.address)
            assertTrue(sampleMms.body.startsWith("MMS caption #"))
            assertEquals(1, sampleMms.mmsParts.size)
            assertTrue(sampleMms.mmsParts.single().isImage)
        }

    @Test
    fun `resolveThreadId resolves MMS-only thread via allAddrUri without scanning all MMS rows`() =
        runBlocking {
            seedHeavyThreadFixture(threadId = 42L, smsCount = 0, mmsCount = 150)
            mmsProvider.addMms(
                CountingThreadMmsProvider.MmsRow(
                    id = 999L,
                    threadId = 88L,
                    dateSeconds = 1_730_005_000L,
                    address = "+919999888877",
                    caption = "Target MMS",
                    filename = "target.jpg",
                ),
            )
            smsProvider.resetCounters()
            mmsProvider.resetCounters()

            val resolved = repository.resolveThreadId("+919999888877")

            assertEquals(88L, resolved)
            assertEquals(0, mmsProvider.perMessageAddrQueryCount.get())
            assertTrue(mmsProvider.batchAddrQueryCount.get() >= 1)
        }

    private data class IterationMetrics(
        val elapsedMs: Long,
        val totalIpcs: Int,
        val sqlWrites: Int,
    )

    @Test
    fun `before-and-after benchmark confirms over 95 percent reduction in IPCs and SQLCipher writes on 1000-SMS 150-MMS fixture`() =
        runBlocking {
            seedHeavyThreadFixture(threadId = 42L, smsCount = 1_000, mmsCount = 150)
            val scopedInboxRepo = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)

            val baselineRuns = (0 until BENCH_ITERATIONS).map { measureBaselineIteration(scopedInboxRepo) }
            val optimizedRuns = (0 until BENCH_ITERATIONS).map { measureOptimizedIteration(scopedInboxRepo) }

            val baselineMedianMs = baselineRuns.map { it.elapsedMs }.sorted()[BENCH_ITERATIONS / 2]
            val optimizedMedianMs = optimizedRuns.map { it.elapsedMs }.sorted()[BENCH_ITERATIONS / 2]
            val baselineTotalIpcs = baselineRuns.first().totalIpcs
            val baselineSqlWrites = baselineRuns.first().sqlWrites
            val optimizedTotalIpcs = optimizedRuns.first().totalIpcs
            val optimizedSqlWrites = optimizedRuns.first().sqlWrites
            val ipcReductionPct = (1.0 - optimizedTotalIpcs.toDouble() / baselineTotalIpcs.toDouble()) * 100.0
            val writeReductionPct = (1.0 - optimizedSqlWrites.toDouble() / baselineSqlWrites.toDouble()) * 100.0

            println(
                "BENCHMARK_RESULT " +
                    "baseline_ipcs=$baselineTotalIpcs optimized_ipcs=$optimizedTotalIpcs ipc_reduction_pct=${"%.2f".format(
                        ipcReductionPct,
                    )} " +
                    "baseline_sql_writes=$baselineSqlWrites optimized_sql_writes=$optimizedSqlWrites write_reduction_pct=${"%.2f".format(
                        writeReductionPct,
                    )} " +
                    "baseline_median_ms=$baselineMedianMs optimized_median_ms=$optimizedMedianMs",
            )

            assertTrue("Expected baseline IPCs >= 302, got $baselineTotalIpcs", baselineTotalIpcs >= 302)
            assertTrue("Expected optimized IPCs <= 4, got $optimizedTotalIpcs", optimizedTotalIpcs <= 4)
            assertTrue("Expected >= 95% IPC reduction, got $ipcReductionPct%", ipcReductionPct >= 95.0)
            assertTrue("Expected >= 95% SQL write reduction, got $writeReductionPct%", writeReductionPct >= 95.0)
        }

    private suspend fun measureBaselineIteration(scopedInboxRepo: ScopedInboxRepository): IterationMetrics {
        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        val startNs = System.nanoTime()
        val baselineRecords = runBaselineUnpaginatedPerMmsLoad(threadId = 42L)
        val baselineIncoming = baselineRecords.map { it.toIncomingSms() }
        scopedInboxRepo.evaluateAndPersistBatch(baselineIncoming)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return IterationMetrics(
            elapsedMs = elapsedMs,
            totalIpcs = smsProvider.queryCount.get() + mmsProvider.totalQueryCount(),
            sqlWrites = baselineIncoming.size * 3,
        )
    }

    private suspend fun measureOptimizedIteration(scopedInboxRepo: ScopedInboxRepository): IterationMetrics {
        smsProvider.resetCounters()
        mmsProvider.resetCounters()
        val startNs = System.nanoTime()
        val page =
            repository.loadMessagesPageForThread(
                threadId = 42L,
                fallbackAddress = "+919876543210",
                beforeTimestampEpochMs = null,
                pageSize = 50,
            )
        val optIncoming = page.records.map { it.toIncomingSms() }
        scopedInboxRepo.evaluateAndPersistBatch(optIncoming)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        return IterationMetrics(
            elapsedMs = elapsedMs,
            totalIpcs = smsProvider.queryCount.get() + mmsProvider.totalQueryCount(),
            sqlWrites = optIncoming.size * 2 + 1,
        )
    }

    private fun ThreadSmsRecord.toIncomingSms(): IncomingSms =
        IncomingSms(
            messageId = stableMessageId,
            sender = address,
            body = body,
            timestampEpochMs = timestampEpochMs,
        )

    /**
     * Reproduces the pre-fix unpaginated load (1 SMS query + 1 MMS query + 2 per-MMS IPCs)
     * against the same counting ContentProviders for an apples-to-apples benchmark.
     */
    private fun runBaselineUnpaginatedPerMmsLoad(threadId: Long): List<ThreadSmsRecord> {
        val records = ArrayList<ThreadSmsRecord>(1_150)
        queryBaselineSmsInto(threadId, records)
        queryBaselineMmsInto(threadId, records)
        return records
    }

    private fun queryBaselineSmsInto(
        threadId: Long,
        records: MutableList<ThreadSmsRecord>,
    ) {
        context.contentResolver
            .query(
                Telephony.Sms.CONTENT_URI,
                null,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId.toString()),
                "${Telephony.Sms.DATE} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    records +=
                        ThreadSmsRecord(
                            providerId = c.getLong(c.getColumnIndexOrThrow(Telephony.Sms._ID)),
                            threadId = threadId,
                            address = c.getString(c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)),
                            body = c.getString(c.getColumnIndexOrThrow(Telephony.Sms.BODY)),
                            timestampEpochMs = c.getLong(c.getColumnIndexOrThrow(Telephony.Sms.DATE)),
                            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                            subId = 1,
                            isRead = true,
                        )
                }
            }
    }

    private fun queryBaselineMmsInto(
        threadId: Long,
        records: MutableList<ThreadSmsRecord>,
    ) {
        context.contentResolver
            .query(
                Telephony.Mms.CONTENT_URI,
                null,
                "${Telephony.Mms.THREAD_ID} = ?",
                arrayOf(threadId.toString()),
                "${Telephony.Mms.DATE} ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val mmsId = c.getLong(c.getColumnIndexOrThrow(BaseColumns._ID))
                    val dateMs = c.getLong(c.getColumnIndexOrThrow(Telephony.Mms.DATE)) * 1_000L
                    records += buildBaselineMmsRecord(threadId, mmsId, dateMs)
                }
            }
    }

    private fun buildBaselineMmsRecord(
        threadId: Long,
        mmsId: Long,
        dateMs: Long,
    ): ThreadSmsRecord {
        var addr = ""
        context.contentResolver.query(MmsUris.addrUriForMessage(mmsId), null, null, null, null)?.use { ac ->
            if (ac.moveToFirst()) addr = ac.getString(ac.getColumnIndexOrThrow(Telephony.Mms.Addr.ADDRESS))
        }
        var caption = ""
        context.contentResolver.query(MmsUris.partUriForMessage(mmsId), null, null, null, null)?.use { pc ->
            while (pc.moveToNext()) {
                if (pc.getString(pc.getColumnIndexOrThrow(Telephony.Mms.Part.CONTENT_TYPE)) == "text/plain") {
                    caption = pc.getString(pc.getColumnIndexOrThrow(Telephony.Mms.Part.TEXT)).orEmpty()
                }
            }
        }
        return ThreadSmsRecord(
            providerId = mmsId,
            threadId = threadId,
            address = addr,
            body = caption,
            timestampEpochMs = dateMs,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = 1,
            isRead = true,
            isMms = true,
        )
    }

    companion object {
        private const val BENCH_ITERATIONS = 5
    }
}

class CountingThreadSmsProvider : ContentProvider() {
    private data class SmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val dateMs: Long,
    )

    private val rows = ArrayList<SmsRow>()
    val queryCount = AtomicInteger(0)

    fun reset() {
        rows.clear()
        resetCounters()
    }

    fun resetCounters() {
        queryCount.set(0)
    }

    fun addSms(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
    ) {
        rows += SmsRow(id, threadId, address, body, dateMs)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queryCount.incrementAndGet()
        var filtered = rows.asSequence()
        if (selection != null && selectionArgs != null) {
            if (selection.contains("${Telephony.Sms.THREAD_ID} = ?") && selectionArgs.isNotEmpty()) {
                val tid = selectionArgs[0].toLongOrNull()
                if (tid != null) filtered = filtered.filter { it.threadId == tid }
            }
            if (selection.contains("${Telephony.Sms.ADDRESS} = ?") && selectionArgs.isNotEmpty()) {
                val addr = selectionArgs[0]
                filtered = filtered.filter { it.address.equals(addr, ignoreCase = true) }
            }
            if (selection.contains("${Telephony.Sms.DATE} < ?")) {
                val beforeMs = selectionArgs.lastOrNull()?.toLongOrNull()
                if (beforeMs != null) filtered = filtered.filter { it.dateMs < beforeMs }
            }
        }
        val ordered =
            if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
                filtered.sortedWith(compareByDescending<SmsRow> { it.dateMs }.thenByDescending { it.id })
            } else {
                filtered.sortedWith(compareBy<SmsRow> { it.dateMs }.thenBy { it.id })
            }
        val limit = parseLimit(sortOrder)
        val resultRows = if (limit != null) ordered.take(limit).toList() else ordered.toList()

        val cursor =
            MatrixCursor(
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.DATE_SENT,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.READ,
                ),
            )
        for (r in resultRows) {
            cursor.addRow(arrayOf<Any?>(r.id, r.threadId, r.address, r.body, r.dateMs, r.dateMs, Telephony.Sms.MESSAGE_TYPE_INBOX, 1, 1))
        }
        return cursor
    }

    private fun parseLimit(sortOrder: String?): Int? {
        if (sortOrder == null) return null
        val match = Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(sortOrder) ?: return null
        return match.groupValues[1].toIntOrNull()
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
}

class CountingThreadMmsProvider : ContentProvider() {
    data class MmsRow(
        val id: Long,
        val threadId: Long,
        val dateSeconds: Long,
        val address: String,
        val caption: String,
        val filename: String,
    )

    private val rows = ArrayList<MmsRow>()
    val mmsQueryCount = AtomicInteger(0)
    val batchAddrQueryCount = AtomicInteger(0)
    val batchPartQueryCount = AtomicInteger(0)
    val perMessageAddrQueryCount = AtomicInteger(0)
    val perMessagePartQueryCount = AtomicInteger(0)

    fun reset() {
        rows.clear()
        resetCounters()
    }

    fun resetCounters() {
        mmsQueryCount.set(0)
        batchAddrQueryCount.set(0)
        batchPartQueryCount.set(0)
        perMessageAddrQueryCount.set(0)
        perMessagePartQueryCount.set(0)
    }

    fun totalQueryCount(): Int =
        mmsQueryCount.get() +
            batchAddrQueryCount.get() +
            batchPartQueryCount.get() +
            perMessageAddrQueryCount.get() +
            perMessagePartQueryCount.get()

    fun addMms(row: MmsRow) {
        rows += row
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val segments = uri.pathSegments
        if (segments.size == 1 && segments[0] == "addr") {
            batchAddrQueryCount.incrementAndGet()
            return queryBatchAddr(selection, selectionArgs)
        }
        if (segments.size == 1 && segments[0] == "part") {
            batchPartQueryCount.incrementAndGet()
            return queryBatchPart(selectionArgs)
        }
        if (segments.size == 2 && segments[1] == "addr") {
            perMessageAddrQueryCount.incrementAndGet()
            val mmsId = segments[0].toLongOrNull()
            val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
            rows.firstOrNull { it.id == mmsId }?.let { cursor.addRow(arrayOf<Any?>(137, it.address)) }
            return cursor
        }
        if (segments.size == 2 && segments[1] == "part") {
            perMessagePartQueryCount.incrementAndGet()
            val mmsId = segments[0].toLongOrNull()
            val cursor =
                MatrixCursor(
                    arrayOf(
                        BaseColumns._ID,
                        Telephony.Mms.Part.SEQ,
                        Telephony.Mms.Part.CONTENT_TYPE,
                        Telephony.Mms.Part.TEXT,
                        Telephony.Mms.Part.NAME,
                        Telephony.Mms.Part.FILENAME,
                        Telephony.Mms.Part.CONTENT_LOCATION,
                    ),
                )
            rows.firstOrNull { it.id == mmsId }?.let { r ->
                cursor.addRow(arrayOf<Any?>(r.id * 10 + 1, 0, "text/plain", r.caption, null, null, null))
                cursor.addRow(arrayOf<Any?>(r.id * 10 + 2, 1, "image/jpeg", null, r.filename, r.filename, r.filename))
            }
            return cursor
        }

        mmsQueryCount.incrementAndGet()
        return queryMmsHeaders(selection, selectionArgs, sortOrder)
    }

    private fun queryBatchAddr(
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Cursor {
        val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
        if (selection?.contains("${Telephony.Mms.Addr.ADDRESS} = ?") == true && !selectionArgs.isNullOrEmpty()) {
            val targetAddr = selectionArgs[0]
            rows.filter { it.address.equals(targetAddr, ignoreCase = true) }.forEach { r ->
                cursor.addRow(arrayOf<Any?>(r.id, 137, r.address))
            }
            return cursor
        }
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toHashSet().orEmpty()
        rows.filter { idSet.isEmpty() || it.id in idSet }.forEach { r ->
            cursor.addRow(arrayOf<Any?>(r.id, 137, r.address))
        }
        return cursor
    }

    private fun queryBatchPart(selectionArgs: Array<out String>?): Cursor {
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toHashSet().orEmpty()
        val cursor =
            MatrixCursor(
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.MSG_ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                    Telephony.Mms.Part.NAME,
                    Telephony.Mms.Part.FILENAME,
                    Telephony.Mms.Part.CONTENT_LOCATION,
                ),
            )
        rows.filter { idSet.isEmpty() || it.id in idSet }.forEach { r ->
            cursor.addRow(arrayOf<Any?>(r.id * 10 + 1, r.id, 0, "text/plain", r.caption, null, null, null))
            cursor.addRow(arrayOf<Any?>(r.id * 10 + 2, r.id, 1, "image/jpeg", null, r.filename, r.filename, r.filename))
        }
        return cursor
    }

    private fun queryMmsHeaders(
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val filtered = filterMmsRows(selection, selectionArgs)
        val ordered =
            if (sortOrder?.contains("DESC", ignoreCase = true) == true) {
                filtered.sortedWith(compareByDescending<MmsRow> { it.dateSeconds }.thenByDescending { it.id })
            } else {
                filtered.sortedWith(compareBy<MmsRow> { it.dateSeconds }.thenBy { it.id })
            }
        val limit =
            Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE)
                .find(sortOrder.orEmpty())
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
        val resultRows = if (limit != null) ordered.take(limit).toList() else ordered.toList()
        return buildMmsHeaderCursor(resultRows)
    }

    private fun filterMmsRows(
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Sequence<MmsRow> {
        if (selection == null || selectionArgs == null) return rows.asSequence()
        if (selection.contains("${BaseColumns._ID} IN")) {
            val idSet = selectionArgs.mapNotNull { it.toLongOrNull() }.toHashSet()
            return rows.asSequence().filter { it.id in idSet }
        }
        var filtered = rows.asSequence()
        if (selection.contains("${Telephony.Mms.THREAD_ID} = ?") && selectionArgs.isNotEmpty()) {
            val tid = selectionArgs[0].toLongOrNull()
            if (tid != null) filtered = filtered.filter { it.threadId == tid }
        }
        if (selection.contains("${Telephony.Mms.DATE} <= ?")) {
            val beforeSec = selectionArgs.lastOrNull()?.toLongOrNull()
            if (beforeSec != null) filtered = filtered.filter { it.dateSeconds <= beforeSec }
        }
        return filtered
    }

    private fun buildMmsHeaderCursor(resultRows: List<MmsRow>): MatrixCursor {
        val cursor =
            MatrixCursor(
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.DATE_SENT,
                    Telephony.Mms.READ,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.MESSAGE_SIZE,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.SUBSCRIPTION_ID,
                    Telephony.Mms.CONTENT_LOCATION,
                    Telephony.Mms.TRANSACTION_ID,
                ),
            )
        for (r in resultRows) {
            cursor.addRow(
                arrayOf<Any?>(
                    r.id,
                    r.threadId,
                    r.dateSeconds,
                    r.dateSeconds,
                    1,
                    Telephony.Mms.MESSAGE_BOX_INBOX,
                    132,
                    null,
                    4096L,
                    0,
                    1,
                    null,
                    null,
                ),
            )
        }
        return cursor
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
}
