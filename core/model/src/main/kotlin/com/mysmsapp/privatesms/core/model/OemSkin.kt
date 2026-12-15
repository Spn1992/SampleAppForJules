package com.mysmsapp.privatesms.core.model

import java.util.Locale

/**
 * Visual & textual guidance for locating `Allow restricted settings` inside App Info across
 * Pixel (AOSP) and major Android 13–15 OEM skins.
 */
enum class OemSkin(
    val displayName: String,
    val menuTriggerLabel: String,
    val menuSummary: String,
    val steps: List<String>,
    val extraSecurityNote: String? = null,
) {
    PIXEL(
        displayName = "Pixel / Stock",
        menuTriggerLabel = "Top-right 3-dot menu (⋮)",
        menuSummary = "Open the top-right menu in App Info and tap Allow restricted settings.",
        steps =
            listOf(
                "In App info, tap the 3-dot overflow menu (⋮) in the top-right corner.",
                "Tap \"Allow restricted settings\".",
                "Confirm with your fingerprint, face unlock, or screen PIN.",
            ),
    ),
    SAMSUNG(
        displayName = "Samsung",
        menuTriggerLabel = "Top-right 3-dot menu (⋮)",
        menuSummary = "In One UI App info, tap the top-right 3-dot menu (⋮) → Allow restricted settings.",
        steps =
            listOf(
                "In One UI App info, tap the 3-dot menu (⋮) in the top-right corner.",
                "Tap \"Allow restricted settings\" and verify your PIN or biometrics.",
                "Return here to finish setting the default SMS app.",
            ),
        extraSecurityNote =
            "On One UI 6+, if the menu item is still disabled, " +
                "check Settings → Security and privacy → Auto Blocker → Maximum restrictions.",
    ),
    XIAOMI(
        displayName = "Xiaomi / POCO",
        menuTriggerLabel = "Scroll down or bottom More (⋯)",
        menuSummary = "In HyperOS / MIUI App info, scroll down to Allow restricted settings (or tap More ⋯).",
        steps =
            listOf(
                "In App info, scroll near the bottom (or tap \"More\" ⋯ in the bottom bar).",
                "Tap \"Allow restricted settings\" and accept Xiaomi's security countdown prompt.",
                "Also enable \"Service SMS\" under Other permissions if MIUI filters bank/OTP texts.",
            ),
        extraSecurityNote = "MIUI 14 and HyperOS display a 10-second security confirmation dialog before unlocking.",
    ),
    ONEPLUS(
        displayName = "OnePlus / OPPO",
        menuTriggerLabel = "Top-right 3-dot menu (⋮)",
        menuSummary = "In OxygenOS / ColorOS App info, tap the top-right 3-dot menu (⋮) → Allow restricted settings.",
        steps =
            listOf(
                "In App info, tap the 3-dot overflow icon (⋮) in the top-right corner.",
                "Select \"Allow restricted settings\".",
                "Authenticate with your lock-screen passcode or fingerprint.",
            ),
    ),
    VIVO(
        displayName = "Vivo / iQOO",
        menuTriggerLabel = "Top-right 3-dot menu (⋮)",
        menuSummary = "In Funtouch OS / OriginOS App info, tap the top-right 3-dot menu (⋮) → Allow restricted settings.",
        steps =
            listOf(
                "In App info, tap the 3-dot menu (⋮) at the top-right corner.",
                "Tap \"Allow restricted settings\" and verify your screen lock.",
                "Press Back to return here and grant default SMS access.",
            ),
    ),
    ;

    companion object {
        fun fromDeviceManufacturer(
            manufacturer: String?,
            brand: String? = null,
        ): OemSkin {
            val combined =
                listOfNotNull(manufacturer, brand)
                    .joinToString(" ")
                    .lowercase(Locale.US)
            return when {
                "xiaomi" in combined || "redmi" in combined || "poco" in combined -> XIAOMI
                "samsung" in combined -> SAMSUNG
                "oneplus" in combined || "oppo" in combined || "realme" in combined -> ONEPLUS
                "vivo" in combined || "iqoo" in combined -> VIVO
                else -> PIXEL
            }
        }
    }
}
