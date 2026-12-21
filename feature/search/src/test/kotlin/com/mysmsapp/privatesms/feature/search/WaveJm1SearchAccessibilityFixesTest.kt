package com.mysmsapp.privatesms.feature.search

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.mysmsapp.privatesms.core.designsystem.component.resolveAccessibleActionSnackbarDuration
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(null))
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(4_000L))
        assertEquals(SnackbarDuration.Long, resolveAccessibleActionSnackbarDuration(10_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveAccessibleActionSnackbarDuration(30_000L))
        assertEquals(SnackbarDuration.Indefinite, resolveAccessibleActionSnackbarDuration(Long.MAX_VALUE))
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
                showAccessibleActionSnackbar(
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

    @Test
    fun persistenceErrorSnackbar_withExtendedAssistiveTimeout_usesIndefiniteDurationAndDismissAction() {
        lateinit var hostState: SnackbarHostState
        lateinit var scope: CoroutineScope
        val extendedAccessibilityManager =
            object : AccessibilityManager {
                override fun calculateRecommendedTimeoutMillis(
                    originalTimeoutMillis: Long,
                    containsIcons: Boolean,
                    containsText: Boolean,
                    containsControls: Boolean,
                ): Long = 30_000L
            }
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            hostState = remember { SnackbarHostState() }
            scope = rememberCoroutineScope()
            MySmsTheme {
                SnackbarHost(hostState = hostState)
            }
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        scope.launch {
            showAccessibleActionSnackbar(
                snackbarHostState = hostState,
                accessibilityManager = extendedAccessibilityManager,
                message = "Could not update saved search.",
                actionLabel = "Retry",
            )
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val retryVisuals = hostState.currentSnackbarData?.visuals
        assertNotNull("Expected retryable error snackbar to be active", retryVisuals)
        assertEquals(SnackbarDuration.Indefinite, retryVisuals?.duration)
        assertTrue(retryVisuals?.withDismissAction == true)
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed().performClick()
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()
        assertNull(hostState.currentSnackbarData)

        scope.launch {
            showAccessibleActionSnackbar(
                snackbarHostState = hostState,
                accessibilityManager = extendedAccessibilityManager,
                message = "Could not save search settings.",
                actionLabel = null,
            )
        }
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val nonRetryVisuals = hostState.currentSnackbarData?.visuals
        assertNotNull("Expected non-retryable error snackbar to be active", nonRetryVisuals)
        assertEquals(SnackbarDuration.Indefinite, nonRetryVisuals?.duration)
        assertTrue(nonRetryVisuals?.withDismissAction == true)
        assertNull(nonRetryVisuals?.actionLabel)
        composeRule.onNodeWithContentDescription("Dismiss").assertIsDisplayed()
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
