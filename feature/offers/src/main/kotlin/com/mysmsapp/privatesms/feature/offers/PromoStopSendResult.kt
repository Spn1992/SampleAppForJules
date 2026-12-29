package com.mysmsapp.privatesms.feature.offers

import android.content.res.Resources

/**
 * Typed failure categories for outbound promotional STOP SMS dispatch from Offers.
 */
enum class PromoStopSendFailureReason {
    DEFAULT_SMS_ROLE_REQUIRED,
    PERMISSION_DENIED,
    INACTIVE_SIM,
    NO_SERVICE,
    RADIO_OFF,
    RATE_LIMIT_EXCEEDED,
    SHORT_CODE_RESTRICTED,
    CARRIER_ERROR,
    UNKNOWN,
}

/**
 * Typed result returned by the host app's STOP SMS dispatch bridge for Offers.
 */
sealed interface PromoStopSendResult {
    data object Sent : PromoStopSendResult

    data class Failed(
        val reason: PromoStopSendFailureReason = PromoStopSendFailureReason.UNKNOWN,
        val detailMessage: String? = null,
    ) : PromoStopSendResult
}

internal fun PromoStopSendResult.Failed.resolveUserMessage(resources: Resources): String {
    val customDetail = detailMessage?.trim()?.takeIf { it.isNotEmpty() }
    if (customDetail != null) return customDetail
    val resId =
        when (reason) {
            PromoStopSendFailureReason.DEFAULT_SMS_ROLE_REQUIRED ->
                R.string.offers_unsubscribe_error_default_sms_required
            PromoStopSendFailureReason.PERMISSION_DENIED ->
                R.string.offers_unsubscribe_error_permission_denied
            PromoStopSendFailureReason.INACTIVE_SIM ->
                R.string.offers_unsubscribe_error_inactive_sim
            PromoStopSendFailureReason.NO_SERVICE ->
                R.string.offers_unsubscribe_error_no_service
            PromoStopSendFailureReason.RADIO_OFF ->
                R.string.offers_unsubscribe_error_radio_off
            PromoStopSendFailureReason.RATE_LIMIT_EXCEEDED ->
                R.string.offers_unsubscribe_error_rate_limit
            PromoStopSendFailureReason.SHORT_CODE_RESTRICTED ->
                R.string.offers_unsubscribe_error_short_code_restricted
            PromoStopSendFailureReason.CARRIER_ERROR ->
                R.string.offers_unsubscribe_error_carrier
            PromoStopSendFailureReason.UNKNOWN ->
                R.string.offers_unsubscribe_send_failed_error
        }
    return resources.getString(resId)
}
