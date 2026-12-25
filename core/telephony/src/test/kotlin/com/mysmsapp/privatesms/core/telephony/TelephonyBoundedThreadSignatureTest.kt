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
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDeliveryStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.Wap209Headers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyBoundedThreadSignatureTest {
    private lateinit var context: Context
    private lateinit var smsProvider: BoundedSignatureSmsProvider
    private lateinit var mmsProvider: BoundedSignatureMmsProvider
    private lateinit var mmsSmsProvider: BoundedSignatureThreadsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(BoundedSignatureSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(BoundedSignatureMmsProvider::class.java, "mms")
        mmsSmsProvider = Robolectric.setupContentProvider(BoundedSignatureThreadsProvider::class.java, "mms-sms")
        smsProvider.reset()
        mmsProvider.reset()
        mmsSmsProvider.reset()
    }

    @Test
    fun `readThreadSignature scans O(1) rows on 5000-row thread and beats unbounded scan by at least 80 percent`() =
        runTest {
            val threadId = 500L
            for (id in 1L..5_000L) {
                smsProvider.rows += BoundedSmsRow(id = id, threadId = threadId)
            }
            mmsSmsProvider.messageCountByThreadId[threadId] = 5_000
            val repo = createRepo(UnconfinedTestDispatcher(testScheduler))

            // Warm up before timing
            val warmSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)
            assertNotNull(warmSig)

            smsProvider.resetCounters()
            mmsProvider.resetCounters()
            mmsSmsProvider.resetCounters()
            var sig: ThreadChangeSignature? = null
            val boundedStartNs = System.nanoTime()
            repeat(BENCHMARK_ITERATIONS) {
                sig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)
            }
            val boundedElapsedNs = System.nanoTime() - boundedStartNs

            assertNotNull(sig)
            assertEquals(5_000, sig!!.smsCount)
            assertEquals(5_000L, sig!!.maxSmsId)
            assertTrue(
                "SMS query must pass ORDER BY _id DESC LIMIT",
                smsProvider.recordedSortOrders.any { it.contains("DESC LIMIT", ignoreCase = true) },
            )
            assertTrue(
                "MMS query must pass ORDER BY _id DESC LIMIT",
                mmsProvider.recordedSortOrders.any { it.contains("DESC LIMIT", ignoreCase = true) },
            )
            val rowsPerCall =
                (smsProvider.rowsReturned.get() + mmsProvider.rowsReturned.get() + mmsSmsProvider.rowsReturned.get()) /
                    BENCHMARK_ITERATIONS
            val maxAllowedRows =
                AndroidTelephonyThreadRepository.SIGNATURE_RECENT_WINDOW_LIMIT +
                    AndroidTelephonyThreadRepository.SIGNATURE_IN_FLIGHT_LIMIT + 1
            assertTrue(
                "Expected O(1) row scan <= $maxAllowedRows on 5,000-row thread, got $rowsPerCall",
                rowsPerCall <= maxAllowedRows,
            )

            val fullScanElapsedNs = measureFullSmsScanNs(threadId)
            val reductionPct =
                if (fullScanElapsedNs > 0L) {
                    (1.0 - boundedElapsedNs.toDouble() / fullScanElapsedNs.toDouble()) * 100.0
                } else {
                    0.0
                }
            println(
                "BOUNDED_SIGNATURE_BENCHMARK rows=5000 scanned_per_call=$rowsPerCall " +
                    "bounded_us=${boundedElapsedNs / 1_000L} full_scan_us=${fullScanElapsedNs / 1_000L} " +
                    "reduction_pct=${"%.1f".format(reductionPct)}",
            )
            assertTrue(
                "Expected >= 80% runtime reduction (bounded=${boundedElapsedNs}ns, full=${fullScanElapsedNs}ns)",
                boundedElapsedNs * 5L <= fullScanElapsedNs,
            )
        }

    private fun measureFullSmsScanNs(threadId: Long): Long {
        val fullScanStartNs = System.nanoTime()
        var fullCount = 0
        var fullHash = 0L
        repeat(BENCHMARK_ITERATIONS) {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.TYPE, Telephony.Sms.STATUS),
                    "${Telephony.Sms.THREAD_ID} = ?",
                    arrayOf(threadId.toString()),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val rowTid = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID))
                        val type = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE))
                        if (rowTid != threadId || type == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                        val id = cursor.getLong(cursor.getColumnIndexOrThrow(Telephony.Sms._ID))
                        val status = cursor.getInt(cursor.getColumnIndexOrThrow(Telephony.Sms.STATUS))
                        fullCount += 1
                        fullHash += id xor (type.toLong() shl 8) xor status.toLong()
                    }
                }
        }
        val elapsedNs = System.nanoTime() - fullScanStartNs
        assertEquals(5_000 * BENCHMARK_ITERATIONS, fullCount)
        assertTrue(fullHash != 0L)
        return elapsedNs
    }

    @Test
    fun `readThreadSignature detects deletion outside recent window and falls back when thread metadata is absent`() =
        runTest {
            val threadId = 501L
            for (id in 1L..200L) {
                smsProvider.rows += BoundedSmsRow(id = id, threadId = threadId)
            }
            mmsSmsProvider.messageCountByThreadId[threadId] = 200
            val repo = createRepo(StandardTestDispatcher(testScheduler))

            val beforeDelete = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            smsProvider.rows.removeIf { it.id == 1L }
            mmsSmsProvider.messageCountByThreadId[threadId] = 199

            val afterDelete = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(beforeDelete, afterDelete)
            assertEquals(199, afterDelete.smsCount)

            // Safe fallback when provider omits Telephony.Threads simple row
            mmsSmsProvider.messageCountByThreadId.clear()
            val fallbackSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertEquals(AndroidTelephonyThreadRepository.SIGNATURE_RECENT_WINDOW_LIMIT, fallbackSig.smsCount)
            assertEquals(200L, fallbackSig.maxSmsId)
        }

    @Test
    fun `readThreadSignature detects older in-flight SMS status transitions outside the recent window`() =
        runTest {
            val threadId = 502L
            for (id in 1L..200L) {
                val type = if (id == 6L) Telephony.Sms.MESSAGE_TYPE_OUTBOX else Telephony.Sms.MESSAGE_TYPE_SENT
                val status = if (id == 5L) Telephony.Sms.STATUS_PENDING else Telephony.Sms.STATUS_NONE
                smsProvider.addRow(BoundedSmsRow(id = id, threadId = threadId, type = type, status = status))
            }
            mmsSmsProvider.messageCountByThreadId[threadId] = 200
            val repo = createRepo(StandardTestDispatcher(testScheduler))

            val initialSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!

            // Transition older row #5 from STATUS_PENDING -> STATUS_COMPLETE
            smsProvider.replaceRow(5L) { it.copy(status = Telephony.Sms.STATUS_COMPLETE) }
            val deliveredSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(initialSig.latestSmsStatusHash, deliveredSig.latestSmsStatusHash)

            // Transition older row #6 from OUTBOX -> FAILED
            smsProvider.replaceRow(6L) { it.copy(type = Telephony.Sms.MESSAGE_TYPE_FAILED) }
            val failedSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(deliveredSig.latestSmsStatusHash, failedSig.latestSmsStatusHash)
        }

    @Test
    fun `readThreadSignature detects older in-flight MMS download and delivery transitions outside the recent window`() =
        runTest {
            val threadId = 503L
            for (id in 1L..100L) {
                val row =
                    when (id) {
                        3L ->
                            BoundedMmsRow(
                                id = id,
                                threadId = threadId,
                                box = Telephony.Mms.MESSAGE_BOX_INBOX,
                                messageType = TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND,
                                status = 0,
                            )
                        4L ->
                            BoundedMmsRow(
                                id = id,
                                threadId = threadId,
                                box = Telephony.Mms.MESSAGE_BOX_SENT,
                                messageType = 128,
                                status = 0,
                                deliveryReport = Wap209Headers.BOOL_YES,
                            )
                        else -> BoundedMmsRow(id = id, threadId = threadId)
                    }
                mmsProvider.rows += row
            }
            mmsSmsProvider.messageCountByThreadId[threadId] = 100
            val repo = createRepo(StandardTestDispatcher(testScheduler))

            val initialSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!

            // Download older pending MMS notification #3
            mmsProvider.replaceRow(3L) { it.copy(messageType = 132) }
            val downloadedSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(initialSig.latestMmsStatusHash, downloadedSig.latestMmsStatusHash)

            // Receive delivery report for older sent MMS #4
            mmsProvider.replaceRow(4L) { it.copy(status = MmsDeliveryStatus.RETRIEVED.wireOctet) }
            val deliveredSig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)!!
            assertNotEquals(downloadedSig.latestMmsStatusHash, deliveredSig.latestMmsStatusHash)
        }

    @Test
    fun `readThreadSignature executes SMS MMS and thread count queries concurrently`() =
        runBlocking {
            val threadId = 504L
            smsProvider.rows += BoundedSmsRow(id = 1L, threadId = threadId)
            mmsProvider.rows += BoundedMmsRow(id = 2L, threadId = threadId)
            mmsSmsProvider.messageCountByThreadId[threadId] = 2

            val executor = Executors.newFixedThreadPool(4).asCoroutineDispatcher()
            try {
                val gate = OverlapGate(parties = 3)
                smsProvider.onQuery = { gate.awaitOverlap() }
                mmsProvider.onQuery = { gate.awaitOverlap() }
                mmsSmsProvider.onQuery = { gate.awaitOverlap() }

                val repo = createRepo(executor)
                val sig = repo.readThreadSignature(threadId = threadId, fallbackAddress = null)

                assertNotNull(sig)
                assertTrue("SMS, MMS, and thread-count queries must overlap concurrently", gate.overlapSucceeded.get())
                assertEquals(3, gate.maxOverlap.get())
            } finally {
                executor.close()
            }
        }

    @Test
    fun `markThreadAsRead suppresses self-triggered SMS and MMS observer events within suppression window`() =
        runTest {
            var nowMs = 5_000L
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val repo =
                createRepo(dispatcher, observerDebounceMs = 0L).apply {
                    clockMs = { nowMs }
                    readSuppressionWindowMs = 250L
                }
            smsProvider.updateReturnCount = 1

            var emissions = 0
            val collectJob = backgroundScope.launch(dispatcher) { repo.observeSmsChanges().collect { emissions++ } }

            val shadowResolver = Shadows.shadowOf(context.contentResolver)
            val smsObserver = shadowResolver.getContentObservers(Telephony.Sms.CONTENT_URI).first()
            val mmsObserver = shadowResolver.getContentObservers(Telephony.Mms.CONTENT_URI).first()

            repo.markThreadAsRead(threadId = 505L, fallbackAddress = "+919876543210")
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            mmsObserver.onChange(false, Telephony.Mms.CONTENT_URI)
            assertEquals(0, emissions)

            nowMs += 300L
            smsObserver.onChange(false, Telephony.Sms.CONTENT_URI)
            assertEquals(1, emissions)

            collectJob.cancel()
        }

    private fun createRepo(
        dispatcher: CoroutineDispatcher,
        observerDebounceMs: Long = AndroidTelephonyThreadRepository.DEFAULT_OBSERVER_DEBOUNCE_MS,
    ): AndroidTelephonyThreadRepository {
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
        val noOpSorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        return AndroidTelephonyThreadRepository(
            context = context,
            accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
            backgroundInboxSorter = noOpSorter,
            ioDispatcher = dispatcher,
            observerDebounceMs = observerDebounceMs,
        )
    }
}

