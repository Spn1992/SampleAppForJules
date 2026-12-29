package com.mysmsapp.privatesms

import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureReason
import com.mysmsapp.privatesms.feature.offers.PromoStopSendFailureReason
import com.mysmsapp.privatesms.feature.offers.PromoStopSendResult
import org.junit.Assert.assertEquals
import org.junit.Test

class OfferStopSmsResultMapperTest {
    @Test
    fun sentResult_mapsToPromoStopSendResultSent() {
        val result = OutboundSmsResult.Sent(messageUris = emptyList(), resolvedSubId = 1)
        assertEquals(PromoStopSendResult.Sent, mapOutboundSmsResultToPromoStopSendResult(result))
    }

    @Test
    fun failedResultWithTypedDetails_preservesFailureCategory() {
        val cases =
            listOf(
                SmsSendFailureReason.PERMISSION_DENIED to PromoStopSendFailureReason.PERMISSION_DENIED,
                SmsSendFailureReason.INACTIVE_SIM to PromoStopSendFailureReason.INACTIVE_SIM,
                SmsSendFailureReason.NO_SERVICE to PromoStopSendFailureReason.NO_SERVICE,
                SmsSendFailureReason.RADIO_OFF to PromoStopSendFailureReason.RADIO_OFF,
                SmsSendFailureReason.RATE_LIMIT_EXCEEDED to PromoStopSendFailureReason.RATE_LIMIT_EXCEEDED,
                SmsSendFailureReason.SHORT_CODE_RESTRICTED to PromoStopSendFailureReason.SHORT_CODE_RESTRICTED,
                SmsSendFailureReason.CARRIER_PDU_ERROR to PromoStopSendFailureReason.CARRIER_ERROR,
                SmsSendFailureReason.GENERIC_FAILURE to PromoStopSendFailureReason.UNKNOWN,
            )

        cases.forEach { (telephonyReason, expectedOffersReason) ->
            val failed =
                OutboundSmsResult.Failed(
                    failedUris = emptyList(),
                    reason = "failed",
                    failureDetails =
                        SmsSendFailureDetails(
                            reason = telephonyReason,
                            resultCode = 1,
                        ),
                )
            assertEquals(
                PromoStopSendResult.Failed(expectedOffersReason),
                mapOutboundSmsResultToPromoStopSendResult(failed),
            )
        }
    }

    @Test
    fun failedResultWithoutDetails_infersRolePermissionAndSimReasons() {
        assertEquals(
            PromoStopSendResult.Failed(PromoStopSendFailureReason.DEFAULT_SMS_ROLE_REQUIRED),
            mapOutboundSmsResultToPromoStopSendResult(
                OutboundSmsResult.Failed(emptyList(), "Default SMS role not held"),
            ),
        )
        assertEquals(
            PromoStopSendResult.Failed(PromoStopSendFailureReason.PERMISSION_DENIED),
            mapOutboundSmsResultToPromoStopSendResult(
                OutboundSmsResult.Failed(emptyList(), "SEND_SMS permission denied"),
            ),
        )
        assertEquals(
            PromoStopSendResult.Failed(PromoStopSendFailureReason.INACTIVE_SIM),
            mapOutboundSmsResultToPromoStopSendResult(
                OutboundSmsResult.Failed(emptyList(), "Selected SIM subscription inactive"),
            ),
        )
        assertEquals(
            PromoStopSendResult.Failed(PromoStopSendFailureReason.UNKNOWN),
            mapOutboundSmsResultToPromoStopSendResult(
                OutboundSmsResult.Failed(emptyList(), "Unexpected error"),
            ),
        )
    }
}
