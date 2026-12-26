package com.mysmsapp.privatesms.core.designsystem.component

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class QuickReplyManagerContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quickReplyManagerContent_hidesReorderButtonsWhenCallbackIsNull() {
        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = listOf("On my way", "Call you back"),
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onResetToDefaults = {},
                    onReorderTemplate = null,
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(0)).assertDoesNotExist()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(0)).assertDoesNotExist()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.editButton(0)).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.deleteButton(0)).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun quickReplyManagerContent_showsReorderButtonsWithBoundaryDisablingWhenCallbackProvided() {
        val reorders = mutableListOf<Pair<Int, Int>>()

        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = listOf("First", "Second"),
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onResetToDefaults = {},
                    onReorderTemplate = { from, to -> reorders += from to to },
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(0)).assertIsNotEnabled()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(0)).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveUpButton(1)).assertIsEnabled().performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.moveDownButton(1)).assertIsNotEnabled()

        assertEquals(listOf(0 to 1, 1 to 0), reorders)
    }

    @Test
    fun quickReplyManagerContent_validatesInputAndGuardsUnsavedDiscard() {
        val added = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = listOf("On my way"),
                    onAddTemplate = { added += it },
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onResetToDefaults = {},
                    maxTemplateLength = 10,
                    maxTemplatesCount = 2,
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()

        // Empty validation
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithText("Enter quick reply text before saving.").assertIsDisplayed()

        // Too-long validation
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("12345678901")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithText("Quick reply must be 10 characters or fewer.").assertIsDisplayed()

        // Case-insensitive duplicate validation
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("ON MY WAY")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()
        composeRule.onNodeWithText("This quick reply already exists.").assertIsDisplayed()

        // Unsaved changes discard guard -> keep editing -> save valid template
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DISCARD_KEEP_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).assertIsDisplayed()

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("  Soon!  ")
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_SAVE_BUTTON).performClick()

        assertEquals(listOf("Soon!"), added)
    }

    @Test
    fun quickReplyManagerContent_guardsDeleteAndResetWithConfirmDialogs() {
        val deleted = mutableListOf<Int>()
        var resetCount = 0

        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = listOf("On my way"),
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = { deleted += it },
                    onResetToDefaults = { resetCount++ },
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.deleteButton(0)).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DELETE_DISMISS_BUTTON).performClick()
        assertEquals(emptyList<Int>(), deleted)

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.deleteButton(0)).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DELETE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf(0), deleted)

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_DISMISS_BUTTON).performClick()
        assertEquals(0, resetCount)

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_CONFIRM_BUTTON).performClick()
        assertEquals(1, resetCount)
    }

    @Test
    fun quickReplyManagerContent_disablesAddAtCapacityWithHintAndDisablesResetOnDefaults() {
        val twentyTemplates = (1..QuickReplyDefaults.MAX_TEMPLATES_COUNT).map { "Template $it" }

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    QuickReplyManagerContent(
                        templates = twentyTemplates,
                        onAddTemplate = {},
                        onEditTemplate = { _, _ -> },
                        onDeleteTemplate = {},
                        onResetToDefaults = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.CAPACITY_HINT).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_BUTTON).performScrollTo().assertIsEnabled()
    }

    @Test
    fun quickReplyManagerContent_disablesResetWhenMatchingDefaults() {
        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = QuickReplyDefaults.DEFAULT_TEMPLATES,
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onResetToDefaults = {},
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.CAPACITY_HINT).assertDoesNotExist()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.RESET_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun quickReplyManagerContent_showsLiveTrimmedCharacterCounterAndOverflowErrorState() {
        composeRule.setContent {
            MySmsTheme {
                QuickReplyManagerContent(
                    templates = listOf("On my way"),
                    onAddTemplate = {},
                    onEditTemplate = { _, _ -> },
                    onDeleteTemplate = {},
                    onResetToDefaults = {},
                )
            }
        }

        composeRule.onNodeWithTag(QuickReplyManagerTestTags.ADD_BUTTON).performClick()
        composeRule.onNodeWithText("0 / 160").assertIsDisplayed()

        // Trimmed length excludes leading/trailing whitespace
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("  Hello  ")
        composeRule.onNodeWithText("5 / 160").assertIsDisplayed()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))

        // Exceeding 160 characters immediately enters error state
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextClearance()
        composeRule.onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT).performTextInput("a".repeat(161))
        composeRule.onNodeWithText("161 / 160").assertIsDisplayed()
        composeRule
            .onNodeWithTag(QuickReplyManagerTestTags.DIALOG_INPUT)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    }
}
