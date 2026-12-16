package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus

enum class MmsRecoveryAction {
    RETRY_TRANSFER,
    ENABLE_SIM_MOBILE_DATA,
    CHECK_APN_SETTINGS,
    SELECT_ACTIVE_SIM,
    REDUCE_ATTACHMENT_SIZE,
    REDUCE_RECIPIENT_COUNT,
    RESTORE_DEFAULT_SMS_ROLE,
    FALLBACK_TO_SMS_OR_SHARE,
    DISMISS_CORRUPT_PAYLOAD,
}

enum class MmsErrorCode {
    DEFAULT_SMS_ROLE_REQUIRED,
    PAYLOAD_TOO_LARGE,
    RECIPIENT_LIMIT_EXCEEDED,
    GROUP_MMS_UNSUPPORTED,
    NO_CELLULAR_DATA_ON_SIM,
    MOBILE_DATA_DISABLED,
    INVALID_OR_MISSING_APN,
    UNABLE_TO_CONNECT_MMSC,
    SIM_SUBSCRIPTION_INACTIVE,
    MMS_DISABLED_BY_CARRIER,
    MMSC_HTTP_ERROR,
    TRANSIENT_IO_OR_RETRY,
    CORRUPT_PDU_PAYLOAD,
    MESSAGE_EXPIRED_OR_NOT_FOUND,
    SERVICE_DENIED_BY_CARRIER,
    UNSPECIFIED_FAILURE,
}

/**
 * Actionable, PII-free UI error state surfaced when an MMS send, download, or decode fails.
 */
data class MmsUiErrorState(
    val code: MmsErrorCode,
    val title: String,
    val userMessage: String,
    val canRetry: Boolean,
    val recommendedAction: MmsRecoveryAction,
    val platformErrorCode: Int? = null,
    val httpStatusCode: Int? = null,
)

/**
 * Translates Android [SmsManager] `MMS_ERROR_*` codes, MMSC `WAP-209` status octets,
 * and pre-flight carrier cap failures into actionable [MmsUiErrorState] models.
 */
object MmsErrorMapper {
    // Platform SmsManager MMS_ERROR_* constants (API 26..35)
    const val MMS_ERROR_UNSPECIFIED: Int = SmsManager.MMS_ERROR_UNSPECIFIED // 1
    const val MMS_ERROR_INVALID_APN: Int = SmsManager.MMS_ERROR_INVALID_APN // 2
    const val MMS_ERROR_UNABLE_CONNECT_MMS: Int = SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS // 3
    const val MMS_ERROR_HTTP_FAILURE: Int = SmsManager.MMS_ERROR_HTTP_FAILURE // 4
    const val MMS_ERROR_IO_ERROR: Int = SmsManager.MMS_ERROR_IO_ERROR // 5
    const val MMS_ERROR_RETRY: Int = SmsManager.MMS_ERROR_RETRY // 6
    const val MMS_ERROR_CONFIGURATION_ERROR: Int = SmsManager.MMS_ERROR_CONFIGURATION_ERROR // 7
    const val MMS_ERROR_NO_DATA_NETWORK: Int = SmsManager.MMS_ERROR_NO_DATA_NETWORK // 8
    const val MMS_ERROR_INVALID_SUBSCRIPTION_ID: Int = 9 // SmsManager.MMS_ERROR_INVALID_SUBSCRIPTION_ID (API 29+)
    const val MMS_ERROR_INACTIVE_SUBSCRIPTION: Int = 10 // SmsManager.MMS_ERROR_INACTIVE_SUBSCRIPTION (API 29+)
    const val MMS_ERROR_DATA_DISABLED: Int = 11 // SmsManager.MMS_ERROR_DATA_DISABLED (API 33+)
    const val MMS_ERROR_MMS_DISABLED_BY_CARRIER: Int = 12 // SmsManager.MMS_ERROR_MMS_DISABLED_BY_CARRIER (API 33+)
    const val MMS_ERROR_TOO_LARGE_FOR_TRANSPORT: Int = 13 // SmsManager.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT (API 35+)

