package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveRSearchRegressionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recentSearchRow_selectAndRemoveActions_workIndependentlyWithButtonRole() {
        val selected = mutableListOf<String>()
        val removed = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    recentQueries = listOf("invoice"),
                    onSelectRecentQuery = { selected.add(it) },
                    onDeleteRecentQuery = { removed.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("recent_search_item_0")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()

        composeRule
            .onNodeWithTag("delete_recent_search_0")
            .assertIsDisplayed()
            .performClick()

        assertEquals(listOf("invoice"), selected)
        assertEquals(listOf("invoice"), removed)
    }

    @Test
    fun formatSearchTimestamp_respectsExplicitLocale() {
        val previousDayMillis = Instant.parse("2026-03-15T12:00:00Z").toEpochMilli()
        val nowMillis = Instant.parse("2026-03-16T12:00:00Z").toEpochMilli()

        val us =
            formatSearchTimestamp(
                timestampMillis = previousDayMillis,
                nowMillis = nowMillis,
                zoneId = ZoneId.of("UTC"),
                locale = Locale.US,
            )
        val de =
            formatSearchTimestamp(
                timestampMillis = previousDayMillis,
                nowMillis = nowMillis,
                zoneId = ZoneId.of("UTC"),
                locale = Locale.GERMANY,
            )

        assertEquals("Mar 15", us)
        assertNotEquals(us, de)
    }
}
