package com.mysmsapp.privatesms.core.model

/**
 * Explicit local capability flags governing which on-device intelligence features are active
 * in this release.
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
