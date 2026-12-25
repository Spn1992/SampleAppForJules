package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class OverlapGate(
    parties: Int = 2,
) {
    private val inFlight = AtomicInteger(0)
    val maxOverlap = AtomicInteger(0)
    val overlapSucceeded = AtomicBoolean(true)

    @Volatile
    private var latch = CountDownLatch(parties)

    fun awaitOverlap(timeoutMs: Long = 2_000L): Boolean {
        val current = inFlight.incrementAndGet()
        maxOverlap.updateAndGet { prev -> maxOf(prev, current) }
        return try {
            latch.countDown()
            val overlapped = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!overlapped) {
                overlapSucceeded.set(false)
            }
            overlapped
        } finally {
            inFlight.decrementAndGet()
        }
    }

    fun reset(parties: Int = 2) {
        inFlight.set(0)
        maxOverlap.set(0)
        overlapSucceeded.set(true)
        latch = CountDownLatch(parties)
    }
}

internal data class ConcurrentSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    val type: Int = Telephony.Sms.MESSAGE_TYPE_INBOX,
)

internal data class ConcurrentMmsRow(
    val id: Long,
    val threadId: Long,
    val dateSeconds: Long,
    val address: String,
    val caption: String,
    val subject: String? = null,
)

internal abstract class NoOpWriteContentProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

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

internal class GatedConcurrentSmsProvider : NoOpWriteContentProvider() {
    val rows = CopyOnWriteArrayList<ConcurrentSmsRow>()
    val queryCount = AtomicInteger(0)

    @Volatile
    var onQuery: ((Uri, Array<out String>?, String?, String?) -> Unit)? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        queryCount.incrementAndGet()
        onQuery?.invoke(uri, projection, selection, sortOrder)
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
        val descending = sortOrder?.contains("DESC", ignoreCase = true) == true
        val sorted = if (descending) rows.sortedByDescending { it.dateMs } else rows.sortedBy { it.dateMs }
        for (row in sorted) {
            cursor.addRow(
                arrayOf<Any?>(
                    row.id,
                    row.threadId,
                    row.address,
                    row.body,
                    row.dateMs,
                    row.dateMs,
                    row.type,
                    1,
                    1,
                    Telephony.Sms.STATUS_NONE,
                ),
            )
        }
        return cursor
    }
}

private val MMS_ADDR_COLUMNS = arrayOf("msg_id", Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE)

private val MMS_PART_COLUMNS =
    arrayOf(
        BaseColumns._ID,
        "mid",
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part.TEXT,
        Telephony.Mms.Part.NAME,
        Telephony.Mms.Part.FILENAME,
        Telephony.Mms.Part.SEQ,
    )

private val MMS_HEADER_COLUMNS =
    arrayOf(
        BaseColumns._ID,
        Telephony.Mms.THREAD_ID,
        Telephony.Mms.DATE,
        Telephony.Mms.DATE_SENT,
        Telephony.Mms.MESSAGE_BOX,
        Telephony.Mms.MESSAGE_TYPE,
        Telephony.Mms.SUBSCRIPTION_ID,
        Telephony.Mms.READ,
        Telephony.Mms.STATUS,
        Telephony.Mms.DELIVERY_REPORT,
        Telephony.Mms.SUBJECT,
        Telephony.Mms.SUBJECT_CHARSET,
        Telephony.Mms.MESSAGE_SIZE,
        Telephony.Mms.CONTENT_LOCATION,
        Telephony.Mms.TRANSACTION_ID,
    )

internal class GatedConcurrentMmsProvider : NoOpWriteContentProvider() {
    val rows = CopyOnWriteArrayList<ConcurrentMmsRow>()
    val headerQueryCount = AtomicInteger(0)

    @Volatile
    var onHeaderQuery: ((Uri, Array<out String>?, String?, String?) -> Unit)? = null

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val path = uri.path.orEmpty()
        if (path.endsWith("/addr")) {
            return MatrixCursor(MMS_ADDR_COLUMNS).apply {
                for (row in rows) addRow(arrayOf<Any?>(row.id, row.address, 137))
            }
        }
        if (path.endsWith("/part")) {
            return MatrixCursor(MMS_PART_COLUMNS).apply {
                for (row in rows) addRow(arrayOf<Any?>(row.id * 100L, row.id, "text/plain", row.caption, null, null, 0))
            }
        }
        headerQueryCount.incrementAndGet()
        onHeaderQuery?.invoke(uri, projection, selection, sortOrder)
        val descending = sortOrder?.contains("DESC", ignoreCase = true) == true
        val sorted = if (descending) rows.sortedByDescending { it.dateSeconds } else rows.sortedBy { it.dateSeconds }
        return MatrixCursor(MMS_HEADER_COLUMNS).apply {
            for (row in sorted) {
                addRow(
                    arrayOf<Any?>(
                        row.id,
                        row.threadId,
                        row.dateSeconds,
                        row.dateSeconds,
                        Telephony.Mms.MESSAGE_BOX_INBOX,
                        132,
                        1,
                        1,
                        0,
                        0,
                        row.subject,
                        106,
                        1024L,
                        null,
                        null,
                    ),
                )
            }
        }
    }
}

internal fun createConcurrentTestRepository(
    context: Context,
    ioDispatcher: CoroutineDispatcher,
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
            override val sdkInt: Int = 34

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }
    val sorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit
        }
    return AndroidTelephonyThreadRepository(
        context = context,
        accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
        backgroundInboxSorter = sorter,
        ioDispatcher = ioDispatcher,
        observerDebounceMs = 0L,
    )
}
