package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager

/**
 * Stateless module-internal helper centralizing API 31+ (`SmsManager.createForSubscriptionId`)
 * and legacy (`SmsManager.getSmsManagerForSubscriptionId` / `SmsManager.getDefault`) resolution
 * across `:core:telephony`.
 */
internal object SmsManagerResolver {
    enum class SubscriptionPolicy {
        /**
         * Uses [subId] as-is when non-null (without filtering negative or invalid IDs) and
         * preserves `context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()`
         * when [subId] is null on pre-API 31.
         */
        RAW_NULLABLE,

        /**
         * Uses [subId] only when non-null, not [SubscriptionManager.INVALID_SUBSCRIPTION_ID], and
         * non-negative; otherwise resolves the default [SmsManager].
         */
        VALIDATED_EXPLICIT,

        /**
         * Uses [subId] when valid (`!= INVALID_SUBSCRIPTION_ID && >= 0`); otherwise queries
         * [SubscriptionManager.getDefaultSmsSubscriptionId] and uses it when valid, or falls back
         * to the default [SmsManager].
         */
        DEFAULT_SMS_FALLBACK,
    }

    fun resolve(
        context: Context,
        subId: Int?,
        policy: SubscriptionPolicy,
    ): SmsManager {
        val effectiveSubId = resolveEffectiveSubscriptionId(subId, policy)
        val systemSmsManager =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || policy == SubscriptionPolicy.RAW_NULLABLE) {
                context.getSystemService(SmsManager::class.java)
            } else {
                null
            }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && systemSmsManager != null) {
            return if (effectiveSubId != null) {
                systemSmsManager.createForSubscriptionId(effectiveSubId)
            } else {
                systemSmsManager
            }
        }
        @Suppress("DEPRECATION")
        return if (effectiveSubId != null) {
            SmsManager.getSmsManagerForSubscriptionId(effectiveSubId)
        } else if (policy == SubscriptionPolicy.RAW_NULLABLE) {
            systemSmsManager ?: SmsManager.getDefault()
        } else {
            SmsManager.getDefault()
        }
    }

    private fun resolveEffectiveSubscriptionId(
        subId: Int?,
        policy: SubscriptionPolicy,
    ): Int? =
        when (policy) {
            SubscriptionPolicy.RAW_NULLABLE -> subId
            SubscriptionPolicy.VALIDATED_EXPLICIT -> subId?.takeIf(::isValidSubscriptionId)
            SubscriptionPolicy.DEFAULT_SMS_FALLBACK -> {
                val candidate =
                    if (subId != null && isValidSubscriptionId(subId)) {
                        subId
                    } else {
                        SubscriptionManager.getDefaultSmsSubscriptionId()
                    }
                candidate.takeIf(::isValidSubscriptionId)
            }
        }

    private fun isValidSubscriptionId(subId: Int): Boolean = subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subId >= 0
}
