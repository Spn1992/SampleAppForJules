package com.mysmsapp.privatesms.core.telephony

import android.app.Activity
import android.content.Intent
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.model.MmsFailureReason
import com.mysmsapp.privatesms.core.model.MmsTransferOutcome
import com.mysmsapp.privatesms.core.model.MmsTransferState

/**
 * Maps `PendingIntent` result codes from `SmsManager.sendMultimediaMessage` and
 * `SmsManager.downloadMultimediaMessage` (`Activity.RESULT_OK` and `SmsManager.MMS_ERROR_*`)
 * into clear, user-actionable guidance and retry states (Requirement 6).
 */
object MmsErrorMapper {

    // Platform constants introduced across API 22-33 (`SmsManager.MMS_ERROR_*`)
    const val MMS_ERROR_UNSPECIFIED = SmsManager.MMS_ERROR_UNSPECIFIED // 1
    const val MMS_ERROR_INVALID_APN = SmsManager.MMS_ERROR_INVALID_APN // 2
    const val MMS_ERROR_UNABLE_CONNECT_MMS = SmsManager.MMS_ERROR_UNABLE_CONNECT_MMS // 3
    const val MMS_ERROR_HTTP_FAILURE = SmsManager.MMS_ERROR_HTTP_FAILURE // 4
    const val MMS_ERROR_IO_ERROR = SmsManager.MMS_ERROR_IO_ERROR // 5
    const val MMS_ERROR_RETRY = SmsManager.MMS_ERROR_RETRY // 6
    const val MMS_ERROR_CONFIGURATION_ERROR = SmsManager.MMS_ERROR_CONFIGURATION_ERROR // 7
    const val MMS_ERROR_NO_DATA_NETWORK = SmsManager.MMS_ERROR_NO_DATA_NETWORK // 8
    const val MMS_ERROR_INVALID_SUBSCRIPTION_ID = 9 // SmsManager.MMS_ERROR_INVALID_SUBSCRIPTION_ID (API 30)
    const val MMS_ERROR_INACTIVE_SUBSCRIPTION = 10 // SmsManager.MMS_ERROR_INACTIVE_SUBSCRIPTION (API 30)
    const val MMS_ERROR_MMS_DISABLED_BY_CARRIER = 11 // SmsManager.MMS_ERROR_MMS_DISABLED_BY_CARRIER (API 31)
    const val MMS_ERROR_TOO_LARGE_FOR_TRANSPORT = 13 // SmsManager.MMS_ERROR_TOO_LARGE_FOR_TRANSPORT (API 33)

    fun mapResult(
        resultCode: Int,
        isInboundDownload: Boolean,
        callbackIntent: Intent? = null
    ): MmsTransferOutcome {
        if (resultCode == Activity.RESULT_OK) {
            return MmsTransferOutcome(
                isSuccess = true,
                resultCode = resultCode,
                httpStatusCode = null,
                failureReason = MmsFailureReason.NONE,
                transferState = if (isInboundDownload) MmsTransferState.DOWNLOADED else MmsTransferState.SENT,
                isRetryable = false,
                userActionMessage = if (isInboundDownload) {
                    "Multimedia message downloaded."
                } else {
                    "Multimedia message sent."
                }
            )
        }

        val httpStatus = callbackIntent
            ?.takeIf { it.hasExtra(SmsManager.EXTRA_MMS_HTTP_STATUS) }
            ?.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)
            ?.takeIf { it > 0 }

        return when (resultCode) {
            MMS_ERROR_NO_DATA_NETWORK -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.NO_DATA_NETWORK,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Mobile data is off or unavailable on the selected SIM. Enable mobile data and tap Retry."
            )

            MMS_ERROR_INVALID_APN -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.INVALID_APN,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Carrier MMS APN is missing or invalid for this SIM. Check Access Point Names in SIM settings and retry."
            )

            MMS_ERROR_UNABLE_CONNECT_MMS -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.UNABLE_TO_CONNECT_MMSC,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Could not connect to the carrier MMS center (MMSC). Check cellular signal, APN, or VPN routing and retry."
            )

            MMS_ERROR_HTTP_FAILURE -> {
                val permanentClientError = httpStatus != null && httpStatus in listOf(400, 403, 404, 410, 413, 415)
                val message = when (httpStatus) {
                    404, 410 -> "The MMS attachment expired or is no longer available on the carrier server."
                    413 -> "The carrier rejected the MMS because the attachment exceeds its size limit."
                    else -> "Carrier MMS server returned an error${httpStatus?.let { " (HTTP $it)" }.orEmpty()}. Tap Retry to try again."
                }
                MmsTransferOutcome(
                    isSuccess = false,
                    resultCode = resultCode,
                    httpStatusCode = httpStatus,
                    failureReason = if (httpStatus == 413) {
                        MmsFailureReason.TOO_LARGE_FOR_TRANSPORT
                    } else {
                        MmsFailureReason.HTTP_FAILURE
                    },
                    transferState = if (permanentClientError) {
                        MmsTransferState.FAILED_PERMANENT
                    } else {
                        MmsTransferState.FAILED_RETRYABLE
                    },
                    isRetryable = !permanentClientError,
                    userActionMessage = message
                )
            }

            MMS_ERROR_IO_ERROR -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.IO_ERROR,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Temporary storage or radio I/O error while transferring MMS. Tap Retry."
            )

            MMS_ERROR_RETRY -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.TRANSIENT_RETRY,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Temporary carrier network congestion. Tap Retry to resend or download."
            )

            MMS_ERROR_CONFIGURATION_ERROR -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.CONFIGURATION_ERROR,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "Carrier MMS configuration error on this SIM. Reset carrier APN settings to default and retry."
            )

            MMS_ERROR_INVALID_SUBSCRIPTION_ID -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.INVALID_SUBSCRIPTION,
                transferState = MmsTransferState.FAILED_PERMANENT,
                isRetryable = false,
                userActionMessage = "The selected SIM card is no longer available. Choose an active SIM and try again."
            )

            MMS_ERROR_INACTIVE_SUBSCRIPTION -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.INACTIVE_SUBSCRIPTION,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "The selected SIM is currently disabled or out of service. Enable the SIM and tap Retry."
            )

            MMS_ERROR_MMS_DISABLED_BY_CARRIER -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.DISABLED_BY_CARRIER,
                transferState = MmsTransferState.FAILED_PERMANENT,
                isRetryable = false,
                userActionMessage = "Your carrier does not support MMS on this SIM plan."
            )

            MMS_ERROR_TOO_LARGE_FOR_TRANSPORT -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.TOO_LARGE_FOR_TRANSPORT,
                transferState = MmsTransferState.FAILED_PERMANENT,
                isRetryable = false,
                userActionMessage = "Attachment exceeds the carrier MMS transport limit. Choose a smaller media file."
            )

            else -> MmsTransferOutcome(
                isSuccess = false,
                resultCode = resultCode,
                httpStatusCode = httpStatus,
                failureReason = MmsFailureReason.UNSPECIFIED,
                transferState = MmsTransferState.FAILED_RETRYABLE,
                isRetryable = true,
                userActionMessage = "MMS transfer failed due to a carrier or radio error. Check mobile data and APN settings, then tap Retry."
            )
        }
    }
}
