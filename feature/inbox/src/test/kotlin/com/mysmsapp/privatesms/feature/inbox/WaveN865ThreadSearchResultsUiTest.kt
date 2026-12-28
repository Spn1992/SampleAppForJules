package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN865ThreadSearchResultsUiTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(ComponentName(appContext, ComponentActivity::class.java).className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Suppress("LongMethod")
    @Test
    fun `search top bar exposes list toggle 48dp touch targets TalkBack labels polite counter and FlowWrap chips`() {
        var isListView by mutableStateOf(false)
        var filterState by mutableStateOf(ThreadSearchFilterState())
        var customPickerOpened = false

        composeRule.setContent {
            MySmsTheme {
                ConversationThreadSearchTopBar(
                    query = "invoice",
                    matchCount = 4,
                    activeMatchIndex = 1,
                    hasMoreOlderMessages = false,
                    isLoadingOlderMessages = false,
                    onQueryChange = {},
                    onCloseClick = {},
                    onPreviousMatchClick = {},
                    onNextMatchClick = {},
                    onLoadOlderClick = {},
                    isListView = isListView,
                    onToggleListView = { isListView = !isListView },
                    filterState = filterState,
                    isGroupMmsThread = true,
                    groupParticipants =
                        listOf(
                            GroupParticipantUiModel(address = "+15551112222", displayName = "Alice Smith"),
                            GroupParticipantUiModel(address = "+15553334444", displayName = "Bob Jones"),
                        ),
                    onSelectSenderFilter = { filterState = filterState.copy(senderFilter = it) },
                    onSelectDateRangePreset = { filterState = filterState.copy(dateRangePreset = it) },
                    onOpenCustomDateRangePicker = { customPickerOpened = true },
                )
            }
        }

        composeRule
            .onNodeWithTag("conversation_thread_search_list_toggle")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Show search results as list")
            .performClick()

        composeRule.waitForIdle()
        assertTrue(isListView)
        composeRule
            .onNodeWithTag("conversation_thread_search_list_toggle")
            .assertContentDescriptionContains("Show in conversation")

        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag("conversation_thread_search_sender_me")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Filter sender: From me")
            .performClick()
        assertEquals(ThreadSearchSenderFilter.FromMe, filterState.senderFilter)

        composeRule
            .onNodeWithTag("conversation_thread_search_sender_participant_0")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Filter sender: Alice")
            .performClick()
        assertEquals(
            ThreadSearchSenderFilter.Participant(address = "+15551112222", displayLabel = "Alice"),
            filterState.senderFilter,
        )

        composeRule
            .onNodeWithTag("conversation_thread_search_date_last_30_days")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Filter date: Last 30d")
            .performClick()
        assertEquals(ThreadSearchDateRangePreset.LAST_30_DAYS, filterState.dateRangePreset)

        composeRule
            .onNodeWithTag("conversation_thread_search_date_custom")
            .assertIsDisplayed()
            .performClick()
        assertTrue(customPickerOpened)
    }

    @Suppress("LongMethod")
    @Test
    fun `results list renders resolved sender timestamp snippet and tap exits list and preserves Search older banner`() {
        var selectedMessageId: String? = null
        var continuedSearch = false
        var isListView by mutableStateOf(true)
        val results =
            listOf(
                ThreadSearchResultItem(
                    messageId = "sms:1",
                    timestampEpochMs = 1_766_500_000_000L,
                    snippet = "Please review the invoice attached today",
                    senderAddress = "+15551112222",
                    isOutbound = false,
                ),
                ThreadSearchResultItem(
                    messageId = "sms:2",
                    timestampEpochMs = 1_766_500_060_000L,
                    snippet = "Sent the invoice confirmation back",
                    senderAddress = "+15551112222",
                    isOutbound = true,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    ConversationThreadSearchTopBar(
                        query = "invoice",
                        matchCount = results.size,
                        activeMatchIndex = 1,
                        hasMoreOlderMessages = true,
                        isLoadingOlderMessages = false,
                        onQueryChange = {},
                        onCloseClick = {},
                        onPreviousMatchClick = {},
                        onNextMatchClick = {},
                        onLoadOlderClick = {},
                        isFullHistorySearchSupported = true,
                        isSearchTruncated = true,
                        onContinueSearchClick = { continuedSearch = true },
                        isListView = isListView,
                        onToggleListView = { isListView = !isListView },
                    )
                    if (isListView) {
                        ConversationThreadSearchResultsList(
                            query = "invoice",
                            results = results,
                            senderDisplayNamesByAddress = mapOf("+15551112222" to "Alice Smith"),
                            fallbackContactName = "Alice Smith",
                            hasActiveFilters = false,
                            isSearchingFullHistory = false,
                            onSelectResult = { id ->
                                selectedMessageId = id
                                isListView = false
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("conversation_thread_search_truncated").assertIsDisplayed()
        composeRule.onNodeWithTag("conversation_thread_search_continue").assertIsDisplayed().performClick()
        assertTrue(continuedSearch)

        composeRule.onNodeWithTag("conversation_thread_search_results_list").assertIsDisplayed()
        composeRule.onNodeWithText("Alice Smith", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Me", substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("conversation_thread_search_result_sms:1")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitForIdle()
        assertEquals("sms:1", selectedMessageId)
        assertFalse(isListView)
    }
}
