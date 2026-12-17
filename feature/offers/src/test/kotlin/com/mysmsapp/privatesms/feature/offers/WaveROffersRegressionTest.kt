package com.mysmsapp.privatesms.feature.offers

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveROffersRegressionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun couponGridCard_openAndCopyActions_workIndependently() {
        val selectedOffers = mutableListOf<String>()
        val copiedCodes = mutableListOf<String>()
        val offer =
            OfferCardItem(
                offerId = "offer-1",
                sourceSmsId = "sms-1",
                senderAddress = "VM-SWIGGY-P",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                merchantInitial = "S",
                couponCode = "SAVE50",
                discountSummary = "Flat ₹50 off",
                expiryEpochMillis = 1_764_950_000_000L,
                expiryLabel = "Expires tonight",
                isExpiringTonight = false,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use SAVE50 on your next order",
                receivedAtEpochMillis = 1_764_928_800_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offer),
                            activeCount = 1,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = { id -> id?.let(selectedOffers::add) },
                    onCopyCode = { copiedCodes.add(it) },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.couponCard("offer-1"))
            .assertIsDisplayed()
            .performClick()

        composeRule
            .onNodeWithTag(OffersTestTags.copyPill("offer-1"))
            .assertIsDisplayed()
            .performClick()

        assertEquals(listOf("offer-1"), selectedOffers)
        assertEquals(listOf("SAVE50"), copiedCodes)
    }

    @Test
    fun formatExpiryLabel_respectsExplicitLocale() {
        val nowMillis = Instant.parse("2026-03-01T10:00:00Z").toEpochMilli()
        val expiryMillis = Instant.parse("2026-03-25T10:00:00Z").toEpochMilli()

        val us = OffersUiStateMapper.formatExpiryLabel(expiryMillis, nowMillis, Locale.US)
        val de = OffersUiStateMapper.formatExpiryLabel(expiryMillis, nowMillis, Locale.GERMANY)

        assertEquals("Expires 25 Mar", us)
        assertNotEquals(us, de)
    }
}
