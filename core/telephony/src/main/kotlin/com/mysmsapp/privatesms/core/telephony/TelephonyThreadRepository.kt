package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Delivery state for outbound SMS or MMS rows stored in Android Telephony.
 * Note: Carrier delivery reports (`deliveryIntent`) are not requested, so `DELIVERED` is omitted.
 */
enum class OutboundDeliveryState {
    SENDING,
    SENT,
    FAILED,
}

/**
 * Individual non-SMIL MMS attachment part from `content://mms/<id>/part`.
 */
data class ThreadMmsPart(
    val partId: Long,
    val partUri: Uri,
    val contentType: String,
    val filename: String? = null,
    val text: String? = null,
) {
    private val normalizedMime: String
        get() = contentType.lowercase(Locale.ROOT)

    val isImage: Boolean
        get() = normalizedMime.startsWith("image/")

    val isVideo: Boolean
        get() = normalizedMime.startsWith("video/")

    val isAudio: Boolean
        get() = normalizedMime.startsWith("audio/")

    val isVCard: Boolean
        get() = normalizedMime.contains("vcard")

    val isText: Boolean
        get() = normalizedMime == "text/plain"
}

/**
 * Metadata required to retry a pending or failed inbound MMS `Notification.ind` download.
 */
data class PendingMmsNotificationMeta(
    val mmsId: Long,
    val threadId: Long,
    val contentLocation: String,
    val transactionId: String,
    val subscriptionId: Int,
    val messageSizeBytes: Long = 0L,
)

/**
 * Chronological SMS or MMS row (inbound or outbound) belonging to a conversation thread.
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
    val mmsParts: List<ThreadMmsPart> = emptyList(),
    val mmsDownloadState: MmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
    val mmsContentLocation: String? = null,
    val mmsTransactionId: String? = null,
    val mmsMessageSizeBytes: Long = 0L,
    val mmsSubject: String? = null,
) {
    val stableMessageId: String
        get() = if (isMms) "mms:$providerId" else "sms:$providerId"

    val providerUri: Uri
        get() =
            if (isMms) {
                ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerId)
            } else {
                ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerId)
            }

    val isOutbound: Boolean
        get() =
            smsType == Telephony.Sms.MESSAGE_TYPE_SENT ||
                smsType == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
                smsType == Telephony.Sms.MESSAGE_TYPE_FAILED ||
                smsType == Telephony.Sms.MESSAGE_TYPE_QUEUED

    val outboundState: OutboundDeliveryState?
        get() =
            when (smsType) {
                Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                Telephony.Sms.MESSAGE_TYPE_QUEUED,
                -> OutboundDeliveryState.SENDING
                Telephony.Sms.MESSAGE_TYPE_SENT -> OutboundDeliveryState.SENT
                Telephony.Sms.MESSAGE_TYPE_FAILED -> OutboundDeliveryState.FAILED
                else -> null
            }
}

/**
 * Queries inbound + outbound SMS and MMS rows by `threadId`, marks unread inbound rows as read,
 * resolves pending MMS notification metadata for download retries, and observes
 * `Telephony.Sms.CONTENT_URI` + `Telephony.Mms.CONTENT_URI` updates for live conversation screens.
 */
interface TelephonyThreadRepository {
    suspend fun resolveThreadId(address: String): Long?

    suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): List<ThreadSmsRecord>

    suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int

    suspend fun markThreadAsUnread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int = 0

    fun observeSmsChanges(): Flow<Unit> = emptyFlow()

    suspend fun findPendingMmsNotificationForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): PendingMmsNotificationMeta? = null

    suspend fun loadDraftForThread(
        threadId: Long,
        fallbackAddress: String? = null,
    ): String? = null

    suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean = false

    suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String? = null,
    ): Int = 0
}

