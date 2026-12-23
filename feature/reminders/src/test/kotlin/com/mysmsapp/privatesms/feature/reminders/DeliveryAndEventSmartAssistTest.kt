package com.mysmsapp.privatesms.feature.reminders

import android.content.Intent
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Schedule
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DeliveryAndEventSmartAssistTest {
    @Test
    fun `derives verified HTTPS Track package actions for major Indian couriers`() {
        val cases =
            listOf(
                Triple("Amazon Package Delivery", "Amazon", ReminderCategoryAssistSupport.URL_AMAZON_TRACKING),
                Triple("Flipkart Package Delivery", "Flipkart", ReminderCategoryAssistSupport.URL_FLIPKART_TRACKING),
                Triple("Myntra Package Delivery", "Myntra", ReminderCategoryAssistSupport.URL_MYNTRA_TRACKING),
                Triple("Blue Dart Package Delivery", "Blue Dart", ReminderCategoryAssistSupport.URL_BLUE_DART_TRACKING),
                Triple("Delhivery Package Delivery", "Delhivery", ReminderCategoryAssistSupport.URL_DELHIVERY_TRACKING),
                Triple("DTDC Package Delivery", "DTDC", ReminderCategoryAssistSupport.URL_DTDC_TRACKING),
                Triple("Ekart Package Delivery", "Ekart", ReminderCategoryAssistSupport.URL_EKART_TRACKING),
                Triple("India Post Speed Post", "India Post", ReminderCategoryAssistSupport.URL_INDIA_POST_TRACKING),
                Triple("XpressBees Shipment", "XpressBees", ReminderCategoryAssistSupport.URL_XPRESSBEES_TRACKING),
                Triple("Shadowfax Shipment", "Shadowfax", ReminderCategoryAssistSupport.URL_SHADOWFAX_TRACKING),
                Triple("Ecom Express Delivery", "Ecom Express", ReminderCategoryAssistSupport.URL_ECOM_EXPRESS_TRACKING),
                Triple("Meesho Order", "Meesho", ReminderCategoryAssistSupport.URL_MEESHO_TRACKING),
                Triple("Nykaa Order", "Nykaa", ReminderCategoryAssistSupport.URL_NYKAA_TRACKING),
            )

        cases.forEach { (title, provider, expectedUrl) ->
            val actions =
                SmartAssistActionHelper.deriveActions(
                    reminderType = ReminderType.DELIVERY,
                    title = title,
                    providerName = provider,
                    referenceCode = "Track AWB99887766",
                )
            assertEquals("Expected single Track package action for $provider", listOf("Track package"), actions.map { it.label })
            assertEquals(listOf("track_package"), actions.map { it.id })
            assertEquals(expectedUrl, actions.first().url)
            assertEquals(R.string.reminders_smart_assist_track_package, actions.first().labelRes)
            assertTrue(SmartAssistActionHelper.isSupportedActionUrl(actions.first().url))
            val intent = SmartAssistActionHelper.createViewUrlIntent(actions.first().url)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(expectedUrl, intent.dataString)
        }
    }

    @Test
    fun `unlisted courier returns empty actions and all allowlisted URLs are strictly HTTPS`() {
        val actions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.DELIVERY,
                title = "Unknown Local Courier Package Delivery",
                providerName = "http://evil.example.com",
                referenceCode = "Track 12345678",
            )
        assertTrue(actions.isEmpty())

        val allPortalUrls =
            ReminderCategoryAssistSupport.verifiedCourierUrls + ReminderCategoryAssistSupport.verifiedEventUrls
        assertTrue(allPortalUrls.isNotEmpty())
        allPortalUrls.forEach { url ->
            assertTrue("Portal URL must be HTTPS: $url", url.startsWith("https://"))
            assertTrue("Portal URL must pass validation: $url", SmartAssistActionHelper.isSupportedActionUrl(url))
        }
    }

    @Test
    fun `derives cinema portal and Book Cab for EVENT reminders and Book Cab alone for generic events`() {
        val bmsActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.EVENT,
                title = "BookMyShow Movie Tickets",
                providerName = "BookMyShow",
                referenceCode = "Booking BMS77889 · Seats F12, F13",
            )
        assertEquals(listOf("View Tickets", "Book Cab"), bmsActions.map { it.label })
        assertEquals(ReminderCategoryAssistSupport.URL_BOOKMYSHOW, bmsActions[0].url)
        assertEquals(SmartAssistActionHelper.URL_BOOK_CAB, bmsActions[1].url)

        val pvrActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.EVENT,
                title = "PVR INOX Movie Tickets",
                providerName = "PVR INOX",
                referenceCode = "Booking PVR12345",
            )
        assertEquals(ReminderCategoryAssistSupport.URL_PVR_INOX, pvrActions[0].url)

        val genericEventActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.EVENT,
                title = "Standup Comedy Night",
                providerName = "Townhall",
                referenceCode = null,
            )
        assertEquals(listOf("Book Cab"), genericEventActions.map { it.label })
        assertEquals(SmartAssistActionHelper.URL_BOOK_CAB, genericEventActions[0].url)
    }

    @Test
    fun `resolves legacy CUSTOM delivery and APPOINTMENT movie rows at read time without affecting regular rows`() {
        assertEquals(
            ReminderType.DELIVERY,
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = ReminderType.CUSTOM,
                title = "Amazon Package Delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB99887766",
            ),
        )
        assertEquals(
            ReminderType.EVENT,
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = ReminderType.APPOINTMENT,
                title = "BookMyShow Movie Tickets",
                providerName = "BookMyShow",
                referenceCode = "Booking BMS77889 · Seats F12, F13",
            ),
        )
        assertEquals(
            ReminderType.CUSTOM,
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = ReminderType.CUSTOM,
                title = "Buy groceries",
                providerName = null,
                referenceCode = null,
            ),
        )
        assertEquals(
            ReminderType.APPOINTMENT,
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = ReminderType.APPOINTMENT,
                title = "Apollo Appointment",
                providerName = "Apollo",
                referenceCode = "ID AP12345",
            ),
        )

        val legacyDeliveryActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.CUSTOM,
                title = "Delhivery Package Delivery",
                providerName = "Delhivery",
                referenceCode = "Track DLH998877",
            )
        assertEquals(listOf("Track package"), legacyDeliveryActions.map { it.label })
        assertEquals(ReminderCategoryAssistSupport.URL_DELHIVERY_TRACKING, legacyDeliveryActions.first().url)

        val legacyMovieActions =
            SmartAssistActionHelper.deriveActions(
                reminderType = ReminderType.APPOINTMENT,
                title = "PVR INOX Movie Tickets",
                providerName = "PVR INOX",
                referenceCode = "Booking PVR77889",
            )
        assertEquals(listOf("View Tickets", "Book Cab"), legacyMovieActions.map { it.label })
    }

    @Test
    fun `extractCopyableCode supports travel PNR, delivery tracking, and event booking codes`() {
        assertEquals(
            CopyableReferenceCode(CopyableCodeKind.TRACKING, "AWB99887766"),
            ReminderCategoryAssistSupport.extractCopyableCode(
                reminderType = ReminderType.DELIVERY,
                title = "Amazon Package Delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB99887766",
            ),
        )
        assertEquals(
            CopyableReferenceCode(CopyableCodeKind.BOOKING, "BMS77889"),
            ReminderCategoryAssistSupport.extractCopyableCode(
                reminderType = ReminderType.EVENT,
                title = "BookMyShow Movie Tickets",
                providerName = "BookMyShow",
                referenceCode = "Booking BMS77889 · Seats F12, F13",
            ),
        )
        assertEquals(
            CopyableReferenceCode(CopyableCodeKind.PNR, "8421904412"),
            ReminderCategoryAssistSupport.extractCopyableCode(
                reminderType = ReminderType.TRAVEL,
                title = "Shatabdi Express",
                providerName = "IRCTC",
                referenceCode = "PNR 8421904412 · Coach C4",
            ),
        )
        assertNull(
            ReminderCategoryAssistSupport.extractCopyableCode(
                reminderType = ReminderType.BILL,
                title = "BESCOM Bill",
                providerName = "BESCOM",
                referenceCode = "Track 12345678",
            ),
        )
    }

    @Test
    fun `filter category matching and reminderIconFor handle new and legacy delivery and event cards`() {
        val deliveryCard =
            ReminderCardUiModel(
                reminderId = "del-1",
                reminderType = ReminderType.DELIVERY,
                title = "Amazon Package Delivery",
                subtitle = "Amazon · Track AWB99887766",
                scheduleSummary = "Today, 10:00 AM",
                providerName = "Amazon",
                referenceCode = "Track AWB99887766",
            )
        val legacyDeliveryCard = deliveryCard.copy(reminderId = "del-legacy", reminderType = ReminderType.CUSTOM)
        val eventCard =
            ReminderCardUiModel(
                reminderId = "evt-1",
                reminderType = ReminderType.EVENT,
                title = "BookMyShow Movie Tickets",
                subtitle = "BookMyShow · Booking BMS77889",
                scheduleSummary = "Tonight, 7:30 PM",
                providerName = "BookMyShow",
                referenceCode = "Booking BMS77889 · Seats F12, F13",
            )
        val legacyEventCard = eventCard.copy(reminderId = "evt-legacy", reminderType = ReminderType.APPOINTMENT)
        val appointmentCard =
            ReminderCardUiModel(
                reminderId = "appt-1",
                reminderType = ReminderType.APPOINTMENT,
                title = "Apollo Appointment",
                subtitle = "Apollo",
                scheduleSummary = "Tomorrow, 11:30 AM",
                providerName = "Apollo",
                referenceCode = "ID AP12345",
            )
        val customCard =
            ReminderCardUiModel(
                reminderId = "cust-1",
                reminderType = ReminderType.CUSTOM,
                title = "Call Mom",
                subtitle = "Private local reminder",
                scheduleSummary = "Tonight, 8:00 PM",
            )

        assertTrue(ReminderFilterCategory.DELIVERIES.matches(deliveryCard))
        assertTrue(ReminderFilterCategory.DELIVERIES.matches(legacyDeliveryCard))
        assertFalse(ReminderFilterCategory.CUSTOM.matches(legacyDeliveryCard))
        assertTrue(ReminderFilterCategory.EVENTS.matches(eventCard))
        assertTrue(ReminderFilterCategory.EVENTS.matches(legacyEventCard))
        assertFalse(ReminderFilterCategory.CUSTOM.matches(legacyEventCard))
        assertTrue(ReminderFilterCategory.CUSTOM.matches(appointmentCard))
        assertTrue(ReminderFilterCategory.CUSTOM.matches(customCard))

        assertEquals(Icons.Outlined.LocalShipping, reminderIconFor(deliveryCard))
        assertEquals(Icons.Outlined.LocalShipping, reminderIconFor(legacyDeliveryCard))
        assertEquals(Icons.Outlined.ConfirmationNumber, reminderIconFor(eventCard))
        assertEquals(Icons.Outlined.ConfirmationNumber, reminderIconFor(legacyEventCard))
        assertEquals(Icons.Outlined.EventAvailable, reminderIconFor(appointmentCard))
        assertEquals(Icons.Outlined.Schedule, reminderIconFor(customCard))
    }
}
