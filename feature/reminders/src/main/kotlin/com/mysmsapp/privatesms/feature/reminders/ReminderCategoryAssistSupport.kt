package com.mysmsapp.privatesms.feature.reminders

import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.model.ReminderType
import java.util.Locale

enum class CopyableCodeKind {
    PNR,
    TRACKING,
    BOOKING,
}

data class CopyableReferenceCode(
    val kind: CopyableCodeKind,
    val code: String,
)

/**
 * Verified official portal allowlists, read-time legacy row classification, and copyable code
 * extraction for delivery and event reminders.
 *
 * All URLs are static `https://` constants opened only via standard Android `ACTION_VIEW` intents
 * to preserve 100% offline operation with zero `INTERNET` permission in the `offline` flavor.
 */
internal object ReminderCategoryAssistSupport {
    const val URL_AMAZON_TRACKING = "https://www.amazon.in/gp/your-account/order-history"
    const val URL_FLIPKART_TRACKING = "https://www.flipkart.com/account/orders"
    const val URL_MYNTRA_TRACKING = "https://www.myntra.com/my/orders"
    const val URL_BLUE_DART_TRACKING = "https://www.bluedart.com/tracking"
    const val URL_DELHIVERY_TRACKING = "https://www.delhivery.com/tracking"
    const val URL_DTDC_TRACKING = "https://www.dtdc.in/tracking.asp"
    const val URL_EKART_TRACKING = "https://ekartlogistics.com/"
    const val URL_INDIA_POST_TRACKING = "https://www.indiapost.gov.in/"
    const val URL_XPRESSBEES_TRACKING = "https://www.xpressbees.com/track"
    const val URL_SHADOWFAX_TRACKING = "https://tracker.shadowfax.in/"
    const val URL_ECOM_EXPRESS_TRACKING = "https://ecomexpress.in/tracking/"
    const val URL_MEESHO_TRACKING = "https://www.meesho.com/orders"
    const val URL_NYKAA_TRACKING = "https://www.nykaa.com/sales/order/history"

    const val URL_BOOKMYSHOW = "https://in.bookmyshow.com/"
    const val URL_PVR_INOX = "https://www.pvrcinemas.com/"
    const val URL_CINEPOLIS = "https://www.cinepolisindia.com/"
    const val URL_DISTRICT = "https://www.district.in/"
    const val URL_PAYTM_INSIDER = "https://insider.in/"

    private data class VerifiedPortal(
        val tokens: List<String>,
        val url: String,
    )

    private val COURIER_PORTALS =
        listOf(
            VerifiedPortal(listOf("amazon"), URL_AMAZON_TRACKING),
            VerifiedPortal(listOf("flipkart"), URL_FLIPKART_TRACKING),
            VerifiedPortal(listOf("myntra"), URL_MYNTRA_TRACKING),
            VerifiedPortal(listOf("blue dart", "bluedart"), URL_BLUE_DART_TRACKING),
            VerifiedPortal(listOf("delhivery"), URL_DELHIVERY_TRACKING),
            VerifiedPortal(listOf("dtdc"), URL_DTDC_TRACKING),
            VerifiedPortal(listOf("ekart"), URL_EKART_TRACKING),
            VerifiedPortal(listOf("india post", "indiapost", "speed post"), URL_INDIA_POST_TRACKING),
            VerifiedPortal(listOf("xpressbees"), URL_XPRESSBEES_TRACKING),
            VerifiedPortal(listOf("shadowfax"), URL_SHADOWFAX_TRACKING),
            VerifiedPortal(listOf("ecom express", "ecomexpress"), URL_ECOM_EXPRESS_TRACKING),
            VerifiedPortal(listOf("meesho"), URL_MEESHO_TRACKING),
            VerifiedPortal(listOf("nykaa"), URL_NYKAA_TRACKING),
        )

    private val EVENT_PORTALS =
        listOf(
            VerifiedPortal(listOf("bookmyshow", "bmshow"), URL_BOOKMYSHOW),
            VerifiedPortal(listOf("pvr", "inox"), URL_PVR_INOX),
            VerifiedPortal(listOf("cinepolis"), URL_CINEPOLIS),
            VerifiedPortal(listOf("district"), URL_DISTRICT),
            VerifiedPortal(listOf("paytm insider", "insider.in"), URL_PAYTM_INSIDER),
        )

    private val LEGACY_DELIVERY_TITLE_TOKENS =
        listOf("package delivery", "out for delivery")

    private val LEGACY_EVENT_TITLE_TOKENS =
        listOf("movie tickets", "movie ticket", "movie show")

    private val LEGACY_EVENT_PROVIDER_TOKENS =
        listOf("bookmyshow", "pvr", "inox", "cinepolis", "district", "cinema")

