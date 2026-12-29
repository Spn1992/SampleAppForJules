package com.mysmsapp.privatesms.core.telephony.mms.carrier

import android.content.Context
import android.telephony.SmsManager
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.telephony.R
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsDecodeFailureReason
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsResponseStatus
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsRetrieveStatus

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
 *
 * Exposes `@StringRes` IDs ([titleResId], [messageResId]) and [messageFormatArgs] for localized
 * UI rendering alongside backward-compatible [title] and [userMessage] fallbacks.
 */
data class MmsUiErrorState(
    val code: MmsErrorCode,
    val title: String,
    val userMessage: String,
    val canRetry: Boolean,
    val httpStatusCode: Int? = null,
    @StringRes val titleResId: Int = 0,
    @StringRes val messageResId: Int = 0,
    val messageFormatArgs: List<Any> = emptyList(),
) {
    fun resolveTitle(context: Context): String =
        if (titleResId != 0) {
            context.getString(titleResId)
        } else {
            title
        }

    fun resolveMessage(context: Context): String =
        if (messageResId != 0) {
            if (messageFormatArgs.isEmpty()) {
                context.getString(messageResId)
            } else {
                context.getString(messageResId, *messageFormatArgs.toTypedArray())
            }
        } else {
            userMessage
        }
}

/**
 * Translates Android [SmsManager] `MMS_ERROR_*` codes, MMSC `WAP-209` status octets,
 * and pre-flight carrier cap failures into actionable [MmsUiErrorState] models.
 */
