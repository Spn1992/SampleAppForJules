package com.mysmsapp.privatesms.feature.search

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
class WaveJm1SearchAccessibilityFixesTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun resolveUndoSnackbarDuration_usesLongByDefaultAndIndefiniteWhenAssistiveTimeoutExtended() {
        assertEquals(SnackbarDuration.Long, resolveUndoSnackbarDuration(null))
        assertEquals(SnackbarDuration.Long, resolveUndoSnackbarDuration(4_000L))
        assertEquals(SnackbarDuration.Long, resolveUndoSnackbarDuration(10_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveUndoSnackbarDuration(30_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveUndoSnackbarDuration(Long.MAX_VALUE))
    }

    @Test
    fun showUndoSnackbar_alwaysProvidesUndoAndDismissControlsAndSurvivesPastFourSeconds() {
        lateinit var hostState: SnackbarHostState
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            hostState = remember { SnackbarHostState() }
            MySmsTheme {
                SnackbarHost(hostState = hostState)
            }
            LaunchedEffect(hostState) {
                showUndoSnackbar(
                    snackbarHostState = hostState,
                    accessibilityManager = null,
                    message = "Deleted saved search \"Bills\".",
                    actionLabel = "Undo",
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val visuals = hostState.currentSnackbarData?.visuals
        assertNotNull("Expected undo snackbar to be active", visuals)
        assertTrue("Expected withDismissAction = true on undo snackbar", visuals?.withDismissAction == true)
        assertEquals(SnackbarDuration.Long, visuals?.duration)
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        // Must NOT auto-dismiss after the legacy 4-second SnackbarDuration.Short window
        composeRule.mainClock.advanceTimeBy(4_500L)
        composeRule.waitForIdle()
        assertNotNull("Undo snackbar must remain visible beyond 4 seconds", hostState.currentSnackbarData)
        composeRule.onNodeWithText("Undo").assertIsDisplayed()
    }

    private fun assertFiltersTriggerSemantics(expectedVisibleLabel: String) {
        val node =
            composeRule
                .onNodeWithTag("search_filters_trigger")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()
        val visibleLabel =
            node.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString(separator = " ") { it.text }
                .orEmpty()
        val description =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertEquals(expectedVisibleLabel, visibleLabel)
        assertTrue(
            "Filters trigger accessible name must start with visible label '$visibleLabel', was: $description",
            description.startsWith(visibleLabel),
        )
    }

    @Test
    fun filtersTriggerChip_exposesButtonRoleAndLabelInName() {
        var activeFilters by mutableStateOf(SearchFilterCriteria())
        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    filters = activeFilters,
                    onToggleStarredOnly = {},
                    onToggleCategoryFilter = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertFiltersTriggerSemantics(expectedVisibleLabel = "Filters")

        activeFilters =
            SearchFilterCriteria(
                starredOnly = true,
                category = SmsCategory.TRANSACTIONS,
            )
        composeRule.waitForIdle()
        assertFiltersTriggerSemantics(expectedVisibleLabel = "Filters (2)")
    }

    @Test
    fun saveSearchPresetDialog_at200PercentFontScale_rendersFullSummaryAndActionsWithoutClipping() {
        val longSummary =
            "Query: flight invoice · Category: Transactions · Starred only · Media: Images · SIM 1 · Last 90 days"

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    SaveSearchPresetDialog(
                        initialName = "Travel receipts",
                        summaryText = longSummary,
                        onConfirm = {},
                        onDismissRequest = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("save_search_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(longSummary).assertIsDisplayed()
        composeRule.onNodeWithTag("save_search_name_input").assertIsDisplayed()
        composeRule.onNodeWithTag("save_search_dialog_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("save_search_dialog_cancel").assertIsDisplayed()
    }
}
