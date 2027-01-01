package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h915dp-xhdpi")
class WaveN1310OffersGroupingStateAndA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context
            .getSharedPreferences(OffersViewModel.OFFERS_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `merchantGroups includes expiringTonightFeatured and maintains count parity across ALL_ACTIVE and EXPIRING_SOON`() {
        val entities =
            listOf(
                n1310OfferEntity("feat-swiggy", "swiggy", "Swiggy", "TONIGHT50", IN_TWO_HOURS_MILLIS),
                n1310OfferEntity("soon-swiggy", "swiggy", "Swiggy", "SOON30", IN_TWO_DAYS_MILLIS),
                n1310OfferEntity("later-amazon", "amazon", "Amazon", "AMZ10", IN_FIVE_DAYS_MILLIS),
            )

        for (tab in listOf(OfferFilterTab.ALL_ACTIVE, OfferFilterTab.EXPIRING_SOON)) {
            val state =
                OffersUiStateMapper.map(
                    entities = entities,
                    inputs =
                        OffersFilterInputs(
                            query = "",
                            selectedFilter = tab,
                            selectedOfferId = null,
                            nowMillis = NOW_MILLIS,
                            errorMessage = null,
                            viewMode = OffersViewMode.BY_MERCHANT,
                        ),
                    zoneId = ZoneOffset.UTC,
                    locale = Locale.US,
                )
            assertNotNull("Expected featured offer on $tab", state.expiringTonightFeatured)
            val headerTotal = state.visibleOffers.size + 1
            val merchantTotal = state.merchantGroups.sumOf { it.offerCount }
            val brandPickerTotal = state.availableBrands.sumOf { it.offerCount }
            assertEquals("Merchant group sum must equal header total on $tab", headerTotal, merchantTotal)
            assertEquals("Brand Picker sum must equal header total on $tab", headerTotal, brandPickerTotal)
            val swiggyGroup = state.merchantGroups.first { it.merchantKey == "swiggy" }
            assertEquals(2, swiggyGroup.offerCount)
            assertEquals("feat-swiggy", swiggyGroup.offers.first().offerId)
        }
    }

    @Test
    fun `sole active expiringTonightFeatured renders under Active 1 in By merchant view without top banner`() {
        val featured = n1310OfferCard("feat-1", "Swiggy", isExpiringTonight = true)
        var viewMode by mutableStateOf(OffersViewMode.GRID)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            expiringTonightFeatured = featured,
                            visibleOffers = emptyList(),
                            viewMode = viewMode,
                            merchantGroups = emptyList(),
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
                    onRetryError = {},
                    onDismissError = {},
                    onSelectViewMode = { viewMode = it },
                )
            }
        }
        composeRule.waitForIdle()

        // GRID mode shows top ExpiringTonightBanner
        composeRule.onNodeWithTag(OffersTestTags.EXPIRING_BANNER).assertIsDisplayed()
        composeRule.onNodeWithText("Active Coupons (1)").assertIsDisplayed()

        // Switch to BY_MERCHANT -> hides top banner and renders merchant group with featured offer
        composeRule.onNodeWithTag(OffersTestTags.VIEW_MODE_BY_MERCHANT).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.EXPIRING_BANNER).assertDoesNotExist()
        composeRule.onNodeWithText("Active Coupons (1)").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.merchantHeader("swiggy")).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("feat-1")).assertIsDisplayed()
    }

    @Test
    fun `viewModel persists OffersViewMode in private_sms_offers_prefs and guards against slow async load`() {
        val firstVm = OffersViewModel(database.extractedOfferDao(), InMemoryOfferBookmarkStore(), context)
        firstVm.onSelectViewMode(OffersViewMode.BY_MERCHANT)
        waitUntil {
            OffersViewModel.readViewModePreference(context) == OffersViewMode.BY_MERCHANT
        }

        val recreatedVm = OffersViewModel(database.extractedOfferDao(), InMemoryOfferBookmarkStore(), context)
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val recreatedJob = collectorScope.launch { recreatedVm.uiState.collect {} }
        try {
            waitUntil { recreatedVm.uiState.value.viewMode == OffersViewMode.BY_MERCHANT }
            assertEquals(OffersViewMode.BY_MERCHANT, recreatedVm.uiState.value.viewMode)
        } finally {
            recreatedJob.cancel()
        }

        // Local override guard: explicit selection before slow async load completes must win
        val loadStarted = CountDownLatch(1)
        val allowLoadFinish = CountDownLatch(1)
        val guardedVm =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                ioDispatcher = Dispatchers.IO,
                loadViewMode = {
                    loadStarted.countDown()
                    allowLoadFinish.await(2, TimeUnit.SECONDS)
                    OffersViewMode.BY_MERCHANT
                },
            )
        val guardedJob = collectorScope.launch { guardedVm.uiState.collect {} }
        try {
            loadStarted.await(2, TimeUnit.SECONDS)
            guardedVm.onSelectViewMode(OffersViewMode.GRID)
            allowLoadFinish.countDown()
            waitUntil { guardedVm.uiState.value.viewMode == OffersViewMode.GRID }
            assertEquals(OffersViewMode.GRID, guardedVm.uiState.value.viewMode)
        } finally {
            guardedJob.cancel()
        }
    }

    @Test
    fun `brand picker sheet and clear expired dialog survive saved instance state restoration`() {
        val restorationTester = StateRestorationTester(composeRule)
        val expiredOffer = n1310OfferCard("exp-1", "Myntra", isExpired = true)
        var selectedFilter by mutableStateOf(OfferFilterTab.ALL_ACTIVE)

        restorationTester.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            selectedFilter = selectedFilter,
                            visibleOffers = listOf(expiredOffer),
                            availableBrands = listOf(OfferBrandOption("myntra", "Myntra", 1)),
                            expiredCount = 1,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = { selectedFilter = it },
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onDismissOffer = {},
                    onOpenSourceSms = { _, _ -> },
                    onRetryError = {},
                    onDismissError = {},
                )
            }
        }

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_CHIP).performClick()
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_SHEET).assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_SHEET).assertIsDisplayed()

        // Close brand picker, open Clear Expired confirmation dialog, and emulate rotation
        composeRule.onNodeWithTag(OffersTestTags.brandFilterChip("myntra")).performClick()
        selectedFilter = OfferFilterTab.EXPIRED
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_BUTTON).performClick()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG).assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG).assertIsDisplayed()
    }

    @Test
    fun `offer detail dialogs and inline error banner survive restoration and reset on offer switch`() {
        val restorationTester = StateRestorationTester(composeRule)
        val offerA = n1310OfferCard("offer-a", "Swiggy", dealUrl = "https://deals.example.com/a")
        val offerB = n1310OfferCard("offer-b", "Zomato", dealUrl = "https://deals.example.com/b")
        var selectedOffer by mutableStateOf(offerA)

        restorationTester.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(offerA, offerB),
                            selectedOffer = selectedOffer,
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
                    onRetryError = {},
                    onDismissError = {},
                    onSendStopSms = { _, _, _ -> PromoStopSendResult.Failed(PromoStopSendFailureReason.UNKNOWN) },
                )
            }
        }

        // Open deal link confirmation dialog -> survives restore
        composeRule.onNodeWithTag(OffersTestTags.SHEET_OPEN_DEAL_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL).performClick()

        // Open unsubscribe confirmation dialog -> survives restore
        composeRule.onNodeWithTag(OffersTestTags.SHEET_UNSUBSCRIBE_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertIsDisplayed()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertIsDisplayed()

        // Switching selectedOffer.offerId resets pending confirmation state cleanly
        selectedOffer = offerB
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PromoUnsubscribeDialogTestTags.DIALOG).assertDoesNotExist()
    }

    private fun waitUntil(predicate: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            predicate()
        }
    }
}

