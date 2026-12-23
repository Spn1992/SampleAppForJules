package com.mysmsapp.privatesms.feature.offers

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class OffersClipboardFeedbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun copyCouponCodeToClipboard_returnsCopiedOnSuccessAndTypedFailureOnError() {
        val base = ApplicationProvider.getApplicationContext<Context>()

        val success = copyCouponCodeToClipboard(base, "SAVE50")
        assertEquals(ClipboardCopyResult.Copied, success)
        assertTrue(success.isSuccess)

        val failingClipboard = mockk<ClipboardManager>()
        every { failingClipboard.setPrimaryClip(any()) } throws RuntimeException("Binder error")
        val failingContext =
            object : ContextWrapper(base) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) failingClipboard else super.getSystemService(name)
            }
        val failed = copyCouponCodeToClipboard(failingContext, "SAVE50")
        assertEquals(ClipboardCopyResult.Failed, failed)
        assertFalse(failed.isSuccess)
    }

    @Test
    fun offersScreen_showsFailureSnackbarWhenClipboardCopyFails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val offer =
            OfferCardItem(
                offerId = "offer-1",
                sourceSmsId = "sms-1",
                senderAddress = "AD-SHOP",
                merchantNormalized = "shopco",
                merchantDisplayName = "ShopCo",
                merchantInitial = "S",
                couponCode = "SAVE50",
                discountSummary = "50% off",
                expiryEpochMillis = 1_800_000_000_000L,
                expiryLabel = "Expires tomorrow",
                isExpiringTonight = false,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use SAVE50 for 50% off",
                receivedAtEpochMillis = 1_799_000_000_000L,
                category = OfferCategory.SHOPPING,
                isBookmarked = false,
                isExpired = false,
            )
        val uiState =
            OffersUiState(
                isLoading = false,
                visibleOffers = listOf(offer),
                activeCount = 1,
                expiringSoonCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state = uiState,
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onCopyCodeWithResult = { ClipboardCopyResult.SecurityDenied },
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }

        composeRule
            .onNodeWithContentDescription(context.getString(R.string.offers_copy_code_cd, "SAVE50", "ShopCo"))
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(context.getString(R.string.offers_copy_failed_snackbar))
            .assertIsDisplayed()
    }
}
