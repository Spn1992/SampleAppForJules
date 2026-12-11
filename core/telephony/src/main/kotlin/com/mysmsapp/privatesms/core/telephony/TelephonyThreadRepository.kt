package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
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
    val isMms: Boolean = false,
) {
    val stableMessageId: String
        get() = if (isMms) "mms:$providerId" else "sms:$providerId"

    val providerUri: Uri
        get() = if (isMms) {
            ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerId)
        } else {
            ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
        }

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

        val rows = ArrayList<ThreadSmsRecord>()
        if (threadId > 0L) {
            rows += querySmsRows(
                selection = "${Telephony.Sms.THREAD_ID} = ?",
                selectionArgs = arrayOf(threadId.toString()),
                threadIdFilter = threadId,
                addressFilter = null,
            )
            rows += queryMmsRowsForThread(
                threadId = threadId,
                fallbackAddress = normalizedFallback,
            )
            if (rows.isEmpty() && normalizedFallback.isNotEmpty()) {
                rows += querySmsRowsByAddressWithFallback(normalizedFallback)
            }
        } else {
            rows += querySmsRowsByAddressWithFallback(normalizedFallback)
        }

        rows.sortedWith(compareBy<ThreadSmsRecord> { it.timestampEpochMs }.thenBy { it.providerId })
    }

    private fun querySmsRowsByAddressWithFallback(address: String): List<ThreadSmsRecord> {
        val exact = querySmsRows(
            selection = "${Telephony.Sms.ADDRESS} = ?",
            selectionArgs = arrayOf(address),
            threadIdFilter = -1L,
            addressFilter = address,
        )
        if (exact.isNotEmpty()) {
            return exact
        }
        val targetKey = normalizeAddressForMatch(address)
        if (targetKey.isEmpty()) return emptyList()
        return querySmsRows(
            selection = null,
            selectionArgs = null,
            threadIdFilter = -1L,
            addressFilter = null,
            normalizedAddressKeyFilter = targetKey,
        )
    }

    private fun querySmsRows(
        selection: String?,
        selectionArgs: Array<String>?,
        threadIdFilter: Long,
        addressFilter: String?,
        normalizedAddressKeyFilter: String? = null,
    ): List<ThreadSmsRecord> {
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
                    val matchesThread = when {
                        threadIdFilter > 0L -> rowThreadId == threadIdFilter
                        !addressFilter.isNullOrEmpty() -> rowAddress.equals(addressFilter, ignoreCase = true)
                        !normalizedAddressKeyFilter.isNullOrEmpty() ->
                            normalizeAddressForMatch(rowAddress) == normalizedAddressKeyFilter
                        else -> true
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
                        isMms = false,
                    )
                }
            }
        }
        return rows
    }

    private fun queryMmsRowsForThread(
        threadId: Long,
        fallbackAddress: String,
    ): List<ThreadSmsRecord> {
        if (threadId <= 0L) return emptyList()
        val rows = ArrayList<ThreadSmsRecord>()
        runCatching {
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_PROJECTION,
                "${Telephony.Mms.THREAD_ID} = ?",
                arrayOf(threadId.toString()),
                "${Telephony.Mms.DATE} ASC, ${BaseColumns._ID} ASC",
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(BaseColumns._ID)
                val threadIdx = cursor.getColumnIndex(Telephony.Mms.THREAD_ID)
                val boxIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_BOX)
                val subjectIdx = cursor.getColumnIndex(Telephony.Mms.SUBJECT)
                val subIdx = cursor.getColumnIndex(Telephony.Mms.SUBSCRIPTION_ID)
                val readIdx = cursor.getColumnIndex(Telephony.Mms.READ)

                while (cursor.moveToNext()) {
                    val mmsId = if (idIdx >= 0 && !cursor.isNull(idIdx)) cursor.getLong(idIdx) else 0L
                    if (mmsId <= 0L) continue
                    val rowThreadId = if (threadIdx >= 0 && !cursor.isNull(threadIdx)) cursor.getLong(threadIdx) else 0L
                    if (rowThreadId != threadId) continue
                    val timestamps = cursor.readMmsTimestamps()
                    val effectiveDate = if (timestamps.date.value > 0L) {
                        timestamps.date.value
                    } else {
                        timestamps.dateSent.value
                    }
                    val msgBox = if (boxIdx >= 0 && !cursor.isNull(boxIdx)) {
                        cursor.getInt(boxIdx)
                    } else {
                        Telephony.Mms.MESSAGE_BOX_INBOX
                    }
                    val subject = if (subjectIdx >= 0 && !cursor.isNull(subjectIdx)) {
                        cursor.getString(subjectIdx).orEmpty().trim()
                    } else {
                        ""
                    }
                    val rowSubId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    val rowRead = if (readIdx >= 0 && !cursor.isNull(readIdx)) cursor.getInt(readIdx) != 0 else true
                    val partText = queryMmsTextSummary(mmsId)
                    val body = when {
                        partText.isNotBlank() && subject.isNotBlank() -> "$subject · $partText"
                        partText.isNotBlank() -> partText
                        subject.isNotBlank() -> "MMS · $subject"
                        else -> "MMS attachment"
                    }
                    val smsType = when (msgBox) {
                        Telephony.Mms.MESSAGE_BOX_SENT -> Telephony.Sms.MESSAGE_TYPE_SENT
                        Telephony.Mms.MESSAGE_BOX_OUTBOX -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
                        Telephony.Mms.MESSAGE_BOX_FAILED -> Telephony.Sms.MESSAGE_TYPE_FAILED
                        else -> Telephony.Sms.MESSAGE_TYPE_INBOX
                    }
                    rows += ThreadSmsRecord(
                        providerId = mmsId,
                        threadId = rowThreadId,
                        address = fallbackAddress,
                        body = body,
                        timestampEpochMs = effectiveDate,
                        smsType = smsType,
                        subId = rowSubId,
                        isRead = rowRead,
                        isMms = true,
                    )
                }
            }
        }
        return rows
    }

    private fun queryMmsTextSummary(mmsId: Long): String {
        val partUri = MmsUris.partUriForMessage(mmsId)
        var mediaLabel: String? = null
        var captionText: String? = null
        runCatching {
            context.contentResolver.query(
                partUri,
                arrayOf(
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                val ctIdx = cursor.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
                val textIdx = cursor.getColumnIndex(Telephony.Mms.Part.TEXT)
                while (cursor.moveToNext()) {
                    val contentType = if (ctIdx >= 0 && !cursor.isNull(ctIdx)) {
                        cursor.getString(ctIdx).orEmpty().lowercase(Locale.ROOT)
                    } else {
                        ""
                    }
                    if (contentType == "application/smil") continue
                    if (contentType == "text/plain") {
                        val txt = if (textIdx >= 0 && !cursor.isNull(textIdx)) {
                            cursor.getString(textIdx).orEmpty().trim()
                        } else {
                            ""
                        }
                        if (txt.isNotEmpty() && captionText == null) {
                            captionText = txt
                        }
                    } else if (mediaLabel == null && contentType.isNotEmpty()) {
                        mediaLabel = when {
                            contentType.startsWith("image/") -> "MMS photo"
                            contentType.startsWith("video/") -> "MMS video"
                            contentType.startsWith("audio/") -> "MMS audio"
                            else -> "MMS attachment"
                        }
                    }
                }
            }
        }
        return when {
            !mediaLabel.isNullOrBlank() && !captionText.isNullOrBlank() -> "$mediaLabel · $captionText"
            !captionText.isNullOrBlank() -> captionText.orEmpty()
            !mediaLabel.isNullOrBlank() -> mediaLabel.orEmpty()
            else -> ""
        }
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

        private val MMS_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.MESSAGE_BOX,
            Telephony.Mms.SUBJECT,
            Telephony.Mms.SUBSCRIPTION_ID,
            Telephony.Mms.READ,
        )

        internal fun normalizeAddressForMatch(address: String): String {
            val trimmed = address.trim()
            if (trimmed.isEmpty()) return ""
            val digitsOnly = trimmed.filter { it.isDigit() }
            return if (digitsOnly.length >= 10 && trimmed.none { it.isLetter() }) {
                digitsOnly.takeLast(10)
            } else {
                trimmed.uppercase(Locale.ROOT)
            }
        }
    }
}
