package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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

    @Suppress("LongMethod")
    @Test
    fun `search top bar reflows at 320dp width and 200 percent font scale without crushing input or controls`() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationThreadSearchTopBar(
                            query = "invoice",
                            matchCount = 14,
                            activeMatchIndex = 1,
                            hasMoreOlderMessages = false,
                            isLoadingOlderMessages = false,
                            onQueryChange = {},
                            onCloseClick = {},
                            onPreviousMatchClick = {},
                            onNextMatchClick = {},
                            onLoadOlderClick = {},
                            onJumpToDateClick = {},
                            isListView = false,
                            onToggleListView = {},
                        )
                    }
                }
            }
        }

        val inputNode =
            composeRule
                .onNodeWithTag("conversation_thread_search_input")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(180.dp)
                .assertHeightIsAtLeast(48.dp)
        val inputBounds = inputNode.getUnclippedBoundsInRoot()

        val controlTags =
            listOf(
                "conversation_thread_search_close",
                "conversation_thread_search_prev",
                "conversation_thread_search_next",
                "conversation_thread_search_list_toggle",
                "conversation_thread_search_date_jump",
            )
        controlTags.forEach { tag ->
            val bounds =
                composeRule
                    .onNodeWithTag(tag)
                    .assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
                    .getUnclippedBoundsInRoot()
            assertTrue("Expected $tag right (${bounds.right}) <= 321.dp", bounds.right <= 321.dp)
        }

        val prevBounds = composeRule.onNodeWithTag("conversation_thread_search_prev").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected action controls to wrap below search input at 320dp/2.0x (prev.top=${prevBounds.top}, input.bottom=${inputBounds.bottom})",
            prevBounds.top >= inputBounds.bottom - 1.dp,
        )

        val counterBounds =
            composeRule
                .onNodeWithTag("conversation_thread_search_counter")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .getUnclippedBoundsInRoot()
        assertTrue("Expected counter right (${counterBounds.right}) <= 321.dp", counterBounds.right <= 321.dp)
    }

    @Suppress("LongMethod")
    @Test
    fun `load older hint banner and empty results states expose polite live region semantics`() {
        var query by mutableStateOf("")
        var isSearchingFullHistory by mutableStateOf(false)
        var hasActiveFilters by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    ConversationThreadSearchTopBar(
                        query = query,
                        matchCount = 0,
                        activeMatchIndex = -1,
                        hasMoreOlderMessages = true,
                        isLoadingOlderMessages = false,
                        isFullHistorySearchSupported = false,
                        onQueryChange = {},
                        onCloseClick = {},
                        onPreviousMatchClick = {},
                        onNextMatchClick = {},
                        onLoadOlderClick = {},
                    )
                    ConversationThreadSearchResultsList(
                        query = query,
                        results = emptyList(),
                        senderDisplayNamesByAddress = emptyMap(),
                        fallbackContactName = "Alice Smith",
                        hasActiveFilters = hasActiveFilters,
                        isSearchingFullHistory = isSearchingFullHistory,
                        onSelectResult = {},
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        composeRule
            .onNodeWithText("Searching loaded messages")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_thread_search_load_older")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule
            .onNodeWithText("Type a keyword to search this conversation")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        query = "invoice"
        isSearchingFullHistory = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("Searching conversation history…")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        isSearchingFullHistory = false
        hasActiveFilters = true
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("No matching messages for the selected filters")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        hasActiveFilters = false
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("No matching messages found")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Suppress("LongMethod")
    @Test
    fun `blank query with active filters shows counter respects scanning precedence and renders 48dp Clear filters CTA`() {
        var filterState by mutableStateOf(ThreadSearchFilterState(senderFilter = ThreadSearchSenderFilter.FromMe))
        var isSearchingFullHistory by mutableStateOf(true)
        var clearFiltersClicks = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    ConversationThreadSearchTopBar(
                        query = "",
                        matchCount = 2,
                        activeMatchIndex = 0,
                        hasMoreOlderMessages = false,
                        isLoadingOlderMessages = false,
                        onQueryChange = {},
                        onCloseClick = {},
                        onPreviousMatchClick = {},
                        onNextMatchClick = {},
                        onLoadOlderClick = {},
                        filterState = filterState,
                    )
                    ConversationThreadSearchResultsList(
                        query = "",
                        results = emptyList(),
                        senderDisplayNamesByAddress = emptyMap(),
                        fallbackContactName = "Alice Smith",
                        hasActiveFilters = filterState.hasActiveFilters,
                        isSearchingFullHistory = isSearchingFullHistory,
                        onSelectResult = {},
                        onClearFilters = {
                            clearFiltersClicks++
                            filterState = ThreadSearchFilterState()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Counter is visible on blank query when filters are active
        composeRule
            .onNodeWithTag("conversation_thread_search_counter")
            .assertIsDisplayed()
        composeRule.onNodeWithText("1 / 2").assertIsDisplayed()

        // Scanning status takes precedence over keyword prompt and filtered empty state even when query is blank
        composeRule
            .onNodeWithText("Searching conversation history…")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Filtered empty state appears on blank query once scanning finishes, with 48dp Clear filters CTA
        isSearchingFullHistory = false
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText("No matching messages for the selected filters")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag("conversation_thread_search_clear_filters")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, clearFiltersClicks)
        assertFalse(filterState.hasActiveFilters)
        composeRule
            .onNodeWithText("Type a keyword to search this conversation")
            .assertIsDisplayed()
    }

    @Test
    fun `result row exposes button role onClickLabel and reflows sender and timestamp at 320dp and 2x font`() {
        val longSender = "Dr. Alexandra Montgomery-Wellington"
        val results =
            listOf(
                ThreadSearchResultItem(
                    messageId = "sms:1",
                    timestampEpochMs = 1_766_500_000_000L,
                    snippet = "Please review the invoice attached today",
                    senderAddress = "+15551112222",
                    isOutbound = false,
                ),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        ConversationThreadSearchResultsList(
                            query = "invoice",
                            results = results,
                            senderDisplayNamesByAddress = mapOf("+15551112222" to longSender),
                            fallbackContactName = longSender,
                            hasActiveFilters = false,
                            isSearchingFullHistory = false,
                            onSelectResult = {},
                        )
                    }
                }
            }
        }

        val rowNode =
            composeRule
                .onNodeWithTag("conversation_thread_search_result_sms:1")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(
                    SemanticsMatcher("OnClick label is Jump to message") { node ->
                        node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == "Jump to message"
                    },
                )
        val rowBounds = rowNode.getUnclippedBoundsInRoot()
        assertTrue("Expected row right (${rowBounds.right}) <= 321.dp", rowBounds.right <= 321.dp)

        val senderNode = composeRule.onNodeWithText(longSender, useUnmergedTree = true).assertIsDisplayed()
        val senderBounds = senderNode.getUnclippedBoundsInRoot()
        assertTrue("Expected sender right (${senderBounds.right}) <= 321.dp", senderBounds.right <= 321.dp)
        assertNoTextOverflow(senderNode)

        val timestampNode = composeRule.onNodeWithText("2025", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val timestampBounds = timestampNode.getUnclippedBoundsInRoot()
        assertTrue("Expected timestamp right (${timestampBounds.right}) <= 321.dp", timestampBounds.right <= 321.dp)
        assertTrue(
            "Expected timestamp to reflow below long sender (timestamp.top=${timestampBounds.top}, sender.bottom=${senderBounds.bottom})",
            timestampBounds.top >= senderBounds.bottom - 1.dp,
        )
        assertNoTextOverflow(timestampNode)
    }

    private fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        assertTrue("Expected text layout result action", action.action?.invoke(layouts) == true)
        assertTrue("Expected at least one TextLayoutResult", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse(
            "Expected zero vertical overflow (size=${layout.size}, lines=${layout.lineCount}, text='${layout.layoutInput.text}')",
            layout.didOverflowHeight,
        )
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected line $line not to be ellipsized", layout.isLineEllipsized(line))
            val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue(
                "Expected line $line width ($lineWidth) to fit within layout width (${layout.size.width})",
                lineWidth <= layout.size.width + 1f,
            )
        }
    }
}
