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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyThreadRangeFetchTest {
    private lateinit var context: Context
    private lateinit var smsProvider: RangeCountingSmsProvider
    private lateinit var mmsProvider: RangeCountingMmsProvider
    private lateinit var repository: AndroidTelephonyThreadRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RangeCountingSmsProvider::class.java, "sms")
        mmsProvider = Robolectric.setupContentProvider(RangeCountingMmsProvider::class.java, "mms")
        smsProvider.reset()
        mmsProvider.reset()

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

    private fun seedMixedThousandMessageThread(threadId: Long = 42L): Long {
        val baseEpochMs = 1_730_000_000_000L
        var targetTs = baseEpochMs
        for (i in 1..1_000) {
            val tsMs = baseEpochMs + i * 1_000L
            if (i == 201) {
                targetTs = tsMs
            }
            if (i % 10 == 0) {
                mmsProvider.addMms(
                    RangeCountingMmsProvider.MmsRow(
                        id = i.toLong(),
                        threadId = threadId,
                        dateSeconds = tsMs / 1_000L,
                        address = "+919876543210",
                        caption = "MMS caption #$i",
                        filename = "photo_$i.jpg",
                    ),
                )
            } else {
                smsProvider.addSms(
                    id = i.toLong(),
                    threadId = threadId,
                    address = "+919876543210",
                    body = "Thread SMS #$i",
                    dateMs = tsMs,
                )
            }
        }
        return targetTs
    }

    @Test
    fun `range fetch cuts 1000-message jump from 15 sequential page calls to 1 SMS, 1 MMS header, and 1 batched hydration`() =
        runBlocking {
            val targetTs = seedMixedThousandMessageThread(threadId = 42L)
            val initialPage =
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    pageSize = 50,
                )
            assertEquals(50, initialPage.records.size)

            // Baseline: sequential 50-message pages until targetTs (750 messages -> 15 page calls, 30+ ContentResolver queries)
            smsProvider.resetCounters()
            mmsProvider.resetCounters()
            var cursor = initialPage.records.first().toCursor()
            var sequentialPageCalls = 0
            while (cursor.timestampEpochMs > targetTs) {
                val page =
                    repository.loadMessagesPageForThread(
                        threadId = 42L,
                        fallbackAddress = "+919876543210",
                        beforeTimestampEpochMs = cursor.timestampEpochMs,
                        pageSize = 50,
                        beforeCursor = cursor,
                    )
                sequentialPageCalls++
                cursor = page.records.first().toCursor()
            }
            val baselineTotalQueries = smsProvider.queryCount.get() + mmsProvider.totalQueryCount()
            assertEquals(15, sequentialPageCalls)
            assertTrue("Expected baseline >= 30 ContentResolver queries, got $baselineTotalQueries", baselineTotalQueries >= 30)

            // After: single bounded range fetch for the same 750-message jump
            smsProvider.resetCounters()
            mmsProvider.resetCounters()
            val rangePage =
                repository.loadMessagesRangeForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeCursor = initialPage.records.first().toCursor(),
                    minTimestampEpochMs = targetTs,
                    maxRecords = 1_450,
                )

            assertEquals(750, rangePage.records.size)
            assertFalse(rangePage.reachedRangeCap)
            assertTrue(rangePage.hasMoreOlder)
            assertEquals(targetTs, rangePage.records.first().timestampEpochMs)
            assertEquals(1, smsProvider.queryCount.get())
            assertEquals(1, mmsProvider.mmsQueryCount.get())
            assertEquals(1, mmsProvider.batchAddrQueryCount.get())
            assertEquals(1, mmsProvider.batchPartQueryCount.get())
            assertEquals(0, mmsProvider.perMessageAddrQueryCount.get())
            assertEquals(0, mmsProvider.perMessagePartQueryCount.get())
        }

    private fun seedBoundaryFixture(startOfDayMs: Long) {
        val beforeDaySec = (startOfDayMs / 1_000L) - 1L
        val onDaySec = startOfDayMs / 1_000L
        mmsProvider.addMms(
            RangeCountingMmsProvider.MmsRow(
                id = 10L,
                threadId = 7L,
                dateSeconds = beforeDaySec,
                address = "+919876543210",
                caption = "Before midnight MMS",
                filename = "old.jpg",
            ),
        )
        mmsProvider.addMms(
            RangeCountingMmsProvider.MmsRow(
                id = 11L,
                threadId = 7L,
                dateSeconds = onDaySec,
                address = "+919876543210",
                caption = "Exact midnight MMS",
                filename = "midnight.jpg",
            ),
        )
        smsProvider.addSms(12L, 7L, "+919876543210", "Same second SMS A", startOfDayMs + 250L)
        smsProvider.addSms(13L, 7L, "+919876543210", "Same second SMS B", startOfDayMs + 250L)
        smsProvider.addSms(14L, 7L, "+919876543210", "Newest SMS", startOfDayMs + 60_000L)
    }

    @Test
    fun `range fetch preserves same-timestamp rows and MMS second-truncation boundaries`() =
        runBlocking {
            val startOfDayMs =
                LocalDate
                    .of(2026, 2, 10)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            seedBoundaryFixture(startOfDayMs)

            // Sub-second minTimestampEpochMs still includes midnight MMS (same second) and both SMS at +250ms
            val rangePage =
                repository.loadMessagesRangeForThread(
                    threadId = 7L,
                    fallbackAddress = "+919876543210",
                    beforeCursor = ThreadMessageCursor(timestampEpochMs = startOfDayMs + 60_000L, providerId = 14L, isMms = false),
                    minTimestampEpochMs = startOfDayMs + 250L,
                    maxRecords = 50,
                )

            assertEquals(listOf("mms:11", "sms:12", "sms:13"), rangePage.records.map { it.stableMessageId })
            assertFalse(rangePage.reachedRangeCap)
            assertTrue(mmsProvider.lastSelection?.contains("${Telephony.Mms.DATE} >= ?") == true)
            assertTrue(smsProvider.lastSelection?.contains("${Telephony.Sms.DATE} >= ?") == true)
        }

    @Test
    fun `range fetch enforces maxRecords cap with LIMIT maxRecords plus 1`() =
        runBlocking {
            val targetTs = seedMixedThousandMessageThread(threadId = 42L)
            val initialPage =
                repository.loadMessagesPageForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    pageSize = 50,
                )

            smsProvider.resetCounters()
            mmsProvider.resetCounters()
            val cappedPage =
                repository.loadMessagesRangeForThread(
                    threadId = 42L,
                    fallbackAddress = "+919876543210",
                    beforeCursor = initialPage.records.first().toCursor(),
                    minTimestampEpochMs = targetTs,
                    maxRecords = 100,
                )

            assertEquals(100, cappedPage.records.size)
            assertTrue(cappedPage.reachedRangeCap)
            assertTrue(cappedPage.hasMoreOlder)
            assertTrue(smsProvider.lastSortOrder?.endsWith("LIMIT 101") == true)
            assertTrue(mmsProvider.lastSortOrder?.endsWith("LIMIT 101") == true)
        }

    @Test
    fun `default interface loadMessagesRangeForThread delegates to loadMessagesForThread`() =
        runBlocking {
            val baseTs = 1_730_000_000_000L
            val allRecords =
                (1..10).map { i ->
                    ThreadSmsRecord(
                        providerId = i.toLong(),
                        threadId = 9L,
                        address = "+919876543210",
                        body = "Msg $i",
                        timestampEpochMs = baseTs + i * 1_000L,
                        smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                        subId = 1,
                        isRead = true,
                    )
                }
            val minimalFake =
                object : TelephonyThreadRepository {
                    override suspend fun resolveThreadId(address: String): Long = 9L

                    override suspend fun loadMessagesForThread(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): List<ThreadSmsRecord> = allRecords

                    override suspend fun markThreadAsRead(
                        threadId: Long,
                        fallbackAddress: String?,
                    ): Int = 0

                    override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
                }

            val page =
                minimalFake.loadMessagesRangeForThread(
                    threadId = 9L,
                    beforeCursor = allRecords[8].toCursor(),
                    minTimestampEpochMs = baseTs + 4_000L,
                    maxRecords = 20,
                )

            assertEquals((4L..8L).map { "sms:$it" }, page.records.map { it.stableMessageId })
            assertFalse(page.reachedRangeCap)
            assertTrue(page.hasMoreOlder)
        }
}

