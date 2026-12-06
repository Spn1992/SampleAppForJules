package com.mysmsapp.privatesms.core.telephony

import android.content.Intent
import android.provider.Telephony
import com.android.messaging.mmslib.ContentType
import com.android.messaging.mmslib.pdu.DeliveryInd
import com.android.messaging.mmslib.pdu.NotificationInd
import com.android.messaging.mmslib.pdu.PduHeaders
import com.android.messaging.mmslib.pdu.PduParser
import com.android.messaging.mmslib.pdu.ReadOrigInd
import com.mysmsapp.privatesms.core.common.IdGenerator
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.MmsPushNotification

sealed interface WapPushResult {
    data class NotificationHandled(
        val notification: MmsPushNotification,
        val downloadInitiated: Boolean
    ) : WapPushResult

    data object DeliveryReportHandled : WapPushResult
    data object ReadReportHandled : WapPushResult
    data class RejectedInvalidPush(val reasonCode: String) : WapPushResult
}

/**
 * Validates and processes incoming `WAP_PUSH_DELIVER` intents (`application/vnd.wap.mms-message`).
 * Enforces Guardrail 4:
 * - Never crashes on null, missing, oversized, truncated, or hostile extras.
 * - Never logs phone numbers, attachment names, content-location URLs, or message content.
 * - Routes auto-download to the exact receiving SIM (`subId`) on dual-SIM devices (e.g., Jio/Airtel).
 */
class WapPushProcessor(
    private val smsManagerProvider: SubscriptionSmsManagerProvider,
    private val carrierConfigReader: MmsCarrierConfigReader,
    private val persistenceCoordinator: MmsPersistenceCoordinator,
    private val mmsClient: PlatformMmsClient,
    private val idGenerator: IdGenerator = IdGenerator.RANDOM_UUID,
    private val logger: PrivacySafeLogger = PrivacySafeLogger(),
    private val autoDownloadEnabledProvider: () -> Boolean = { true }
) {
    suspend fun processWapPushIntent(intent: Intent?): WapPushResult {
        if (intent == null) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "null_intent"))
            return WapPushResult.RejectedInvalidPush("null_intent")
        }

        val action = intent.action
        if (action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION &&
            action != Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION
        ) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "unexpected_action"))
            return WapPushResult.RejectedInvalidPush("unexpected_action")
        }

        val mimeType = intent.type
        if (!ContentType.MMS_MESSAGE.equals(mimeType, ignoreCase = true)) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "unsupported_mime"))
            return WapPushResult.RejectedInvalidPush("unsupported_mime")
        }

        val pduBytes = runCatching { intent.getByteArrayExtra("data") }.getOrNull()
        if (pduBytes == null || pduBytes.isEmpty() || pduBytes.size > MAX_WAP_PUSH_BYTES) {
            logger.w(
                TAG,
                "wap_push_rejected",
                mapOf("reason" to "invalid_data_extra", "sizeBytes" to (pduBytes?.size ?: -1))
            )
            return WapPushResult.RejectedInvalidPush("invalid_data_extra")
        }

        val receivingSubId = smsManagerProvider.extractSubscriptionIdFromIntent(intent)
        val carrierLimits = carrierConfigReader.getLimitsForSubscription(receivingSubId)

        val genericPdu = try {
            PduParser(pduBytes, carrierLimits.supportMmsContentDisposition).parse()
        } catch (t: Throwable) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "parser_exception"), t)
            return WapPushResult.RejectedInvalidPush("parser_exception")
        }

        if (genericPdu == null) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "malformed_pdu"))
            return WapPushResult.RejectedInvalidPush("malformed_pdu")
        }

        return when (genericPdu) {
            is NotificationInd -> handleNotificationInd(genericPdu, receivingSubId)
            is DeliveryInd -> {
                persistenceCoordinator.recordDeliveryIndication(genericPdu)
                logger.i(TAG, "wap_push_delivery_ind", mapOf("pduType" to PduHeaders.MESSAGE_TYPE_DELIVERY_IND))
                WapPushResult.DeliveryReportHandled
            }
            is ReadOrigInd -> {
                logger.i(TAG, "wap_push_read_orig_ind", mapOf("pduType" to PduHeaders.MESSAGE_TYPE_READ_ORIG_IND))
                WapPushResult.ReadReportHandled
            }
            else -> {
                logger.w(
                    TAG,
                    "wap_push_rejected",
                    mapOf("reason" to "unsupported_pdu_type", "pduType" to genericPdu.messageType)
                )
                WapPushResult.RejectedInvalidPush("unsupported_pdu_type")
            }
        }
    }

    private suspend fun handleNotificationInd(
        notificationInd: NotificationInd,
        receivingSubId: Int
    ): WapPushResult {
        val rawLocation = notificationInd.contentLocation
            ?.let { String(it, Charsets.ISO_8859_1).trim() }
        if (!PlatformMmsClient.isValidMmscContentLocation(rawLocation)) {
            logger.w(TAG, "wap_push_rejected", mapOf("reason" to "invalid_content_location"))
            return WapPushResult.RejectedInvalidPush("invalid_content_location")
        }

        val transactionId = notificationInd.transactionId
            ?.let { String(it, Charsets.ISO_8859_1).trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: idGenerator.nextId()

        val persistedUri = persistenceCoordinator.persistInboundNotification(
            notificationInd = notificationInd,
            subscriptionId = receivingSubId
        )

        val model = MmsPushNotification(
            transactionId = transactionId,
            contentLocationUrl = rawLocation!!,
            subscriptionId = receivingSubId,
            messageSizeBytes = notificationInd.messageSize,
            expiryEpochSeconds = notificationInd.expiry,
            senderAddress = notificationInd.from?.string,
            subject = notificationInd.subject?.string,
            notificationProviderUri = persistedUri.toString()
        )

        var downloadStarted = false
        if (autoDownloadEnabledProvider()) {
            val transferId = idGenerator.nextId()
            runCatching {
                mmsClient.downloadMultimediaMessage(
                    transferId = transferId,
                    notification = model
                )
                downloadStarted = true
            }.onFailure { t ->
                logger.e(
                    TAG,
                    "auto_download_dispatch_failed",
                    mapOf("subId" to receivingSubId),
                    t
                )
            }
        }

        logger.i(
            TAG,
            "wap_push_notification_processed",
            mapOf(
                "subId" to receivingSubId,
                "messageSizeBytes" to notificationInd.messageSize,
                "downloadStarted" to downloadStarted
            )
        )
        return WapPushResult.NotificationHandled(
            notification = model,
            downloadInitiated = downloadStarted
        )
    }

    companion object {
        private const val TAG = "WapPushProcessor"
        private const val MAX_WAP_PUSH_BYTES = 64 * 1024 // 64 KiB guard against memory exhaustion
    }
}
