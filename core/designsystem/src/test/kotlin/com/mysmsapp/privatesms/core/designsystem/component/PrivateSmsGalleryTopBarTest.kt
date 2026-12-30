package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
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
class PrivateSmsGalleryTopBarTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `PrivateSmsGalleryTopBar enforces 48dp touch targets, heading title, search expand, and extra trailing action`() {
        var backClicks = 0
        var selectClicks = 0
        var searchExpanded by mutableStateOf(false)
        var searchQuery by mutableStateOf("")

        composeRule.setContent {
            val focusRequester = remember { FocusRequester() }
            MySmsTheme {
                PrivateSmsGalleryTopBar(
                    title = "Media, links, and files",
                    subtitle = "Priya",
                    isSearchExpanded = searchExpanded,
                    searchQuery = searchQuery,
                    searchFocusRequester = focusRequester,
                    onBackClick = { backClicks += 1 },
                    onToggleSearch = { searchExpanded = !searchExpanded },
                    onSearchQueryChange = { searchQuery = it },
                    onClearSearchQuery = { searchQuery = "" },
                    subtitleMaxLines = 1,
                    subtitleOverflow = TextOverflow.Ellipsis,
                    backButtonTestTag = "gallery_back",
                    searchToggleTestTag = "gallery_search_toggle",
                    searchFieldTestTag = "gallery_search_field",
                    searchClearTestTag = "gallery_search_clear",
                    extraTrailingActions = {
                        TextButton(
                            onClick = { selectClicks += 1 },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("gallery_select"),
                        ) {
                            Text("Select")
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        assertGalleryTopBarControlsAndSearch(
            getSearchQuery = { searchQuery },
            getBackClicks = { backClicks },
            getSelectClicks = { selectClicks },
        )
    }

    private fun assertGalleryTopBarControlsAndSearch(
        getSearchQuery: () -> String,
        getBackClicks: () -> Int,
        getSelectClicks: () -> Int,
    ) {
        composeRule
            .onNodeWithText("Media, links, and files")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Priya").assertIsDisplayed()

        composeRule
            .onNodeWithTag("gallery_back")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("gallery_select")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithTag("gallery_search_toggle")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("gallery_search_field").assertIsDisplayed().performTextInput("receipt")
        composeRule.waitForIdle()
        assertEquals("receipt", getSearchQuery())

        composeRule.onNodeWithTag("gallery_search_clear").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("", getSearchQuery())
        assertEquals(1, getBackClicks())
        assertEquals(1, getSelectClicks())
    }

    @Test
    fun `PrivateSmsGalleryTopBar hides trailing actions and search field while loading`() {
        composeRule.setContent {
            val focusRequester = remember { FocusRequester() }
            MySmsTheme {
                PrivateSmsGalleryTopBar(
                    title = "Media, links, and files",
                    subtitle = "Priya",
                    isLoading = true,
                    isSearchExpanded = true,
                    searchQuery = "abc",
                    searchFocusRequester = focusRequester,
                    onBackClick = {},
                    onToggleSearch = {},
                    onSearchQueryChange = {},
                    onClearSearchQuery = {},
                    backButtonTestTag = "gallery_back",
                    searchToggleTestTag = "gallery_search_toggle",
                    searchFieldTestTag = "gallery_search_field",
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("gallery_back").assertIsDisplayed()
        composeRule.onNodeWithTag("gallery_search_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("gallery_search_field").assertDoesNotExist()
    }

    @Test
    fun `AccessibleListEmptyState supports optional null title and isolates Polite liveRegion from actionContent`() {
        var clearClicks = 0

        composeRule.setContent {
            MySmsTheme {
                AccessibleListEmptyState(
                    icon = Icons.Outlined.Search,
                    title = null,
                    message = "No matching items for the current search or filter.",
                    iconSize = 40.dp,
                    messageStyle = MaterialTheme.typography.bodyMedium,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("gallery_filtered_empty"),
                    actionContent = {
                        PrivateSmsOutlinedButton(
                            onClick = { clearClicks += 1 },
                            modifier = Modifier.testTag("gallery_clear_filters"),
                        ) {
                            Text("Clear filters")
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("gallery_filtered_empty")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("No matching items for the current search or filter.")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("gallery_clear_filters")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()

        assertEquals(1, clearClicks)
    }

    @Test
    fun `AccessibleListEmptyState supports titleIsHeading false and statusModifier testTag`() {
        composeRule.setContent {
            MySmsTheme {
                AccessibleListEmptyState(
                    icon = Icons.Outlined.Search,
                    title = "No encrypted photos yet",
                    message = "Photos shared in this thread appear here.",
                    iconSize = 40.dp,
                    titleStyle = MaterialTheme.typography.titleMedium,
                    titleIsHeading = false,
                    messageStyle = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxSize(),
                    statusModifier = Modifier.testTag("gallery_empty_status"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("gallery_empty_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("No encrypted photos yet", substring = true)
            .assertTextContains("Photos shared in this thread appear here.", substring = true)
        composeRule
            .onNodeWithText("No encrypted photos yet", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }
}
