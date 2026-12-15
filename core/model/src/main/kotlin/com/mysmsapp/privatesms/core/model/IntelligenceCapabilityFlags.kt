package com.mysmsapp.privatesms.core.model

/**
 * Explicit local capability flags governing which on-device intelligence features are active
 * in this release versus scheduled for a subsequent update.
 *
 * Unimplemented engines (OTP strip, non-AutoPay travel/bill reminders, extended scam shield)
 * remain gated off so production screens display honest status/empty states with zero fake cards.
 */
data class IntelligenceCapabilityFlags(
    val traiSmartSortingEnabled: Boolean = true,
    val passbookLedgerEnabled: Boolean = true,
    val rbiAutoPayRemindersEnabled: Boolean = true,
    val promoPhishingHeaderAlertEnabled: Boolean = true,
    val otpStripEnabled: Boolean = false,
    val nonAutoPayTravelAndBillRemindersEnabled: Boolean = false,
    val extendedScamShieldEnabled: Boolean = false,
) {
    val hasUpcomingGatedCapabilities: Boolean
        get() =
            !otpStripEnabled ||
                !nonAutoPayTravelAndBillRemindersEnabled ||
                !extendedScamShieldEnabled

    companion object {
        val ReleaseDefault = IntelligenceCapabilityFlags()
    }
}
