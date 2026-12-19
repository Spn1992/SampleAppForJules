package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.CalendarContract
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Train
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SmartAssistActionHelperTest {
    @Test
    fun `derives official PNR Status and Book Cab actions for IRCTC train reminders`() {
        val actions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009 · Mumbai Central",
                providerName = "IRCTC",
                referenceCode = "PNR 8421904412 · Coach C4 Seat 21",
            )

        assertEquals(listOf("PNR Status", "Book Cab"), actions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_IRCTC_PNR_STATUS, actions[0].url)
        assertEquals(SmartAssistActionHelper.URL_BOOK_CAB, actions[1].url)

        val viewIntent = SmartAssistActionHelper.createViewUrlIntent(actions[0].url)
        assertEquals(Intent.ACTION_VIEW, viewIntent.action)
        assertEquals(SmartAssistActionHelper.URL_IRCTC_PNR_STATUS, viewIntent.dataString)
    }

    @Test
    fun `derives Flight Status, Web Check-in, and Book Cab for IndiGo and Air India flights`() {
        val indigoActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "IndiGo 6E-204 · BLR to DEL",
                providerName = "IndiGo",
                referenceCode = "PNR AB12CD",
            )
        assertEquals(listOf("Flight Status", "Web Check-in", "Book Cab"), indigoActions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_INDIGO_FLIGHT_STATUS, indigoActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_INDIGO_WEB_CHECKIN, indigoActions[1].url)

        val airIndiaActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Air India AI-505 · BOM to DEL",
                providerName = "Air India",
                referenceCode = null,
            )
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_FLIGHT_STATUS, airIndiaActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_WEB_CHECKIN, airIndiaActions[1].url)
    }

    @Test
    fun `routes Air India Express flights to Air India Express portal instead of IRCTC`() {
        val actions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Air India Express IX-1234 · BLR to COK",
                providerName = "Air India Express",
                referenceCode = "PNR AB12CD",
            )
        assertEquals(listOf("Flight Status", "Web Check-in", "Book Cab"), actions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_EXPRESS_FLIGHT_STATUS, actions[0].url)
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_EXPRESS_WEB_CHECKIN, actions[1].url)
        assertTrue(actions.none { it.url == SmartAssistActionHelper.URL_IRCTC_PNR_STATUS })
        assertTrue(
            SmartAssistActionHelper.isFlightReminder(
                title = "Air India Express IX-1234 · BLR to COK",
                providerName = "Air India Express",
                referenceCode = "PNR AB12CD",
            ),
        )
    }

    @Test
    fun `creates plain-text Share Bill chooser intent with biller, amount, and due date`() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val shareText =
            SmartAssistActionHelper.formatShareBillText(
                resources = resources,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                dueEpochMillis = 1_765_942_200_000L,
                referenceCode = "CA 123456789",
            )
        assertTrue(shareText.contains("Bill Reminder: BESCOM Electricity Bill (BESCOM)"))
        assertTrue(shareText.contains("₹1,840"))
        assertTrue(shareText.contains("Due:"))
        assertTrue(shareText.contains("Ref: CA 123456789"))

        val chooserIntent =
            SmartAssistActionHelper.createShareBillIntent(
                resources = resources,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                amountPaise = 184_000L,
                dueEpochMillis = 1_765_942_200_000L,
            )
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertEquals(
            resources.getString(R.string.reminders_share_bill_action),
            chooserIntent.getCharSequenceExtra(Intent.EXTRA_TITLE),
        )
    }

    @Test
    fun `creates permissionless Calendar insert intent`() {
        val startMillis = 1_765_942_200_000L
        val intent =
            SmartAssistActionHelper.createAddToCalendarIntent(
                title = "BESCOM Electricity Bill",
                description = "Due tomorrow · Auto-extracted locally",
                startEpochMillis = startMillis,
            )
        assertEquals(Intent.ACTION_INSERT, intent.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, intent.data)
        assertEquals("BESCOM Electricity Bill", intent.getStringExtra(CalendarContract.Events.TITLE))
        assertEquals(startMillis, intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L))
    }

    @Test
    fun `maps Vistara flights to Air India portal and handles SpiceJet and Akasa`() {
        val vistaraActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Vistara UK-811 · DEL to BLR",
                providerName = "Vistara",
                referenceCode = "PNR VIST12",
            )
        assertEquals(listOf("Flight Status", "Web Check-in", "Book Cab"), vistaraActions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_FLIGHT_STATUS, vistaraActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_AIR_INDIA_WEB_CHECKIN, vistaraActions[1].url)

        val spiceJetActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "SpiceJet SG-402 · DEL to GOI",
                providerName = "SpiceJet",
                referenceCode = null,
            )
        assertEquals(SmartAssistActionHelper.URL_SPICEJET_FLIGHT_STATUS, spiceJetActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_SPICEJET_WEB_CHECKIN, spiceJetActions[1].url)

        val akasaActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Akasa Air QP-1352 · BLR to BOM",
                providerName = "Akasa Air",
                referenceCode = null,
            )
        assertEquals(SmartAssistActionHelper.URL_AKASA_FLIGHT_STATUS, akasaActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_AKASA_WEB_CHECKIN, akasaActions[1].url)
    }

    @Test
    fun `unlisted airline emits generic Flight Status and Book Cab without IndiGo Web Check-in`() {
        val unlistedActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.TRAVEL,
                title = "Emirates Flight EK-511 · DEL to DXB",
                providerName = "Emirates",
                referenceCode = "PNR EM1234",
            )
        assertEquals(listOf("Flight Status", "Book Cab"), unlistedActions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_GENERIC_FLIGHT_STATUS, unlistedActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_BOOK_CAB, unlistedActions[1].url)
        assertTrue(unlistedActions.none { it.url == SmartAssistActionHelper.URL_INDIGO_WEB_CHECKIN })
    }

    @Test
    fun `isFlightReminder and reminderIconFor recognize all supported airlines`() {
        val flightCases =
            listOf(
                Triple("SpiceJet SG-402 · DEL to GOI", "SpiceJet", null),
                Triple("Akasa QP-1352 · BLR to BOM", "Akasa", null),
                Triple("UK-811 · DEL to BLR", "Vistara", null),
                Triple("IndiGo 6E-204 · BLR to DEL", "IndiGo", null),
                Triple("Air India AI-505", "Air India", null),
            )
        flightCases.forEach { (title, provider, ref) ->
            assertTrue("Expected flight detection for $title", SmartAssistActionHelper.isFlightReminder(title, provider, ref))
            val card =
                ReminderCardUiModel(
                    reminderId = "id",
                    reminderType = ReminderType.TRAVEL,
                    title = title,
                    subtitle = "",
                    scheduleSummary = "",
                    providerName = provider,
                    referenceCode = ref,
                    eventEpochMillis = 0L,
                )
            assertEquals(Icons.Outlined.Flight, reminderIconFor(card))
        }

        assertFalse(SmartAssistActionHelper.isFlightReminder("Shatabdi Express 12009", "IRCTC", "PNR 8421904412"))
        val trainCard =
            ReminderCardUiModel(
                reminderId = "train",
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express 12009",
                subtitle = "",
                scheduleSummary = "",
                providerName = "IRCTC",
                referenceCode = "PNR 8421904412",
                eventEpochMillis = 0L,
            )
        assertEquals(Icons.Outlined.Train, reminderIconFor(trainCard))

        val billCard =
            ReminderCardUiModel(
                reminderId = "bill",
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                subtitle = "",
                scheduleSummary = "",
                providerName = "BESCOM",
                eventEpochMillis = 0L,
            )
        assertEquals(Icons.AutoMirrored.Outlined.ReceiptLong, reminderIconFor(billCard))
    }

    @Test
    fun `derives Pay Bill UPI and Bharat BillPay actions for bill reminders`() {
        val actions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.BILL,
                title = "BESCOM Electricity Bill",
                providerName = "BESCOM",
                referenceCode = "CA 123456789",
            )

        assertEquals(listOf("Pay Bill", "Bharat BillPay"), actions.map { it.label })
        assertEquals(listOf("pay_bill", "pay_bill_web"), actions.map { it.id })
        assertEquals(SmartAssistActionHelper.URL_UPI_PAY, actions[0].url)
        assertEquals(SmartAssistActionHelper.URL_BHARAT_BILLPAY, actions[1].url)
        assertEquals(R.string.reminders_smart_assist_pay_bill, actions[0].labelRes)
        assertEquals(R.string.reminders_smart_assist_bharat_billpay, actions[1].labelRes)

        val payIntent = SmartAssistActionHelper.createViewUrlIntent(actions[0].url)
        assertEquals(Intent.ACTION_VIEW, payIntent.action)
        assertEquals(SmartAssistActionHelper.URL_UPI_PAY, payIntent.dataString)
    }

    @Test
    fun `validates supported Smart Assist URL schemes and rejects unsafe schemes`() {
        assertTrue(SmartAssistActionHelper.isSupportedActionUrl(SmartAssistActionHelper.URL_UPI_PAY))
        assertTrue(SmartAssistActionHelper.isSupportedActionUrl(SmartAssistActionHelper.URL_BHARAT_BILLPAY))
        assertFalse(SmartAssistActionHelper.isSupportedActionUrl("javascript:alert(1)"))
        assertFalse(SmartAssistActionHelper.isSupportedActionUrl("http://insecure.example.com"))
        assertFalse(SmartAssistActionHelper.isSupportedActionUrl("file:///etc/passwd"))

        var threw = false
        try {
            SmartAssistActionHelper.createViewUrlIntent("javascript:alert(1)")
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected unsafe URL scheme to throw IllegalArgumentException", threw)
    }

    @Test
    fun `extractPnrCode extracts train and flight PNRs and ignores non-PNR references`() {
        assertEquals("8421904412", SmartAssistActionHelper.extractPnrCode("PNR 8421904412 · Coach C4 Seat 21"))
        assertEquals("8421904412", SmartAssistActionHelper.extractPnrCode("PNR: 8421904412"))
        assertEquals("AB12CD", SmartAssistActionHelper.extractPnrCode("PNR AB12CD · Flight 6E-204"))
        assertEquals("VIST12", SmartAssistActionHelper.extractPnrCode("pnr-VIST12"))
        assertEquals(null, SmartAssistActionHelper.extractPnrCode("CA 123456789"))
        assertEquals(null, SmartAssistActionHelper.extractPnrCode("Card XX1234"))
        assertEquals(null, SmartAssistActionHelper.extractPnrCode("   "))
        assertEquals(null, SmartAssistActionHelper.extractPnrCode(null))
    }
}
