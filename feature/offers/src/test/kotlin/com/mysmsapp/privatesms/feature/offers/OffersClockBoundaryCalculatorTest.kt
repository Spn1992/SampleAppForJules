package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class OffersClockBoundaryCalculatorTest {
    private val utcZone = ZoneId.of("UTC")
    private val pacificZone = ZoneId.of("America/Los_Angeles")

    @Test
    fun nextClockBoundaryMillis_returnsNullForEmptyListNoExpiryAlreadyExpiredAndDismissed() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 12, 0, utcZone)

        assertNull(OffersUiStateMapper.nextClockBoundaryMillis(emptyList(), nowMillis, utcZone))

        val noExpiryOffer = sampleEntity("no-expiry", expiryEpochMillis = null, status = ExtractedOfferStatus.ACTIVE)
        val expiredEarlierOffer =
            sampleEntity("expired-earlier", expiryEpochMillis = nowMillis - 1_000L, status = ExtractedOfferStatus.ACTIVE)
        val expiredExactOffer =
            sampleEntity("expired-exact", expiryEpochMillis = nowMillis, status = ExtractedOfferStatus.ACTIVE)
        val expiredUsedOffer =
            sampleEntity("expired-used", expiryEpochMillis = nowMillis - 60_000L, status = ExtractedOfferStatus.USED)
        val dismissedFutureOffer =
            sampleEntity("dismissed-future", expiryEpochMillis = nowMillis + 3_600_000L, status = ExtractedOfferStatus.DISMISSED)

        assertNull(OffersUiStateMapper.nextClockBoundaryMillis(listOf(noExpiryOffer), nowMillis, utcZone))
        assertNull(
            OffersUiStateMapper.nextClockBoundaryMillis(
                listOf(noExpiryOffer, expiredEarlierOffer, expiredExactOffer, expiredUsedOffer, dismissedFutureOffer),
                nowMillis,
                utcZone,
            ),
        )
    }

    @Test
    fun nextClockBoundaryMillis_picks72HourExpiringSoonBoundaryWhenBeforeMidnight() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 14, 0, utcZone)
        val expiryMillis = millisOf(LocalDate.of(2026, 12, 19), 18, 0, utcZone) // 76 hours away
        val expected72HourEntry = expiryMillis - OffersUiStateMapper.EXPIRING_SOON_WINDOW_MILLIS // Dec 16 18:00 UTC

        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(sampleEntity("offer-76h", expiryMillis, ExtractedOfferStatus.ACTIVE)),
                nowMillis = nowMillis,
                zoneId = utcZone,
            )

        assertEquals(expected72HourEntry, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_picksLocalMidnightWhenOfferOutside72HoursAndEntryAfterMidnight() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 20, 0, utcZone)
        val expiryMillis = millisOf(LocalDate.of(2026, 12, 26), 23, 59, utcZone)
        val expectedMidnight = millisOf(LocalDate.of(2026, 12, 17), 0, 0, utcZone)

        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(sampleEntity("offer-10d", expiryMillis, ExtractedOfferStatus.ACTIVE)),
                nowMillis = nowMillis,
                zoneId = utcZone,
            )

        assertEquals(expectedMidnight, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_ignoresAlreadyCrossed72HourBoundaryAndPicksMidnightWhenInsideWindow() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 18, 0, utcZone)
        val expiryMillis = nowMillis + OffersUiStateMapper.EXPIRING_SOON_WINDOW_MILLIS // Exactly 72h away
        val expectedMidnight = millisOf(LocalDate.of(2026, 12, 17), 0, 0, utcZone)

        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(sampleEntity("offer-exact-72h", expiryMillis, ExtractedOfferStatus.ACTIVE)),
                nowMillis = nowMillis,
                zoneId = utcZone,
            )

        assertEquals(expectedMidnight, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_picksExactExpiryWhenBeforeLocalMidnight() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 20, 0, utcZone)
        val expiryTonight = millisOf(LocalDate.of(2026, 12, 16), 23, 30, utcZone)
        val futureOffer = sampleEntity("offer-future", millisOf(LocalDate.of(2026, 12, 20), 12, 0, utcZone), ExtractedOfferStatus.ACTIVE)
        val tonightOffer = sampleEntity("offer-tonight", expiryTonight, ExtractedOfferStatus.ACTIVE)

        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(futureOffer, tonightOffer),
                nowMillis = nowMillis,
                zoneId = utcZone,
            )

        assertEquals(expiryTonight, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_includesUsedOffersWithFutureExpiry() {
        val nowMillis = millisOf(LocalDate.of(2026, 12, 16), 20, 0, utcZone)
        val usedExpiryTonight = millisOf(LocalDate.of(2026, 12, 16), 22, 15, utcZone)
        val usedOffer = sampleEntity("offer-used", usedExpiryTonight, ExtractedOfferStatus.USED)

        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(usedOffer),
                nowMillis = nowMillis,
                zoneId = utcZone,
            )

        assertEquals(usedExpiryTonight, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_handles23HourSpringForwardDstDay() {
        // America/Los_Angeles springs forward on 2026-03-08 (23-hour day).
        val startOfSpringForwardDay = millisOf(LocalDate.of(2026, 3, 8), 0, 0, pacificZone)
        val nextLocalMidnight = millisOf(LocalDate.of(2026, 3, 9), 0, 0, pacificZone)
        assertEquals(23L * 60L * 60L * 1_000L, nextLocalMidnight - startOfSpringForwardDay)

        val farExpiry = millisOf(LocalDate.of(2026, 3, 20), 12, 0, pacificZone)
        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(sampleEntity("dst-spring", farExpiry, ExtractedOfferStatus.ACTIVE)),
                nowMillis = startOfSpringForwardDay,
                zoneId = pacificZone,
            )

        assertEquals(nextLocalMidnight, boundary)
    }

    @Test
    fun nextClockBoundaryMillis_handles25HourFallBackDstDay() {
        // America/Los_Angeles falls back on 2026-11-01 (25-hour day).
        val startOfFallBackDay = millisOf(LocalDate.of(2026, 11, 1), 0, 0, pacificZone)
        val nextLocalMidnight = millisOf(LocalDate.of(2026, 11, 2), 0, 0, pacificZone)
        assertEquals(25L * 60L * 60L * 1_000L, nextLocalMidnight - startOfFallBackDay)

        val farExpiry = millisOf(LocalDate.of(2026, 11, 15), 12, 0, pacificZone)
        val boundary =
            OffersUiStateMapper.nextClockBoundaryMillis(
                entities = listOf(sampleEntity("dst-fall", farExpiry, ExtractedOfferStatus.ACTIVE)),
                nowMillis = startOfFallBackDay,
                zoneId = pacificZone,
            )

        assertEquals(nextLocalMidnight, boundary)
    }

    private fun millisOf(
        date: LocalDate,
        hour: Int,
        minute: Int,
        zoneId: ZoneId,
    ): Long =
        date
            .atTime(hour, minute)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    private fun sampleEntity(
        offerId: String,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-TEST-P",
            merchantNormalized = "testmerchant",
            merchantDisplayName = "TestMerchant",
            couponCode = "SAVE20",
            discountSummary = "20% off",
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.99f,
            status = status,
            sourceBodyPreview = "Use SAVE20",
            receivedAtEpochMillis = 0L,
            createdAtEpochMillis = 0L,
            updatedAtEpochMillis = 0L,
        )
}