class RangeCountingSmsProvider : ContentProvider() {
    data class SmsRow(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val dateMs: Long,
    )

    private val rows = ArrayList<SmsRow>()
    val queryCount = AtomicInteger(0)
    var lastSelection: String? = null
        private set
    var lastSortOrder: String? = null
        private set

    fun reset() {
        rows.clear()
        resetCounters()
    }

    fun resetCounters() {
        queryCount.set(0)
        lastSelection = null
        lastSortOrder = null
    }

    fun addSms(
        id: Long,
        threadId: Long,
        address: String,
        body: String,
        dateMs: Long,
    ) {
        rows += SmsRow(id = id, threadId = threadId, address = address, body = body, dateMs = dateMs)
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
        lastSelection = selection
        lastSortOrder = sortOrder
        val filtered = filterSmsRows(selection, selectionArgs.orEmpty())
        val descending = sortOrder?.contains("DESC", ignoreCase = true) == true
        val sorted =
            if (descending) {
                filtered.sortedWith(compareByDescending<SmsRow> { it.dateMs }.thenByDescending { it.id })
            } else {
                filtered.sortedWith(compareBy<SmsRow> { it.dateMs }.thenBy { it.id })
            }
        val limit = parseLimit(sortOrder)
        val finalRows = if (limit != null) sorted.take(limit).toList() else sorted.toList()
        return buildSmsCursor(finalRows)
    }

