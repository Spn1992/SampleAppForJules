package com.mysmsapp.privatesms.core.telephony

import android.telephony.SubscriptionManager

/**
 * Result of validating an outbound SMS or MMS subscription ID against currently active SIMs.
 */
sealed interface OutboundSimResolution {
    /**
     * Subscription ID is valid for dispatch (either already active, unambiguously fallen back to
     * the sole active default SMS SIM, or passed through when unset / `READ_PHONE_STATE` is denied).
     */
    data class Active(
        val subscriptionId: Int?,
    ) : OutboundSimResolution

    /**
     * Requested subscription ID is no longer active and no unambiguous fallback SIM exists
     * (either zero SIMs are active, two or more active SIMs are present, or the sole active SIM
     * does not match the system default SMS subscription).
     */
    data object Inactive : OutboundSimResolution
}

/**
 * Shared active-SIM resolution policy for all outbound SMS and MMS dispatch flows in
 * `:core:telephony`.
 *
 * - Passes `null`, [SubscriptionManager.INVALID_SUBSCRIPTION_ID], and
 *   [SubscriptionManager.DEFAULT_SUBSCRIPTION_ID] through unchanged.
 * - Passes stored IDs through unchanged when [ActiveSimProvider.hasReadPhoneStatePermission] is
 *   `false` so missing permission never blocks default-SIM dispatch.
 * - Returns [OutboundSimResolution.Active] with the requested ID when it matches an active SIM via
 *   [ActiveSimProvider.findSimBySubscriptionId].
 * - Falls back to [ActiveSimProvider.resolveUnambiguousFallbackSim] when the requested SIM is
 *   inactive, or returns [OutboundSimResolution.Inactive] when fallback is ambiguous or unavailable.
 */
object OutboundSimResolver {
    fun resolve(
        requestedSubId: Int?,
        activeSimProvider: ActiveSimProvider,
    ): OutboundSimResolution {
        if (
            requestedSubId == null ||
            requestedSubId == SubscriptionManager.INVALID_SUBSCRIPTION_ID ||
            requestedSubId == SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
        ) {
            return OutboundSimResolution.Active(requestedSubId)
        }
        if (!activeSimProvider.hasReadPhoneStatePermission()) {
            return OutboundSimResolution.Active(requestedSubId)
        }
        if (activeSimProvider.findSimBySubscriptionId(requestedSubId) != null) {
            return OutboundSimResolution.Active(requestedSubId)
        }
        val fallbackSim = activeSimProvider.resolveUnambiguousFallbackSim()
        return if (fallbackSim != null) {
            OutboundSimResolution.Active(fallbackSim.subscriptionId)
        } else {
            OutboundSimResolution.Inactive
        }
    }
}