internal data class BoundedSmsRow(
    val id: Long,
    val threadId: Long,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
    val status: Int = Telephony.Sms.STATUS_NONE,
)

internal data class BoundedMmsRow(
    val id: Long,
    val threadId: Long,
    val box: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
    val messageType: Int = 132,
    val status: Int = 0,
    val deliveryReport: Int = 0,
)

internal class BoundedSignatureSmsProvider : ContentProvider() {
    val rows = CopyOnWriteArrayList<BoundedSmsRow>()
    val inFlightRows = CopyOnWriteArrayList<BoundedSmsRow>()
    val rowsReturned = AtomicInteger(0)
    val recordedSortOrders = CopyOnWriteArrayList<String>()

    @Volatile
    var onQuery: (() -> Unit)? = null

    @Volatile
    var updateReturnCount: Int = 0

    fun reset() {
        rows.clear()
        inFlightRows.clear()
        resetCounters()
        onQuery = null
        updateReturnCount = 0
    }

    fun resetCounters() {
        rowsReturned.set(0)
        recordedSortOrders.clear()
    }

    fun addRow(row: BoundedSmsRow) {
        rows += row
        if (isInFlightRow(row)) {
            inFlightRows += row
        }
    }

    fun replaceRow(
        id: Long,
        transform: (BoundedSmsRow) -> BoundedSmsRow,
    ) {
        val idx = rows.indexOfFirst { it.id == id }
        if (idx >= 0) {
            val updated = transform(rows[idx])
            rows[idx] = updated
            inFlightRows.removeIf { it.id == id }
            if (isInFlightRow(updated)) {
                inFlightRows += updated
            }
        }
    }