    fun mapSmsManagerError(
        resultCode: Int,
        httpStatusCode: Int = 0,
    ): MmsUiErrorState =
        when (resultCode) {
            MMS_ERROR_NO_DATA_NETWORK ->
                MmsUiErrorState(
                    code = MmsErrorCode.NO_CELLULAR_DATA_ON_SIM,
                    title = "Mobile data required on SIM",
                    userMessage =
                        "Turn on Mobile Data for the selected SIM slot " +
                            "(carrier MMS cannot route over Wi-Fi alone) and tap Retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.ENABLE_SIM_MOBILE_DATA,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_DATA_DISABLED ->
                MmsUiErrorState(
                    code = MmsErrorCode.MOBILE_DATA_DISABLED,
                    title = "Mobile data is turned off",
                    userMessage = "Enable Mobile Data on this SIM card to send or download multimedia messages, then tap Retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.ENABLE_SIM_MOBILE_DATA,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_INVALID_APN,
            MMS_ERROR_CONFIGURATION_ERROR,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.INVALID_OR_MISSING_APN,
                    title = "Carrier MMS APN not configured",
                    userMessage =
                        "Check your SIM Access Point Names (APN) settings to ensure an active MMSC URL " +
                            "is configured for your carrier (common on BSNL and swapped SIMs).",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.CHECK_APN_SETTINGS,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_UNABLE_CONNECT_MMS ->
                MmsUiErrorState(
                    code = MmsErrorCode.UNABLE_TO_CONNECT_MMSC,
                    title = "Cannot reach carrier MMS gateway",
                    userMessage = "Verify cellular signal, active SIM Mobile Data, and carrier MMSC APN settings, then tap Retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.ENABLE_SIM_MOBILE_DATA,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_INVALID_SUBSCRIPTION_ID,
            MMS_ERROR_INACTIVE_SUBSCRIPTION,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE,
                    title = "Selected SIM is unavailable",
                    userMessage = "The selected SIM card is inactive or was removed. Switch to an active SIM slot and retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.SELECT_ACTIVE_SIM,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_MMS_DISABLED_BY_CARRIER ->
                MmsUiErrorState(
                    code = MmsErrorCode.MMS_DISABLED_BY_CARRIER,
                    title = "MMS not supported by carrier plan",
                    userMessage =
                        "Your telecom operator or circle has disabled MMS on this plan. " +
                            "Send a plain SMS or share the file directly instead.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.FALLBACK_TO_SMS_OR_SHARE,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_TOO_LARGE_FOR_TRANSPORT ->
                MmsUiErrorState(
                    code = MmsErrorCode.PAYLOAD_TOO_LARGE,
                    title = "Attachment exceeds carrier MMS limit",
                    userMessage =
                        "This multimedia message is larger than your carrier's MMSC size limit. " +
                            "Choose a smaller attachment and retry.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.REDUCE_ATTACHMENT_SIZE,
                    platformErrorCode = resultCode,
                )
            MMS_ERROR_HTTP_FAILURE -> mapHttpGatewayError(resultCode, httpStatusCode)
            MMS_ERROR_IO_ERROR,
            MMS_ERROR_RETRY,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.TRANSIENT_IO_OR_RETRY,
                    title = "Temporary network interruption",
                    userMessage = "The carrier MMS transfer was interrupted. Check signal and Mobile Data, then tap Retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
                    platformErrorCode = resultCode,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.UNSPECIFIED_FAILURE,
                    title = "MMS transfer failed",
                    userMessage = "Could not complete the MMS transfer with your carrier. Ensure SIM Mobile Data is active and tap Retry.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
                    platformErrorCode = resultCode,
                    httpStatusCode = httpStatusCode.takeIf { it > 0 },
                )
        }

    private fun mapHttpGatewayError(
        resultCode: Int,
        httpStatusCode: Int,
    ): MmsUiErrorState =
        when (httpStatusCode) {
            413 ->
                MmsUiErrorState(
                    code = MmsErrorCode.PAYLOAD_TOO_LARGE,
                    title = "Rejected by carrier size limit (HTTP 413)",
                    userMessage = "The carrier MMSC gateway rejected this MMS as too large. Remove or shrink attachments and try again.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.REDUCE_ATTACHMENT_SIZE,
                    platformErrorCode = resultCode,
                    httpStatusCode = httpStatusCode,
                )
            404, 410 ->
                MmsUiErrorState(
                    code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                    title = "MMS no longer available on carrier",
                    userMessage = "This multimedia message expired or was removed by the carrier MMSC before download completed.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.DISMISS_CORRUPT_PAYLOAD,
                    platformErrorCode = resultCode,
                    httpStatusCode = httpStatusCode,
                )
            401, 403 ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "Carrier gateway denied MMS access",
                    userMessage = "Your carrier MMSC rejected access. Check SIM APN settings or plan MMS eligibility.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.CHECK_APN_SETTINGS,
                    platformErrorCode = resultCode,
                    httpStatusCode = httpStatusCode,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.MMSC_HTTP_ERROR,
                    title = "Carrier MMSC gateway error",
                    userMessage =
                        "The carrier MMS server returned an error" +
                            "${if (httpStatusCode > 0) " (HTTP $httpStatusCode)" else ""}. " +
                            "Tap Retry when Mobile Data is stable.",
                    canRetry = true,
                    recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
                    platformErrorCode = resultCode,
                    httpStatusCode = httpStatusCode.takeIf { it > 0 },
                )
        }

    fun mapSendConfFailure(status: MmsResponseStatus): MmsUiErrorState =
        when (status) {
            MmsResponseStatus.ERR_CONTENT_NOT_ACCEPTED,
            MmsResponseStatus.ERR_PERMANENT_CONTENT_NOT_ACCEPTED,
            MmsResponseStatus.ERR_UNSUPPORTED_MESSAGE,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.PAYLOAD_TOO_LARGE,
                    title = "Attachment rejected by carrier",
                    userMessage = "Your carrier MMSC did not accept the attachment format or size. Try a smaller JPEG image or plain SMS.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.REDUCE_ATTACHMENT_SIZE,
                )
            MmsResponseStatus.ERR_SERVICE_DENIED,
            MmsResponseStatus.ERR_PERMANENT_SERVICE_DENIED,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "MMS denied by carrier",
                    userMessage = "Your carrier rejected MMS sending on this plan or circle.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.FALLBACK_TO_SMS_OR_SHARE,
                )
            else ->
                MmsUiErrorState(
                    code =
                        if (status.isTransientFailure) {
                            MmsErrorCode.TRANSIENT_IO_OR_RETRY
                        } else {
                            MmsErrorCode.UNSPECIFIED_FAILURE
                        },
                    title = "Carrier could not send MMS",
                    userMessage =
                        if (status.isTransientFailure) {
                            "Temporary carrier MMSC issue while sending. Tap Retry."
                        } else {
                            "Carrier MMSC rejected the outbound MMS. Check recipient number and SIM APN settings."
                        },
                    canRetry = status.isTransientFailure,
                    recommendedAction =
                        if (status.isTransientFailure) {
                            MmsRecoveryAction.RETRY_TRANSFER
                        } else {
                            MmsRecoveryAction.CHECK_APN_SETTINGS
                        },
                )
        }

