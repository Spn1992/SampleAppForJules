package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import android.content.res.Resources
import android.provider.CalendarContract
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.ScheduleTimeFormatter
import com.mysmsapp.privatesms.core.model.ReminderType
import java.util.Locale

data class SmartAssistAction(
    val id: String,
    val label: String,
    val url: String,
    @StringRes val labelRes: Int? = null,
)

/**
 * Deterministic Smart Assist, Share Bill, and permissionless Calendar insert intent builder.
 *
 * Security & Offline Flavor Guardrails:
 * - Strictly opens verified official websites/apps via standard Android `ACTION_VIEW` intents.
 * - Zero scraping, zero private APIs, zero `INTERNET` permission required in the `offline` flavor.
 * - `Add to calendar` uses `CalendarContract.Events.CONTENT_URI` insert intent with zero calendar permissions.
 */
object SmartAssistActionHelper {
    const val URL_IRCTC_PNR_STATUS = "https://www.indianrail.gov.in/enquiry/PNR/PnrEnquiry.html"
    const val URL_INDIGO_FLIGHT_STATUS = "https://www.goindigo.in/flight-status.html"
    const val URL_INDIGO_WEB_CHECKIN = "https://www.goindigo.in/web-check-in.html"
    const val URL_AIR_INDIA_FLIGHT_STATUS = "https://www.airindia.com/in/en/manage/flight-status.html"
    const val URL_AIR_INDIA_WEB_CHECKIN = "https://www.airindia.com/in/en/manage/web-checkin.html"
    const val URL_AIR_INDIA_EXPRESS_FLIGHT_STATUS = "https://www.airindiaexpress.com/flight-status"
    const val URL_AIR_INDIA_EXPRESS_WEB_CHECKIN = "https://www.airindiaexpress.com/check-in"
    const val URL_SPICEJET_FLIGHT_STATUS = "https://www.spicejet.com/"
    const val URL_SPICEJET_WEB_CHECKIN = "https://www.spicejet.com/"
    const val URL_AKASA_FLIGHT_STATUS = "https://www.akasaair.com/flight-status"
    const val URL_AKASA_WEB_CHECKIN = "https://www.akasaair.com/check-in"
    const val URL_GENERIC_FLIGHT_STATUS = "https://www.civilaviation.gov.in/"
    const val URL_BOOK_CAB = "https://m.uber.com/"
    const val URL_UPI_PAY = "upi://pay"
    const val URL_BHARAT_BILLPAY = "https://www.bharatbillpay.com/"

    fun deriveActions(
        reminderType: ReminderType,
        title: String,
        providerName: String?,
        referenceCode: String?,
    ): List<SmartAssistAction> {
        val effectiveType =
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = reminderType,
                title = title,
                providerName = providerName,
                referenceCode = referenceCode,
            )
        val combined =
            listOfNotNull(title, providerName, referenceCode)
                .joinToString(" ")
                .lowercase(Locale.ROOT)

