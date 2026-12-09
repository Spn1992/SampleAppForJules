package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Mms
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.DeliveryInd
import com.android.messaging.mmslib.pdu.NotificationInd
import com.android.messaging.mmslib.pdu.PduHeaders
import com.android.messaging.mmslib.pdu.PduParser
import com.android.messaging.mmslib.pdu.PduPersister
import com.android.messaging.mmslib.pdu.RetrieveConf
import com.android.messaging.mmslib.pdu.SendConf
import com.android.messaging.mmslib.pdu.SendReq
import com.mysmsapp.privatesms.core.common.Clock
import com.mysmsapp.privatesms.core.database.MmsMetadataSyncRepository
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MmsDirection
import com.mysmsapp.privatesms.core.model.MmsMessageMetadata
import com.mysmsapp.privatesms.core.model.MmsTransferOutcome
import com.mysmsapp.privatesms.core.model.MmsTransferState

/**
 * Coordinates persistence into the system `Telephony.Mms` ContentProvider as the canonical source
 * of truth and synchronizes derived metadata into the encrypted Room+SQLCipher database (Requirement 7).
 */
class MmsPersistenceCoordinator(
    private val context: Context,
    private val metadataSyncRepository: MmsMetadataSyncRepository,
    private val clock: Clock = Clock.SYSTEM,
    private val logger: PrivacySafeLogger = PrivacySafeLogger()
) {
    private val persister: PduPersister
        get() = PduPersister.getPduPersister(context)

    suspend fun persistOutboundQueued(
        sendReq: SendReq,
        subscriptionId: Int,
        pduSizeBytes: Int,
        isGroupMms: Boolean
    ): Uri {
        val outboxUri = persister.persist(
            sendReq,
            Mms.Outbox.CONTENT_URI,
            subscriptionId,
            null,
            null
        )
        val msgId = ContentUris.parseId(outboxUri)
        val threadId = queryThreadId(outboxUri)
        val attachments = extractAttachmentMetadata(sendReq.body)

        metadataSyncRepository.syncMetadata(
            MmsMessageMetadata(
                providerMmsId = msgId,
                threadId = threadId,
                subscriptionId = subscriptionId,
                direction = MmsDirection.OUTBOUND,
                transferState = MmsTransferState.STAGED_IN_FLIGHT,
                messageSizeBytes = pduSizeBytes.toLong(),
                partCount = sendReq.body?.partsNum ?: 0,
                isGroupMms = isGroupMms,
                transactionId = sendReq.transactionId?.let { String(it, Charsets.ISO_8859_1) },
                timestampMillis = clock.nowMillis(),
                attachments = attachments
            )
        )
        logger.i(TAG, "persisted_outbound_outbox", mapOf("providerMmsId" to msgId, "subId" to subscriptionId))
        return outboxUri
    }

    suspend fun finalizeOutboundResult(
        outboxUri: Uri,
        outcome: MmsTransferOutcome,
        sendConfBytes: ByteArray?,
        parseContentDisposition: Boolean = true
    ): Uri {
        val msgId = ContentUris.parseId(outboxUri)
        if (outcome.isSuccess) {
            val sendConf = sendConfBytes
                ?.takeIf { it.isNotEmpty() }
                ?.let { PduParser(it, parseContentDisposition).parse() as? SendConf }

            // Check if MMSC accepted at protocol level when SendConf is supplied
            if (sendConf != null &&
                sendConf.responseStatus != 0 &&
                sendConf.responseStatus != PduHeaders.RESPONSE_STATUS_OK
            ) {
                markProviderBoxFailed(outboxUri, sendConf.responseStatus)
                metadataSyncRepository.updateTransferStatus(
                    providerMmsId = msgId,
                    newState = MmsTransferState.FAILED_PERMANENT,
                    failureReason = com.mysmsapp.privatesms.core.model.MmsFailureReason.HTTP_FAILURE,
                    rawErrorCode = sendConf.responseStatus,
                    updatedAtMillis = clock.nowMillis()
                )
                return outboxUri
            }

            val values = ContentValues().apply {
                put(Mms.RESPONSE_STATUS, PduHeaders.RESPONSE_STATUS_OK)
                put(Mms.DATE_SENT, clock.nowMillis() / 1000L)
                sendConf?.messageId?.let {
                    put(Mms.MESSAGE_ID, PduPersister.toIsoString(it))
                }
            }
            context.contentResolver.update(outboxUri, values, null, null)
            val sentUri = persister.move(outboxUri, Mms.Sent.CONTENT_URI)
            metadataSyncRepository.updateTransferStatus(
                providerMmsId = msgId,
                newState = MmsTransferState.SENT,
                failureReason = outcome.failureReason,
                rawErrorCode = 0,
                updatedAtMillis = clock.nowMillis()
            )
            logger.i(TAG, "moved_outbound_to_sent", mapOf("providerMmsId" to msgId))
            return sentUri
        } else {
            markProviderBoxFailed(outboxUri, outcome.resultCode)
            metadataSyncRepository.updateTransferStatus(
                providerMmsId = msgId,
                newState = outcome.transferState,
                failureReason = outcome.failureReason,
                rawErrorCode = outcome.resultCode,
                updatedAtMillis = clock.nowMillis()
            )
            logger.w(
                TAG,
                "marked_outbound_failed",
                mapOf("providerMmsId" to msgId, "resultCode" to outcome.resultCode)
            )
            return outboxUri
        }
    }

    suspend fun persistInboundNotification(
        notificationInd: NotificationInd,
        subscriptionId: Int
    ): Uri {
        val uri = persister.persist(
            notificationInd,
            Mms.Inbox.CONTENT_URI,
            subscriptionId,
            null,
            null
        )
        val msgId = ContentUris.parseId(uri)
        val threadId = queryThreadId(uri)
        metadataSyncRepository.syncMetadata(
            MmsMessageMetadata(
                providerMmsId = msgId,
                threadId = threadId,
                subscriptionId = subscriptionId,
                direction = MmsDirection.INBOUND,
                transferState = MmsTransferState.STAGED_IN_FLIGHT,
                messageSizeBytes = notificationInd.messageSize,
                partCount = 0,
                isGroupMms = false,
                transactionId = notificationInd.transactionId?.let { String(it, Charsets.ISO_8859_1) },
                timestampMillis = clock.nowMillis()
            )
        )
        logger.i(TAG, "persisted_notification_ind", mapOf("providerMmsId" to msgId, "subId" to subscriptionId))
        return uri
    }

    suspend fun finalizeInboundDownload(
        notificationUri: Uri?,
        outcome: MmsTransferOutcome,
        downloadedPduBytes: ByteArray?,
        subscriptionId: Int,
        parseContentDisposition: Boolean = true
    ): Uri? {
        if (!outcome.isSuccess || downloadedPduBytes == null || downloadedPduBytes.isEmpty()) {
            notificationUri?.let { uri ->
                val notifId = ContentUris.parseId(uri)
                val cv = ContentValues().apply {
                    put(Mms.STATUS, PduHeaders.STATUS_DEFERRED)
                }
                context.contentResolver.update(uri, cv, null, null)
                metadataSyncRepository.updateTransferStatus(
                    providerMmsId = notifId,
                    newState = outcome.transferState,
                    failureReason = outcome.failureReason,
                    rawErrorCode = outcome.resultCode,
                    updatedAtMillis = clock.nowMillis()
                )
            }
            return notificationUri
        }

        val parsed = PduParser(downloadedPduBytes, parseContentDisposition).parse() as? RetrieveConf
        if (parsed == null) {
            logger.w(TAG, "downloaded_pdu_not_retrieve_conf")
            notificationUri?.let { uri ->
                val notifId = ContentUris.parseId(uri)
                metadataSyncRepository.updateTransferStatus(
                    providerMmsId = notifId,
                    newState = MmsTransferState.FAILED_PERMANENT,
                    failureReason = com.mysmsapp.privatesms.core.model.MmsFailureReason.IO_ERROR,
                    rawErrorCode = MmsErrorMapper.MMS_ERROR_IO_ERROR,
                    updatedAtMillis = clock.nowMillis()
                )
            }
            return notificationUri
        }

        val inboxUri = persister.persist(
            parsed,
            Mms.Inbox.CONTENT_URI,
            subscriptionId,
            null,
            null
        )
        val cv = ContentValues().apply {
            put(Mms.READ, 0)
            put(Mms.SEEN, 0)
            put(Mms.MESSAGE_SIZE, downloadedPduBytes.size)
        }
        context.contentResolver.update(inboxUri, cv, null, null)

        // Delete superseded M-Notification.ind placeholder row
        notificationUri?.let { oldUri ->
            val oldId = ContentUris.parseId(oldUri)
            context.contentResolver.delete(oldUri, null, null)
            metadataSyncRepository.removeMetadata(oldId)
        }

        val msgId = ContentUris.parseId(inboxUri)
        val threadId = queryThreadId(inboxUri)
        val toCount = parsed.to?.size ?: 0
        val ccCount = parsed.cc?.size ?: 0
        val isGroup = (toCount + ccCount) > 1
        val attachments = extractAttachmentMetadata(parsed.body)

        metadataSyncRepository.syncMetadata(
            MmsMessageMetadata(
                providerMmsId = msgId,
                threadId = threadId,
                subscriptionId = subscriptionId,
                direction = MmsDirection.INBOUND,
                transferState = MmsTransferState.DOWNLOADED,
                messageSizeBytes = downloadedPduBytes.size.toLong(),
                partCount = parsed.body?.partsNum ?: 0,
                isGroupMms = isGroup,
                transactionId = parsed.transactionId?.let { String(it, Charsets.ISO_8859_1) },
                timestampMillis = clock.nowMillis(),
                attachments = attachments
            )
        )
        val partCount = parsed.body?.partsNum ?: 0
        logger.i(
            TAG,
            "persisted_retrieve_conf",
            mapOf(
                "providerMmsId" to msgId,
                "subId" to subscriptionId,
                "sizeBytes" to downloadedPduBytes.size,
                "partCount" to partCount
            )
        )
        return inboxUri
    }

    /**
     * Truthfully updates carrier delivery status ONLY when an explicit `M-Delivery.ind` arrives
     * with `STATUS_RETRIEVED` (Spec Section 4.1: "Never show Delivered unless the carrier delivery report confirms it").
     */
    suspend fun recordDeliveryIndication(deliveryInd: DeliveryInd) {
        val messageIdBytes = deliveryInd.messageId ?: return
        val messageId = PduPersister.toIsoString(messageIdBytes)
        val status = deliveryInd.status
        if (status != PduHeaders.STATUS_RETRIEVED) return

        val cursor = context.contentResolver.query(
            Mms.Sent.CONTENT_URI,
            arrayOf(Mms._ID),
            "${Mms.MESSAGE_ID} = ?",
            arrayOf(messageId),
            null
        )
        cursor?.use { c ->
            if (c.moveToFirst()) {
                val mmsId = c.getLong(0)
                val targetUri = ContentUris.withAppendedId(Mms.Sent.CONTENT_URI, mmsId)
                val cv = ContentValues().apply {
                    put(Mms.STATUS, status)
                    put(Mms.DELIVERY_TIME, clock.nowMillis() / 1000L)
                }
                context.contentResolver.update(targetUri, cv, null, null)
                metadataSyncRepository.updateTransferStatus(
                    providerMmsId = mmsId,
                    newState = MmsTransferState.DELIVERED,
                    updatedAtMillis = clock.nowMillis()
                )
                logger.i(TAG, "recorded_mms_delivered", mapOf("providerMmsId" to mmsId))
            }
        }
    }

    private fun markProviderBoxFailed(uri: Uri, errorCode: Int) {
        val values = ContentValues().apply {
            put(Mms.MESSAGE_BOX, Mms.MESSAGE_BOX_FAILED)
            put(Mms.RESPONSE_STATUS, errorCode)
        }
        context.contentResolver.update(uri, values, null, null)
    }

    private fun queryThreadId(mmsUri: Uri): Long {
        val cursor = context.contentResolver.query(
            mmsUri,
            arrayOf(Mms.THREAD_ID),
            null,
            null,
            null
        )
        return cursor?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }

    private fun extractAttachmentMetadata(body: com.android.messaging.mmslib.pdu.PduBody?): List<MmsAttachmentMetadata> {
        if (body == null) return emptyList()
        val list = mutableListOf<MmsAttachmentMetadata>()
        for (i in 0 until body.partsNum) {
            val part = body.getPart(i)
            val mime = part.contentType?.let { String(it, Charsets.ISO_8859_1) }.orEmpty()
            if (mime.isNotEmpty() && mime != ContentType.APP_SMIL) {
                val partId = part.dataUri?.let { runCatching { ContentUris.parseId(it) }.getOrDefault(i.toLong()) }
                    ?: i.toLong()
                val size = part.data?.size?.toLong() ?: 0L
                list += MmsAttachmentMetadata(
                    providerPartId = partId,
                    mimeType = mime,
                    sizeBytes = size
                )
            }
        }
        return list
    }

    companion object {
        private const val TAG = "MmsPersistenceCoord"
    }
}
