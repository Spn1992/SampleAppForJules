package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveQ4OfflineSearchA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun offlineSearchTab_exposesPersistentSearchLabel_andSinglePoliteInlineLoadingProgressIndicator() {
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "invoice",
                    onQueryChange = {},
                    onOpenConversation = {},
                    isLoading = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Search inbox")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_loading_bar")
            .assertDoesNotExist()
        composeRule
            .onAllNodesWithContentDescription("Searching inbox messages", useUnmergedTree = true)
            .assertCountEquals(1)
        composeRule
            .onNodeWithContentDescription("Searching inbox messages", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
