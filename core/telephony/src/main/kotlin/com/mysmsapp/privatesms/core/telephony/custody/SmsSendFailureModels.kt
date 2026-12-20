package com.mysmsapp.privatesms.core.telephony.custody

import android.app.Activity
import android.content.Context
import android.telephony.SmsManager
import androidx.annotation.StringRes
import com.mysmsapp.privatesms.core.telephony.R

/**
 * Typed, PII-free outbound SMS failure categories derived from Android [SmsManager] result codes
 * or radio dispatch exceptions.
 */
enum class SmsSendFailureReason(
    val suggestsAlternateSim: Boolean,
    @StringRes val messageResId: Int,
) {
    NONE(
        suggestsAlternateSim = false,
        messageResId = 0,
    ),
    NO_SERVICE(
        suggestsAlternateSim = true,
        messageResId = R.string.sms_send_failure_no_service,
    ),
    RADIO_OFF(
        suggestsAlternateSim = false,
        messageResId = R.string.sms_send_failure_radio_off,
    ),
    RATE_LIMIT_EXCEEDED(
        suggestsAlternateSim = true,
        messageResId = R.string.sms_send_failure_rate_limit,
    ),
    SHORT_CODE_RESTRICTED(
        suggestsAlternateSim = false,
        messageResId = R.string.sms_send_failure_short_code,
    ),
    CARRIER_PDU_ERROR(
        suggestsAlternateSim = false,
        messageResId = R.string.sms_send_failure_carrier_format,
    ),
    PERMISSION_DENIED(
        suggestsAlternateSim = false,
        messageResId = R.string.sms_send_failure_permission,
    ),
    INACTIVE_SIM(
        suggestsAlternateSim = true,
        messageResId = R.string.sms_send_failure_inactive_sim,
    ),
    GENERIC_FAILURE(
        suggestsAlternateSim = true,
        messageResId = R.string.sms_send_failure_generic,
    ),
    ;

    companion object {
        fun fromStorageName(raw: String?): SmsSendFailureReason = entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
    }
}

/**
 * Strictly PII-free persisted failure details for a failed outbound SMS message so downstream
 * conversation UIs can surface plain-language failure causes and alternate-SIM retry options.
 */
data class SmsSendFailureDetails(
    val reason: SmsSendFailureReason,
    val resultCode: Int,
    val carrierErrorCode: Int = 0,
    val suggestsAlternateSim: Boolean = reason.suggestsAlternateSim,
    @StringRes val messageResId: Int = reason.messageResId,
) {
    fun resolveMessage(context: Context): String =
        if (messageResId != 0) {
            context.getString(messageResId)
        } else {
            ""
        }
}

/**
 * Maps Android [SmsManager] `RESULT_ERROR_*` codes, optional carrier `errorCode` intent extras,
 * and dispatch exceptions into typed [SmsSendFailureDetails].
 */
object SmsSendFailureMapper {
    // Platform SmsManager result constants available on API 30+ kept as literal constants for API 26+ safety.
    private const val RESULT_RADIO_NOT_AVAILABLE = 9
    private const val RESULT_NETWORK_REJECT = 10
    private const val RESULT_INVALID_SMS_FORMAT = 14
    private const val RESULT_NETWORK_ERROR = 17
    private const val RESULT_ENCODING_ERROR = 18
    private const val RESULT_OPERATION_NOT_ALLOWED = 20
    private const val RESULT_NO_DEFAULT_SMS_APP = 32
    internal const val RESULT_INACTIVE_SUBSCRIPTION = 1001

    fun inactiveSimFailure(): SmsSendFailureDetails =
        SmsSendFailureDetails(
            reason = SmsSendFailureReason.INACTIVE_SIM,
            resultCode = RESULT_INACTIVE_SUBSCRIPTION,
            carrierErrorCode = 0,
            suggestsAlternateSim = SmsSendFailureReason.INACTIVE_SIM.suggestsAlternateSim,
            messageResId = SmsSendFailureReason.INACTIVE_SIM.messageResId,
        )

    fun fromSmsManagerResult(
        resultCode: Int,
        carrierErrorCode: Int = 0,
    ): SmsSendFailureDetails {
        if (resultCode == Activity.RESULT_OK) {
            return SmsSendFailureDetails(
                reason = SmsSendFailureReason.NONE,
                resultCode = Activity.RESULT_OK,
                carrierErrorCode = 0,
            )
        }
        val reason = mapReasonFromResultCode(resultCode)
        return SmsSendFailureDetails(
            reason = reason,
            resultCode = resultCode,
            carrierErrorCode = carrierErrorCode.coerceAtLeast(0),
            suggestsAlternateSim = reason.suggestsAlternateSim,
            messageResId = reason.messageResId,
        )
    }

    fun fromDispatchException(throwable: Throwable?): SmsSendFailureDetails {
        val (reason, resultCode) =
            when (throwable) {
                is SecurityException -> SmsSendFailureReason.PERMISSION_DENIED to RESULT_OPERATION_NOT_ALLOWED
                else -> SmsSendFailureReason.GENERIC_FAILURE to SmsManager.RESULT_ERROR_GENERIC_FAILURE
            }
        return SmsSendFailureDetails(
            reason = reason,
            resultCode = resultCode,
            carrierErrorCode = 0,
            suggestsAlternateSim = reason.suggestsAlternateSim,
            messageResId = reason.messageResId,
        )
    }

    fun fromPersistedErrorCode(errorCode: Int): SmsSendFailureDetails? {
        if (errorCode <= 0) return null
        return fromSmsManagerResult(resultCode = errorCode)
    }

    private fun mapReasonFromResultCode(resultCode: Int): SmsSendFailureReason =
        when (resultCode) {
            SmsManager.RESULT_ERROR_NO_SERVICE,
            RESULT_NETWORK_REJECT,
            RESULT_NETWORK_ERROR,
            -> SmsSendFailureReason.NO_SERVICE

            SmsManager.RESULT_ERROR_RADIO_OFF,
            RESULT_RADIO_NOT_AVAILABLE,
            -> SmsSendFailureReason.RADIO_OFF

            SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> SmsSendFailureReason.RATE_LIMIT_EXCEEDED

            SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED,
            SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED,
            -> SmsSendFailureReason.SHORT_CODE_RESTRICTED

            SmsManager.RESULT_ERROR_NULL_PDU,
            RESULT_INVALID_SMS_FORMAT,
            RESULT_ENCODING_ERROR,
            -> SmsSendFailureReason.CARRIER_PDU_ERROR

            RESULT_OPERATION_NOT_ALLOWED,
            RESULT_NO_DEFAULT_SMS_APP,
            -> SmsSendFailureReason.PERMISSION_DENIED

            RESULT_INACTIVE_SUBSCRIPTION -> SmsSendFailureReason.INACTIVE_SIM

            else -> SmsSendFailureReason.GENERIC_FAILURE
        }
}
