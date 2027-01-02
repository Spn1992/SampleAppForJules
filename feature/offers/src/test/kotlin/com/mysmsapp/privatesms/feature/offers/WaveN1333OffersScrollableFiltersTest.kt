package com.mysmsapp.privatesms.feature.offers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1333OffersScrollableFiltersTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun loadingState_showsPlaceholderDirectlyUnderTopBarWithoutSearchOrFilters() {
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = true,
                            availableBrands = listOf(OfferBrandOption("swiggy", "Swiggy", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING),
                            errorMessage = "Transient error",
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithText("Loading offers...").assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
    }

    @Test
    fun populatedGrid_scrollsSearchFiltersAndErrorBannerOffScreen() {
        val offers = (1..16).map { index -> sampleOffer("offer-$index", "Brand $index") }
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = offers,
                            availableBrands = listOf(OfferBrandOption("brand1", "Brand 1", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING, OfferCategory.TRAVEL),
                            errorMessage = "Could not sync latest alerts.",
                            activeCount = offers.size,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertIsDisplayed()

        composeRule
            .onNodeWithTag(OffersTestTags.COUPONS_GRID)
            .performScrollToNode(hasTestTag(OffersTestTags.couponCard("offer-16")))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.couponCard("offer-16")).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.ERROR_BANNER).assertDoesNotExist()
    }

    @Test
    fun secondaryFilters_startCollapsed_expandInOneTap_andSurviveStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(sampleOffer("offer-1", "Swiggy")),
                            availableBrands = listOf(OfferBrandOption("swiggy", "Swiggy", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING, OfferCategory.TRAVEL),
                            activeCount = 1,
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
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertSecondaryFiltersToggleState(
            expectedState = "Collapsed",
            expectedActionLabel = "Show brand and category filters",
        )
        composeRule
            .onNodeWithTag(OffersTestTags.SORT_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).performClick()
        composeRule.waitForIdle()

        assertSecondaryFiltersToggleState(
            expectedState = "Expanded",
            expectedActionLabel = "Hide brand and category filters",
        )
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.BRAND_FILTER_CHIP).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertIsDisplayed()
    }

    private fun assertSecondaryFiltersToggleState(
        expectedState: String,
        expectedActionLabel: String,
    ) {
        val toggleNode = composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE)
        toggleNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedState))
        assertEquals(
            expectedActionLabel,
            toggleNode.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
    }

    @Test
    fun secondaryFilters_showActiveCountBadgeAndAutoExpandWhenBrandOrCategoryActive() {
        var selectedBrand by mutableStateOf<String?>(null)
        var selectedCategory by mutableStateOf<OfferCategory?>(null)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            selectedBrand = selectedBrand,
                            selectedCategory = selectedCategory,
                            visibleOffers = listOf(sampleOffer("offer-1", "Swiggy")),
                            availableBrands = listOf(OfferBrandOption("swiggy", "Swiggy", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING, OfferCategory.TRAVEL),
                            activeCount = 1,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertDoesNotExist()

        // Activate a brand filter -> auto-expands and shows badge "1"
        selectedBrand = "swiggy"
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertIsDisplayed()
        composeRule
            .onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE)
            .fetchSemanticsNode()
            .assertVoiceLabelAndToggleSemantics()
        composeRule
            .onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()

        // Activate a category filter too -> shows badge "2"
        selectedCategory = OfferCategory.FOOD_AND_DINING
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

        // User can still manually collapse while keeping active filter badge visible
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule.onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun sortChip_staysVisibleOutsideFiltersDrawer_andNonDefaultSortDoesNotBadgeOrAutoExpandFilters() {
        var selectedSort by mutableStateOf(OfferSortOption.EXPIRING_SOONEST)
        var selectedBrand by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            selectedSort = selectedSort,
                            selectedBrand = selectedBrand,
                            visibleOffers = listOf(sampleOffer("offer-1", "Swiggy")),
                            availableBrands = listOf(OfferBrandOption("swiggy", "Swiggy", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING),
                            activeCount = 1,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed().assertIsNotSelected()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()

        selectedSort = OfferSortOption.NEWEST_RECEIVED
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertIsNotSelected()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithText("Sort: Newest received").assertIsDisplayed()

        selectedBrand = "swiggy"
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertIsSelected()
        composeRule.onNodeWithText("1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed().assertIsSelected()

        selectedBrand = null
        selectedSort = OfferSortOption.MERCHANT_AZ
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_BADGE, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertIsNotSelected()
        composeRule.onNodeWithTag(OffersTestTags.SORT_CHIP).assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithText("Sort: Merchant A–Z").assertIsDisplayed()
    }

    @Test
    fun sortChip_remainsVisibleWhenBrandsAndCategoriesAreEmpty() {
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            visibleOffers = listOf(sampleOffer("offer-1", "Swiggy")),
                            availableBrands = emptyList(),
                            availableCategories = emptyList(),
                            activeCount = 1,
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertDoesNotExist()
        composeRule.onNodeWithTag(OffersTestTags.CATEGORY_FILTERS_ROW).assertDoesNotExist()
        composeRule
            .onNodeWithTag(OffersTestTags.SORT_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun emptyAndLoadErrorStates_renderScrollableSearchAndFiltersAboveStateContent() {
        var hasLoadError by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            hasLoadError = hasLoadError,
                            query = "nomatch",
                            visibleOffers = emptyList(),
                            availableBrands = listOf(OfferBrandOption("swiggy", "Swiggy", 1)),
                            availableCategories = listOf(OfferCategory.FOOD_AND_DINING),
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.SECONDARY_FILTERS_TOGGLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.EMPTY_STATE).assertIsDisplayed()

        hasLoadError = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.SEARCH_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertIsDisplayed()
        composeRule.onNodeWithTag(OffersTestTags.LOAD_ERROR_STATE).assertIsDisplayed()
    }

    private fun sampleOffer(
        id: String,
        merchant: String,
    ): OfferCardItem =
        OfferCardItem(
            offerId = id,
            sourceSmsId = "sms-$id",
            senderAddress = "VM-${merchant.uppercase()}-P",
            merchantNormalized = merchant.lowercase().replace(" ", ""),
            merchantDisplayName = merchant,
            merchantInitial = merchant.first().uppercase(),
            couponCode = "SAVE20",
            discountSummary = "20% OFF",
            expiryEpochMillis = 1_765_000_000_000L,
            expiryLabel = "2 days left",
            isExpiringTonight = false,
            isExpiringSoon = true,
            isUsed = false,
            sourceBodyPreview = "Use SAVE20 for 20% off",
            receivedAtEpochMillis = 1_764_900_000_000L,
        )
}
