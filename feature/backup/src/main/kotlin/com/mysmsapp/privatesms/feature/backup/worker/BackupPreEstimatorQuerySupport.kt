package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import android.database.Cursor
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

internal data class MutableEstimateAccumulator(
    var smsCount: Int = 0,
    var mmsCount: Int = 0,
    var mmsAttachmentCount: Int = 0,
    var attachmentBytes: Long = 0L,
)

internal data class MutableConversationSummary(
    val threadId: Long,
    var displayLabel: String,
    var address: String,
    var messageCount: Int = 0,
    var latestTimestampEpochMs: Long = 0L,
) {
    fun recordMessage(
        candidateLabel: String,
        candidateAddress: String,
        timestampEpochMs: Long,
    ) {
        messageCount++
        if (timestampEpochMs >= latestTimestampEpochMs) {
            latestTimestampEpochMs = timestampEpochMs
            if (candidateLabel.isNotBlank()) {
                displayLabel = candidateLabel
            }
            if (candidateAddress.isNotBlank()) {
                address = candidateAddress
            }
        } else {
            if (displayLabel.isBlank() && candidateLabel.isNotBlank()) {
                displayLabel = candidateLabel
            }
            if (address.isBlank() && candidateAddress.isNotBlank()) {
                address = candidateAddress
            }
        }
    }

    fun toImmutable(): BackupConversationSummary =
        BackupConversationSummary(
            threadId = threadId,
            displayLabel = displayLabel.ifBlank { address.ifBlank { "Conversation #$threadId" } },
            address = address,
            messageCount = messageCount,
            latestTimestampEpochMs = latestTimestampEpochMs,
        )
}

private const val VAULT_ESTIMATE_PAGE_SIZE = 100

private val SMS_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.DATE,
        Telephony.Sms.DATE_SENT,
    )

private val SMS_CONVERSATION_PROJECTION =
    arrayOf(
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.DATE,
        Telephony.Sms.DATE_SENT,
    )

private val MMS_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Mms._ID,
        Telephony.Mms.THREAD_ID,
        Telephony.Mms.DATE,
        Telephony.Mms.MESSAGE_SIZE,
    )

private val MMS_PART_ESTIMATE_PROJECTION =
    arrayOf(
        Telephony.Mms.Part._ID,
        Telephony.Mms.Part.CONTENT_TYPE,
        Telephony.Mms.Part._DATA,
        Telephony.Mms.Part.TEXT,
    )

internal suspend fun accumulateTelephonySmsEstimate(
    contentResolver: ContentResolver,
    scopeFilter: BackupScopeFilter,
    acc: MutableEstimateAccumulator,
) {
    val cursor = querySafe(contentResolver, Telephony.Sms.CONTENT_URI, SMS_ESTIMATE_PROJECTION) ?: return
    cursor.use { c ->
        val threadIdCol = c.getColumnIndex(Telephony.Sms.THREAD_ID)
        val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val threadId = c.longOrNull(threadIdCol)?.takeIf { it > 0L }
            val date = c.longOrNull(dateCol) ?: 0L
            val effectiveDate = if (date > 0L) date else (c.longOrNull(dateSentCol) ?: 0L)
            if (scopeFilter.matchesMessage(effectiveDate, threadId)) {
                acc.smsCount++
            }
        }
    }
}

internal suspend fun accumulateTelephonyMmsEstimate(
    contentResolver: ContentResolver,
    scopeFilter: BackupScopeFilter,
    includeMmsAttachments: Boolean,
    acc: MutableEstimateAccumulator,
) {
    val cursor = querySafe(contentResolver, Telephony.Mms.CONTENT_URI, MMS_ESTIMATE_PROJECTION) ?: return
    cursor.use { c ->
        val idCol = c.getColumnIndex(Telephony.Mms._ID)
        val threadIdCol = c.getColumnIndex(Telephony.Mms.THREAD_ID)
        val dateCol = c.getColumnIndex(Telephony.Mms.DATE)
        val msgSizeCol = c.getColumnIndex(Telephony.Mms.MESSAGE_SIZE)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val mmsId = c.longOrNull(idCol) ?: continue
            val threadId = c.longOrNull(threadIdCol)?.takeIf { it > 0L }
            val dateSeconds = c.longOrNull(dateCol) ?: 0L
            val timestampMs = EpochMillis.fromMmsProvider(dateSeconds).value
            if (!scopeFilter.matchesMessage(timestampMs, threadId)) continue
            acc.mmsCount++
            if (includeMmsAttachments) {
                val pduMessageSize = (c.longOrNull(msgSizeCol) ?: 0L).coerceAtLeast(0L)
                accumulateMmsPartMetadataSizes(contentResolver, mmsId, pduMessageSize, acc)
            }
        }
    }
}

private fun accumulateMmsPartMetadataSizes(
    contentResolver: ContentResolver,
    mmsId: Long,
    pduMessageSize: Long,
    acc: MutableEstimateAccumulator,
) {
    val partUri =
        Telephony.Mms.CONTENT_URI
            .buildUpon()
            .appendPath(mmsId.toString())
            .appendPath("part")
            .build()
    val partCursor = querySafe(contentResolver, partUri, MMS_PART_ESTIMATE_PROJECTION) ?: return
    var binaryPartCount = 0
    var measuredBytes = 0L
    partCursor.use { c ->
        val contentTypeCol = c.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
        val dataCol = c.getColumnIndex(Telephony.Mms.Part._DATA)
        val textCol = c.getColumnIndex(Telephony.Mms.Part.TEXT)
        while (c.moveToNext()) {
            val contentType = c.stringOrNull(contentTypeCol).orEmpty()
            val dataPath = c.stringOrNull(dataCol)
            val textContent = c.stringOrNull(textCol)
            val isTextOrSmil =
                contentType.equals("application/smil", ignoreCase = true) ||
                    contentType.startsWith("text/plain", ignoreCase = true)
            val isBinary = !dataPath.isNullOrBlank() || (textContent == null && !isTextOrSmil)
            if (!isBinary) continue
            binaryPartCount++
            if (!dataPath.isNullOrBlank()) {
                measuredBytes += runCatching { File(dataPath).length() }.getOrDefault(0L).coerceAtLeast(0L)
            }
        }
    }
    acc.mmsAttachmentCount += binaryPartCount
    acc.attachmentBytes +=
        when {
            measuredBytes > 0L -> measuredBytes
            binaryPartCount > 0 && pduMessageSize > 0L -> pduMessageSize
            else -> 0L
        }
}