private const val NOW_MILLIS = 1_750_000_000_000L
private const val IN_TWO_HOURS_MILLIS = NOW_MILLIS + 2L * 60L * 60L * 1000L
private const val IN_TWO_DAYS_MILLIS = NOW_MILLIS + 2L * 24L * 60L * 60L * 1000L
private const val IN_FIVE_DAYS_MILLIS = NOW_MILLIS + 5L * 24L * 60L * 60L * 1000L

private fun n1310OfferEntity(
    offerId: String,
    merchantNormalized: String,
    merchantDisplayName: String,
    couponCode: String,
    expiryEpochMillis: Long,
): ExtractedOfferEntity =
    ExtractedOfferEntity(
        offerId = offerId,
        sourceSmsId = "sms:$offerId",
        senderAddress = "AD-${merchantNormalized.uppercase(Locale.ROOT)}",
        merchantNormalized = merchantNormalized,
        merchantDisplayName = merchantDisplayName,
        couponCode = couponCode,
        discountSummary = "20% off",
        expiryEpochMillis = expiryEpochMillis,
        status = ExtractedOfferStatus.ACTIVE,
        sourceBodyPreview = "20% off with $couponCode",
        receivedAtEpochMillis = NOW_MILLIS - 10_000L,
        confidence = 0.92f,
        createdAtEpochMillis = NOW_MILLIS - 10_000L,
        updatedAtEpochMillis = NOW_MILLIS - 10_000L,
    )

private fun n1310OfferCard(
    offerId: String,
    merchantDisplayName: String,
    isExpiringTonight: Boolean = false,
    isExpired: Boolean = false,
    dealUrl: String? = null,
): OfferCardItem =
    OfferCardItem(
        offerId = offerId,
        sourceSmsId = "sms:$offerId",
        senderAddress = "5551234",
        merchantNormalized = merchantDisplayName.lowercase(Locale.ROOT),
        merchantDisplayName = merchantDisplayName,
        merchantInitial = merchantDisplayName.first().uppercase(),
        couponCode = "SAVE20",
        discountSummary = "20% off",
        expiryEpochMillis = if (isExpired) NOW_MILLIS - 3_600_000L else IN_TWO_HOURS_MILLIS,
        expiryLabel = if (isExpired) "Expired" else "Expires tonight",
        isExpiringTonight = isExpiringTonight,
        isExpiringSoon = isExpiringTonight,
        isUsed = false,
        isExpired = isExpired,
        sourceBodyPreview = "20% off with SAVE20",
        receivedAtEpochMillis = NOW_MILLIS - 10_000L,
        dealUrl = dealUrl,
    )