@Suppress("TooManyFunctions")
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
                    titleResId = R.string.mms_error_no_cellular_data_title,
                    messageResId = R.string.mms_error_no_cellular_data_message,
                )
            MMS_ERROR_DATA_DISABLED ->
                MmsUiErrorState(
                    code = MmsErrorCode.MOBILE_DATA_DISABLED,
                    title = "Mobile data is turned off",
                    userMessage = "Enable Mobile Data on this SIM card to send or download multimedia messages, then tap Retry.",
                    canRetry = true,
                    titleResId = R.string.mms_error_mobile_data_disabled_title,
                    messageResId = R.string.mms_error_mobile_data_disabled_message,
                )
            MMS_ERROR_INVALID_APN,
            MMS_ERROR_CONFIGURATION_ERROR,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.INVALID_OR_MISSING_APN,
                    title = "Mobile network settings need attention",
                    userMessage =
                        "Check your SIM mobile network settings so multimedia messaging " +
                            "is configured for your carrier.",
                    canRetry = true,
                    titleResId = R.string.mms_error_invalid_apn_title,
                    messageResId = R.string.mms_error_invalid_apn_message,
                )
            MMS_ERROR_UNABLE_CONNECT_MMS ->
                MmsUiErrorState(
                    code = MmsErrorCode.UNABLE_TO_CONNECT_MMSC,
                    title = "Could not reach your carrier",
                    userMessage = "Check your signal, mobile data, and SIM network settings, then tap Retry.",
                    canRetry = true,
                    titleResId = R.string.mms_error_unable_to_connect_title,
                    messageResId = R.string.mms_error_unable_to_connect_message,
                )
            MMS_ERROR_INVALID_SUBSCRIPTION_ID,
            MMS_ERROR_INACTIVE_SUBSCRIPTION,
            -> simSubscriptionInactive()
            MMS_ERROR_MMS_DISABLED_BY_CARRIER ->
                MmsUiErrorState(
                    code = MmsErrorCode.MMS_DISABLED_BY_CARRIER,
                    title = "MMS is not available on this plan",
                    userMessage =
                        "Your mobile carrier has disabled multimedia messaging on this plan. " +
                            "Send a regular text or share the file directly instead.",
                    canRetry = false,
                    titleResId = R.string.mms_error_disabled_by_carrier_title,
                    messageResId = R.string.mms_error_disabled_by_carrier_message,
                )
            MMS_ERROR_TOO_LARGE_FOR_TRANSPORT ->
                MmsUiErrorState(
                    code = MmsErrorCode.PAYLOAD_TOO_LARGE,
                    title = "Attachment is too large",
                    userMessage =
                        "This attachment is larger than your carrier allows. " +
                            "Choose a smaller file and try again.",
                    canRetry = false,
                    titleResId = R.string.mms_error_payload_too_large_title,
                    messageResId = R.string.mms_error_payload_too_large_message,
                )
            MMS_ERROR_HTTP_FAILURE -> mapHttpGatewayError(httpStatusCode)
            MMS_ERROR_IO_ERROR,
            MMS_ERROR_RETRY,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.TRANSIENT_IO_OR_RETRY,
                    title = "Temporary connection issue",
                    userMessage = "The transfer was interrupted. Check your signal and mobile data, then tap Retry.",
                    canRetry = true,
                    titleResId = R.string.mms_error_transient_retry_title,
                    messageResId = R.string.mms_error_transient_retry_message,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.UNSPECIFIED_FAILURE,
                    title = "Could not complete multimedia message",
                    userMessage =
                        "Could not finish sending or downloading this multimedia message. " +
                            "Make sure mobile data is on and tap Retry.",
                    canRetry = true,
                    httpStatusCode = httpStatusCode.takeIf { it > 0 },
                    titleResId = R.string.mms_error_unspecified_title,
                    messageResId = R.string.mms_error_unspecified_message,
                )
        }

    private fun mapHttpGatewayError(httpStatusCode: Int): MmsUiErrorState =
        when (httpStatusCode) {
            413 ->
                MmsUiErrorState(
                    code = MmsErrorCode.PAYLOAD_TOO_LARGE,
                    title = "Attachment is too large",
                    userMessage =
                        "Your carrier rejected this multimedia message because it is too large. " +
                            "Remove or shrink attachments and try again.",
                    canRetry = false,
                    httpStatusCode = httpStatusCode,
                    titleResId = R.string.mms_error_payload_too_large_title,
                    messageResId = R.string.mms_error_payload_too_large_http_message,
                )
            404, 410 ->
                MmsUiErrorState(
                    code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                    title = "Message is no longer available",
                    userMessage = "This multimedia message expired or was removed by your carrier before it finished downloading.",
                    canRetry = false,
                    httpStatusCode = httpStatusCode,
                    titleResId = R.string.mms_error_message_expired_title,
                    messageResId = R.string.mms_error_message_expired_message,
                )
            401, 403 ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "Carrier blocked this multimedia message",
                    userMessage = "Your carrier did not allow this multimedia message. Check your SIM settings or plan support.",
                    canRetry = false,
                    httpStatusCode = httpStatusCode,
                    titleResId = R.string.mms_error_service_denied_title,
                    messageResId = R.string.mms_error_service_denied_message,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.MMSC_HTTP_ERROR,
                    title = "Carrier messaging service unavailable",
                    userMessage =
                        "Your carrier messaging service returned an error" +
                            "${if (httpStatusCode > 0) " (code $httpStatusCode)" else ""}. " +
                            "Tap Retry when your mobile data connection is stable.",
                    canRetry = true,
                    httpStatusCode = httpStatusCode.takeIf { it > 0 },
                    titleResId = R.string.mms_error_http_gateway_title,
                    messageResId =
                        if (httpStatusCode > 0) R.string.mms_error_http_gateway_code_message else R.string.mms_error_http_gateway_message,
                    messageFormatArgs = if (httpStatusCode > 0) listOf(httpStatusCode) else emptyList(),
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
                    userMessage = "Your carrier did not accept the attachment format or size. Try a smaller image or regular text.",
                    canRetry = false,
                    titleResId = R.string.mms_error_send_rejected_title,
                    messageResId = R.string.mms_error_send_rejected_message,
                )
            MmsResponseStatus.ERR_SERVICE_DENIED,
            MmsResponseStatus.ERR_PERMANENT_SERVICE_DENIED,
            ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "Carrier blocked this multimedia message",
                    userMessage = "Your carrier did not allow multimedia messaging on this plan.",
                    canRetry = false,
                    titleResId = R.string.mms_error_service_denied_title,
                    messageResId = R.string.mms_error_send_denied_message,
                )
            else ->
                MmsUiErrorState(
                    code =
                        if (status.isTransientFailure) {
                            MmsErrorCode.TRANSIENT_IO_OR_RETRY
                        } else {
                            MmsErrorCode.UNSPECIFIED_FAILURE
                        },
                    title = "Could not send multimedia message",
                    userMessage =
                        if (status.isTransientFailure) {
                            "Temporary carrier issue while sending. Tap Retry."
                        } else {
                            "Your carrier could not send this multimedia message. Check the recipient number and SIM settings."
                        },
                    canRetry = status.isTransientFailure,
                    titleResId = R.string.mms_error_send_failed_title,
                    messageResId =
                        if (status.isTransientFailure) {
                            R.string.mms_error_send_transient_message
                        } else {
                            R.string.mms_error_send_permanent_message
                        },
                )
        }

    fun mapRetrieveConfFailure(status: MmsRetrieveStatus): MmsUiErrorState =
        when (status) {
            MmsRetrieveStatus.ERR_PERMANENT_MESSAGE_NOT_FOUND ->
                MmsUiErrorState(
                    code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                    title = "Message is no longer available",
                    userMessage = "Your carrier no longer holds this multimedia message.",
                    canRetry = false,
                    titleResId = R.string.mms_error_message_expired_title,
                    messageResId = R.string.mms_error_retrieve_not_found_message,
                )
            MmsRetrieveStatus.ERR_PERMANENT_SERVICE_DENIED ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "Carrier blocked this multimedia message",
                    userMessage = "Your carrier denied downloading this message. Check mobile data and SIM settings.",
                    canRetry = false,
                    titleResId = R.string.mms_error_service_denied_title,
                    messageResId = R.string.mms_error_retrieve_denied_message,
                )
            else ->
                MmsUiErrorState(
                    code = MmsErrorCode.TRANSIENT_IO_OR_RETRY,
                    title = "Could not download multimedia message",
                    userMessage =
                        "Could not download this multimedia message from your carrier. " +
                            "Make sure mobile data is on and tap Retry.",
                    canRetry = status.isTransientFailure,
                    titleResId = R.string.mms_error_retrieve_failed_title,
                    messageResId = R.string.mms_error_retrieve_failed_message,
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
            title = "Attachment is too large",
            userMessage =
                "This message is $actualKiB KB, which exceeds your carrier limit of $capKiB KB. " +
                    "Remove or shrink an attachment and try again.",
            canRetry = false,
            titleResId = R.string.mms_error_payload_too_large_title,
            messageResId = R.string.mms_error_payload_too_large_sized_message,
            messageFormatArgs = listOf(actualKiB, capKiB),
        )
    }

    fun recipientLimitExceeded(
        recipientCount: Int,
        maxRecipients: Int,
    ): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED,
            title = "Too many recipients",
            userMessage = "This message has $recipientCount recipients, exceeding your carrier limit of $maxRecipients.",
            canRetry = false,
            titleResId = R.string.mms_error_recipient_limit_title,
            messageResId = R.string.mms_error_recipient_limit_message,
            messageFormatArgs = listOf(recipientCount, maxRecipients),
        )

    fun groupMmsUnsupported(): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.GROUP_MMS_UNSUPPORTED,
            title = "Group multimedia messages not supported",
            userMessage = "Your carrier does not support group multimedia threads. Send individual messages instead.",
            canRetry = false,
            titleResId = R.string.mms_error_group_unsupported_title,
            messageResId = R.string.mms_error_group_unsupported_message,
        )

    fun defaultSmsRoleRequired(): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED,
            title = "Default messaging app required",
            userMessage = "Set this app as your default SMS app to send, receive, and save multimedia messages.",
            canRetry = true,
            titleResId = R.string.mms_error_default_sms_role_title,
            messageResId = R.string.mms_error_default_sms_role_message,
        )

    fun retrySourceUnavailable(userMessage: String): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
            title = "Unable to retry message",
            userMessage = userMessage,
            canRetry = false,
            titleResId = R.string.mms_error_retry_unavailable_title,
        )

    fun corruptPayload(
        @Suppress("UNUSED_PARAMETER") reason: MmsDecodeFailureReason,
        canRetryDownload: Boolean,
    ): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.CORRUPT_PDU_PAYLOAD,
            title = "Could not read multimedia message",
            userMessage =
                if (canRetryDownload) {
                    "The downloaded multimedia message was incomplete or damaged. Tap Retry to download it again."
                } else {
                    "This multimedia message could not be opened because the data from the carrier was damaged."
                },
            canRetry = canRetryDownload,
            titleResId = R.string.mms_error_corrupt_payload_title,
            messageResId =
                if (canRetryDownload) {
                    R.string.mms_error_corrupt_payload_retryable_message
                } else {
                    R.string.mms_error_corrupt_payload_permanent_message
                },
        )

    @Suppress("CyclomaticComplexMethod")
    fun localize(
        context: Context,
        error: MmsUiErrorState,
    ): MmsUiErrorState {
        if (error.titleResId != 0 || error.messageResId != 0) {
            return error.copy(
                title = error.resolveTitle(context),
                userMessage = error.resolveMessage(context),
            )
        }
        val (titleRes, message) =
            when (error.code) {
                MmsErrorCode.NO_CELLULAR_DATA_ON_SIM ->
                    R.string.mms_error_no_cellular_data_title to context.getString(R.string.mms_error_no_cellular_data_message)
                MmsErrorCode.MOBILE_DATA_DISABLED ->
                    R.string.mms_error_mobile_data_disabled_title to context.getString(R.string.mms_error_mobile_data_disabled_message)
                MmsErrorCode.INVALID_OR_MISSING_APN ->
                    R.string.mms_error_invalid_apn_title to context.getString(R.string.mms_error_invalid_apn_message)
                MmsErrorCode.UNABLE_TO_CONNECT_MMSC ->
                    R.string.mms_error_unable_to_connect_title to context.getString(R.string.mms_error_unable_to_connect_message)
                MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE ->
                    R.string.mms_error_sim_inactive_title to context.getString(R.string.mms_error_sim_inactive_message)
                MmsErrorCode.MMS_DISABLED_BY_CARRIER ->
                    R.string.mms_error_disabled_by_carrier_title to context.getString(R.string.mms_error_disabled_by_carrier_message)
                MmsErrorCode.PAYLOAD_TOO_LARGE ->
                    R.string.mms_error_payload_too_large_title to context.getString(R.string.mms_error_payload_too_large_message)
                MmsErrorCode.MMSC_HTTP_ERROR ->
                    R.string.mms_error_http_gateway_title to
                        if (error.httpStatusCode != null && error.httpStatusCode > 0) {
                            context.getString(R.string.mms_error_http_gateway_code_message, error.httpStatusCode)
                        } else {
                            context.getString(R.string.mms_error_http_gateway_message)
                        }
                MmsErrorCode.TRANSIENT_IO_OR_RETRY ->
                    R.string.mms_error_transient_retry_title to context.getString(R.string.mms_error_transient_retry_message)
                MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND ->
                    R.string.mms_error_message_expired_title to context.getString(R.string.mms_error_message_expired_message)
                MmsErrorCode.SERVICE_DENIED_BY_CARRIER ->
                    R.string.mms_error_service_denied_title to context.getString(R.string.mms_error_service_denied_message)
                MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED ->
                    R.string.mms_error_recipient_limit_title to error.userMessage
                MmsErrorCode.GROUP_MMS_UNSUPPORTED ->
                    R.string.mms_error_group_unsupported_title to context.getString(R.string.mms_error_group_unsupported_message)
                MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED ->
                    R.string.mms_error_default_sms_role_title to context.getString(R.string.mms_error_default_sms_role_message)
                MmsErrorCode.CORRUPT_PDU_PAYLOAD ->
                    R.string.mms_error_corrupt_payload_title to
                        if (error.canRetry) {
                            context.getString(R.string.mms_error_corrupt_payload_retryable_message)
                        } else {
                            context.getString(R.string.mms_error_corrupt_payload_permanent_message)
                        }
                MmsErrorCode.UNSPECIFIED_FAILURE ->
                    R.string.mms_error_unspecified_title to context.getString(R.string.mms_error_unspecified_message)
            }
        return error.copy(
            title = context.getString(titleRes),
            userMessage = message,
        )
    }

    fun simSubscriptionInactive(): MmsUiErrorState =
        MmsUiErrorState(
            code = MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE,
            title = "Selected SIM is unavailable",
            userMessage = "The selected SIM card is inactive or removed. Switch to an active SIM and try again.",
            canRetry = true,
            titleResId = R.string.mms_error_sim_inactive_title,
            messageResId = R.string.mms_error_sim_inactive_message,
        )

    @Suppress("CyclomaticComplexMethod")
    fun fromPersistedCode(
        code: MmsErrorCode,
        canRetry: Boolean,
        httpStatusCode: Int? = null,
    ): MmsUiErrorState {
        val validHttp = httpStatusCode?.takeIf { it > 0 }
        return when (code) {
            MmsErrorCode.NO_CELLULAR_DATA_ON_SIM ->
                mapSmsManagerError(MMS_ERROR_NO_DATA_NETWORK).copy(canRetry = canRetry)
            MmsErrorCode.MOBILE_DATA_DISABLED ->
                mapSmsManagerError(MMS_ERROR_DATA_DISABLED).copy(canRetry = canRetry)
            MmsErrorCode.INVALID_OR_MISSING_APN ->
                mapSmsManagerError(MMS_ERROR_INVALID_APN).copy(canRetry = canRetry)
            MmsErrorCode.UNABLE_TO_CONNECT_MMSC ->
                mapSmsManagerError(MMS_ERROR_UNABLE_CONNECT_MMS).copy(canRetry = canRetry)
            MmsErrorCode.SIM_SUBSCRIPTION_INACTIVE ->
                simSubscriptionInactive().copy(canRetry = canRetry)
            MmsErrorCode.MMS_DISABLED_BY_CARRIER ->
                mapSmsManagerError(MMS_ERROR_MMS_DISABLED_BY_CARRIER).copy(canRetry = canRetry)
            MmsErrorCode.PAYLOAD_TOO_LARGE ->
                if (validHttp == 413) {
                    mapHttpGatewayError(413).copy(canRetry = canRetry)
                } else {
                    mapSmsManagerError(MMS_ERROR_TOO_LARGE_FOR_TRANSPORT).copy(
                        canRetry = canRetry,
                        httpStatusCode = validHttp,
                    )
                }
            MmsErrorCode.MMSC_HTTP_ERROR ->
                mapHttpGatewayError(validHttp ?: 0).copy(canRetry = canRetry)
            MmsErrorCode.TRANSIENT_IO_OR_RETRY ->
                mapSmsManagerError(MMS_ERROR_IO_ERROR).copy(canRetry = canRetry, httpStatusCode = validHttp)
            MmsErrorCode.GROUP_MMS_UNSUPPORTED ->
                groupMmsUnsupported().copy(canRetry = canRetry)
            MmsErrorCode.DEFAULT_SMS_ROLE_REQUIRED ->
                defaultSmsRoleRequired().copy(canRetry = canRetry)
            MmsErrorCode.CORRUPT_PDU_PAYLOAD ->
                corruptPayload(reason = MmsDecodeFailureReason.entries.first(), canRetryDownload = canRetry)
            else -> fromPersistedCarrierOrGenericCode(code, canRetry, validHttp)
        }
    }

    private fun fromPersistedCarrierOrGenericCode(
        code: MmsErrorCode,
        canRetry: Boolean,
        validHttp: Int?,
    ): MmsUiErrorState =
        when (code) {
            MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND ->
                MmsUiErrorState(
                    code = MmsErrorCode.MESSAGE_EXPIRED_OR_NOT_FOUND,
                    title = "Message is no longer available",
                    userMessage = "This multimedia message expired or was removed by your carrier before it finished downloading.",
                    canRetry = canRetry,
                    httpStatusCode = validHttp,
                    titleResId = R.string.mms_error_message_expired_title,
                    messageResId = R.string.mms_error_message_expired_message,
                )
            MmsErrorCode.SERVICE_DENIED_BY_CARRIER ->
                MmsUiErrorState(
                    code = MmsErrorCode.SERVICE_DENIED_BY_CARRIER,
                    title = "Carrier blocked this multimedia message",
                    userMessage = "Your carrier did not allow this multimedia message. Check your SIM settings or plan support.",
                    canRetry = canRetry,
                    httpStatusCode = validHttp,
                    titleResId = R.string.mms_error_service_denied_title,
                    messageResId = R.string.mms_error_service_denied_message,
                )
            MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED ->
                MmsUiErrorState(
                    code = MmsErrorCode.RECIPIENT_LIMIT_EXCEEDED,
                    title = "Too many recipients",
                    userMessage = "This message has more recipients than your carrier allows.",
                    canRetry = canRetry,
                    httpStatusCode = validHttp,
                    titleResId = R.string.mms_error_recipient_limit_title,
                    messageResId = R.string.mms_error_recipient_limit_generic_message,
                )
            else ->
                if (canRetry) {
                    mapSmsManagerError(MMS_ERROR_UNSPECIFIED, validHttp ?: 0)
                } else {
                    MmsUiErrorState(
                        code = MmsErrorCode.UNSPECIFIED_FAILURE,
                        title = "Could not send multimedia message",
                        userMessage =
                            "Your carrier could not send this multimedia message. " +
                                "Check the recipient number and SIM settings.",
                        canRetry = false,
                        httpStatusCode = validHttp,
                        titleResId = R.string.mms_error_send_failed_title,
                        messageResId = R.string.mms_error_send_permanent_message,
                    )
                }
        }
}
