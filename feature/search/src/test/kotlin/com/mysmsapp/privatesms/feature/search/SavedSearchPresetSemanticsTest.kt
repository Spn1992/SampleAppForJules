package com.mysmsapp.privatesms.feature.search

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.component.assertVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SavedSearchPresetSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun savedSearchPresetRow_preservesVisibleNameAndSubtitleWithoutContentDescriptionOverride() {
        var appliedPreset: SavedSearchPreset? = null
        var deletedId: String? = null
        val preset =
            SavedSearchPreset(
                id = "preset-a11y",
                name = "Tax receipts",
                query = "invoice",
                filters = SearchFilterCriteria(starredOnly = true, linksOnly = true),
                createdAtEpochMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                OfflineSearchTab(
                    results = emptyList(),
                    query = "",
                    onQueryChange = {},
                    onOpenConversation = {},
                    savedSearches = listOf(preset),
                    onApplySavedSearch = { appliedPreset = it },
                    onDeleteSavedSearch = { deletedId = it },
                )
            }
        }
        composeRule.waitForIdle()
        assertRootSemanticsClean()

        val rowNode = composeRule.onNodeWithTag("saved_search_item_0")
        rowNode
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))

        val semanticsNode = rowNode.fetchSemanticsNode()
        semanticsNode.assertVoiceLabelAndToggleSemantics()
        val mergedTexts =
            semanticsNode.config
                .getOrNull(SemanticsProperties.Text)
                .orEmpty()
                .map { it.text }
        assertTrue("Expected preset name in merged text, got $mergedTexts", mergedTexts.any { it == "Tax receipts" })
        assertTrue(
            "Expected visible filter subtitle in merged text, got $mergedTexts",
            mergedTexts.any { it.contains("invoice", ignoreCase = true) },
        )
        assertEquals("Apply saved search Tax receipts", semanticsNode.config[SemanticsActions.OnClick].label)

        rowNode.performClick()
        assertEquals(preset, appliedPreset)

        composeRule
            .onNodeWithTag("delete_saved_search_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals("preset-a11y", deletedId)
    }

    private fun assertRootSemanticsClean() {
        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        mergedRoot.assertNoNestedInteractiveNodes()
        unmergedRoot.assertNoNestedInteractiveNodes()
        mergedRoot.assertClickableNodesHaveRole()
        unmergedRoot.assertClickableNodesHaveRole()
    }
}
