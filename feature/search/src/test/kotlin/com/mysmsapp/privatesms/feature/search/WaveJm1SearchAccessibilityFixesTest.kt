package com.mysmsapp.privatesms.feature.search

import androidx.compose.material3.SnackbarDuration
import androidx.compose.runtime.CompositionLocalProvider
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
    fun filtersTriggerChip_exposesButtonRoleAndLabelInName() {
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
                        ),
                    onToggleStarredOnly = {},
                    onToggleCategoryFilter = {},
                )
            }
        }
        composeRule.waitForIdle()

        val node =
            composeRule
                .onNodeWithTag("search_filters_trigger")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()
        val description =
            node.config
                .getOrNull(SemanticsProperties.ContentDescription)
                ?.firstOrNull()
                .orEmpty()
        assertTrue(
            "Filters trigger accessible name must contain visible label 'Filters (2)', was: $description",
            description.contains("Filters (2)"),
        )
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
