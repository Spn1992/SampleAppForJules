package com.mysmsapp.privatesms.feature.offers

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveD4OffersRadioGroupA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun brandFilterSheet_exposesSelectableGroupForBrandRadioOptions() {
        composeRule.setContent {
            MySmsTheme {
                OffersBrandFilterSheet(
                    brands =
                        listOf(
                            OfferBrandOption(normalizedKey = "swiggy", displayName = "Swiggy"),
                            OfferBrandOption(normalizedKey = "zomato", displayName = "Zomato"),
                        ),
                    selectedBrand = "swiggy",
                    onSelectBrand = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("offers_brand_filter_options_group")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup))
    }

    @Test
    fun offersFilterRow_exposesSelectableGroupAndRadioButtonRoles() {
        composeRule.setContent {
            var selectedFilter by remember { mutableStateOf(OfferFilterTab.ALL_ACTIVE) }
            MySmsTheme {
                OffersScreen(
                    state =
                        OffersUiState(
                            isLoading = false,
                            selectedFilter = selectedFilter,
                        ),
                    onBackClick = {},
                    onQueryChange = {},
                    onSelectFilter = { selectedFilter = it },
                    onSelectBrand = {},
                    onSelectCategory = {},
                    onSelectOffer = {},
                    onCopyCode = {},
                    onMarkAsUsed = {},
                    onMarkAsActive = {},
                    onToggleBookmark = {},
                    onDismissOffer = {},
                    onUndoStatusChange = { _, _ -> },
                    onUndoBookmarkRemoval = {},
                    onShareOffer = {},
                    onOpenSourceSms = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)
        listOf(
            OffersTestTags.FILTER_ALL_ACTIVE,
            OffersTestTags.FILTER_EXPIRING_SOON,
            OffersTestTags.FILTER_SAVED,
            OffersTestTags.FILTER_USED,
        ).forEach { tag ->
            composeRule
                .onNode(hasTestTag(tag) and hasAnyAncestor(selectableGroupMatcher))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        }

        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertIsSelected()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_SAVED).assertIsNotSelected()

        composeRule.onNodeWithTag(OffersTestTags.FILTER_SAVED).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OffersTestTags.FILTER_SAVED).assertIsSelected()
        composeRule.onNodeWithTag(OffersTestTags.FILTER_ALL_ACTIVE).assertIsNotSelected()
    }

    @Test
    fun offersSecondaryFilterRow_keepsBrandTriggerOutsideSelectableGroupWithButtonRole() {
        var brandPickerOpened = false
        composeRule.setContent {
            var selectedCategory by remember { mutableStateOf<OfferCategory?>(OfferCategory.FOOD_AND_DINING) }
            MySmsTheme {
                OffersSecondaryFilterRow(
                    brands =
                        listOf(
                            OfferBrandOption(normalizedKey = "swiggy", displayName = "Swiggy"),
                        ),
                    selectedBrand = null,
                    onOpenBrandPicker = { brandPickerOpened = true },
                    categories = listOf(OfferCategory.FOOD_AND_DINING, OfferCategory.TRAVEL),
                    selectedCategory = selectedCategory,
                    onSelectCategory = { selectedCategory = it },
                )
            }
        }
        composeRule.waitForIdle()

        val selectableGroupMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup)

        // Category chips are inside SelectableGroup with Role.RadioButton
        composeRule
            .onNode(
                hasTestTag(OffersTestTags.categoryFilterChip(OfferCategory.FOOD_AND_DINING)) and
                    hasAnyAncestor(selectableGroupMatcher),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
        composeRule
            .onNode(
                hasTestTag(OffersTestTags.categoryFilterChip(OfferCategory.TRAVEL)) and
                    hasAnyAncestor(selectableGroupMatcher),
            ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsNotSelected()

        // Brand trigger sits outside SelectableGroup with Role.Button
        composeRule
            .onNodeWithTag(OffersTestTags.BRAND_FILTER_CHIP)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        composeRule.waitForIdle()
        assertTrue(brandPickerOpened)

        composeRule
            .onNode(hasTestTag(OffersTestTags.BRAND_FILTER_CHIP) and hasAnyAncestor(selectableGroupMatcher))
            .assertDoesNotExist()
    }
}
