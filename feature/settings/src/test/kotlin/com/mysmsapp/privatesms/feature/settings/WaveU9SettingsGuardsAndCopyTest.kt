package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveU9SettingsGuardsAndCopyTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `SettingsAutoDeleteCard guards Run cleanup now with cancel and confirm dialog`() {
        var cleanupRuns = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsAutoDeleteCard(
                    preferences = RetentionPreferences(),
                    onSelectOtpRetention = {},
                    onSelectPromotionsRetention = {},
                    onSelectBlockedRetention = {},
                    onSelectSpamRetention = {},
                    onRunCleanupNow = { cleanupRuns += 1 },
                )
            }
        }

        // Cancel path leaves cleanup count at 0
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_DISMISS_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(0, cleanupRuns)

        // Confirm path triggers cleanup
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON).performClick()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, cleanupRuns)
    }

    @Test
    fun `SettingsSmartSortingCard guards move rule and keyword rule deletions`() {
        val deletedMoveRules = mutableListOf<String>()
        val deletedKeywordRules = mutableListOf<String>()
        val moveRule =
            SavedMoveRuleSummary(
                ruleId = "move-1",
                sender = "HDFCBK",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
            )
        val keywordRule =
            SavedKeywordRuleSummary(
                ruleId = "kw-1",
                keyword = "invoice",
                matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
                isEnabled = true,
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = listOf(moveRule),
                    customFolders = emptyList(),
                    savedKeywordRules = listOf(keywordRule),
                    onDeleteMoveRule = { deletedMoveRules += it },
                    onDeleteKeywordRule = { deletedKeywordRules += it },
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()

        // Move rule delete: cancel then confirm
        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_DISMISS_BUTTON).performClick()
        assertTrue(deletedMoveRules.isEmpty())

        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("move-1"), deletedMoveRules)

        // Keyword rule delete: cancel then confirm
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.deleteKeywordRuleButton("kw-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_DISMISS_BUTTON).performClick()
        assertTrue(deletedKeywordRules.isEmpty())

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.deleteKeywordRuleButton("kw-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_KEYWORD_RULE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("kw-1"), deletedKeywordRules)
    }

    @Test
    fun `SettingsSmartSortingCard guards custom folder deletion with associated rules warning`() {
        val deletedFolders = mutableListOf<Pair<String, String>>()
        val customFolder = CustomFolderSummary(folderId = "folder-1", displayName = "Receipts")

        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders = listOf(customFolder),
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { id, name -> deletedFolders += id to name },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.deleteFolderButton("folder-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("associated sorting rules", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_FOLDER_DISMISS_BUTTON).performClick()
        assertTrue(deletedFolders.isEmpty())

        composeRule.onNodeWithTag(SettingsTestTags.deleteFolderButton("folder-1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_FOLDER_CONFIRM_BUTTON).performClick()
        assertEquals(listOf("folder-1" to "Receipts"), deletedFolders)
    }

    @Test
    fun `SettingsCustomQuickRepliesCard guards delete and reset to defaults with confirmation dialogs`() {
        val deletedIndices = mutableListOf<Int>()
        var resetRuns = 0

        composeRule.setContent {
            MySmsTheme {
                SettingsCustomQuickRepliesCard(
                    templates = listOf("On my way", "Call you later"),
                    onAddQuickReply = {},
                    onEditQuickReply = { _, _ -> },
                    onDeleteQuickReply = { deletedIndices += it },
                    onResetQuickRepliesToDefaults = { resetRuns += 1 },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON).performClick()

        // Delete quick reply: cancel then confirm
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.quickReplyDeleteButton(0)).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_DISMISS_BUTTON).performClick()
        assertTrue(deletedIndices.isEmpty())

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.quickReplyDeleteButton(0)).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DELETE_CONFIRM_BUTTON).performClick()
        assertEquals(listOf(0), deletedIndices)

        // Reset to defaults: cancel then confirm, verifying impact copy
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText("replaces your custom quick replies", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_DISMISS_BUTTON).performClick()
        assertEquals(0, resetRuns)

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_RESET_CONFIRM_BUTTON).performClick()
        assertEquals(1, resetRuns)
    }

    @Test
    fun `KeywordRuleEditorSheet dismisses immediately when clean and prompts when dirty`() {
        var dismissCount = 0
        composeRule.setContent {
            MySmsTheme {
                KeywordRuleEditorSheet(
                    editingRule = null,
                    customFolders = listOf(CustomFolderSummary("f-1", "Travel")),
                    onDismiss = { dismissCount += 1 },
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }

        // Clean dismiss closes immediately without confirmation prompt
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Make editor dirty by entering a keyword
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("receipt")
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()

        // Discard dialog appears with Keep editing / Discard
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_KEEP_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_EDITOR_SHEET).assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Confirm discard invokes onDismiss
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_CONFIRM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun `EditMoveRuleSheet dismisses immediately when clean and prompts when dirty`() {
        var dismissCount = 0
        val rule =
            SavedMoveRuleSummary(
                ruleId = "move-1",
                sender = "HDFCBK",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
            )

        composeRule.setContent {
            MySmsTheme {
                EditMoveRuleSheet(
                    rule = rule,
                    customFolders = listOf(CustomFolderSummary("f-1", "Bills")),
                    onDismiss = { dismissCount += 1 },
                    onSave = { _, _, _, _ -> },
                )
            }
        }

        // Clean dismiss closes immediately
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertDoesNotExist()
        assertEquals(1, dismissCount)

        // Change scope -> dirty
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.ruleScopeOption(RuleScope.ALL_NON_OTP))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()

        // Keep editing keeps sheet open
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_KEEP_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_SHEET).assertIsDisplayed()
        assertEquals(1, dismissCount)

        // Discard closes sheet
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_CONFIRM_BUTTON).performClick()
        assertEquals(2, dismissCount)
    }

    @Test
    fun `KeywordRuleEditorSheet clears discard dialog when switching rules`() {
        var editingKeywordRule by mutableStateOf<SavedKeywordRuleSummary?>(null)

        composeRule.setContent {
            MySmsTheme {
                KeywordRuleEditorSheet(
                    editingRule = editingKeywordRule,
                    customFolders = emptyList(),
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("invoice")
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertIsDisplayed()

        composeRule.runOnUiThread {
            editingKeywordRule =
                SavedKeywordRuleSummary(
                    ruleId = "kw-2",
                    keyword = "statement",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                    isEnabled = true,
                )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertDoesNotExist()
    }

    @Test
    fun `EditMoveRuleSheet clears discard dialog when switching rules`() {
        val firstMoveRule =
            SavedMoveRuleSummary(
                ruleId = "move-1",
                sender = "HDFCBK",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
            )
        val secondMoveRule =
            SavedMoveRuleSummary(
                ruleId = "move-2",
                sender = "ICICIB",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.PROMOTIONS,
                customFolderName = null,
            )
        var editingMoveRule by mutableStateOf(firstMoveRule)

        composeRule.setContent {
            MySmsTheme {
                EditMoveRuleSheet(
                    rule = editingMoveRule,
                    customFolders = emptyList(),
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.ruleScopeOption(RuleScope.ALL_NON_OTP))
            .performScrollTo()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertIsDisplayed()

        composeRule.runOnUiThread { editingMoveRule = secondMoveRule }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertDoesNotExist()
    }

    @Test
    fun `encryption settings copy uses plain language without re-key, 256-bit key, or Wrapping key jargon`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val copyStrings =
            listOf(
                context.getString(R.string.settings_db_encryption_title),
                context.getString(R.string.settings_db_encryption_body),
                context.getString(R.string.settings_db_encryption_rotate_cta),
                context.getString(R.string.settings_db_encryption_rotating_cta),
                context.getString(R.string.settings_db_encryption_rekey_cta),
                context.getString(R.string.settings_db_encryption_rekeying_cta),
                context.getString(R.string.settings_db_encryption_rotating_progress),
                context.getString(R.string.settings_db_encryption_rotated_format, 1, 2),
                context.getString(R.string.settings_db_encryption_rotated_retired_format, 1, 2),
                context.getString(R.string.settings_db_encryption_rekeying_progress),
                context.getString(R.string.settings_db_encryption_rekeyed_format, 3),
                context.getString(R.string.settings_db_encryption_rekey_failed_recovery),
                context.getString(R.string.settings_db_encryption_rekey_failed_unchanged),
                context.getString(R.string.settings_db_encryption_rekey_failed_unexpected),
            )

        copyStrings.forEach { text ->
            assertFalse("Unexpected 're-key' jargon in: $text", text.contains("re-key", ignoreCase = true))
            assertFalse("Unexpected '256-bit key' jargon in: $text", text.contains("256-bit key", ignoreCase = true))
            assertFalse("Unexpected 'wrapping key' jargon in: $text", text.contains("wrapping key", ignoreCase = true))
        }

        val refreshed = context.getString(R.string.settings_db_encryption_rekeyed_format, 3)
        assertTrue(refreshed.contains("Key v3"))
        assertTrue(refreshed.contains("refreshed", ignoreCase = true))
    }
}