    private fun isInFlightRow(row: BoundedSmsRow): Boolean =
        row.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
            row.type == Telephony.Sms.MESSAGE_TYPE_QUEUED ||
            row.type == Telephony.Sms.MESSAGE_TYPE_FAILED ||
            row.status == Telephony.Sms.STATUS_PENDING

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        onQuery?.invoke()
        sortOrder?.let { recordedSortOrders += it }
        val limit = parseSqlLimit(sortOrder)
        val isInFlightQuery = selection?.contains("IN (?, ?, ?)") == true
        val minIdExclusive = if (isInFlightQuery) selectionArgs?.getOrNull(1)?.toLongOrNull() else null
        val targetThreadId = selectionArgs?.getOrNull(0)?.toLongOrNull()
        val descending = sortOrder?.contains("DESC", ignoreCase = true) == true
        val cursor =
            MatrixCursor(
                arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.TYPE, Telephony.Sms.STATUS),
            )
        val source = if (isInFlightQuery) inFlightRows else rows
        val indices = if (descending) (source.size - 1 downTo 0) else (0 until source.size)
        var emitted = 0
        for (idx in indices) {
            if (limit != null && emitted >= limit) break
            val row = source[idx]
            if (!matchesSmsFilter(row, targetThreadId, minIdExclusive, isInFlightQuery)) continue
            emitted += 1
            rowsReturned.incrementAndGet()
            cursor.addRow(arrayOf<Any?>(row.id, row.threadId, row.type, row.status))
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
    ): Int = updateReturnCount
}

