package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PrivateSmsThreadSearchTopBarTest {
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

    @Composable
    private fun SampleThreadSearchTopBar(
        query: String,
        matchCount: Int,
        activeMatchIndex: Int,
        onQueryChange: (String) -> Unit,
        onNextMatchClick: () -> Unit,
        isSearching: Boolean = false,
    ) {
        PrivateSmsThreadSearchTopBar(
            query = query,
            matchCount = matchCount,
            activeMatchIndex = activeMatchIndex,
            onQueryChange = onQueryChange,
            onCloseClick = {},
            onPreviousMatchClick = {},
            onNextMatchClick = onNextMatchClick,
            searchLabel = "Search in thread",
            closeContentDescription = "Close search",
            clearContentDescription = "Clear search",
            previousMatchContentDescription = "Previous match",
            nextMatchContentDescription = "Next match",
            barTestTag = "test_search_bar",
            closeTestTag = "test_search_close",
            inputTestTag = "test_search_input",
            clearTestTag = "test_search_clear",
            counterTestTag = "test_search_counter",
            previousTestTag = "test_search_prev",
            nextTestTag = "test_search_next",
            isSearching = isSearching,
            extraTrailingActions = {
                Button(
                    onClick = {},
                    modifier = Modifier.testTag("test_extra_action"),
                ) {
                    Text("Extra")
                }
            },
            bottomContent = {
                Text(
                    text = "Bottom slot",
                    modifier = Modifier.testTag("test_bottom_slot"),
                )
            },
        )
    }

    @Test
    fun `requests initial focus on mount and wires IME Search action safely`() {
        var query by mutableStateOf("invoice")
        var matchCount by mutableIntStateOf(3)
        var activeMatchIndex by mutableIntStateOf(0)
        var nextClicks = 0

        composeRule.setContent {
            MySmsTheme {
                SampleThreadSearchTopBar(
                    query = query,
                    matchCount = matchCount,
                    activeMatchIndex = activeMatchIndex,
                    onQueryChange = { query = it },
                    onNextMatchClick = {
                        nextClicks += 1
                        activeMatchIndex = (activeMatchIndex + 1) % matchCount
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("test_search_input").assertIsDisplayed().assertIsFocused()
        composeRule.onNodeWithTag("test_extra_action").assertIsDisplayed()
        composeRule.onNodeWithTag("test_bottom_slot").assertIsDisplayed()

        composeRule
            .onNodeWithTag("test_search_counter")
            .assertIsDisplayed()
            .assertTextEquals("1 / 3")
            .assertContentDescriptionEquals("Match 1 of 3")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("test_search_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, nextClicks)
        composeRule
            .onNodeWithTag("test_search_counter")
            .assertTextEquals("2 / 3")
            .assertContentDescriptionEquals("Match 2 of 3")

        matchCount = 0
        activeMatchIndex = -1
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("test_search_counter")
            .assertIsDisplayed()
            .assertTextEquals("0 / 0")
            .assertContentDescriptionEquals("No matches")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("test_search_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, nextClicks)
    }

    @Test
    fun `isSearching hides stale counter shows loading indicator and disables match navigation`() {
        var isSearching by mutableStateOf(true)
        var nextClicks = 0

        composeRule.setContent {
            MySmsTheme {
                SampleThreadSearchTopBar(
                    query = "invoice",
                    matchCount = 3,
                    activeMatchIndex = 1,
                    onQueryChange = {},
                    onNextMatchClick = { nextClicks += 1 },
                    isSearching = isSearching,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("test_search_counter").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Searching").assertIsDisplayed()
        composeRule.onNodeWithTag("test_search_prev").assertIsNotEnabled()
        composeRule.onNodeWithTag("test_search_next").assertIsNotEnabled()

        composeRule.onNodeWithTag("test_search_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(0, nextClicks)

        isSearching = false
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Searching").assertDoesNotExist()
        composeRule.onNodeWithTag("test_search_counter").assertIsDisplayed().assertTextEquals("2 / 3")
        composeRule.onNodeWithTag("test_search_prev").assertIsEnabled()
        composeRule.onNodeWithTag("test_search_next").assertIsEnabled()

        composeRule.onNodeWithTag("test_search_input").performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, nextClicks)
    }
}
