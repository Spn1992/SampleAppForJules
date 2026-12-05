package com.mysmsapp.privatesms.core.telephony

import android.os.Bundle
import android.telephony.CarrierConfigManager
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.model.MmsCarrierLimits

/**
 * Reads per-SIM MMS constraints from `SmsManager.getCarrierConfigValues()` prior to attachment
 * compression and PDU composition (Requirement 6).
 */
class MmsCarrierConfigReader(
    private val smsManagerProvider: SubscriptionSmsManagerProvider
) {
    fun getLimitsForSubscription(subscriptionId: Int): MmsCarrierLimits {
        val bound = smsManagerProvider.resolveSmsManager(subscriptionId)
        val config: Bundle? = bound.smsManager.carrierConfigValues
        return parseCarrierBundle(bound.resolvedSubscriptionId, config)
    }

    fun parseCarrierBundle(subscriptionId: Int, bundle: Bundle?): MmsCarrierLimits {
        if (bundle == null || bundle.isEmpty) {
            return MmsCarrierLimits(subscriptionId = subscriptionId)
        }

        val isMmsEnabled = bundle.getBoolean(
            SmsManager.MMS_CONFIG_MMS_ENABLED,
            true
        )
        val isGroupMmsEnabled = bundle.getBoolean(
            SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED,
            true
        )
        val rawMaxSize = bundle.getInt(
            SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE,
            bundle.getInt(
                CarrierConfigManager.KEY_MMS_MAX_MESSAGE_SIZE_INT,
                MmsCarrierLimits.DEFAULT_MAX_MESSAGE_SIZE_BYTES
            )
        )
        val rawMaxWidth = bundle.getInt(
            SmsManager.MMS_CONFIG_MAX_IMAGE_WIDTH,
            bundle.getInt(
                CarrierConfigManager.KEY_MMS_MAX_IMAGE_WIDTH_INT,
                MmsCarrierLimits.DEFAULT_MAX_IMAGE_WIDTH_PX
            )
        )
        val rawMaxHeight = bundle.getInt(
            SmsManager.MMS_CONFIG_MAX_IMAGE_HEIGHT,
            bundle.getInt(
                CarrierConfigManager.KEY_MMS_MAX_IMAGE_HEIGHT_INT,
                MmsCarrierLimits.DEFAULT_MAX_IMAGE_HEIGHT_PX
            )
        )
        val rawRecipientLimit = bundle.getInt(
            SmsManager.MMS_CONFIG_RECIPIENT_LIMIT,
            bundle.getInt(
                CarrierConfigManager.KEY_MMS_RECIPIENT_LIMIT_INT,
                MmsCarrierLimits.DEFAULT_RECIPIENT_LIMIT
            )
        )
        val rawSubjectMax = bundle.getInt(
            SmsManager.MMS_CONFIG_SUBJECT_MAX_LENGTH,
            bundle.getInt(
                CarrierConfigManager.KEY_MMS_SUBJECT_MAX_LENGTH_INT,
                MmsCarrierLimits.DEFAULT_MAX_SUBJECT_LENGTH
            )
        )
        val supportContentDisposition = bundle.getBoolean(
            SmsManager.MMS_CONFIG_SUPPORT_MMS_CONTENT_DISPOSITION,
            true
        )
        val supportHttpCharset = bundle.getBoolean(
            SmsManager.MMS_CONFIG_SUPPORT_HTTP_CHARSET_HEADER,
            false
        )

        return MmsCarrierLimits(
            subscriptionId = subscriptionId,
            isMmsEnabled = isMmsEnabled,
            isGroupMmsEnabled = isGroupMmsEnabled,
            maxMessageSizeBytes = if (rawMaxSize > 0) rawMaxSize else MmsCarrierLimits.DEFAULT_MAX_MESSAGE_SIZE_BYTES,
            maxImageWidthPx = if (rawMaxWidth > 0) rawMaxWidth else MmsCarrierLimits.DEFAULT_MAX_IMAGE_WIDTH_PX,
            maxImageHeightPx = if (rawMaxHeight > 0) rawMaxHeight else MmsCarrierLimits.DEFAULT_MAX_IMAGE_HEIGHT_PX,
            recipientLimit = if (rawRecipientLimit > 0 && rawRecipientLimit < Int.MAX_VALUE) {
                rawRecipientLimit
            } else {
                MmsCarrierLimits.DEFAULT_RECIPIENT_LIMIT
            },
            maxSubjectLength = if (rawSubjectMax > 0) rawSubjectMax else MmsCarrierLimits.DEFAULT_MAX_SUBJECT_LENGTH,
            supportMmsContentDisposition = supportContentDisposition,
            supportHttpCharsetHeader = supportHttpCharset
        )
    }
}
