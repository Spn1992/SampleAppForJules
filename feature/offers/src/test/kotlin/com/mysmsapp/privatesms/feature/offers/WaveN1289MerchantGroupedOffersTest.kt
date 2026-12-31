package com.mysmsapp.privatesms.feature.offers

import android.app.Application
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w412dp-h915dp-xhdpi")
class WaveN1289MerchantGroupedOffersTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: PrivateSmsDatabase

    private val nowMillis = 1_750_000_000_000L
    private val inTwoDaysMillis = nowMillis + 2L * 24L * 60L * 60L * 1000L
    private val inFiveDaysMillis = nowMillis + 5L * 24L * 60L * 60L * 1000L
    private val expiredYesterdayMillis = nowMillis - 24L * 60L * 60L * 1000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `mapper computes accurate per-brand counts across all five tabs`() {
        val entities = multiTabOfferEntities()

        val allActive = mapForTab(entities, OfferFilterTab.ALL_ACTIVE)
        assertEquals(
            listOf(
                OfferBrandOption("swiggy", "Swiggy", 2),
                OfferBrandOption("amazon", "Amazon", 1),
                OfferBrandOption("zomato", "Zomato", 1),
            ),
            allActive.availableBrands,
        )

        val expiringSoon = mapForTab(entities, OfferFilterTab.EXPIRING_SOON)
        assertEquals(
            listOf(
                OfferBrandOption("swiggy", "Swiggy", 1),
                OfferBrandOption("zomato", "Zomato", 1),
            ),
            expiringSoon.availableBrands,
        )

        val saved = mapForTab(entities, OfferFilterTab.SAVED, bookmarkedOfferIds = setOf("swiggy-1", "used-uber"))
        assertEquals(
            listOf(
                OfferBrandOption("swiggy", "Swiggy", 1),
                OfferBrandOption("uber", "Uber", 1),
            ),
            saved.availableBrands,
        )

        val used = mapForTab(entities, OfferFilterTab.USED)
        assertEquals(listOf(OfferBrandOption("uber", "Uber", 1)), used.availableBrands)

        val expired = mapForTab(entities, OfferFilterTab.EXPIRED)
        assertEquals(listOf(OfferBrandOption("myntra", "Myntra", 2)), expired.availableBrands)
    }

    @Test
    fun `mapper orders merchantGroups deterministically and scopes brand counts by active category`() {
        val entities = multiTabOfferEntities()

        val allActive = mapForTab(entities, OfferFilterTab.ALL_ACTIVE, viewMode = OffersViewMode.BY_MERCHANT)
        assertEquals(listOf("swiggy", "amazon", "zomato"), allActive.merchantGroups.map { it.merchantKey })
        assertEquals(listOf(2, 1, 1), allActive.merchantGroups.map { it.offerCount })

        val expired = mapForTab(entities, OfferFilterTab.EXPIRED, viewMode = OffersViewMode.BY_MERCHANT)
        assertEquals(listOf("myntra"), expired.merchantGroups.map { it.merchantKey })
        assertEquals(listOf(2), expired.merchantGroups.map { it.offerCount })

        val foodOnly =
            mapForTab(
                entities = entities,
                tab = OfferFilterTab.ALL_ACTIVE,
                selectedCategory = OfferCategory.FOOD_AND_DINING,
            )
        assertEquals(
            listOf(
                OfferBrandOption("swiggy", "Swiggy", 2),
                OfferBrandOption("zomato", "Zomato", 1),
            ),
            foodOnly.availableBrands,
        )
    }

    private fun mapForTab(
        entities: List<ExtractedOfferEntity>,
        tab: OfferFilterTab,
        bookmarkedOfferIds: Set<String> = emptySet(),
        selectedCategory: OfferCategory? = null,
        viewMode: OffersViewMode = OffersViewMode.GRID,
    ): OffersUiState =
        OffersUiStateMapper.map(
            entities = entities,
            inputs =
                OffersFilterInputs(
                    query = "",
                    selectedFilter = tab,
                    selectedOfferId = null,
                    nowMillis = nowMillis,
                    errorMessage = null,
                    selectedCategory = selectedCategory,
                    bookmarkedOfferIds = bookmarkedOfferIds,
                    viewMode = viewMode,
                ),
            zoneId = ZoneOffset.UTC,
            locale = Locale.US,
        )

    private fun multiTabOfferEntities(): List<ExtractedOfferEntity> =
        listOf(
            offerEntity("swiggy-1", "swiggy", "Swiggy", "SWIGGY1", "50% off food", inTwoDaysMillis, ExtractedOfferStatus.ACTIVE),
            offerEntity("swiggy-2", "swiggy", "Swiggy", "SWIGGY2", "30% off dining", inFiveDaysMillis, ExtractedOfferStatus.ACTIVE),
            offerEntity("amazon-1", "amazon", "Amazon", "AMZ10", "10% off shopping", inFiveDaysMillis, ExtractedOfferStatus.ACTIVE),
            offerEntity("zomato-1", "zomato", "Zomato", "ZOM50", "Rs 50 off food", inTwoDaysMillis, ExtractedOfferStatus.ACTIVE),
            offerEntity("used-uber", "uber", "Uber", "RIDE20", "20% off cab", inFiveDaysMillis, ExtractedOfferStatus.USED),
            offerEntity(
                "expired-myntra-1",
                "myntra",
                "Myntra",
                "OLD1",
                "15% off fashion",
                expiredYesterdayMillis,
                ExtractedOfferStatus.ACTIVE,
            ),
            offerEntity(
                "expired-myntra-2",
                "myntra",
                "Myntra",
                "OLD2",
                "25% off apparel",
                expiredYesterdayMillis,
                ExtractedOfferStatus.ACTIVE,
            ),
        )

    @Test
    fun `collapsing and expanding merchant group updates only that merchant without clearing search or category filters`() {
        seedSampleOffers()
        val viewModel = mountOffersRoute()

        // Apply active category filter + search query
        viewModel.onSelectCategory(OfferCategory.FOOD_AND_DINING)
        viewModel.onQueryChange("off")
        viewModel.onSelectViewMode(OffersViewMode.BY_MERCHANT)
        waitUntilState {
            val state = viewModel.uiState.value
            state.viewMode == OffersViewMode.BY_MERCHANT &&
                state.selectedCategory == OfferCategory.FOOD_AND_DINING &&
                state.query == "off" &&
                state.merchantGroups.size == 2
        }

        // Collapse Swiggy -> only Swiggy is collapsed; Zomato remains expanded; filters preserved
        viewModel.onToggleMerchantGroup("swiggy")
        waitUntilState { "swiggy" in viewModel.uiState.value.collapsedMerchantKeys }

        val collapsedState = viewModel.uiState.value
        assertEquals("off", collapsedState.query)
        assertEquals(OfferCategory.FOOD_AND_DINING, collapsedState.selectedCategory)
        assertFalse(collapsedState.merchantGroups.first { it.merchantKey == "swiggy" }.isExpanded)
        assertTrue(collapsedState.merchantGroups.first { it.merchantKey == "zomato" }.isExpanded)

        // Expand Swiggy again -> both expanded; filters still preserved
        viewModel.onToggleMerchantGroup("swiggy")
        waitUntilState { "swiggy" !in viewModel.uiState.value.collapsedMerchantKeys }

        val expandedState = viewModel.uiState.value
        assertEquals("off", expandedState.query)
        assertEquals(OfferCategory.FOOD_AND_DINING, expandedState.selectedCategory)
        assertTrue(expandedState.merchantGroups.first { it.merchantKey == "swiggy" }.isExpanded)
        assertTrue(expandedState.merchantGroups.first { it.merchantKey == "zomato" }.isExpanded)
    }

    @Test
    fun `offers screen toggles between Grid and By merchant, collapses groups with TalkBack state, and preserves card actions`() {
        seedSampleOffers()
        val viewModel = mountOffersRoute()

        // Initially Grid is selected and no merchant headers are shown
        composeRule.onNodeWithTag(OffersTestTags.VIEW_MODE_GRID).assertIsSelected()
        composeRule.onNodeWithTag(OffersTestTags.VIEW_MODE_BY_MERCHANT).assertIsNotSelected()
        composeRule.onNodeWithTag(OffersTestTags.merchantHeader("swiggy")).assertDoesNotExist()

        // Switch to By merchant
        composeRule
            .onNodeWithTag(OffersTestTags.VIEW_MODE_BY_MERCHANT)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        waitUntilState { viewModel.uiState.value.viewMode == OffersViewMode.BY_MERCHANT }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.VIEW_MODE_BY_MERCHANT).assertIsSelected()
        composeRule.onNodeWithTag(OffersTestTags.VIEW_MODE_GRID).assertIsNotSelected()

        // Merchant headers render with Heading semantics, >= 48dp touch target, count badges, and Expanded TalkBack state
        val swiggyHeaderNode =
            composeRule
                .onNodeWithTag(OffersTestTags.merchantHeader("swiggy"))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
                .fetchSemanticsNode()
        val swiggyHeaderTexts =
            swiggyHeaderNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue("Expected merchant name in merged header text: $swiggyHeaderTexts", "Swiggy" in swiggyHeaderTexts)
        assertFalse("Decorative avatar initial must not leak into merged header text: $swiggyHeaderTexts", "S" in swiggyHeaderTexts)
        composeRule
            .onNodeWithTag(OffersTestTags.merchantCountBadge("swiggy"), useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("2 offers", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("swiggy-1")).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("zomato-1")).assertIsDisplayed()

        // Collapse Swiggy -> hides Swiggy cards, announces Collapsed, keeps Zomato card visible
        composeRule.onNodeWithTag(OffersTestTags.merchantHeader("swiggy")).performClick()
        waitUntilState { "swiggy" in viewModel.uiState.value.collapsedMerchantKeys }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.merchantHeader("swiggy"))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onNodeWithTag(OffersTestTags.couponCard("swiggy-1")).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("zomato-1")).assertIsDisplayed()

        // Expand Swiggy back -> cards reappear
        composeRule.onNodeWithTag(OffersTestTags.merchantHeader("swiggy")).performClick()
        waitUntilState { "swiggy" !in viewModel.uiState.value.collapsedMerchantKeys }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.couponCard("swiggy-1")).assertIsDisplayed()

        // Card actions work identically in By merchant view: copy, bookmark, mark used
        composeRule.onNodeWithTag(OffersTestTags.copyPill("swiggy-1")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Copied SWIGGY1").assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.bookmarkButton("swiggy-1")).performClick()
        waitUntilState { viewModel.uiState.value.savedCount == 1 }

        composeRule.onNodeWithTag(OffersTestTags.markUsedButton("swiggy-1")).performClick()
        waitUntilState { viewModel.uiState.value.usedCount == 1 }
    }

    @Test
    fun `brand filter sheet renders per-brand offer counts and preserves radio-group accessibility semantics`() {
        composeRule.setContent {
            MySmsTheme {
                OffersBrandFilterSheet(
                    brands =
                        listOf(
                            OfferBrandOption(normalizedKey = "swiggy", displayName = "Swiggy", offerCount = 4),
                            OfferBrandOption(normalizedKey = "zomato", displayName = "Zomato", offerCount = 1),
                        ),
                    selectedBrand = "swiggy",
                    onSelectBrand = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        composeRule
            .onNodeWithTag("offers_brand_filter_options_group")
            .assert(selectableGroupMatcher)

        composeRule
            .onNode(
                hasTestTag(OffersTestTags.brandFilterChip("swiggy")) and hasAnyAncestor(selectableGroupMatcher),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNode(
                hasTestTag(OffersTestTags.brandFilterChip("zomato")) and hasAnyAncestor(selectableGroupMatcher),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)

        composeRule
            .onNodeWithTag(OffersTestTags.brandFilterCountBadge("swiggy"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasContentDescription("4 offers"))
        composeRule
            .onNodeWithTag(OffersTestTags.brandFilterCountBadge("zomato"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasContentDescription("1 offer"))

        val swiggyChipNode = composeRule.onNodeWithTag(OffersTestTags.brandFilterChip("swiggy")).fetchSemanticsNode()
        val swiggyChipTexts =
            swiggyChipNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        val swiggyChipCds = swiggyChipNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertFalse("Merged Swiggy chip must not expose raw duplicate count text: $swiggyChipTexts", "4" in swiggyChipTexts)
        assertTrue("Merged Swiggy chip should announce plural count: $swiggyChipCds", swiggyChipCds.any { "4 offers" in it })

        val zomatoChipNode = composeRule.onNodeWithTag(OffersTestTags.brandFilterChip("zomato")).fetchSemanticsNode()
        val zomatoChipTexts =
            zomatoChipNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        val zomatoChipCds = zomatoChipNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertFalse("Merged Zomato chip must not expose raw duplicate count text: $zomatoChipTexts", "1" in zomatoChipTexts)
        assertTrue("Merged Zomato chip should announce plural count: $zomatoChipCds", zomatoChipCds.any { "1 offer" in it })
    }

    @Test
    fun `merchant group header reflows without clipping at 200 percent font scale on 320dp width`() {
        val state = longMerchantReflowState(nowMillis = nowMillis, expiryMillis = inFiveDaysMillis)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OffersScreen(
                            state = state,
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
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val headerNode = composeRule.onNodeWithTag(OffersTestTags.merchantHeader("coffee"))
        headerNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val headerBounds = headerNode.getUnclippedBoundsInRoot()
        val badgeBounds =
            composeRule
                .onNodeWithTag(OffersTestTags.merchantCountBadge("coffee"), useUnmergedTree = true)
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Count badge right edge (${badgeBounds.right}) must fit within header bounds (${headerBounds.right})",
            badgeBounds.right <= headerBounds.right + 1.dp,
        )
        assertTrue(
            "Header height (${headerBounds.bottom - headerBounds.top}) should scale cleanly at 200% font scale",
            (headerBounds.bottom - headerBounds.top) >= 68.dp,
        )
    }

    private fun mountOffersRoute(): OffersViewModel {
        val viewModel =
            OffersViewModel(
                extractedOfferDao = database.extractedOfferDao(),
                clockMillis = { nowMillis },
                zoneId = { ZoneOffset.UTC },
                bookmarkStore = InMemoryOfferBookmarkStore(),
            )
        composeRule.setContent {
            MySmsTheme {
                OffersRoute(
                    onBackClick = {},
                    onOpenSourceSms = { _, _ -> },
                    viewModel = viewModel,
                )
            }
        }
        waitUntilState {
            !viewModel.uiState.value.isLoading &&
                viewModel.uiState.value.visibleOffers
                    .isNotEmpty()
        }
        composeRule.waitForIdle()
        return viewModel
    }

    private fun seedSampleOffers() {
        runBlocking {
            val entities =
                listOf(
                    offerEntity(
                        offerId = "swiggy-1",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SWIGGY1",
                        discountSummary = "50% off food",
                        expiryEpochMillis = inFiveDaysMillis,
                        status = ExtractedOfferStatus.ACTIVE,
                    ),
                    offerEntity(
                        offerId = "swiggy-2",
                        merchantNormalized = "swiggy",
                        merchantDisplayName = "Swiggy",
                        couponCode = "SWIGGY2",
                        discountSummary = "30% off dining",
                        expiryEpochMillis = inFiveDaysMillis,
                        status = ExtractedOfferStatus.ACTIVE,
                    ),
                    offerEntity(
                        offerId = "zomato-1",
                        merchantNormalized = "zomato",
                        merchantDisplayName = "Zomato",
                        couponCode = "ZOM50",
                        discountSummary = "Rs 50 off food",
                        expiryEpochMillis = inFiveDaysMillis,
                        status = ExtractedOfferStatus.ACTIVE,
                    ),
                )
            database.passbookDao().upsertSmsMessages(
                entities.map { entity ->
                    SmsMessageMetaEntity(
                        smsId = entity.sourceSmsId,
                        senderAddress = entity.senderAddress,
                        previewBody = entity.sourceBodyPreview,
                        timestampEpochMillis = entity.receivedAtEpochMillis,
                        simSlot = 0,
                        category = "PROMOTIONS",
                        createdAt = nowMillis,
                        updatedAt = nowMillis,
                    )
                },
            )
            database.extractedOfferDao().upsertAll(entities)
        }
    }

    @Suppress("LongParameterList")
    private fun offerEntity(
        offerId: String,
        merchantNormalized: String,
        merchantDisplayName: String,
        couponCode: String,
        discountSummary: String,
        expiryEpochMillis: Long?,
        status: String,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = "AD-${merchantNormalized.uppercase(Locale.ROOT)}",
            merchantNormalized = merchantNormalized,
            merchantDisplayName = merchantDisplayName,
            couponCode = couponCode,
            discountSummary = discountSummary,
            expiryEpochMillis = expiryEpochMillis,
            status = status,
            sourceBodyPreview = "$discountSummary. Use $couponCode",
            receivedAtEpochMillis = nowMillis - 10_000L,
            confidence = 0.90f,
            createdAtEpochMillis = nowMillis - 10_000L,
            updatedAtEpochMillis = nowMillis - 10_000L,
        )

    private fun waitUntilState(predicate: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            ShadowLooper.idleMainLooper()
            predicate()
        }
    }
}

private fun longMerchantReflowState(
    nowMillis: Long,
    expiryMillis: Long,
): OffersUiState {
    val longMerchant = "Super Long Neighborhood Coffee Roasters & Bakery"
    val offer =
        OfferCardItem(
            offerId = "long-1",
            sourceSmsId = "sms:long-1",
            senderAddress = "AD-COFFEE",
            merchantNormalized = "coffee",
            merchantDisplayName = longMerchant,
            merchantInitial = "S",
            couponCode = "BREW20",
            discountSummary = "20% off",
            expiryEpochMillis = expiryMillis,
            expiryLabel = "Expires in 5d",
            isExpiringTonight = false,
            isExpiringSoon = false,
            isUsed = false,
            sourceBodyPreview = "20% off with BREW20",
            receivedAtEpochMillis = nowMillis - 10_000L,
        )
    return OffersUiState(
        isLoading = false,
        visibleOffers = listOf(offer),
        viewMode = OffersViewMode.BY_MERCHANT,
        merchantGroups =
            listOf(
                OfferMerchantGroup(
                    merchantKey = "coffee",
                    displayName = longMerchant,
                    merchantInitial = "S",
                    offers = listOf(offer),
                    isExpanded = true,
                ),
            ),
    )
}