internal suspend fun accumulateVaultTrashEstimate(
    database: PrivateSmsDatabase,
    scopeFilter: BackupScopeFilter,
    includeMmsAttachments: Boolean,
    includeVaultMetadata: Boolean,
    acc: MutableEstimateAccumulator,
) {
    val dao = database.vaultTrashDao()
    var lastId = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val page =
            if (includeVaultMetadata) {
                dao.getHiddenMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            } else {
                dao.getNonVaultTrashedMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            }
        if (page.isEmpty()) break
        lastId = page.last().messageMetaId
        val matched = page.filter { scopeFilter.matchesMessage(it.timestampMillis, it.threadId) }
        acc.smsCount += matched.count { it.protocol == MessageProtocol.SMS }
        val matchedMmsIds = matched.filter { it.protocol == MessageProtocol.MMS }.map { it.messageMetaId }
        acc.mmsCount += matchedMmsIds.size
        if (includeMmsAttachments && matchedMmsIds.isNotEmpty()) {
            val encryptedParts = dao.getArchivedMmsPartsByIds(matchedMmsIds).mapNotNull { it.toDomainPart().encryptedAttachment }
            acc.mmsAttachmentCount += encryptedParts.size
            acc.attachmentBytes += encryptedParts.sumOf { it.plaintextByteSize.coerceAtLeast(0L) }
        }
        if (page.size < VAULT_ESTIMATE_PAGE_SIZE) break
    }
}

internal suspend fun collectTelephonySmsConversations(
    contentResolver: ContentResolver,
    byThread: MutableMap<Long, MutableConversationSummary>,
) {
    val cursor = querySafe(contentResolver, Telephony.Sms.CONTENT_URI, SMS_CONVERSATION_PROJECTION) ?: return
    cursor.use { c ->
        val threadIdCol = c.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addressCol = c.getColumnIndex(Telephony.Sms.ADDRESS)
        val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
        val dateSentCol = c.getColumnIndex(Telephony.Sms.DATE_SENT)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val threadId = c.longOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            val address = c.stringOrNull(addressCol).orEmpty().trim()
            val date = c.longOrNull(dateCol) ?: 0L
            val effectiveDate = if (date > 0L) date else (c.longOrNull(dateSentCol) ?: 0L)
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, address, address) }
                .recordMessage(address, address, effectiveDate)
        }
    }
}

internal suspend fun collectTelephonyMmsConversations(
    contentResolver: ContentResolver,
    byThread: MutableMap<Long, MutableConversationSummary>,
) {
    val cursor = querySafe(contentResolver, Telephony.Mms.CONTENT_URI, MMS_ESTIMATE_PROJECTION) ?: return
    cursor.use { c ->
        val threadIdCol = c.getColumnIndex(Telephony.Mms.THREAD_ID)
        val dateCol = c.getColumnIndex(Telephony.Mms.DATE)
        while (c.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val threadId = c.longOrNull(threadIdCol)?.takeIf { it > 0L } ?: continue
            val timestampMs = EpochMillis.fromMmsProvider(c.longOrNull(dateCol) ?: 0L).value
            byThread
                .getOrPut(threadId) { MutableConversationSummary(threadId, "", "") }
                .recordMessage("", "", timestampMs)
        }
    }
}

internal suspend fun collectVaultTrashConversations(
    database: PrivateSmsDatabase,
    includeVaultMetadata: Boolean,
    byThread: MutableMap<Long, MutableConversationSummary>,
) {
    val dao = database.vaultTrashDao()
    var lastId = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val page: List<MessageMetaEntity> =
            if (includeVaultMetadata) {
                dao.getHiddenMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            } else {
                dao.getNonVaultTrashedMessageMetasPage(lastId, VAULT_ESTIMATE_PAGE_SIZE)
            }
        if (page.isEmpty()) break
        for (meta in page) {
            lastId = meta.messageMetaId
            if (meta.threadId <= 0L) continue
            val label = meta.displayTitle.ifBlank { meta.address }
            byThread
                .getOrPut(meta.threadId) { MutableConversationSummary(meta.threadId, label, meta.address) }
                .recordMessage(label, meta.address, meta.timestampMillis)
        }
        if (page.size < VAULT_ESTIMATE_PAGE_SIZE) break
    }
}

private fun querySafe(
    contentResolver: ContentResolver,
    uri: android.net.Uri,
    projection: Array<String>,
): Cursor? =
    try {
        try {
            contentResolver.query(uri, projection, null, null, null)
        } catch (_: IllegalArgumentException) {
            contentResolver.query(uri, null, null, null, null)
        }
    } catch (_: SecurityException) {
        null
    }

private fun Cursor.longOrNull(idx: Int): Long? = if (idx < 0 || isNull(idx)) null else getLong(idx)

private fun Cursor.stringOrNull(idx: Int): String? = if (idx < 0 || isNull(idx)) null else getString(idx)
