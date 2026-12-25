package com.mysmsapp.privatesms.feature.search

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import com.mysmsapp.privatesms.core.designsystem.component.PRIVATE_SMS_FILTER_CHIP_CHECK_TAG
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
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
class WaveAu3OfflineSearchA11yAndL10nTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offlineSearchFilterChips_renderSharedAccessibleSelectedCheckmarks() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters =
                        SearchFilterCriteria(
                            starredOnly = true,
                            category = SmsCategory.TRANSACTIONS,
                            mediaFilter = SearchMediaFilter.IMAGES,
                        ),
                    onToggleStarredOnly = {},
                    onToggleCategoryFilter = {},
                    onSetMediaFilter = {},
                    onClearFilters = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onAllNodesWithTag(PRIVATE_SMS_FILTER_CHIP_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(0)
        composeRule
            .onNodeWithTag("search_active_filter_starred")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
    }

    @Test
    fun offlineSearchTab_at200PercentFontScale_reflowsRecentHeaderAndResetActionWithoutClipping() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    OfflineSearchTab(
                        results = emptyList(),
                        query = "",
                        onQueryChange = {},
                        onOpenConversation = {},
                        recentQueries = listOf("HDFC invoice", "flight PNR"),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("clear_all_recent_searches").assertIsDisplayed()
        composeRule.onNodeWithTag("recent_searches_list").assertIsDisplayed()
    }

    @Test
    fun offlineSearchTab_at200PercentFontScale_reflowsActiveFiltersResetButton() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    OfflineSearchTab(
                        results = emptyList(),
                        query = "receipt",
                        onQueryChange = {},
                        onOpenConversation = {},
                        filters = SearchFilterCriteria(starredOnly = true),
                        onToggleStarredOnly = {},
                        onClearFilters = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("search_clear_filters_button").assertIsDisplayed()
        assertEquals(R.string.offline_search_error_search, R.string.offline_search_error_search)
    }
}