        return when (effectiveType) {
            ReminderType.TRAVEL -> deriveTravelActions(combined)
            ReminderType.DELIVERY -> ReminderCategoryAssistSupport.deriveDeliveryActions(combined)
            ReminderType.EVENT -> ReminderCategoryAssistSupport.deriveEventActions(combined, BOOK_CAB_ACTION)
            ReminderType.APPOINTMENT -> listOf(BOOK_CAB_ACTION)
            ReminderType.BILL -> BILL_PAYMENT_ACTIONS
            ReminderType.CUSTOM -> emptyList()
        }
    }

    fun extractPnrCode(referenceCode: String?): String? {
        if (referenceCode.isNullOrBlank()) return null
        return PNR_CODE_EXTRACT_REGEX
            .find(referenceCode)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun isSupportedActionUrl(url: String): Boolean {
        val scheme = url.toUri().scheme?.lowercase(Locale.ROOT)
        return scheme == "https" || scheme == "upi"
    }

    fun isFlightReminder(
        title: String,
        providerName: String?,
        referenceCode: String? = null,
    ): Boolean {
        val combined =
            listOfNotNull(title, providerName, referenceCode)
                .joinToString(" ")
                .lowercase(Locale.ROOT)
        return isFlightCombinedText(combined)
    }

    private fun deriveTravelActions(combinedLower: String): List<SmartAssistAction> {
        if (isFlightCombinedText(combinedLower)) {
            val portal = AIRLINE_PORTALS.firstOrNull { entry -> entry.tokens.any { combinedLower.contains(it) } }
            return if (portal != null) {
                listOf(
                    SmartAssistAction(
                        id = "flight_status",
                        label = "Flight Status",
                        url = portal.statusUrl,
                        labelRes = R.string.reminders_smart_assist_flight_status,
                    ),
                    SmartAssistAction(
                        id = "web_checkin",
                        label = "Web Check-in",
                        url = portal.checkInUrl,
                        labelRes = R.string.reminders_smart_assist_web_checkin,
                    ),
                    BOOK_CAB_ACTION,
                )
            } else {
                listOf(
                    SmartAssistAction(
                        id = "flight_status",
                        label = "Flight Status",
                        url = URL_GENERIC_FLIGHT_STATUS,
                        labelRes = R.string.reminders_smart_assist_flight_status,
                    ),
                    BOOK_CAB_ACTION,
                )
            }
        }

        if (TRAIN_KEYWORDS.any { combinedLower.contains(it) } || TRAIN_PNR_REGEX.containsMatchIn(combinedLower)) {
            return listOf(
                SmartAssistAction(
                    id = "pnr_status",
                    label = "PNR Status",
                    url = URL_IRCTC_PNR_STATUS,
                    labelRes = R.string.reminders_smart_assist_pnr_status,
                ),
                BOOK_CAB_ACTION,
            )
        }

        return listOf(BOOK_CAB_ACTION)
    }

    private fun isFlightCombinedText(combinedLower: String): Boolean =
        FLIGHT_KEYWORDS.any { combinedLower.contains(it) } ||
            AIRLINE_PORTALS.any { portal -> portal.tokens.any { combinedLower.contains(it) } }

    private data class AirlinePortal(
        val tokens: List<String>,
        val statusUrl: String,
        val checkInUrl: String,
    )

    private val BOOK_CAB_ACTION =
        SmartAssistAction(
            id = "book_cab",
            label = "Book Cab",
            url = URL_BOOK_CAB,
            labelRes = R.string.reminders_smart_assist_book_cab,
        )

    private val BILL_PAYMENT_ACTIONS =
        listOf(
            SmartAssistAction(
                id = "pay_bill",
                label = "Pay Bill",
                url = URL_UPI_PAY,
                labelRes = R.string.reminders_smart_assist_pay_bill,
            ),
            SmartAssistAction(
                id = "pay_bill_web",
                label = "Bharat BillPay",
                url = URL_BHARAT_BILLPAY,
                labelRes = R.string.reminders_smart_assist_bharat_billpay,
            ),
        )

    private val TRAIN_KEYWORDS =
        listOf("irctc", "train", "express", "shatabdi", "rajdhani", "vande bharat")

    private val FLIGHT_KEYWORDS =
        listOf("flight", "airline", "boarding pass")

    private val AIRLINE_PORTALS =
        listOf(
            AirlinePortal(listOf("indigo", "6e-"), URL_INDIGO_FLIGHT_STATUS, URL_INDIGO_WEB_CHECKIN),
            AirlinePortal(
                listOf("air india express", "ix-"),
                URL_AIR_INDIA_EXPRESS_FLIGHT_STATUS,
                URL_AIR_INDIA_EXPRESS_WEB_CHECKIN,
            ),
            AirlinePortal(
                listOf("air india", "ai-", "vistara", "uk-"),
                URL_AIR_INDIA_FLIGHT_STATUS,
                URL_AIR_INDIA_WEB_CHECKIN,
            ),
            AirlinePortal(listOf("spicejet", "sg-"), URL_SPICEJET_FLIGHT_STATUS, URL_SPICEJET_WEB_CHECKIN),
            AirlinePortal(listOf("akasa", "qp-"), URL_AKASA_FLIGHT_STATUS, URL_AKASA_WEB_CHECKIN),
        )

    fun createViewUrlIntent(url: String): Intent {
        require(isSupportedActionUrl(url)) { "Unsupported Smart Assist URL scheme" }
        return Intent(Intent.ACTION_VIEW, url.toUri())
    }

    @Suppress("LongParameterList")
    fun formatShareBillText(
        resources: Resources,
        title: String,
        providerName: String?,
        amountPaise: Long?,
        dueEpochMillis: Long,
        referenceCode: String? = null,
        hideAmount: Boolean = false,
    ): String {
        val biller = providerName?.takeIf { it.isNotBlank() } ?: title
        val amountText =
            if (hideAmount) {
                null
            } else {
                amountPaise?.let { InrCurrencyFormatter.formatRupeesFromPaise(it) }
            }
        val dueDateText = ScheduleTimeFormatter.formatDateTime(dueEpochMillis)
        return buildString {
            val header =
                if (!biller.equals(title, ignoreCase = true)) {
                    resources.getString(R.string.reminders_share_bill_header_with_biller, title, biller)
                } else {
                    resources.getString(R.string.reminders_share_bill_header, title)
                }
            append(header)
            amountText?.let {
                append('\n')
                append(resources.getString(R.string.reminders_share_bill_amount_line, it))
            }
            append('\n')
            append(resources.getString(R.string.reminders_share_bill_due_line, dueDateText))
            referenceCode?.takeIf { it.isNotBlank() }?.let {
                append('\n')
                append(resources.getString(R.string.reminders_share_bill_ref_line, it))
            }
        }
    }

    @Suppress("LongParameterList")
    fun createShareBillIntent(
        resources: Resources,
        title: String,
        providerName: String?,
        amountPaise: Long?,
        dueEpochMillis: Long,
        referenceCode: String? = null,
        hideAmount: Boolean = false,
    ): Intent {
        val shareText =
            formatShareBillText(
                resources = resources,
                title = title,
                providerName = providerName,
                amountPaise = amountPaise,
                dueEpochMillis = dueEpochMillis,
                referenceCode = referenceCode,
                hideAmount = hideAmount,
            )
        val sendIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
        return Intent.createChooser(sendIntent, resources.getString(R.string.reminders_share_bill_action))
    }

    fun createAddToCalendarIntent(
        title: String,
        description: String,
        startEpochMillis: Long,
    ): Intent =
        Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startEpochMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startEpochMillis + 3_600_000L)
        }

    private val TRAIN_PNR_REGEX = Regex("\\bpnr\\s*\\d{10}\\b")
    private val PNR_CODE_EXTRACT_REGEX = Regex("\\bpnr\\s*[:#-]?\\s*([A-Za-z0-9]{5,12})\\b", RegexOption.IGNORE_CASE)
}
