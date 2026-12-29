package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertNoNestedInteractiveNodes
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsDisclosureStateSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun smartSortingManageButton_exposesDisclosureStateTransitions() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = emptyList(),
                        customFolders = listOf(CustomFolderSummary(folderId = "f1", displayName = "Receipts")),
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> },
                        onResortAllMessages = {},
                        onCreateCustomFolder = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        val toggle = composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON)
        toggle.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON)
            .assertDoesNotExist()

        toggle.performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()

        toggle.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON)
            .assertDoesNotExist()
    }

    @Test
    fun quickRepliesManageButton_exposesDisclosureStateTransitions() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsCustomQuickRepliesCard(
                        templates = listOf("On my way", "Call you back"),
                        onAddQuickReply = {},
                        onEditQuickReply = { _, _ -> },
                        onDeleteQuickReply = {},
                        onResetQuickRepliesToDefaults = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        val toggle = composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON)
        toggle.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON)
            .assertDoesNotExist()

        toggle.performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Expanded",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()

        toggle.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertSemanticsInvariants()

        assertEquals(
            "Collapsed",
            toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        composeRule
            .onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON)
            .assertDoesNotExist()
    }

    private fun assertSemanticsInvariants() {
        val mergedRoot = composeRule.onRoot(useUnmergedTree = false).fetchSemanticsNode()
        val unmergedRoot = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        mergedRoot.assertNoNestedInteractiveNodes()
        unmergedRoot.assertNoNestedInteractiveNodes()
        mergedRoot.assertClickableNodesHaveRole()
    }
}
