package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.PrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
@Suppress("TooManyFunctions")
class WaveN5OffersUxDefectsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_765_886_400_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun detailSheet_withDealUrl_demotesViewSourceSmsToSecondaryButton() {
        val offer = sampleCardItem(offerId = "offer-deal", dealUrl = "https://www.swiggy.com/deals/150")
        var scheme: ColorScheme? = null

        composeRule.setContent {
            MySmsTheme {
                scheme = MaterialTheme.colorScheme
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithTag("offer_sheet_view_source_sms").assertIsDisplayed()

        val dialogDecorView = requireNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
        val bitmap = captureBitmap(dialogDecorView, "/tmp/offers_detail_sheet_with_deal_url.png")
        val colors = requireNotNull(scheme)
        val openDealColor = sampleButtonBackgroundArgb(bitmap, OffersTestTags.SHEET_OPEN_DEAL_BUTTON)
        val viewSmsColor = sampleButtonBackgroundArgb(bitmap, "offer_sheet_view_source_sms")

        assertEquals(colors.primary.toArgb(), openDealColor)
        assertEquals(colors.secondaryContainer.toArgb(), viewSmsColor)
        assertNotEquals(openDealColor, viewSmsColor)
    }

    @Test
    fun detailSheet_withoutDealUrl_keepsViewSourceSmsAsPrimaryFilledButton() {
        val offer = sampleCardItem(offerId = "offer-no-deal", dealUrl = null)
        var scheme: ColorScheme? = null

        composeRule.setContent {
            MySmsTheme {
                scheme = MaterialTheme.colorScheme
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag("offer_sheet_view_source_sms").assertIsDisplayed()

        val dialogDecorView = requireNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
        val bitmap = captureBitmap(dialogDecorView, "/tmp/offers_detail_sheet_without_deal_url.png")
        val colors = requireNotNull(scheme)
        val viewSmsColor = sampleButtonBackgroundArgb(bitmap, "offer_sheet_view_source_sms")
        assertEquals(colors.primary.toArgb(), viewSmsColor)
    }

    @Test
    fun emptyState_showsFilterSpecificCopyWhenFilteredWithoutSearch_andSearchCopyWhenSearching() {
        var clearedFilters = false
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                capturedView = LocalView.current
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(600.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersEmptyState(
                        selectedFilter = OfferFilterTab.ALL_ACTIVE,
                        hasSearchQuery = false,
                        hasActiveFilters = true,
                        onClearSearch = {},
                        onClearFilters = { clearedFilters = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        captureBitmap(capturedView, "/tmp/offers_empty_state_filtered.png")

        composeRule.onNodeWithText("No offers match these filters").assertIsDisplayed()
        composeRule
            .onNodeWithText("Try a different brand or category, or clear filters to see all offers.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("No matching offers").assertDoesNotExist()
        composeRule.onNodeWithText("Try a different brand name or coupon code.").assertDoesNotExist()
        composeRule.onNodeWithText("Clear filters").assertIsDisplayed().performClick()
        assertTrue(clearedFilters)
    }

    @Test
    fun emptyState_withSearchQuery_showsSearchSpecificCopy() {
        composeRule.setContent {
            MySmsTheme {
                OffersEmptyState(
                    selectedFilter = OfferFilterTab.ALL_ACTIVE,
                    hasSearchQuery = true,
                    hasActiveFilters = true,
                    onClearSearch = {},
                    onClearFilters = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("No matching offers").assertIsDisplayed()
        composeRule.onNodeWithText("Try a different brand name or coupon code.").assertIsDisplayed()
        composeRule.onNodeWithText("No offers match these filters").assertDoesNotExist()
        composeRule.onNodeWithText("Clear search").assertIsDisplayed()
    }

    @Test
    fun expiredUsedOffer_hidesRestoreActions_showsExpiredNotice_andCannotSilentlyDisappear() {
        val (viewModel, capturedView) = mountUsedTabRoute()
        captureBitmap(capturedView, "/tmp/offers_used_tab_expired_vs_valid.png")

        val byId =
            viewModel.uiState.value.visibleOffers
                .associateBy { it.offerId }
        assertTrue(byId["offer-used-expired"]?.isExpired == true)
        assertFalse(byId["offer-used-expired"]?.canRestoreToActive == true)
        assertFalse(byId["offer-used-valid"]?.isExpired == true)
        assertTrue(byId["offer-used-valid"]?.canRestoreToActive == true)

        // Card hides Restore on expired used offer, keeps Restore on valid used offer
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-used-expired")).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-used-valid")).assertIsDisplayed()

        // Detail sheet hides Mark Active and displays expired notice
        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-used-expired")).performTouchInput {
            click(Offset(width * 0.5f, height * 0.2f))
        }
        waitUntilState {
            viewModel.uiState.value.selectedOffer
                ?.offerId == "offer-used-expired"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.DETAIL_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SHEET_EXPIRED_NOTICE).assertIsDisplayed()
        composeRule.onNodeWithTag("offer_sheet_mark_used").assertDoesNotExist()

        // Calling markAsActive directly on expired used offer must be a no-op (never vanish silently)
        viewModel.markAsActive("offer-used-expired")
        composeRule.waitForIdle()
        val persistedStatus = runBlocking { database.extractedOfferDao().getById("offer-used-expired")?.status }
        assertEquals(ExtractedOfferStatus.USED, persistedStatus)
        assertTrue(
            viewModel.uiState.value.visibleOffers
                .any { it.offerId == "offer-used-expired" },
        )
    }

    @Test
    fun validUsedOffer_restoreShowsUndoSnackbar_andUndoMovesBackToUsed() {
        val (viewModel, _) = mountUsedTabRoute()

        // Restore valid used offer -> status becomes ACTIVE and undo snackbar appears
        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("offer-used-valid")).performClick()
        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-used-valid")?.status == ExtractedOfferStatus.ACTIVE }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Offer restored to Active").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        waitUntilState {
            runBlocking { database.extractedOfferDao().getById("offer-used-valid")?.status == ExtractedOfferStatus.USED } &&
                viewModel.uiState.value.visibleOffers
                    .any { it.offerId == "offer-used-valid" }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ValidBrand").assertIsDisplayed()
    }

    private fun mountUsedTabRoute(): Pair<OffersViewModel, View?> {
        seedUsedOffers(
            expiredOfferId = "offer-used-expired",
            validOfferId = "offer-used-valid",
        )
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { nowMillis },
                zoneId = { ZoneOffset.UTC },
            )
        var capturedView: View? = null

        composeRule.setContent {
            MySmsTheme {
                capturedView = LocalView.current
                Box(
                    modifier =
                        Modifier
                            .width(390.dp)
                            .height(844.dp)
                            .background(MaterialTheme.colorScheme.surface),
                ) {
                    OffersRoute(
                        onBackClick = {},
                        onOpenSourceSms = { _, _ -> },
                        viewModel = viewModel,
                    )
                }
            }
        }
        waitUntilState { !viewModel.uiState.value.isLoading }

        composeRule.onNodeWithTag(OffersTestTags.FILTER_USED).performClick()
        waitUntilState {
            viewModel.uiState.value.selectedFilter == OfferFilterTab.USED &&
                viewModel.uiState.value.visibleOffers.size == 2
        }
        composeRule.waitForIdle()
        return viewModel to capturedView
    }

    @Test
    fun filterChipLeadingIconTint_switchesToSelectedContentColor_andMeetsContrastAcrossThemes() {
        val currentTheme = androidx.compose.runtime.mutableStateOf(ThemePreference.LIGHT)
        var scheme: ColorScheme? = null
        var extended: PrivateSmsExtendedColors? = null

        composeRule.setContent {
            MySmsTheme(themePreference = currentTheme.value) {
                scheme = MaterialTheme.colorScheme
                extended = LocalPrivateSmsExtendedColors.current
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            selectedFilter = OfferFilterTab.EXPIRING_SOON,
                            visibleOffers = listOf(sampleCardItem(offerId = "offer-1", dealUrl = null)),
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }

        for (preference in listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)) {
            currentTheme.value = preference
            composeRule.waitForIdle()
            assertFilterChipTintContrastForTheme(
                preference = preference,
                colors = requireNotNull(scheme),
                ext = requireNotNull(extended),
            )
        }
    }

    private fun assertFilterChipTintContrastForTheme(
        preference: ThemePreference,
        colors: ColorScheme,
        ext: PrivateSmsExtendedColors,
    ) {
        val expiringSelected =
            resolveOfferFilterChipLeadingIconTint(
                tab = OfferFilterTab.EXPIRING_SOON,
                isSelected = true,
                selectedContentColor = ext.primaryAction.content,
                expiringSoonUnselectedColor = ext.onAutoPayBadgeContainer,
                savedUnselectedColor = colors.onSurfaceVariant,
            )
        val savedSelected =
            resolveOfferFilterChipLeadingIconTint(
                tab = OfferFilterTab.SAVED,
                isSelected = true,
                selectedContentColor = ext.primaryAction.content,
                expiringSoonUnselectedColor = ext.onAutoPayBadgeContainer,
                savedUnselectedColor = colors.onSurfaceVariant,
            )
        val expiringUnselected =
            resolveOfferFilterChipLeadingIconTint(
                tab = OfferFilterTab.EXPIRING_SOON,
                isSelected = false,
                selectedContentColor = ext.primaryAction.content,
                expiringSoonUnselectedColor = ext.onAutoPayBadgeContainer,
                savedUnselectedColor = colors.onSurfaceVariant,
            )
        val savedUnselected =
            resolveOfferFilterChipLeadingIconTint(
                tab = OfferFilterTab.SAVED,
                isSelected = false,
                selectedContentColor = ext.primaryAction.content,
                expiringSoonUnselectedColor = ext.onAutoPayBadgeContainer,
                savedUnselectedColor = colors.onSurfaceVariant,
            )

        assertEquals(ext.primaryAction.content, expiringSelected)
        assertEquals(ext.primaryAction.content, savedSelected)
        assertEquals(ext.onAutoPayBadgeContainer, expiringUnselected)
        assertEquals(colors.onSurfaceVariant, savedUnselected)
        assertTrue(
            "$preference selected chip icon contrast too low",
            contrastRatio(expiringSelected, ext.primaryAction.container) >= 4.5,
        )
        assertTrue(
            "$preference unselected EXPIRING_SOON icon contrast too low",
            contrastRatio(expiringUnselected, colors.surfaceContainerLowest) >= 3.0,
        )
        assertTrue(
            "$preference unselected SAVED icon contrast too low",
            contrastRatio(savedUnselected, colors.surfaceContainerLowest) >= 3.0,
        )
    }

    private fun seedUsedOffers(
        expiredOfferId: String,
        validOfferId: String,
    ) = runBlocking {
        database.passbookDao().upsertSmsMessages(
            listOf(
                sampleSmsMeta("sms:expired", "VM-EXPIRED-P", "Old deal expired yesterday. Use OLD50.", nowMillis - 172_800_000L),
                sampleSmsMeta("sms:valid", "VM-VALID-P", "Flat Rs.100 off on ValidBrand. Use VALID100.", nowMillis - 3_600_000L),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                usedOfferEntity(
                    offerId = expiredOfferId,
                    sourceSmsId = "sms:expired",
                    merchant = "ExpiredBrand",
                    couponCode = "OLD50",
                    discount = "Flat ₹50 off",
                    expiryEpochMillis = nowMillis - 86_400_000L,
                ),
                usedOfferEntity(
                    offerId = validOfferId,
                    sourceSmsId = "sms:valid",
                    merchant = "ValidBrand",
                    couponCode = "VALID100",
                    discount = "Flat ₹100 off",
                    expiryEpochMillis = nowMillis + 48L * 3_600_000L,
                ),
            ),
        )
    }

    private fun sampleSmsMeta(
        smsId: String,
        sender: String,
        body: String,
        timestampMillis: Long,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestampMillis,
            simSlot = 0,
            category = "PROMOTIONS",
            createdAt = nowMillis,
            updatedAt = nowMillis,
        )

    @Suppress("LongParameterList")
    private fun usedOfferEntity(
        offerId: String,
        sourceSmsId: String,
        merchant: String,
        couponCode: String,
        discount: String,
        expiryEpochMillis: Long,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = sourceSmsId,
            senderAddress = "VM-${merchant.uppercase(Locale.US)}-P",
            merchantNormalized = merchant.lowercase(Locale.US),
            merchantDisplayName = merchant,
            couponCode = couponCode,
            discountSummary = discount,
            expiryEpochMillis = expiryEpochMillis,
            confidence = 0.95f,
            status = ExtractedOfferStatus.USED,
            sourceBodyPreview = "$discount on $merchant. Use $couponCode.",
            receivedAtEpochMillis = nowMillis - 3_600_000L,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )

    private fun sampleCardItem(
        offerId: String,
        dealUrl: String?,
    ): OfferCardItem =
        OfferCardItem(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "VM-SWIGGY-P",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            merchantInitial = "S",
            couponCode = "SWIGGY150",
            discountSummary = "Flat ₹150 off",
            expiryEpochMillis = nowMillis + 48L * 3_600_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "Flat Rs.150 off on Swiggy. Use SWIGGY150.",
            receivedAtEpochMillis = nowMillis - 3_600_000L,
            dealUrl = dealUrl,
        )

    private fun captureBitmap(
        view: View?,
        outputPath: String,
    ): Bitmap {
        val targetView = requireNotNull(view)
        val bitmap =
            Bitmap.createBitmap(
                targetView.width.coerceAtLeast(1),
                targetView.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
        targetView.draw(Canvas(bitmap))
        FileOutputStream(File(outputPath)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return bitmap
    }

    private fun sampleButtonBackgroundArgb(
        bitmap: Bitmap,
        testTag: String,
    ): Int {
        val bounds = composeRule.onNodeWithTag(testTag).getBoundsInRoot()
        val density = composeRule.density.density
        val x = ((bounds.left.value + 16f) * density).toInt().coerceIn(0, bitmap.width - 1)
        val y = (((bounds.top.value + bounds.bottom.value) / 2f) * density).toInt().coerceIn(0, bitmap.height - 1)
        return bitmap.getPixel(x, y)
    }

    private fun contrastRatio(
        foreground: Color,
        background: Color,
    ): Double {
        val l1 = foreground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun waitUntilState(
        timeoutMillis: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMillis) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }
}