internal class BoundedSignatureMmsProvider : ContentProvider() {
    val rows = CopyOnWriteArrayList<BoundedMmsRow>()
    val rowsReturned = AtomicInteger(0)
    val recordedSortOrders = CopyOnWriteArrayList<String>()

    @Volatile
    var onQuery: (() -> Unit)? = null

    fun reset() {
        rows.clear()
        resetCounters()
        onQuery = null
    }

    fun resetCounters() {
        rowsReturned.set(0)
        recordedSortOrders.clear()
    }

    fun replaceRow(
        id: Long,
        transform: (BoundedMmsRow) -> BoundedMmsRow,
    ) {
        val idx = rows.indexOfFirst { it.id == id }
        if (idx >= 0) rows[idx] = transform(rows[idx])
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        onQuery?.invoke()
        sortOrder?.let { recordedSortOrders += it }
        val limit = parseSqlLimit(sortOrder)
        val isInFlightQuery = selection?.contains("MESSAGE_BOX", ignoreCase = true) == true || selection?.contains("msg_box") == true
        val minIdExclusive = if (isInFlightQuery) selectionArgs?.getOrNull(1)?.toLongOrNull() else null
        val targetThreadId = selectionArgs?.getOrNull(0)?.toLongOrNull()
        val filtered =
            rows.filter { row ->
                matchesMmsFilter(row, targetThreadId, minIdExclusive, isInFlightQuery)
            }
        val ordered = if (sortOrder?.contains("DESC", ignoreCase = true) == true) filtered.sortedByDescending { it.id } else filtered
        val sliced = if (limit != null) ordered.take(limit) else ordered
        val cursor =
            MatrixCursor(
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.DELIVERY_REPORT,
                ),
            )
        for (row in sliced) {
            rowsReturned.incrementAndGet()
            cursor.addRow(arrayOf<Any?>(row.id, row.threadId, row.box, row.messageType, row.status, row.deliveryReport))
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

internal class BoundedSignatureThreadsProvider : ContentProvider() {
    val messageCountByThreadId = LinkedHashMap<Long, Int>()
    val rowsReturned = AtomicInteger(0)

    @Volatile
    var onQuery: (() -> Unit)? = null

    fun reset() {
        messageCountByThreadId.clear()
        resetCounters()
        onQuery = null
    }

    fun resetCounters() {
        rowsReturned.set(0)
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        onQuery?.invoke()
        val cursor = MatrixCursor(arrayOf(BaseColumns._ID, Telephony.ThreadsColumns.MESSAGE_COUNT))
        val targetThreadId = selectionArgs?.firstOrNull()?.toLongOrNull()
        val count = targetThreadId?.let { messageCountByThreadId[it] }
        if (targetThreadId != null && count != null) {
            rowsReturned.incrementAndGet()
            cursor.addRow(arrayOf<Any?>(targetThreadId, count))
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

private const val BENCHMARK_ITERATIONS = 5
private val SQL_LIMIT_REGEX = Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE)

private fun parseSqlLimit(sortOrder: String?): Int? =
    sortOrder?.let {
        SQL_LIMIT_REGEX
            .find(it)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }

private fun matchesSmsFilter(
    row: BoundedSmsRow,
    targetThreadId: Long?,
    minIdExclusive: Long?,
    isInFlightQuery: Boolean,
): Boolean {
    if (targetThreadId != null && row.threadId != targetThreadId) return false
    if (minIdExclusive != null && row.id >= minIdExclusive) return false
    return if (isInFlightQuery) {
        row.type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
            row.type == Telephony.Sms.MESSAGE_TYPE_QUEUED ||
            row.type == Telephony.Sms.MESSAGE_TYPE_FAILED ||
            row.status == Telephony.Sms.STATUS_PENDING
    } else {
        row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT
    }
}

private fun matchesMmsFilter(
    row: BoundedMmsRow,
    targetThreadId: Long?,
    minIdExclusive: Long?,
    isInFlightQuery: Boolean,
): Boolean {
    if (targetThreadId != null && row.threadId != targetThreadId) return false
    if (minIdExclusive != null && row.id >= minIdExclusive) return false
    if (!isInFlightQuery) return true
    return row.box == Telephony.Mms.MESSAGE_BOX_OUTBOX ||
        row.box == Telephony.Mms.MESSAGE_BOX_FAILED ||
        row.messageType == TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND ||
        (row.deliveryReport == Wap209Headers.BOOL_YES && row.status == 0) ||
        row.status == MmsDeliveryStatus.DEFERRED.wireOctet ||
        row.status == MmsDeliveryStatus.INDETERMINATE.wireOctet
}