    private fun filterSmsRows(
        selection: String?,
        args: Array<out String>,
    ): Sequence<SmsRow> {
        var filtered = rows.asSequence()
        var argIdx = 0
        if (selection?.contains("${Telephony.Sms.THREAD_ID} = ?") == true && argIdx < args.size) {
            args[argIdx++].toLongOrNull()?.let { tid -> filtered = filtered.filter { it.threadId == tid } }
        }
        if (selection?.contains("${Telephony.Sms.TYPE} != ?") == true && argIdx < args.size) {
            argIdx++
        }
        if (selection?.contains("${Telephony.Sms.DATE} >= ?") == true && argIdx < args.size) {
            args[argIdx++].toLongOrNull()?.let { minDate -> filtered = filtered.filter { it.dateMs >= minDate } }
        }
        return applySmsUpperBound(filtered, selection, args, argIdx)
    }

    private fun applySmsUpperBound(
        rowsSeq: Sequence<SmsRow>,
        selection: String?,
        args: Array<out String>,
        startIdx: Int,
    ): Sequence<SmsRow> {
        if (selection?.contains("${Telephony.Sms.DATE} < ? OR") == true && startIdx + 2 < args.size) {
            val beforeDate = args[startIdx].toLong()
            val beforeId = args[startIdx + 2].toLong()
            val inclusiveId = selection.contains("<= ?")
            return rowsSeq.filter {
                it.dateMs < beforeDate ||
                    (it.dateMs == beforeDate && if (inclusiveId) it.id <= beforeId else it.id < beforeId)
            }
        }
        if (selection?.contains("${Telephony.Sms.DATE} < ?") == true && startIdx < args.size) {
            val beforeDate = args[startIdx].toLong()
            return rowsSeq.filter { it.dateMs < beforeDate }
        }
        return rowsSeq
    }

