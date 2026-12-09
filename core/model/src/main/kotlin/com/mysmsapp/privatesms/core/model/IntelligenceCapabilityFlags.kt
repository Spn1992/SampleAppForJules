package com.mysmsapp.privatesms.core.model

/**
 * Explicit local capability flags governing which on-device intelligence features are active
 * in this release versus scheduled for a subsequent update.
 *
 * All on-device versioned rule-pack engines (TRAI sorting, Passbook, RBI AutoPay, OTP strip,
 * travel/bill/delivery/appointment reminders, and Scam Shield) are enabled offline.
 */
data class IntelligenceCapabilityFlags(
    val traiSmartSortingEnabled: Boolean = true,
    val passbookLedgerEnabled: Boolean = true,
    val rbiAutoPayRemindersEnabled: Boolean = true,
    val promoPhishingHeaderAlertEnabled: Boolean = true,
    val otpStripEnabled: Boolean = true,
    val nonAutoPayTravelAndBillRemindersEnabled: Boolean = true,
    val extendedScamShieldEnabled: Boolean = true,
) {
    val hasUpcomingGatedCapabilities: Boolean
        get() = !otpStripEnabled ||
            !nonAutoPayTravelAndBillRemindersEnabled ||
            !extendedScamShieldEnabled

    companion object {
        val ReleaseDefault = IntelligenceCapabilityFlags()
    }
}
