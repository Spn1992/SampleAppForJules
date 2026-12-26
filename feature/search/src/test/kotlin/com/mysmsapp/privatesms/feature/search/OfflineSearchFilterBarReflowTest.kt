package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-xxhdpi")
class OfflineSearchFilterBarReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun compactFilterBar_wrapsAt100PercentAnd200PercentFontScaleOn320dpWidth() {
        var fontScale by mutableStateOf(1.0f)
        val filters =
            SearchFilterCriteria(
                starredOnly = true,
                category = SmsCategory.TRANSACTIONS,
                directionFilter = SearchDirectionFilter.RECEIVED,
                mediaFilter = SearchMediaFilter.ATTACHMENTS,
            )
        val callbacks =
            OfflineSearchFilterCallbacks(
                onToggleCategoryFilter = {},
                onToggleStarredOnly = {},
                onSetDirectionFilter = {},
                onSetMediaFilter = {},
                onClearFilters = {},
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp).testTag("search_filter_bar_container")) {
                        OfflineSearchCompactFilterBar(
                            filters = filters,
                            callbacks = callbacks,
                            onOpenFiltersSheet = {},
                            canSaveCurrentSearch = true,
                            isCurrentSearchSaved = false,
                            onSaveCurrentSearch = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFilterBarWrapped("320dp/1.0x")

        fontScale = 2.0f
        composeRule.waitForIdle()
        assertFilterBarWrapped("320dp/2.0x")
    }

    private fun assertFilterBarWrapped(caseLabel: String) {
        composeRule.onNodeWithTag("offline_search_filters_row").assertIsDisplayed()
        val container = composeRule.onNodeWithTag("search_filter_bar_container").fetchSemanticsNode().boundsInRoot
        val tags =
            listOf(
                "search_filters_trigger",
                "search_save_preset_button",
                "search_active_filter_starred",
                "search_active_filter_category",
                "search_active_filter_direction",
                "search_active_filter_media",
                "search_clear_filters_button",
            )
        val boundsList =
            tags.map { tag ->
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            }
        boundsList.forEachIndexed { index, bounds ->
            assertTrue(
                "Expected ${tags[index]} within 320dp container ($bounds vs $container) at $caseLabel",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        val minBottom = boundsList.minOf { it.bottom }
        val maxTop = boundsList.maxOf { it.top }
        assertTrue("Expected filter bar chips to wrap onto multiple lines at $caseLabel", maxTop >= minBottom - 1f)
    }
}
