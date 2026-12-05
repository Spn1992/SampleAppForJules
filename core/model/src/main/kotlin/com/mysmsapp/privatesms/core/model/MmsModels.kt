package com.mysmsapp.privatesms.core.model

/**
 * Carrier MMS limits resolved via `SmsManager.getCarrierConfigValues()` for a specific SIM
 * subscription, with conservative 3GPP/OMA defaults when carrier values are absent.
 */
data class MmsCarrierLimits(
    val subscriptionId: Int,
    val isMmsEnabled: Boolean = true,
    val isGroupMmsEnabled: Boolean = true,
    val maxMessageSizeBytes: Int = DEFAULT_MAX_MESSAGE_SIZE_BYTES,
    val maxImageWidthPx: Int = DEFAULT_MAX_IMAGE_WIDTH_PX,
    val maxImageHeightPx: Int = DEFAULT_MAX_IMAGE_HEIGHT_PX,
    val recipientLimit: Int = DEFAULT_RECIPIENT_LIMIT,
    val maxSubjectLength: Int = DEFAULT_MAX_SUBJECT_LENGTH,
    val supportMmsContentDisposition: Boolean = true,
    val supportHttpCharsetHeader: Boolean = false
) {
    /**
     * Usable byte budget for media/text parts after reserving space for binary MMS headers and SMIL.
     */
    val attachmentBudgetBytes: Int
        get() = (maxMessageSizeBytes - HEADER_AND_SMIL_RESERVE_BYTES).coerceAtLeast(MIN_PART_BUDGET_BYTES)

    companion object {
        const val DEFAULT_MAX_MESSAGE_SIZE_BYTES: Int = 307_200 // 300 KiB conservative carrier baseline
        const val DEFAULT_MAX_IMAGE_WIDTH_PX: Int = 640
        const val DEFAULT_MAX_IMAGE_HEIGHT_PX: Int = 480
        const val DEFAULT_RECIPIENT_LIMIT: Int = 20
        const val DEFAULT_MAX_SUBJECT_LENGTH: Int = 40
        const val HEADER_AND_SMIL_RESERVE_BYTES: Int = 6_144
        const val MIN_PART_BUDGET_BYTES: Int = 16_384
    }
}

/**
 * Outbound attachment supplied by the compose flow prior to carrier-limit compression.
 */
data class MmsAttachmentDraft(
    val contentUriString: String? = null,
    val rawBytes: ByteArray? = null,
    val mimeType: String,
    val displayName: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MmsAttachmentDraft) return false
        return contentUriString == other.contentUriString &&
            (rawBytes?.contentEquals(other.rawBytes) ?: (other.rawBytes == null)) &&
            mimeType == other.mimeType &&
            displayName == other.displayName
    }

    override fun hashCode(): Int {
        var result = contentUriString?.hashCode() ?: 0
        result = 31 * result + (rawBytes?.contentHashCode() ?: 0)
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + (displayName?.hashCode() ?: 0)
        return result
    }
}

/**
 * Outbound MMS request supporting single-recipient and group MMS across chosen SIMs.
 */
data class MmsSendRequest(
    val transferId: String,
    val subscriptionId: Int,
    val recipients: List<String>,
    val subject: String? = null,
    val bodyText: String? = null,
    val attachments: List<MmsAttachmentDraft> = emptyList(),
    val requestDeliveryReport: Boolean = true,
    val requestReadReport: Boolean = false
)

/**
 * Parsed inbound MMS WAP Push (`M-Notification.ind`) metadata ready for SIM-bound download.
 */
data class MmsPushNotification(
    val transactionId: String,
    val contentLocationUrl: String,
    val subscriptionId: Int,
    val messageSizeBytes: Long,
    val expiryEpochSeconds: Long,
    val senderAddress: String?,
    val subject: String?,
    val notificationProviderUri: String? = null
)

/**
 * Active SIM subscription summary for dual-SIM selection and incoming push routing.
 */
data class SimSubscriptionInfo(
    val subscriptionId: Int,
    val simSlotIndex: Int,
    val carrierName: String,
    val displayName: String,
    val mcc: Int = 0,
    val mnc: Int = 0
)

enum class MmsDirection {
    INBOUND,
    OUTBOUND
}

enum class MmsTransferState {
    QUEUED,
    STAGED_IN_FLIGHT,
    SENT,
    DELIVERED,
    DOWNLOADED,
    FAILED_RETRYABLE,
    FAILED_PERMANENT
}

/**
 * Normalized failure categories mapped from `android.telephony.SmsManager.MMS_ERROR_*`.
 */
enum class MmsFailureReason {
    NONE,
    NO_DATA_NETWORK,
    INVALID_APN,
    UNABLE_TO_CONNECT_MMSC,
    HTTP_FAILURE,
    IO_ERROR,
    TRANSIENT_RETRY,
    CONFIGURATION_ERROR,
    INVALID_SUBSCRIPTION,
    INACTIVE_SUBSCRIPTION,
    DISABLED_BY_CARRIER,
    TOO_LARGE_FOR_TRANSPORT,
    UNSPECIFIED
}

/**
 * User-actionable transfer result produced by `MmsErrorMapper`.
 */
data class MmsTransferOutcome(
    val isSuccess: Boolean,
    val resultCode: Int,
    val httpStatusCode: Int? = null,
    val failureReason: MmsFailureReason = MmsFailureReason.NONE,
    val transferState: MmsTransferState,
    val isRetryable: Boolean,
    val userActionMessage: String
)

/**
 * Derived MMS record stored in the encrypted Room+SQLCipher database (`:core:database`)
 * while `Telephony.Mms` remains the message source of truth.
 */
data class MmsMessageMetadata(
    val providerMmsId: Long,
    val threadId: Long,
    val subscriptionId: Int,
    val direction: MmsDirection,
    val transferState: MmsTransferState,
    val failureReason: MmsFailureReason = MmsFailureReason.NONE,
    val rawErrorCode: Int = 0,
    val messageSizeBytes: Long = 0L,
    val partCount: Int = 0,
    val isGroupMms: Boolean = false,
    val transactionId: String? = null,
    val timestampMillis: Long,
    val attachments: List<MmsAttachmentMetadata> = emptyList()
)

data class MmsAttachmentMetadata(
    val providerPartId: Long,
    val mimeType: String,
    val sizeBytes: Long
)