@Singleton
@Suppress("LargeClass")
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

    override suspend fun resolveThreadId(address: String): Long? =
        withContext(ioDispatcher) {
            val trimmed = address.trim()
            if (trimmed.isEmpty() || !accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val fromQuery =
                runCatching {
                    context.contentResolver
                        .query(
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

            val fromMms = resolveThreadIdFromMms(trimmed)
            if (fromMms != null && fromMms > 0L) {
                return@withContext fromMms
            }

            runCatching {
                Telephony.Threads.getOrCreateThreadId(context, trimmed)
            }.getOrNull()?.takeIf { it > 0L }
        }

    override suspend fun loadMessagesForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): List<ThreadSmsRecord> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext emptyList()
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext emptyList()
            }

            val rows = ArrayList<ThreadSmsRecord>()
            if (threadId > 0L) {
                rows +=
                    querySmsRows(
                        selection = "${Telephony.Sms.THREAD_ID} = ?",
                        selectionArgs = arrayOf(threadId.toString()),
                        threadIdFilter = threadId,
                        addressFilter = null,
                    )
                rows +=
                    queryMmsRowsForThread(
                        threadId = threadId,
                        normalizedFallback = normalizedFallback,
                    )
                if (rows.isEmpty() && normalizedFallback.isNotEmpty()) {
                    rows += querySmsRowsByAddressWithFallback(normalizedFallback)
                }
            } else {
                rows += querySmsRowsByAddressWithFallback(normalizedFallback)
                rows +=
                    queryMmsRowsForThread(
                        threadId = threadId,
                        normalizedFallback = normalizedFallback,
                    )
            }

            rows.sortedWith(
                compareBy<ThreadSmsRecord> { it.timestampEpochMs }
                    .thenBy { it.providerId }
                    .thenBy { if (it.isMms) 1 else 0 },
            )
        }

    override suspend fun markThreadAsRead(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext 0
            }

            val (smsSelection, smsSelectionArgs) =
                if (threadId > 0L) {
                    "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to
                        arrayOf(
                            threadId.toString(),
                            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                        )
                } else {
                    "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ? AND ${Telephony.Sms.READ} = 0" to
                        arrayOf(
                            normalizedFallback,
                            Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                        )
                }

            val smsValues =
                ContentValues().apply {
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                }

            val updatedSms =
                runCatching {
                    context.contentResolver.update(
                        Telephony.Sms.CONTENT_URI,
                        smsValues,
                        smsSelection,
                        smsSelectionArgs,
                    )
                }.getOrDefault(0)

            val updatedMms = markMmsThreadAsRead(threadId, normalizedFallback)
            val totalUpdated = updatedSms + updatedMms

            if (totalUpdated > 0) {
                backgroundInboxSorter.markThreadReadInPlace(
                    threadId = threadId,
                    fallbackAddress = normalizedFallback.ifEmpty { null },
                )
            }
            totalUpdated
        }

    override suspend fun markThreadAsUnread(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext 0
            }

            val latestInboundSmsId = queryLatestInboundSmsId(threadId, normalizedFallback)
            val latestInboundMmsId = queryLatestInboundMmsId(threadId, normalizedFallback)

            var updated = 0
            if (latestInboundSmsId != null) {
                val smsValues =
                    ContentValues().apply {
                        put(Telephony.Sms.READ, 0)
                    }
                updated =
                    runCatching {
                        context.contentResolver.update(
                            ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, latestInboundSmsId),
                            smsValues,
                            null,
                            null,
                        )
                    }.getOrDefault(0)
            }
            if (updated == 0 && latestInboundMmsId != null) {
                val mmsValues =
                    ContentValues().apply {
                        put(Telephony.Mms.READ, 0)
                    }
                updated =
                    runCatching {
                        context.contentResolver.update(
                            ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, latestInboundMmsId),
                            mmsValues,
                            null,
                            null,
                        )
                    }.getOrDefault(0)
            }

            if (updated > 0) {
                backgroundInboxSorter.refreshInboxIfAuthorized()
            }
            updated
        }

    private fun queryLatestInboundSmsId(
        threadId: Long,
        normalizedFallback: String,
    ): Long? {
        val (selection, selectionArgs) =
            if (threadId > 0L) {
                "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?" to
                    arrayOf(
                        threadId.toString(),
                        Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    )
            } else {
                "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ?" to
                    arrayOf(
                        normalizedFallback,
                        Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                    )
            }
        return runCatching {
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    arrayOf(Telephony.Sms._ID),
                    selection,
                    selectionArgs,
                    "${Telephony.Sms.DATE} DESC",
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getLongOrDefault(Telephony.Sms._ID, -1L).takeIf { it > 0L }
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun queryLatestInboundMmsId(
        threadId: Long,
        normalizedFallback: String,
    ): Long? {
        if (threadId > 0L) {
            val selection = "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.MESSAGE_BOX} = ?"
            val selectionArgs =
                arrayOf(
                    threadId.toString(),
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
                )
            return runCatching {
                context.contentResolver
                    .query(
                        Telephony.Mms.CONTENT_URI,
                        arrayOf(BaseColumns._ID),
                        selection,
                        selectionArgs,
                        "${Telephony.Mms.DATE} DESC",
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getLongOrDefault(BaseColumns._ID, -1L).takeIf { it > 0L }
                        } else {
                            null
                        }
                    }
            }.getOrNull()
        }
        return queryMmsRowsForThread(threadId = -1L, normalizedFallback = normalizedFallback)
            .filter { !it.isOutbound }
            .maxByOrNull { it.timestampEpochMs }
            ?.providerId
    }

    override fun observeSmsChanges(): Flow<Unit> =
        callbackFlow {
            if (!accessGuard.canReadHistoricalTelephony()) {
                close()
                return@callbackFlow
            }
            val observer =
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        trySend(Unit)
                    }
                }
            val smsRegistered =
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Telephony.Sms.CONTENT_URI,
                        true,
                        observer,
                    )
                    true
                }.getOrDefault(false)
            val mmsRegistered =
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Telephony.Mms.CONTENT_URI,
                        true,
                        observer,
                    )
                    true
                }.getOrDefault(false)

            awaitClose {
                if (smsRegistered || mmsRegistered) {
                    runCatching { context.contentResolver.unregisterContentObserver(observer) }
                }
            }
        }

    override suspend fun findPendingMmsNotificationForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): PendingMmsNotificationMeta? =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext null
            }

            val mmsRows = queryMmsRowsForThread(threadId, normalizedFallback)
            val pending =
                mmsRows
                    .filter {
                        !it.isOutbound &&
                            (
                                it.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE ||
                                    it.mmsDownloadState == MmsDownloadState.DOWNLOADING
                            ) &&
                            !it.mmsContentLocation.isNullOrBlank()
                    }.maxByOrNull { it.timestampEpochMs }
                    ?: return@withContext null

            PendingMmsNotificationMeta(
                mmsId = pending.providerId,
                threadId = pending.threadId,
                contentLocation = pending.mmsContentLocation.orEmpty(),
                transactionId = pending.mmsTransactionId.orEmpty(),
                subscriptionId = pending.subId,
                messageSizeBytes = pending.mmsMessageSizeBytes,
            )
        }

    private val draftStore =
        TelephonyDraftStore(
            context = context,
            accessGuard = accessGuard,
            ioDispatcher = ioDispatcher,
            normalizeAddress = ::normalizeAddressForMatch,
        )

    override suspend fun loadDraftForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): String? = draftStore.loadDraftForThread(threadId, fallbackAddress)

    override suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean = draftStore.saveDraft(threadId, address, body)

    override suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String?,
    ): Int = draftStore.clearDraft(threadId, fallbackAddress)

    private fun querySmsRowsByAddressWithFallback(address: String): List<ThreadSmsRecord> {
        val exact =
            querySmsRows(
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
            context.contentResolver
                .query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_PROJECTION,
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
                        val effectiveDate = if (timestamps.date.value > 0L) timestamps.date.value else timestamps.dateSent.value
                        val rowType =
                            if (typeIdx >= 0 && !cursor.isNull(typeIdx)) {
                                cursor.getInt(typeIdx)
                            } else {
                                Telephony.Sms.MESSAGE_TYPE_INBOX
                            }
                        if (rowType == Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
                        val rowSubId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                        val rowRead = if (readIdx >= 0 && !cursor.isNull(readIdx)) cursor.getInt(readIdx) != 0 else true

                        // Defensive filter when running against simple test providers that ignore selection
                        val matchesThread =
                            when {
                                threadIdFilter > 0L -> rowThreadId == threadIdFilter
                                !addressFilter.isNullOrEmpty() -> rowAddress.equals(addressFilter, ignoreCase = true)
                                !normalizedAddressKeyFilter.isNullOrEmpty() ->
                                    normalizeAddressForMatch(rowAddress) == normalizedAddressKeyFilter
                                else -> true
                            }
                        if (!matchesThread) continue

                        rows +=
                            ThreadSmsRecord(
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
        normalizedFallback: String,
    ): List<ThreadSmsRecord> {
        val (selection, selectionArgs) =
            if (threadId > 0L) {
                "${Telephony.Mms.THREAD_ID} = ?" to arrayOf(threadId.toString())
            } else {
                null to null
            }

        val rows = ArrayList<ThreadSmsRecord>()
        runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_PROJECTION,
                    selection,
                    selectionArgs,
                    "${Telephony.Mms.DATE} ASC, ${BaseColumns._ID} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        if (mmsId <= 0L) continue
                        val rowThreadId = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                        if (threadId > 0L && rowThreadId != threadId) continue

                        val msgBox = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                        val mmsType = cursor.getIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                        val status = cursor.getIntOrDefault(Telephony.Mms.STATUS, 0)
                        val isOutboundBox =
                            msgBox == Telephony.Mms.MESSAGE_BOX_SENT ||
                                msgBox == Telephony.Mms.MESSAGE_BOX_OUTBOX ||
                                msgBox == Telephony.Mms.MESSAGE_BOX_FAILED

                        val resolvedAddress =
                            queryMmsCounterpartyAddress(
                                mmsId = mmsId,
                                preferRecipient = isOutboundBox,
                            )
                        if (threadId <= 0L) {
                            val matchesExact = resolvedAddress.equals(normalizedFallback, ignoreCase = true)
                            val matchesNormalized =
                                resolvedAddress.isNotEmpty() &&
                                    normalizeAddressForMatch(resolvedAddress) == normalizeAddressForMatch(normalizedFallback)
                            if (!matchesExact && !matchesNormalized) {
                                continue
                            }
                        }

                        val timestamps = cursor.readMmsTimestamps()
                        val effectiveDate =
                            if (timestamps.date.value > 0L) {
                                timestamps.date.value
                            } else {
                                timestamps.dateSent.value
                            }
                        val subId = cursor.getIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                        val isRead = cursor.getIntOrDefault(Telephony.Mms.READ, 1) != 0
                        val subject = cursor.getStringOrEmpty(Telephony.Mms.SUBJECT).trim().takeIf { it.isNotEmpty() }
                        val messageSize = cursor.getLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L)
                        val contentLocation =
                            cursor
                                .getStringOrEmpty(Telephony.Mms.CONTENT_LOCATION)
                                .trim()
                                .takeIf { it.isNotEmpty() }
                        val transactionId =
                            cursor
                                .getStringOrEmpty(Telephony.Mms.TRANSACTION_ID)
                                .trim()
                                .takeIf { it.isNotEmpty() }

                        val downloadState =
                            if (isOutboundBox) {
                                MmsDownloadState.NOT_APPLICABLE
                            } else {
                                resolveMmsDownloadState(mmsType, status)
                            }
                        val partsResult = queryMmsParts(mmsId)
                        val bodyText =
                            when {
                                !partsResult.captionText.isNullOrBlank() && !subject.isNullOrBlank() ->
                                    "$subject · ${partsResult.captionText}"
                                !partsResult.captionText.isNullOrBlank() -> partsResult.captionText
                                !subject.isNullOrBlank() -> subject
                                else -> ""
                            }

                        rows +=
                            ThreadSmsRecord(
                                providerId = mmsId,
                                threadId = rowThreadId,
                                address = resolvedAddress.ifEmpty { normalizedFallback },
                                body = bodyText,
                                timestampEpochMs = effectiveDate,
                                smsType = mapMessageBoxToSmsType(msgBox),
                                subId = subId,
                                isRead = isRead,
                                isMms = true,
                                mmsParts = partsResult.attachments,
                                mmsDownloadState = downloadState,
                                mmsContentLocation = contentLocation,
                                mmsTransactionId = transactionId,
                                mmsMessageSizeBytes = messageSize,
                                mmsSubject = subject,
                            )
                    }
                }
        }
        return rows
    }

    private fun resolveThreadIdFromMms(address: String): Long? {
        return runCatching {
            context.contentResolver
                .query(
                    Telephony.Mms.CONTENT_URI,
                    arrayOf(BaseColumns._ID, Telephony.Mms.THREAD_ID),
                    null,
                    null,
                    "${Telephony.Mms.DATE} DESC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val mmsId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        val tid = cursor.getLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                        if (mmsId <= 0L || tid <= 0L) continue
                        val addr = queryMmsCounterpartyAddress(mmsId = mmsId, preferRecipient = false)
                        if (addr.equals(address, ignoreCase = true)) {
                            return@use tid
                        }
                    }
                    null
                }
        }.getOrNull()
    }

    private fun markMmsThreadAsRead(
        threadId: Long,
        normalizedFallback: String,
    ): Int {
        val mmsValues =
            ContentValues().apply {
                put(Telephony.Mms.READ, 1)
                put(Telephony.Mms.SEEN, 1)
            }
        if (threadId > 0L) {
            val selection = "${Telephony.Mms.THREAD_ID} = ? AND ${Telephony.Mms.MESSAGE_BOX} = ? AND ${Telephony.Mms.READ} = 0"
            val selectionArgs =
                arrayOf(
                    threadId.toString(),
                    Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
                )
            return runCatching {
                context.contentResolver.update(
                    Telephony.Mms.CONTENT_URI,
                    mmsValues,
                    selection,
                    selectionArgs,
                )
            }.getOrDefault(0)
        }

        val matchingUnreadIds =
            queryMmsRowsForThread(threadId = -1L, normalizedFallback = normalizedFallback)
                .filter { !it.isOutbound && !it.isRead }
                .map { it.providerId }
        var updated = 0
        for (mmsId in matchingUnreadIds) {
            updated +=
                runCatching {
                    context.contentResolver.update(
                        ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId),
                        mmsValues,
                        null,
                        null,
                    )
                }.getOrDefault(0)
        }
        return updated
    }

    private fun queryMmsCounterpartyAddress(
        mmsId: Long,
        preferRecipient: Boolean,
    ): String {
        val addrUri = MmsUris.addrUriForMessage(mmsId)
        val preferredType = if (preferRecipient) MMS_ADDR_TYPE_TO else MMS_ADDR_TYPE_FROM
        var fallbackAddress = ""
        runCatching {
            context.contentResolver
                .query(
                    addrUri,
                    arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val addr = cursor.getStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                        if (addr.isEmpty() || addr.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)) {
                            continue
                        }
                        val type = cursor.getIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
                        if (type == preferredType) {
                            return addr
                        }
                        if (fallbackAddress.isEmpty()) {
                            fallbackAddress = addr
                        }
                    }
                }
        }
        return fallbackAddress
    }

    private data class QueriedMmsParts(
        val captionText: String?,
        val attachments: List<ThreadMmsPart>,
    )

    private fun queryMmsParts(mmsId: Long): QueriedMmsParts {
        val partUri = MmsUris.partUriForMessage(mmsId)
        val textSegments = ArrayList<String>()
        val attachments = ArrayList<ThreadMmsPart>()

        runCatching {
            context.contentResolver
                .query(
                    partUri,
                    MMS_PART_PROJECTION,
                    null,
                    null,
                    "${Telephony.Mms.Part.SEQ} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val partId = cursor.getLongOrDefault(BaseColumns._ID, 0L)
                        val contentType =
                            cursor
                                .getStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE)
                                .trim()
                                .lowercase(Locale.ROOT)
                        if (contentType.isEmpty() || contentType == MIME_SMIL) continue

                        if (contentType == MIME_TEXT_PLAIN) {
                            val txt = cursor.getStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                            if (txt.isNotEmpty()) {
                                textSegments += txt
                            }
                        } else if (partId > 0L) {
                            val filename =
                                cursor
                                    .getStringOrEmpty(Telephony.Mms.Part.FILENAME)
                                    .trim()
                                    .ifEmpty { cursor.getStringOrEmpty(Telephony.Mms.Part.NAME).trim() }
                                    .ifEmpty { cursor.getStringOrEmpty(Telephony.Mms.Part.CONTENT_LOCATION).trim() }
                                    .takeIf { it.isNotEmpty() }
                            attachments +=
                                ThreadMmsPart(
                                    partId = partId,
                                    partUri = MmsUris.singlePartUri(partId),
                                    contentType = contentType,
                                    filename = filename,
                                    text = null,
                                )
                        }
                    }
                }
        }

        val combinedCaption = textSegments.takeIf { it.isNotEmpty() }?.joinToString("\n")
        return QueriedMmsParts(
            captionText = combinedCaption,
            attachments = attachments,
        )
    }

    private fun mapMessageBoxToSmsType(messageBox: Int): Int =
        when (messageBox) {
            Telephony.Mms.MESSAGE_BOX_SENT -> Telephony.Sms.MESSAGE_TYPE_SENT
            Telephony.Mms.MESSAGE_BOX_OUTBOX -> Telephony.Sms.MESSAGE_TYPE_OUTBOX
            Telephony.Mms.MESSAGE_BOX_FAILED -> Telephony.Sms.MESSAGE_TYPE_FAILED
            Telephony.Mms.MESSAGE_BOX_DRAFTS -> Telephony.Sms.MESSAGE_TYPE_DRAFT
            else -> Telephony.Sms.MESSAGE_TYPE_INBOX
        }

    private fun resolveMmsDownloadState(
        messageType: Int,
        status: Int,
    ): MmsDownloadState =
        when {
            status == MMS_STATUS_TRANSIENT_FAILURE || status == MMS_STATUS_PERMANENT_FAILURE ->
                MmsDownloadState.RETRYABLE_FAILURE
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND && status == MMS_STATUS_DOWNLOADING ->
                MmsDownloadState.DOWNLOADING
            messageType == MMS_MESSAGE_TYPE_NOTIFICATION_IND ->
                MmsDownloadState.RETRYABLE_FAILURE
            else -> MmsDownloadState.DOWNLOADED
        }

    private fun Cursor.getLongOrDefault(
        columnName: String,
        defaultValue: Long,
    ): Long {
        val idx = getColumnIndex(columnName)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else defaultValue
    }

    private fun Cursor.getIntOrDefault(
        columnName: String,
        defaultValue: Int,
    ): Int {
        val idx = getColumnIndex(columnName)
        return if (idx >= 0 && !isNull(idx)) getInt(idx) else defaultValue
    }

    private fun Cursor.getStringOrEmpty(columnName: String): String {
        val idx = getColumnIndex(columnName)
        return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
    }

    companion object {
        private const val INSERT_ADDRESS_TOKEN = "insert-address-token"
        private const val MIME_SMIL = "application/smil"
        private const val MIME_TEXT_PLAIN = "text/plain"
        private const val MMS_ADDR_TYPE_FROM = 137 // PduHeaders.FROM (0x89)
        private const val MMS_ADDR_TYPE_TO = 151 // PduHeaders.TO (0x97)
        private const val MMS_MESSAGE_TYPE_NOTIFICATION_IND = 130 // 0x82
        private const val MMS_STATUS_DOWNLOADING = 129 // 0x81
        private const val MMS_STATUS_TRANSIENT_FAILURE = 130 // 0x82
        private const val MMS_STATUS_PERMANENT_FAILURE = 135 // 0x87

        private val SMS_PROJECTION =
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
            )

        private val MMS_PROJECTION =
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
            )

        private val MMS_PART_PROJECTION =
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.CONTENT_LOCATION,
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
