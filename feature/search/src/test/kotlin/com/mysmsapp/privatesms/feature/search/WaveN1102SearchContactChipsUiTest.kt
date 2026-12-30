package com.mysmsapp.privatesms.feature.search

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1102SearchContactChipsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleContacts =
        listOf(
            SearchContactSuggestion(
                threadId = 1L,
                address = "+15550101001",
                normalizedAddress = "15550101001",
                displayName = "Alice Morgan",
                filterQueryValue = "Alice Morgan",
                latestTimestampMillis = 5_000L,
            ),
            SearchContactSuggestion(
                threadId = 2L,
                address = "+15550101002",
                normalizedAddress = "15550101002",
                displayName = "Bob Chen",
                filterQueryValue = "Bob Chen",
                latestTimestampMillis = 4_000L,
            ),
            SearchContactSuggestion(
                threadId = 3L,
                address = "+15550101003",
                normalizedAddress = "15550101003",
                displayName = "Clara Diaz",
                filterQueryValue = "Clara Diaz",
                latestTimestampMillis = 3_000L,
            ),
            SearchContactSuggestion(
                threadId = 4L,
                address = "+15550101004",
                normalizedAddress = "15550101004",
                displayName = "David Kim",
                filterQueryValue = "David Kim",
                latestTimestampMillis = 2_000L,
            ),
        )

    @Test
    fun idleSearch_rendersSuggestedContactChipsAndOneTapAppliesAndRemovesActiveFilter() {
        var appliedContactFilter = ""
        composeRule.setContent {
            MySmsTheme {
                var filters by remember { mutableStateOf(SearchFilterCriteria()) }
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    suggestedContacts = sampleContacts,
                    onContactFilterChange = { next ->
                        appliedContactFilter = next
                        filters = filters.copy(contactFilter = next)
                    },
                    onSelectContactSuggestion = { suggestion ->
                        appliedContactFilter = suggestion.filterQueryValue
                        filters = filters.copy(contactFilter = suggestion.filterQueryValue)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("suggested_contacts_section").assertIsDisplayed()
        composeRule.onNodeWithTag("suggested_contacts_row").assertIsDisplayed()
        composeRule
            .onNodeWithTag("suggested_contact_chip_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Alice Morgan", substring = true)
            .performClick()

        composeRule.waitForIdle()
        assertEquals("Alice Morgan", appliedContactFilter)
        composeRule.onNodeWithTag("search_active_filter_contact").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals("", appliedContactFilter)
    }

    @Test
    fun typingQuery_rendersCappedLiveContactStripAndAppliesFilterOnTap() {
        var selectedContact = ""
        composeRule.setContent {
            MySmsTheme {
                var query by remember { mutableStateOf("Al") }
                var filters by remember { mutableStateOf(SearchFilterCriteria()) }
                OfflineSearchTab(
                    results = emptyList(),
                    query = query,
                    onQueryChange = { query = it },
                    onOpenConversation = {},
                    filters = filters,
                    matchingContactSuggestions = sampleContacts,
                    onContactFilterChange = { filters = filters.copy(contactFilter = it) },
                    onSelectContactSuggestion = { suggestion ->
                        selectedContact = suggestion.filterQueryValue
                        filters = filters.copy(contactFilter = suggestion.filterQueryValue)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("live_contact_suggestions_strip").assertIsDisplayed()
        composeRule
            .onNodeWithTag("live_contact_suggestion_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionContains("Alice Morgan", substring = true)
        // Capped to 3 live matches even when 4 items are passed
        composeRule.onNodeWithTag("live_contact_suggestion_2").assertExists()
        composeRule.onNodeWithTag("live_contact_suggestion_3").assertDoesNotExist()

        composeRule.onNodeWithTag("live_contact_suggestion_0").performClick()
        composeRule.waitForIdle()
        assertEquals("Alice Morgan", selectedContact)
        composeRule.onNodeWithTag("live_contact_suggestions_strip").assertDoesNotExist()
    }

    @Test
    fun filterSheet_showsInlineContactAutocompleteAndSelectsSender() {
        var selectedSender = ""
        composeRule.setContent {
            MySmsTheme {
                var filters by remember { mutableStateOf(SearchFilterCriteria()) }
                val matches =
                    remember(filters.contactFilter) {
                        val needle = filters.contactFilter.trim()
                        if (needle.isEmpty()) {
                            emptyList()
                        } else {
                            sampleContacts.filter { it.displayName.contains(needle, ignoreCase = true) }
                        }
                    }
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = filters,
                    suggestedContacts = sampleContacts,
                    filterSheetContactSuggestions = matches,
                    onContactFilterChange = { next ->
                        selectedSender = next
                        filters = filters.copy(contactFilter = next)
                    },
                    onSelectContactSuggestion = { suggestion ->
                        selectedSender = suggestion.filterQueryValue
                        filters = filters.copy(contactFilter = suggestion.filterQueryValue)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("search_filters_trigger").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_contact_filter_input").performScrollTo().performTextInput("Bob")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("filter_sheet_contact_suggestions").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("filter_sheet_contact_suggestion_0")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals("Bob Chen", selectedSender)
        composeRule.onNodeWithText("Bob Chen").assertExists()
    }

    @Test
    fun suggestedAndLiveContactChips_supportLargeFontScaling() {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    OfflineSearchTab(
                        results = emptyList(),
                        query = "",
                        onQueryChange = {},
                        onOpenConversation = {},
                        suggestedContacts = sampleContacts.take(2),
                        onContactFilterChange = {},
                        onSelectContactSuggestion = {},
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag("suggested_contact_chip_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun filterSheetContactAutocomplete_exposesHeadingAndMergedSubtitlesForDuplicateNames() {
        val duplicateContacts =
            listOf(
                SearchContactSuggestion(
                    threadId = 10L,
                    address = "+15550101001",
                    normalizedAddress = "15550101001",
                    displayName = "Alex Rivera",
                    filterQueryValue = "Alex Rivera",
                    latestTimestampMillis = 5_000L,
                ),
                SearchContactSuggestion(
                    threadId = 11L,
                    address = "+15550102002",
                    normalizedAddress = "15550102002",
                    displayName = "Alex Rivera",
                    filterQueryValue = "Alex Rivera",
                    latestTimestampMillis = 4_000L,
                ),
                SearchContactSuggestion(
                    threadId = 12L,
                    address = "+15550103003",
                    normalizedAddress = "15550103003",
                    displayName = "+15550103003",
                    filterQueryValue = "+15550103003",
                    latestTimestampMillis = 3_000L,
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                FilterSheetContactAutocompleteList(
                    suggestions = duplicateContacts,
                    onSelectContact = {},
                )
            }
        }

        composeRule
            .onNode(
                hasText("Suggested senders") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
            ).assertIsDisplayed()

        assertFilterRowSemantics("filter_sheet_contact_suggestion_0", listOf("Alex Rivera", "+15550101001"))
        assertFilterRowSemantics("filter_sheet_contact_suggestion_1", listOf("Alex Rivera", "+15550102002"))
        assertFilterRowSemantics("filter_sheet_contact_suggestion_2", listOf("+15550103003"))
    }

    @Test
    fun allContactSuggestionStrips_reflowMultiLineLabelsWithoutClippingAt200PercentFontScale() {
        val longName = "Dr. Bartholomew Montgomery-Fitzwilliam Alexander III"
        val longSubtitle = "alexandra.montgomery.fitzwilliam.department@example-organization.org"
        val longContact =
            SearchContactSuggestion(
                threadId = 20L,
                address = longSubtitle,
                normalizedAddress = longSubtitle,
                displayName = longName,
                filterQueryValue = longName,
                latestTimestampMillis = 9_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Column {
                        SuggestedContactsStrip(contacts = listOf(longContact), onSelectContact = {})
                        LiveContactSuggestionsStrip(suggestions = listOf(longContact), onSelectContact = {})
                        FilterSheetContactAutocompleteList(suggestions = listOf(longContact), onSelectContact = {})
                    }
                }
            }
        }

        assertChipWrapsWithoutOverflow("suggested_contact_chip_0", longName)
        assertChipWrapsWithoutOverflow("live_contact_suggestion_0", longName)

        composeRule
            .onNodeWithTag("filter_sheet_contact_suggestion_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertUnmergedTextWrapsWithoutOverflow("filter_sheet_contact_suggestion_0", longName)
        assertUnmergedTextWrapsWithoutOverflow("filter_sheet_contact_suggestion_0", longSubtitle)
    }

    private fun assertFilterRowSemantics(
        tag: String,
        expectedMergedText: List<String>,
    ) {
        val rowNode =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode()
        assertEquals(Role.Button, rowNode.config.getOrNull(SemanticsProperties.Role))
        assertNull(rowNode.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(
            expectedMergedText,
            rowNode.config.getOrNull(SemanticsProperties.Text)?.map { it.text },
        )
    }

    private fun assertChipWrapsWithoutOverflow(
        tag: String,
        expectedLabel: String,
    ) {
        val chipNode =
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertContentDescriptionContains(expectedLabel, substring = true)
                .fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        chipNode.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(layouts)
        assertTrue("Expected layout result for $tag", layouts.isNotEmpty())
        assertTrue("Expected $tag label to wrap onto multiple lines", layouts.any { it.lineCount > 1 })
        assertFalse("Expected $tag label not to visually overflow", layouts.any { it.hasVisualOverflow })
    }

    private fun assertUnmergedTextWrapsWithoutOverflow(
        ancestorTag: String,
        text: String,
    ) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNode(
                hasText(text) and hasAnyAncestor(hasTestTag(ancestorTag)),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(layouts)
        assertEquals("Expected layout result for $text", 1, layouts.size)
        assertTrue("Expected $text to wrap onto multiple lines", layouts[0].lineCount > 1)
        assertFalse("Expected $text not to visually overflow", layouts[0].hasVisualOverflow)
    }
}