    private val TRACKING_CODE_EXTRACT_REGEX =
        Regex("\\btrack(?:ing)?\\s*[:#-]?\\s*([A-Za-z0-9-]{5,24})\\b", RegexOption.IGNORE_CASE)

    private val BOOKING_CODE_EXTRACT_REGEX =
        Regex("\\bbooking\\s*(?:id|ref|code)?\\s*[:#-]?\\s*([A-Za-z0-9-]{4,20})\\b", RegexOption.IGNORE_CASE)

    val verifiedCourierUrls: Set<String> = COURIER_PORTALS.mapTo(linkedSetOf()) { it.url }

    val verifiedEventUrls: Set<String> = EVENT_PORTALS.mapTo(linkedSetOf()) { it.url }

    fun resolveEffectiveReminderType(reminder: ReminderEntity): ReminderType {
        val storedType = runCatching { ReminderType.valueOf(reminder.reminderType) }.getOrDefault(ReminderType.CUSTOM)
        return resolveEffectiveReminderType(storedType, reminder.title, reminder.providerName, reminder.referenceCode)
    }

    fun resolveEffectiveReminderType(
        storedType: ReminderType,
        title: String,
        providerName: String?,
        referenceCode: String?,
    ): ReminderType =
        when (storedType) {
            ReminderType.CUSTOM ->
                if (isLegacyDelivery(title, referenceCode)) ReminderType.DELIVERY else ReminderType.CUSTOM
            ReminderType.APPOINTMENT ->
                if (isLegacyEvent(title, providerName)) ReminderType.EVENT else ReminderType.APPOINTMENT
            else -> storedType
        }

    fun deriveDeliveryActions(combinedLower: String): List<SmartAssistAction> {
        val portal =
            COURIER_PORTALS.firstOrNull { entry -> entry.tokens.any { combinedLower.contains(it) } }
                ?: return emptyList()
        return listOf(
            SmartAssistAction(
                id = "track_package",
                label = "Track package",
                url = portal.url,
                labelRes = R.string.reminders_smart_assist_track_package,
            ),
        )
    }

    fun deriveEventActions(
        combinedLower: String,
        bookCabAction: SmartAssistAction,
    ): List<SmartAssistAction> {
        val portal = EVENT_PORTALS.firstOrNull { entry -> entry.tokens.any { combinedLower.contains(it) } }
        return if (portal != null) {
            listOf(
                SmartAssistAction(
                    id = "view_tickets",
                    label = "View Tickets",
                    url = portal.url,
                    labelRes = R.string.reminders_smart_assist_view_tickets,
                ),
                bookCabAction,
            )
        } else {
            listOf(bookCabAction)
        }
    }

    fun extractTrackingCode(referenceCode: String?): String? {
        if (referenceCode.isNullOrBlank()) return null
        return TRACKING_CODE_EXTRACT_REGEX
            .find(referenceCode)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun extractBookingCode(referenceCode: String?): String? {
        if (referenceCode.isNullOrBlank()) return null
        return BOOKING_CODE_EXTRACT_REGEX
            .find(referenceCode)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun extractCopyableCode(
        reminderType: ReminderType,
        title: String,
        providerName: String?,
        referenceCode: String?,
    ): CopyableReferenceCode? =
        when (resolveEffectiveReminderType(reminderType, title, providerName, referenceCode)) {
            ReminderType.TRAVEL ->
                SmartAssistActionHelper.extractPnrCode(referenceCode)?.let {
                    CopyableReferenceCode(CopyableCodeKind.PNR, it)
                }
            ReminderType.DELIVERY ->
                extractTrackingCode(referenceCode)?.let {
                    CopyableReferenceCode(CopyableCodeKind.TRACKING, it)
                }
            ReminderType.EVENT ->
                extractBookingCode(referenceCode)?.let {
                    CopyableReferenceCode(CopyableCodeKind.BOOKING, it)
                }
            ReminderType.BILL, ReminderType.APPOINTMENT, ReminderType.CUSTOM -> null
        }

    private fun isLegacyDelivery(
        title: String,
        referenceCode: String?,
    ): Boolean {
        val titleLower = title.lowercase(Locale.ROOT)
        return LEGACY_DELIVERY_TITLE_TOKENS.any { titleLower.contains(it) } ||
            extractTrackingCode(referenceCode) != null
    }

    private fun isLegacyEvent(
        title: String,
        providerName: String?,
    ): Boolean {
        val titleLower = title.lowercase(Locale.ROOT)
        val providerLower = providerName.orEmpty().lowercase(Locale.ROOT)
        return LEGACY_EVENT_TITLE_TOKENS.any { titleLower.contains(it) } ||
            LEGACY_EVENT_PROVIDER_TOKENS.any { providerLower.contains(it) }
    }
}
