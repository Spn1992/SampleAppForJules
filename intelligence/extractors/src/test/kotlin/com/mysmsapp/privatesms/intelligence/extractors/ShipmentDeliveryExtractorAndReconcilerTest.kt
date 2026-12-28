package com.mysmsapp.privatesms.intelligence.extractors

import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId

class ShipmentDeliveryExtractorAndReconcilerTest {
    private val extractor = DeterministicSmartCardExtractor()
    private val reconciler = DeliveryReminderReconciler()
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val dayMs = 24L * 60L * 60L * 1000L
    private val anchorMillis: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `extractPackageDelivery emits deterministic normalized shipmentGroupingKey across updates`() {
        val arrivingTomorrow =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1001",
                    sender = "VM-BLUDRT-S",
                    body = "Blue Dart: Your package is arriving tomorrow. Tracking AWB-12345.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        val outForDelivery =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1002",
                    sender = "AX-BLUDRT-S",
                    body = "BlueDart: Your order awb12345 is out for delivery today by 04:00 PM.",
                    timestampEpochMillis = anchorMillis + dayMs,
                    zoneId = istZone,
                ),
            )

        assertNotNull(arrivingTomorrow)
        assertNotNull(outForDelivery)
        assertEquals("bluedart:AWB12345", arrivingTomorrow!!.shipmentGroupingKey)
        assertEquals(arrivingTomorrow.shipmentGroupingKey, outForDelivery!!.shipmentGroupingKey)
        assertEquals("Blue Dart Package Delivery", arrivingTomorrow.title)
        assertEquals(DeliveryStage.SCHEDULED, arrivingTomorrow.deliveryStage)
        assertEquals("Blue Dart Package Delivery", outForDelivery.title)
        assertEquals(DeliveryStage.OUT_FOR_DELIVERY, outForDelivery.deliveryStage)
    }

    @Test
    fun `extractPackageDelivery falls back to null grouping key without tracking ref and separates distinct orders`() {
        val noTracking =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1003",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package is arriving tomorrow between 9 AM and 5 PM.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(noTracking)
        assertNull(noTracking!!.shipmentGroupingKey)

        val orderOne =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1004",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package is arriving tomorrow. Tracking AWB111111.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        val orderTwo =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1005",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package is arriving tomorrow. Tracking AWB222222.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(orderOne)
        assertNotNull(orderTwo)
        assertEquals("amazon:AWB111111", orderOne!!.shipmentGroupingKey)
        assertEquals("amazon:AWB222222", orderTwo!!.shipmentGroupingKey)
        assertNotEquals(orderOne.shipmentGroupingKey, orderTwo.shipmentGroupingKey)
    }

    @Test
    fun `non-delivery smart cards keep null shipmentGroupingKey and delivered SMS does not extract open card`() {
        val bill =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1006",
                    sender = "AD-BESCOM-G",
                    body = "BESCOM Electricity Bill for CA 123456789 of Rs. 1,840.00 is due by 15-Dec-2026.",
                    timestampEpochMillis = anchorMillis,
                    zoneId = istZone,
                ),
            )
        assertNotNull(bill)
        assertNull(bill!!.shipmentGroupingKey)

        val delivered =
            extractor.extract(
                SmartCardInput(
                    smsId = "sms:1007",
                    sender = "VM-AMAZON-S",
                    body = "Amazon: Your package AWB12345 has been delivered and left at doorstep.",
                    timestampEpochMillis = anchorMillis + dayMs,
                    zoneId = istZone,
                ),
            )
        assertNull(delivered)
    }

    @Test
    fun `reconcile matches delivered phrases by tracking reference and single-open-courier fallback`() {
        val openAmazon =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-amazon-1",
                status = ReminderStatus.ACTIVE,
                title = "Amazon Package Delivery · Out for delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB12345",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val openFlipkart =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-flipkart-1",
                status = ReminderStatus.SUGGESTED,
                title = "Flipkart Package Delivery · Arriving today",
                providerName = "Flipkart",
                referenceCode = null,
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )

        val matches =
            reconciler.reconcile(
                openReminders = listOf(openAmazon, openFlipkart),
                messages =
                    listOf(
                        DeliverySmsCandidate(
                            smsId = "sms:del-1",
                            sender = "VM-AMAZON-S",
                            body = "Amazon: Your package Tracking AWB-12345 has been delivered and left at doorstep.",
                            timestampEpochMillis = anchorMillis + dayMs + 3_600_000L,
                        ),
                        DeliverySmsCandidate(
                            smsId = "sms:del-2",
                            sender = "AX-FLPKRT-S",
                            body = "Flipkart: Your parcel was handed over to security at reception.",
                            timestampEpochMillis = anchorMillis + dayMs + 7_200_000L,
                        ),
                    ),
            )

        assertEquals(2, matches.size)
        assertEquals("rem-amazon-1", matches[0].reminderId)
        assertEquals(DeliveryReconciliationMatchReason.TRACKING_REFERENCE, matches[0].matchReason)
        assertEquals("rem-flipkart-1", matches[1].reminderId)
        assertEquals(DeliveryReconciliationMatchReason.SINGLE_OPEN_COURIER_FALLBACK, matches[1].matchReason)
    }

    @Test
    fun `reconcile skips ambiguous courier fallback and never cross-matches different tracked orders`() {
        val orderOne =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-amz-1",
                status = ReminderStatus.ACTIVE,
                title = "Amazon Package Delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB111111",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val orderTwo =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-amz-2",
                status = ReminderStatus.ACTIVE,
                title = "Amazon Package Delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB222222",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )

        val ambiguousNoTracking =
            reconciler.reconcile(
                openReminders = listOf(orderOne, orderTwo),
                messages =
                    listOf(
                        DeliverySmsCandidate(
                            smsId = "sms:amz-del-notrack",
                            sender = "VM-AMAZON-S",
                            body = "Amazon: Your package has been delivered today.",
                            timestampEpochMillis = anchorMillis + dayMs + 10_000L,
                        ),
                    ),
            )
        assertTrue(ambiguousNoTracking.isEmpty())

        val mismatchedTracking =
            reconciler.reconcile(
                openReminders = listOf(orderOne),
                messages =
                    listOf(
                        DeliverySmsCandidate(
                            smsId = "sms:amz-del-other",
                            sender = "VM-AMAZON-S",
                            body = "Amazon: Order AWB999999 has been delivered today.",
                            timestampEpochMillis = anchorMillis + dayMs + 10_000L,
                        ),
                    ),
            )
        assertTrue(mismatchedTracking.isEmpty())
    }

    @Test
    fun `reconcile enforces time window, non-delivery exclusions, sender guards, and user override`() {
        val openDelivery =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-dlh-1",
                status = ReminderStatus.ACTIVE,
                title = "Delhivery Package Delivery",
                providerName = "Delhivery",
                referenceCode = "Track DLH123456",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val validTs = anchorMillis + dayMs + 3_600_000L
        val nonMatchingMessages =
            listOf(
                sms("sms:pre-1", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 is out for delivery today.", anchorMillis + 3_600_000L),
                sms("sms:fail-1", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 could not be delivered. Delivery attempted.", validTs),
                sms("sms:promo-1", "VM-DLHVRY-P", "Delhivery: Order DLH123456 has been delivered! Rate us now.", validTs),
                sms("sms:personal-1", "+919876543210", "Delhivery order DLH123456 has been delivered.", validTs),
                sms("sms:phish-1", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", validTs, isPhishing = true),
                sms("sms:before-open-sms", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", anchorMillis - 60_000L),
                sms("sms:too-late", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", anchorMillis + 25L * dayMs),
            )
        assertTrue(reconciler.reconcile(listOf(openDelivery), nonMatchingMessages).isEmpty())
        assertFalse(reconciler.hasPotentialDeliveryConfirmation(nonMatchingMessages.take(5)))

        val validDelivered = listOf(sms("sms:valid-del", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", validTs))
        val userModifiedDelivery = openDelivery.copy(userModifiedAtEpochMillis = anchorMillis + 2L * dayMs)
        assertTrue(reconciler.reconcile(listOf(userModifiedDelivery), validDelivered).isEmpty())

        val ineligible =
            listOf(
                openDelivery.copy(reminderId = "rem-vault", isVaultOrTrashOwned = true),
                openDelivery.copy(reminderId = "rem-bill", reminderType = ReminderType.BILL),
                openDelivery.copy(reminderId = "rem-dismissed", status = ReminderStatus.DISMISSED),
            )
        assertTrue(reconciler.reconcile(ineligible, validDelivered).isEmpty())
    }

    @Test
    fun `reconcileParsed matches reconcile across tracking, courier fallback, and unsorted confirmations`() {
        val openAmazon =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-amazon-1",
                status = ReminderStatus.ACTIVE,
                title = "Amazon Package Delivery · Out for delivery",
                providerName = "Amazon",
                referenceCode = "Track AWB12345",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val openFlipkart =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-flipkart-1",
                status = ReminderStatus.SUGGESTED,
                title = "Flipkart Package Delivery · Arriving today",
                providerName = "Flipkart",
                referenceCode = null,
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val sameTs = anchorMillis + dayMs + 3_600_000L
        val unsortedMessages =
            listOf(
                sms("sms:del-b", "AX-FLPKRT-S", "Flipkart: Your parcel was handed over to security at reception.", sameTs),
                sms(
                    "sms:del-a",
                    "VM-AMAZON-S",
                    "Amazon: Your package Tracking AWB-12345 has been delivered and left at doorstep.",
                    sameTs,
                ),
                sms("sms:noise", "AX-HDFCBK-S", "Your OTP for login is 123456. Do not share.", sameTs - 10_000L),
            )
        val reminders = listOf(openAmazon, openFlipkart)
        val confirmations = reconciler.parseDeliveredConfirmations(unsortedMessages)

        assertEquals(2, confirmations.size)
        val expected = reconciler.reconcile(reminders, unsortedMessages)
        val actual = reconciler.reconcileParsed(reminders, confirmations.reversed())

        assertEquals(expected, actual)
        assertEquals(
            listOf(
                DeliveryReminderReconciliationMatch("rem-amazon-1", DeliveryReconciliationMatchReason.TRACKING_REFERENCE),
                DeliveryReminderReconciliationMatch("rem-flipkart-1", DeliveryReconciliationMatchReason.SINGLE_OPEN_COURIER_FALLBACK),
            ),
            actual,
        )
    }

    @Test
    fun `reconcileParsed matches reconcile across empty inputs, time windows, ineligible reminders, and user overrides`() {
        val openDelivery =
            OpenDeliveryReminderCandidate(
                reminderId = "rem-dlh-1",
                status = ReminderStatus.ACTIVE,
                title = "Delhivery Package Delivery",
                providerName = "Delhivery",
                referenceCode = "Track DLH123456",
                eventEpochMillis = anchorMillis + dayMs,
                deliverySmsTimestampEpochMillis = anchorMillis,
            )
        val validTs = anchorMillis + dayMs + 3_600_000L
        val validDelivered = listOf(sms("sms:valid-del", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", validTs))
        val validConfirmations = reconciler.parseDeliveredConfirmations(validDelivered)

        assertTrue(reconciler.parseDeliveredConfirmations(emptyList()).isEmpty())
        assertTrue(reconciler.reconcileParsed(emptyList(), validConfirmations).isEmpty())
        assertTrue(reconciler.reconcileParsed(listOf(openDelivery), emptyList()).isEmpty())

        val outOfWindowMessages =
            listOf(
                sms("sms:before-open", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", anchorMillis - 60_000L),
                sms("sms:too-late", "VM-DLHVRY-S", "Delhivery: Package AWB DLH123456 has been delivered.", anchorMillis + 25L * dayMs),
            )
        val outOfWindowConfirmations = reconciler.parseDeliveredConfirmations(outOfWindowMessages)
        assertEquals(2, outOfWindowConfirmations.size)
        assertEquals(
            reconciler.reconcile(listOf(openDelivery), outOfWindowMessages),
            reconciler.reconcileParsed(listOf(openDelivery), outOfWindowConfirmations),
        )
        assertTrue(reconciler.reconcileParsed(listOf(openDelivery), outOfWindowConfirmations).isEmpty())

        val userModifiedDelivery = openDelivery.copy(userModifiedAtEpochMillis = anchorMillis + 2L * dayMs)
        assertEquals(
            reconciler.reconcile(listOf(userModifiedDelivery), validDelivered),
            reconciler.reconcileParsed(listOf(userModifiedDelivery), validConfirmations),
        )
        assertTrue(reconciler.reconcileParsed(listOf(userModifiedDelivery), validConfirmations).isEmpty())

        val ineligible =
            listOf(
                openDelivery.copy(reminderId = "rem-vault", isVaultOrTrashOwned = true),
                openDelivery.copy(reminderId = "rem-bill", reminderType = ReminderType.BILL),
                openDelivery.copy(reminderId = "rem-dismissed", status = ReminderStatus.DISMISSED),
            )
        assertEquals(
            reconciler.reconcile(ineligible, validDelivered),
            reconciler.reconcileParsed(ineligible, validConfirmations),
        )
        assertTrue(reconciler.reconcileParsed(ineligible, validConfirmations).isEmpty())
    }

    private fun sms(
        id: String,
        sender: String,
        body: String,
        timestampMillis: Long,
        isPhishing: Boolean = false,
    ): DeliverySmsCandidate =
        DeliverySmsCandidate(
            smsId = id,
            sender = sender,
            body = body,
            timestampEpochMillis = timestampMillis,
            isPhishingFlagged = isPhishing,
        )
}