    fun mapRetrieveConfFailure(status: MmsRetrieveStatus): MmsUiErrorState =
        when (status) {
            MmsRetrieveStatus.ERR_PERMANENT_MESSAGE_NOT_FOUND ->
                MmsUiErrorState(
                    code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                    title = "MMS expired on carrier server",
                    userMessage = "The carrier MMSC no longer holds this multimedia message.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.DISMISS_CORRUPT_PAYLOAD,
                )
            MmsRetrieveStatus.ERR_PERMANENT_SERVICE_DENIED ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "MMS download denied by carrier",
                    userMessage = "Your carrier MMSC denied retrieval. Verify SIM Mobile Data and APN settings.",
                    canRetry = false,
                    recommendedAction = MmsRecoveryAction.CHECK_APN_SETTINGS,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.TRANSIENT_IO_OR_RETRY,
                    title = "MMS download incomplete",
                    userMessage =
                        "Could not retrieve the MMS payload from the carrier gateway. " +
                            "Ensure SIM Mobile Data is enabled and tap Retry.",
                    canRetry = status.isTransientFailure,
                    recommendedAction = MmsRecoveryAction.RETRY_TRANSFER,
                )
        }

    fun payloadTooLarge(
        actualBytes: Int,
        maxCarrierBytes: Int,
    ): MmsUiErrorState {
        val actualKiB = (actualBytes + 1023) / 1024
        val capKiB = maxCarrierBytes / 1024
        return MmsUiErrorState(
            code = MmsErrorCode.PAYLOAD_TOO_LARGE,
            title = "MMS exceeds carrier size limit",
            userMessage =
                "Encoded MMS is $actualKiB KB, exceeding your SIM carrier limit of $capKiB KB. " +
                    "Remove or shrink an attachment and retry.",
            canRetry = false,
            recommendedAction = MmsRecoveryAction.REDUCE_ATTACHMENT_SIZE,
        )
    }

    fun recipientLimitExceeded(
        recipientCount: Int,
        maxRecipients: Int,
    ): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED,
            title = "Too many MMS recipients",
            userMessage = "This MMS has $recipientCount recipients, exceeding your carrier limit of $maxRecipients.",
            canRetry = false,
            recommendedAction = MmsRecoveryAction.REDUCE_RECIPIENT_COUNT,
        )

    fun groupMmsUnsupported(): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.GROUP_MMS_UNSUPPORTED,
            title = "Group MMS unsupported by carrier",
            userMessage = "Your SIM carrier does not support group MMS threads. Send individual messages instead.",
            canRetry = false,
            recommendedAction = MmsRecoveryAction.FALLBACK_TO_SMS_OR_SHARE,
        )

    fun defaultSmsRoleRequired(): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED,
            title = "Default SMS role required",
            userMessage = "Set this app as your Default SMS app to send, receive, or persist MMS messages.",
            canRetry = true,
            recommendedAction = MmsRecoveryAction.RESTORE_DEFAULT_SMS_ROLE,
        )

    fun retrySourceUnavailable(userMessage: String): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
            title = "Unable to retry MMS",
            userMessage = userMessage,
            canRetry = false,
            recommendedAction = MmsRecoveryAction.DISMISS_CORRUPT_PAYLOAD,
        )

    fun corruptPayload(
        reason: MmsDecodeFailureReason,
        canRetryDownload: Boolean,
    ): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.CORRUPT_PDU_PAYLOAD,
            title = "Unreadable carrier MMS payload",
            userMessage =
                if (canRetryDownload) {
                    "The downloaded MMS data was incomplete or malformed (${reason.name}). Tap Retry to download again."
                } else {
                    "Received a malformed MMS push payload (${reason.name}) that was safely rejected."
                },
            canRetry = canRetryDownload,
            recommendedAction =
                if (canRetryDownload) {
                    MmsRecoveryAction.RETRY_TRANSFER
                } else {
                    MmsRecoveryAction.DISMISS_CORRUPT_PAYLOAD
                },
        )
}
