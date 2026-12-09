package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.database.Cursor
import android.provider.BaseColumns
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Single SMS or MMS row read from Android's Telephony provider during checkpointed paging.
 */
data class ProviderMessagePageItem(
    val messageId: String,
    val providerRowId: Long,
    val isMms: Boolean,
    val threadId: Long,
    val threadKey: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMs: Long,
    val isRead: Boolean,
    val subId: Int,
    val mmsDownloadState: MmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
)

/**
 * Paginated, read-only Telephony provider reader strictly gated by [TelephonyAccessGuard].
 */
interface TelephonyPageReader {
    suspend fun countTotalMessages(): Int
    suspend fun readSmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem>
    suspend fun readMmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem>
}

@Singleton
class ContentResolverTelephonyPageReader(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TelephonyPageReader {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        accessGuard: TelephonyAccessGuard,
    ) : this(
        context = context,
        accessGuard = accessGuard,
        ioDispatcher = Dispatchers.IO,
    )

    override suspend fun countTotalMessages(): Int = withContext(ioDispatcher) {
        if (!accessGuard.canReadHistoricalTelephony()) return@withContext 0
        val sms = queryCount(Telephony.Sms.CONTENT_URI)
        val mms = queryCount(Telephony.Mms.CONTENT_URI)
        sms + mms
    }

    override suspend fun readSmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony() || limit <= 0) {
                return@withContext emptyList()
            }
            val collected = ArrayList<ProviderMessagePageItem>()
            try {
                context.contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    SMS_PROJECTION,
                    "${Telephony.Sms._ID} > ?",
                    arrayOf(afterRowId.toString()),
                    "${Telephony.Sms._ID} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (!accessGuard.canReadHistoricalTelephony()) {
                            return@withContext emptyList()
                        }
                        val rowId = cursor.readLongOrDefault(Telephony.Sms._ID, 0L)
                        if (rowId <= afterRowId) continue
                        val threadId = cursor.readLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                        val sender = cursor.readStringOrEmpty(Telephony.Sms.ADDRESS).trim()
                            .ifBlank { "Unknown sender" }
                        val body = cursor.readStringOrEmpty(Telephony.Sms.BODY)
                        val timestamps = cursor.readSmsTimestamps()
                        val effectiveDate = if (timestamps.date.value > 0L) {
                            timestamps.date.value
                        } else {
                            timestamps.dateSent.value
                        }
                        val isRead = cursor.readIntOrDefault(Telephony.Sms.READ, 1) != 0
                        val subId = cursor.readIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
                        val threadKey = if (threadId > 0L) {
                            "thread:$threadId"
                        } else {
                            "sender:${ContentResolverTelephonyInboxThreadLoader.normalizeSenderForGrouping(sender)}"
                        }
                        collected += ProviderMessagePageItem(
                            messageId = "sms:$rowId",
                            providerRowId = rowId,
                            isMms = false,
                            threadId = threadId,
                            threadKey = threadKey,
                            senderAddress = sender,
                            body = body,
                            timestampEpochMs = effectiveDate,
                            isRead = isRead,
                            subId = subId,
                            mmsDownloadState = MmsDownloadState.NOT_APPLICABLE,
                        )
                    }
                }
            } catch (_: SecurityException) {
                return@withContext emptyList()
            } catch (_: IllegalArgumentException) {
                return@withContext emptyList()
            }
            collected.sortedBy { it.providerRowId }.take(limit)
        }

    override suspend fun readMmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem> =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony() || limit <= 0) {
                return@withContext emptyList()
            }
            val collected = ArrayList<ProviderMessagePageItem>()
            try {
                context.contentResolver.query(
                    Telephony.Mms.CONTENT_URI,
                    MMS_PROJECTION,
                    "${BaseColumns._ID} > ?",
                    arrayOf(afterRowId.toString()),
                    "${BaseColumns._ID} ASC",
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (!accessGuard.canReadHistoricalTelephony()) {
                            return@withContext emptyList()
                        }
                        val mmsId = cursor.readLongOrDefault(BaseColumns._ID, 0L)
                        if (mmsId <= afterRowId) continue
                        val threadId = cursor.readLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                        val timestamps = cursor.readMmsTimestamps()
                        val effectiveDate = if (timestamps.date.value > 0L) {
                            timestamps.date.value
                        } else {
                            timestamps.dateSent.value
                        }
                        val isRead = cursor.readIntOrDefault(Telephony.Mms.READ, 1) != 0
                        val subId = cursor.readIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                        val subject = cursor.readStringOrEmpty(Telephony.Mms.SUBJECT).trim()
                        val messageSize = cursor.readLongOrDefault(Telephony.Mms.MESSAGE_SIZE, 0L)
                        val mmsType = cursor.readIntOrDefault(Telephony.Mms.MESSAGE_TYPE, 0)
                        val status = cursor.readIntOrDefault(Telephony.Mms.STATUS, 0)
                        val sender = queryMmsSender(mmsId).ifBlank { "Unknown sender" }
                        val downloadState = resolveMmsState(mmsType, status)
                        val snippet = buildMmsBodyPreview(mmsId, subject, messageSize, downloadState)
                        val threadKey = if (threadId > 0L) {
                            "thread:$threadId"
                        } else {
                            "sender:${ContentResolverTelephonyInboxThreadLoader.normalizeSenderForGrouping(sender)}"
                        }
                        collected += ProviderMessagePageItem(
                            messageId = "mms:$mmsId",
                            providerRowId = mmsId,
                            isMms = true,
                            threadId = threadId,
                            threadKey = threadKey,
                            senderAddress = sender,
                            body = snippet,
                            timestampEpochMs = effectiveDate,
                            isRead = isRead,
                            subId = subId,
                            mmsDownloadState = downloadState,
                        )
                    }
                }
            } catch (_: SecurityException) {
                return@withContext emptyList()
            } catch (_: IllegalArgumentException) {
                return@withContext emptyList()
            }
            collected.sortedBy { it.providerRowId }.take(limit)
        }

    private fun queryCount(uri: android.net.Uri): Int {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(BaseColumns._ID),
                null,
                null,
                null,
            )?.use { it.count } ?: 0
        } catch (_: SecurityException) {
            0
        } catch (_: IllegalArgumentException) {
            0
        }
    }

    private fun queryMmsSender(mmsId: Long): String {
        var fallback = ""
        try {
            context.contentResolver.query(
                MmsUris.addrUriForMessage(mmsId),
                arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val addr = cursor.readStringOrEmpty(Telephony.Mms.Addr.ADDRESS).trim()
                    if (addr.isEmpty() || addr.equals("insert-address-token", ignoreCase = true)) continue
                    val type = cursor.readIntOrDefault(Telephony.Mms.Addr.TYPE, 0)
                    if (type == MMS_ADDR_TYPE_FROM) return addr
                    if (fallback.isEmpty()) fallback = addr
                }
            }
        } catch (_: Exception) {
            // Child addr URI not implemented in test stub
        }
        return fallback
    }

    private fun buildMmsBodyPreview(
        mmsId: Long,
        subject: String,
        messageSize: Long,
        downloadState: MmsDownloadState,
    ): String {
        var mediaLabel: String? = null
        var caption: String? = null
        try {
            context.contentResolver.query(
                MmsUris.partUriForMessage(mmsId),
                arrayOf(
                    BaseColumns._ID,
                    Telephony.Mms.Part.SEQ,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part.TEXT,
                ),
                null,
                null,
                "${Telephony.Mms.Part.SEQ} ASC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val ct = cursor.readStringOrEmpty(Telephony.Mms.Part.CONTENT_TYPE).lowercase(Locale.ROOT)
                    if (ct == "application/smil") continue
                    if (ct == "text/plain") {
                        val txt = cursor.readStringOrEmpty(Telephony.Mms.Part.TEXT).trim()
                        if (txt.isNotEmpty() && caption == null) caption = txt
                    } else if (mediaLabel == null) {
                        mediaLabel = when {
                            ct.startsWith("image/") -> "MMS photo"
                            ct.startsWith("video/") -> "MMS video"
                            ct.startsWith("audio/") -> "MMS audio"
                            ct.contains("vcard") -> "MMS contact card"
                            ct.isNotEmpty() -> "MMS attachment"
                            else -> null
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Child part URI not implemented
        }
        val sizeSuffix = when {
            messageSize >= 1024L -> " (${messageSize / 1024L} KB)"
            messageSize > 0L -> " ($messageSize B)"
            else -> ""
        }
        if (downloadState == MmsDownloadState.RETRYABLE_FAILURE) {
            val prefix = if (subject.isNotEmpty()) "MMS · $subject" else "MMS attachment"
            return "$prefix$sizeSuffix · Tap to retry when mobile data is on"
        }
        val label = mediaLabel ?: "MMS message"
        val detail = when {
            !caption.isNullOrBlank() -> caption
            subject.isNotEmpty() -> subject
            downloadState == MmsDownloadState.DOWNLOADING -> "Downloading multimedia attachment"
            else -> null
        }
        return if (detail != null) "$label · $detail$sizeSuffix" else "$label$sizeSuffix"
    }

    private fun resolveMmsState(messageType: Int, status: Int): MmsDownloadState = when {
        status == 130 || status == 135 -> MmsDownloadState.RETRYABLE_FAILURE
        messageType == 130 -> MmsDownloadState.DOWNLOADING
        else -> MmsDownloadState.DOWNLOADED
    }

    companion object {
        private const val MMS_ADDR_TYPE_FROM = 137

        private val SMS_PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.READ,
            Telephony.Sms.SUBSCRIPTION_ID,
        )

        private val MMS_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.READ,
            Telephony.Mms.MESSAGE_TYPE,
            Telephony.Mms.SUBJECT,
            Telephony.Mms.MESSAGE_SIZE,
            Telephony.Mms.STATUS,
            Telephony.Mms.SUBSCRIPTION_ID,
        )
    }
}

private fun Cursor.readStringOrEmpty(column: String): String {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getString(idx).orEmpty() else ""
}

private fun Cursor.readLongOrDefault(column: String, default: Long): Long {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getLong(idx) else default
}

private fun Cursor.readIntOrDefault(column: String, default: Int): Int {
    val idx = getColumnIndex(column)
    return if (idx >= 0 && !isNull(idx)) getInt(idx) else default
}
