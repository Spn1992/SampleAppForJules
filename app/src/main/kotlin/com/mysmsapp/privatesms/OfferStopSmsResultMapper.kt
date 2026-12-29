package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.feature.offers.PromoStopSendFailureReason
import com.mysmsapp.privatesms.feature.offers.PromoStopSendResult

internal fun mapOutboundSmsResultToPromoStopSendResult(result: OutboundSmsResult): PromoStopSendResult =
    when (result) {
        is OutboundSmsResult.Sent -> PromoStopSendResult.Sent
        is OutboundSmsResult.Failed -> {
            val mappedReason =
                result.failureDetails
                    ?.reason
                    ?.let(::mapSmsSendFailureReason)
                    ?: inferReasonFromText(result.reason)
            PromoStopSendResult.Failed(reason = mappedReason)
        }
    }

internal fun mapSmsSendFailureReason(reason: SmsSendFailureReason): PromoStopSendFailureReason =
    when (reason) {
        SmsSendFailureReason.PERMISSION_DENIED -> PromoStopSendFailureReason.PERMISSION_DENIED
        SmsSendFailureReason.INACTIVE_SIM -> PromoStopSendFailureReason.INACTIVE_SIM
        SmsSendFailureReason.NO_SERVICE -> PromoStopSendFailureReason.NO_SERVICE
        SmsSendFailureReason.RADIO_OFF -> PromoStopSendFailureReason.RADIO_OFF
        SmsSendFailureReason.RATE_LIMIT_EXCEEDED -> PromoStopSendFailureReason.RATE_LIMIT_EXCEEDED
        SmsSendFailureReason.SHORT_CODE_RESTRICTED -> PromoStopSendFailureReason.SHORT_CODE_RESTRICTED
        SmsSendFailureReason.CARRIER_PDU_ERROR -> PromoStopSendFailureReason.CARRIER_ERROR
        SmsSendFailureReason.GENERIC_FAILURE,
        SmsSendFailureReason.NONE,
        -> PromoStopSendFailureReason.UNKNOWN
    }

private fun inferReasonFromText(reasonText: String): PromoStopSendFailureReason {
    val normalized = reasonText.lowercase()
    return when {
        "default sms" in normalized || "role" in normalized ->
            PromoStopSendFailureReason.DEFAULT_SMS_ROLE_REQUIRED
        "permission" in normalized ->
            PromoStopSendFailureReason.PERMISSION_DENIED
        "sim" in normalized || "subscription" in normalized ->
            PromoStopSendFailureReason.INACTIVE_SIM
        else -> PromoStopSendFailureReason.UNKNOWN
    }
}
