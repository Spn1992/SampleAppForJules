package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN634SearchActiveFilterChipA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun assertActionChipRemovalSemantics(
        testTag: String,
        expectedLabelFragment: String,
    ) {
        val node =
            composeRule
                .onNodeWithTag(testTag)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
                .fetchSemanticsNode()

        val onClickLabel =
            node.config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
                .orEmpty()
        assertTrue(
            "Expected custom remove onClick label containing '$expectedLabelFragment' for $testTag, was: '$onClickLabel'",
            onClickLabel.contains(expectedLabelFragment, ignoreCase = true),
        )
    }

    @Test
    fun activeFilterSummaryChips_exposeButtonRoleWithoutSelectedAndInvokeOnRemove() {
        var starredRemoved = 0
        var removedCategory: SmsCategory? = null
        var removedDirection: SearchDirectionFilter? = null
        var removedMedia: SearchMediaFilter? = null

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
                            directionFilter = SearchDirectionFilter.SENT,
                            mediaFilter = SearchMediaFilter.IMAGES,
                        ),
                    onToggleStarredOnly = { starredRemoved++ },
                    onToggleCategoryFilter = { removedCategory = it },
                    onSetDirectionFilter = { removedDirection = it },
                    onSetMediaFilter = { removedMedia = it },
                )
            }
        }
        composeRule.waitForIdle()

        assertActionChipRemovalSemantics("search_active_filter_starred", "Starred")
        assertActionChipRemovalSemantics("search_active_filter_category", "Transactions")
        assertActionChipRemovalSemantics("search_active_filter_direction", "Sent")
        assertActionChipRemovalSemantics("search_active_filter_media", "Images")

        composeRule.onNodeWithTag("search_active_filter_starred").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_active_filter_category").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_active_filter_direction").performScrollTo().performClick()
        composeRule.onNodeWithTag("search_active_filter_media").performScrollTo().performClick()

        assertEquals(1, starredRemoved)
        assertEquals(SmsCategory.TRANSACTIONS, removedCategory)
        assertEquals(SearchDirectionFilter.ANY, removedDirection)
        assertEquals(SearchMediaFilter.ANY, removedMedia)
    }

    @Test
    fun activeCustomFolderSummaryChip_exposesButtonRoleWithoutSelectedAndClearsFolder() {
        var clearedFolder = false

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters =
                        SearchFilterCriteria(
                            customFolderName = "Receipts",
                        ),
                    onSetCustomFolderFilter = { folder ->
                        if (folder == null) clearedFolder = true
                    },
                )
            }
        }
        composeRule.waitForIdle()

        assertActionChipRemovalSemantics("search_active_filter_custom_folder", "Receipts")

        composeRule.onNodeWithTag("search_active_filter_custom_folder").performClick()
        assertTrue("Expected custom folder filter removal callback to clear folder", clearedFolder)
    }
}
