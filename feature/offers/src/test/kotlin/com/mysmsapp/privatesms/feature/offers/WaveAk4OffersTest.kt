package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk4OffersTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun offersEmptyState_exposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                OffersEmptyState(
                    selectedFilter = OfferFilterTab.ALL_ACTIVE,
                    hasSearchQuery = false,
                    onClearSearch = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(OffersTestTags.EMPTY_STATE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("${OffersTestTags.EMPTY_STATE}_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi", fontScale = 2.0f)
    fun offerDetailSheet_actionsReflowCleanlyAt200PercentFontScale() {
        val offer =
            OfferCardItem(
                offerId = "offer-1",
                sourceSmsId = "sms:42",
                senderAddress = "VM-SWIGGY",
                merchantNormalized = "swiggy",
                merchantDisplayName = "Swiggy",
                merchantInitial = "S",
                couponCode = "SWIGGY50",
                discountSummary = "Flat 50% off on orders above ₹199",
                expiryEpochMillis = null,
                expiryLabel = "Expires in 2 days",
                isExpiringTonight = false,
                isExpiringSoon = true,
                isUsed = false,
                sourceBodyPreview = "Use code SWIGGY50 for 50% off",
                receivedAtEpochMillis = 1_765_942_200_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OfferDetailSheet(
                    offer = offer,
                    onDismissSheet = {},
                    onCopyCode = {},
                    onOpenSourceSms = {},
                    onToggleUsed = {},
                    onDismissOffer = {},
                )
            }
        }

        composeRule.onNodeWithTag("offer_sheet_mark_used").assertIsDisplayed()
        composeRule.onNodeWithTag("offer_sheet_dismiss").assertIsDisplayed()
    }
}