    private fun buildSmsCursor(finalRows: List<SmsRow>): MatrixCursor {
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
                    Telephony.Sms.STATUS,
                ),
            )
        for (row in finalRows) {
            cursor.addRow(
                arrayOf<Any?>(
                    row.id,
                    row.threadId,
                    row.address,
                    row.body,
                    row.dateMs,
                    row.dateMs,
                    Telephony.Sms.MESSAGE_TYPE_INBOX,
                    1,
                    1,
                    Telephony.Sms.STATUS_NONE,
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

class RangeCountingMmsProvider : ContentProvider() {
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
    var lastSelection: String? = null
        private set
    var lastSortOrder: String? = null
        private set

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
        lastSelection = null
        lastSortOrder = null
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
            return queryBatchAddr(selectionArgs)
        }
        if (segments.size == 1 && segments[0] == "part") {
            batchPartQueryCount.incrementAndGet()
            return queryBatchPart(selectionArgs)
        }
        if (segments.size == 2 && segments[1] == "addr") {
            perMessageAddrQueryCount.incrementAndGet()
            return MatrixCursor(arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
        }
        if (segments.size == 2 && segments[1] == "part") {
            perMessagePartQueryCount.incrementAndGet()
            return MatrixCursor(arrayOf(BaseColumns._ID, Telephony.Mms.Part.CONTENT_TYPE))
        }
        mmsQueryCount.incrementAndGet()
        lastSelection = selection
        lastSortOrder = sortOrder
        return queryHeaders(selection, selectionArgs, sortOrder)
    }

    private fun queryBatchAddr(selectionArgs: Array<out String>?): Cursor {
        val idSet = selectionArgs?.mapNotNull { it.toLongOrNull() }?.toHashSet().orEmpty()
        val cursor = MatrixCursor(arrayOf(Telephony.Mms.Addr.MSG_ID, Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS))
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

    private fun queryHeaders(
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val filtered = filterMmsRows(selection, selectionArgs.orEmpty())
        val descending = sortOrder?.contains("DESC", ignoreCase = true) == true
        val sorted =
            if (descending) {
                filtered.sortedWith(compareByDescending<MmsRow> { it.dateSeconds }.thenByDescending { it.id })
            } else {
                filtered.sortedWith(compareBy<MmsRow> { it.dateSeconds }.thenBy { it.id })
            }
        val limit = parseLimit(sortOrder)
        val finalRows = if (limit != null) sorted.take(limit).toList() else sorted.toList()
        return buildMmsHeadersCursor(finalRows)
    }

    private fun filterMmsRows(
        selection: String?,
        args: Array<out String>,
    ): Sequence<MmsRow> {
        var filtered = rows.asSequence()
        var argIdx = 0
        if (selection?.contains("${Telephony.Mms.THREAD_ID} = ?") == true && argIdx < args.size) {
            args[argIdx++].toLongOrNull()?.let { tid -> filtered = filtered.filter { it.threadId == tid } }
        }
        if (selection?.contains("${Telephony.Mms.DATE} >= ?") == true && argIdx < args.size) {
            args[argIdx++].toLongOrNull()?.let { minSec -> filtered = filtered.filter { it.dateSeconds >= minSec } }
        }
        return applyMmsUpperBound(filtered, selection, args, argIdx)
    }

    private fun applyMmsUpperBound(
        rowsSeq: Sequence<MmsRow>,
        selection: String?,
        args: Array<out String>,
        startIdx: Int,
    ): Sequence<MmsRow> {
        if (selection?.contains("${Telephony.Mms.DATE} < ? OR") == true && startIdx + 2 < args.size) {
            val beforeSec = args[startIdx].toLong()
            val beforeId = args[startIdx + 2].toLong()
            return rowsSeq.filter { it.dateSeconds < beforeSec || (it.dateSeconds == beforeSec && it.id < beforeId) }
        }
        if (selection?.contains("${Telephony.Mms.DATE} <= ?") == true && startIdx < args.size) {
            val beforeSec = args[startIdx].toLong()
            return rowsSeq.filter { it.dateSeconds <= beforeSec }
        }
        if (selection?.contains("${Telephony.Mms.DATE} < ?") == true && startIdx < args.size) {
            val beforeSec = args[startIdx].toLong()
            return rowsSeq.filter { it.dateSeconds < beforeSec }
        }
        return rowsSeq
    }

    private fun buildMmsHeadersCursor(finalRows: List<MmsRow>): MatrixCursor {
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
        for (row in finalRows) {
            cursor.addRow(
                arrayOf<Any?>(
                    row.id,
                    row.threadId,
                    row.dateSeconds,
                    row.dateSeconds,
                    1,
                    Telephony.Mms.MESSAGE_BOX_INBOX,
                    132,
                    null,
                    1024L,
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

private fun parseLimit(sortOrder: String?): Int? {
    if (sortOrder == null) return null
    val match = Regex("LIMIT\\s+(\\d+)", RegexOption.IGNORE_CASE).find(sortOrder) ?: return null
    return match.groupValues[1].toIntOrNull()
}
