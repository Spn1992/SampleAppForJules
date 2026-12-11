package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext

/**
 * Delivery state for outbound SMS rows stored in Android Telephony.
 * Note: Carrier delivery reports (`deliveryIntent`) are not requested, so `DELIVERED` is omitted.
 */
enum class OutboundDeliveryState {
    SENDING,
    SENT,
    FAILED,
}

/**
 * Chronological SMS row (inbound or outbound) belonging to a conversation thread.
 */
data class ThreadSmsRecord(
    val providerId: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val timestampEpochMs: Long,
    val smsType: Int,
    val subId: Int,
    val isRead: Boolean,
) {
    val stableMessageId: String
        get() = "sms:$providerId"

    val providerUri: Uri
        get() = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)

    val isOutbound: Boolean
        get() = smsType == Telephony.Sms.MESSAGE_TYPE_SENT ||
            smsType == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
            smsType == Telephony.Sms.MESSAGE_TYPE_FAILED ||
            smsType == Telephony.Sms.MESSAGE_TYPE_QUEUED

    val outboundState: OutboundDeliveryState?
        get() = when (smsType) {
            Telephony.Sms.MESSAGE_TYPE_OUTBOX,
            Telephony.Sms.MESSAGE_TYPE_QUEUED -> OutboundDeliveryState.SENDING
            Telephony.Sms.MESSAGE_TYPE_SENT -> OutboundDeliveryState.SENT
            Telephony.Sms.MESSAGE_TYPE_FAILED -> OutboundDeliveryState.FAILED
            else -> null
        }
}

/**
 * Queries inbound + outbound SMS rows by `threadId`, marks unread inbound rows as read,
 * and observes `Telephony.Sms.CONTENT_URI` updates for live conversation screens.
 */
interface TelephonyThreadRepository {
    suspend fun resolveThreadId(address: String): Long?
    suspend fun loadMessagesForThread(threadId: Long, fallbackAddress: String? = null): List<ThreadSmsRecord>
    suspend fun markThreadAsRead(threadId: Long, fallbackAddress: String? = null): Int
    fun observeSmsChanges(): Flow<Unit> = emptyFlow()
}

@Singleton
class AndroidTelephonyThreadRepository(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TelephonyThreadRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
        backgroundInboxSorter: BackgroundInboxSorter,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        backgroundInboxSorter = backgroundInboxSorter,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun resolveThreadId(address: String): Long? = withContext(ioDispatcher) {
        val trimmed = address.trim()
        if (trimmed.isEmpty() || !accessGuard.canReadHistoricalTelephony()) {
            return@withContext null
        }
        val fromQuery = runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS),
                "${Telephony.Sms.ADDRESS} = ?",
                arrayOf(trimmed),
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                while (cursor.moveToNext()) {
                    val rowAddr = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else ""
                    if (rowAddr.equals(trimmed, ignoreCase = true) || addrIdx < 0) {
                        val tid = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                        if (tid > 0L) return@use tid
                    }
                }
                null
            }
        }.getOrNull()

        if (fromQuery != null && fromQuery > 0L) {
            return@withContext fromQuery
        }

        runCatching {
            Telephony.Threads.getOrCreateThreadId(context, trimmed)
        }.getOrNull()?.takeIf { it > 0L }
    }

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) {
            return@withContext emptyList()
        }
        val normalizedFallback = fallbackAddress?.trim().orEmpty()
        if (threadId <= 0L && normalizedFallback.isEmpty()) {
            return@withContext emptyList()
        }

        val (selection, selectionArgs) = if (threadId > 0L) {
            "${Telephony.Sms.THREAD_ID} = ?" to arrayOf(threadId.toString())
        } else {
            "${Telephony.Sms.ADDRESS} = ?" to arrayOf(normalizedFallback)
        }

        val rows = ArrayList<ThreadSmsRecord>()
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                PROJECTION,
                selection,
                selectionArgs,
                "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(Telephony.Sms._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                val readIdx = cursor.getColumnIndex(Telephony.Sms.READ)

                while (cursor.moveToNext()) {
                    val rowId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else 0L
                    val rowThreadId = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                    val rowAddress = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty().trim() else ""
                    val rowBody = if (bodyIdx >= 0 && !cursor.isNull(bodyIdx)) cursor.getString(bodyIdx).orEmpty() else ""
                    val timestamps = cursor.readSmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val rowType = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) {
                        cursor.getInt(typeIdx)
                    } else {
                        Telephony.Sms.MESSAGE_TYPE_INBOX
                    }
                    val rowSubId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    val rowRead = if (readIdx >= 0 && !cursor.isNull(readIdx)) cursor.getInt(readIdx) != 0 else true

                    // Defensive filter when running against simple test providers that ignore selection
                    val matchesThread = if (threadId > 0L) {
                        rowThreadId == threadId
                    } else {
                        rowAddress.equals(normalizedFallback, ignoreCase = true)
                    }
                    if (!matchesThread) continue

                    rows += ThreadSmsRecord(
                        providerId = rowId,
                        threadId = rowThreadId,
                        address = rowAddress,
                        body = rowBody,
                        timestampEpochMs = effectiveDate,
                        smsType = rowType,
                        subId = rowSubId,
                        isRead = rowRead,
                    )
                }
            }
        }

        rows.sortedWith(compareBy<ThreadSmsRecord> { it.timestampEpochMs }.thenBy { it.providerId })
    }

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = withContext(ioDispatcher) {
        if (!accessGuard.canAcceptInboundCustody()) {
            return@withContext 0
        }
        val normalizedFallback = fallbackAddress?.trim().orEmpty()
        if (threadId <= 0L && normalizedFallback.isEmpty()) {
            return@withContext 0
        }

        val (selection, selectionArgs) = if (threadId > 0L) {
            "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to arrayOf(
                threadId.toString(),
                Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
            )
        } else {
            "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to arrayOf(
                normalizedFallback,
                Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
            )
        }

        val values = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
        }

        val updated = runCatching {
            context.contentResolver.update(
                Telephony.Sms.CONTENT_URI,
                values,
                selection,
                selectionArgs,
            )
        }.getOrDefault(0)

        if (updated > 0) {
            backgroundInboxSorter.refreshInboxIfAuthorized()
        }
        updated
    }

    override fun observeSmsChanges(): Flow<Unit> = callbackFlow {
        if (!accessGuard.canReadHistoricalTelephony()) {
            close()
            return@callbackFlow
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        val registered = runCatching {
            context.contentResolver.registerContentObserver(
                Telephony.Sms.CONTENT_URI,
                true,
                observer,
            )
            true
        }.getOrDefault(false)

        awaitClose {
            if (registered) {
                runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }
    }

    companion object {
        private val PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.TYPE,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.READ,
        )
    }
}
