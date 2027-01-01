package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsSubScreenHeaderAndRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun notificationSubScreens_doNotDuplicateTopBarTitlesAndKeepSubtitles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            isSmsRoleHeld = true,
                            isNotificationsGranted = true,
                            isContactsGranted = true,
                            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            distributionFlavor = DistributionFlavor.OFFLINE,
                            appVersionLabel = "2.0.0 (20)",
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)

        // Repeat unread alerts
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_REPEAT_UNREAD_ALERTS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_repeat_unread_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_repeat_unread_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Notification action buttons
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_notification_actions_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_notification_actions_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Quiet hours
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUIET_HOURS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_quiet_hours_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_quiet_hours_subtitle)).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()

        // Per-SIM notification channels
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.settings_notifications_per_sim_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.settings_notifications_per_sim_enable_title)).assertIsDisplayed()
    }

    @Test
    fun settingsQuietHoursSection_preservesInlineTimeEditorAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                SettingsQuietHoursSection(
                    config = QuietHoursConfig(enabled = true),
                    onUpdateConfig = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_START_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_QUIET_HOURS_TIME_EDITOR).assertIsDisplayed()
    }

    @Test
    fun settingsAwayModeCard_preservesDraftsErrorAndExpandedStateAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var lastUnsaved = false

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = AwayModeSettings(isEnabled = false, carrierCostAcknowledged = true),
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = {},
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                        onUnsavedChangesChanged = { lastUnsaved = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().performTextInput("Driving back soon")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().performTextInput("invalid")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ADD_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.MESSAGE_INPUT).performScrollTo().assertTextContains("Driving back soon")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_INPUT).performScrollTo().assertTextContains("invalid")
        composeRule.onNodeWithTag(AwayModeTestTags.EXCLUSION_ERROR, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(lastUnsaved)
    }

    @Test
    fun settingsSmartSortingCard_preservesExpandedStateAndDeleteDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        val moveRule =
            SavedMoveRuleSummary(
                ruleId = "move-1",
                sender = "HDFCBK",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
            )

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = listOf(moveRule),
                        customFolders = emptyList(),
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> },
                        onResortAllMessages = {},
                        initialExpanded = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("move-1")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DELETE_MOVE_RULE_CONFIRM_DIALOG).assertIsDisplayed()
    }

    @Test
    fun keywordRuleEditorSheet_preservesDraftValidationAndDiscardDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                KeywordRuleEditorSheet(
                    editingRule = null,
                    customFolders = listOf(CustomFolderSummary(folderId = "f1", displayName = "Travel")),
                    onDismiss = {},
                    onSave = { _, _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Trigger validation error on empty submit, then verify restoration preserves it.
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_VALIDATION_ERROR, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        // Type keyword and open discard confirmation dialog.
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("boarding pass")
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).assertTextContains("boarding pass")
    }

    @Test
    fun editMoveRuleSheet_preservesDraftAndDiscardDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        val rule =
            SavedMoveRuleSummary(
                ruleId = "move-2",
                sender = "ICICIB",
                scope = RuleScope.SIMILAR_MESSAGES,
                destinationCategory = SmsCategory.PROMOTIONS,
                customFolderName = null,
            )

        restorationTester.setContent {
            MySmsTheme {
                EditMoveRuleSheet(
                    rule = rule,
                    customFolders = emptyList(),
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.ruleScopeOption(RuleScope.ALL_NON_OTP)).performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_CANCEL_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.EDIT_MOVE_RULE_DISCARD_DIALOG).assertIsDisplayed()
    }

    @Test
    fun createCustomFolderDialog_preservesDraftAndDiscardDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                CreateCustomFolderDialog(
                    customFolders = emptyList(),
                    onDismiss = {},
                    onCreate = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("Receipts")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).assertTextContains("Receipts")
    }

    @Test
    fun smartSortingEditorStateController_roundTripsSavedStateHandle() {
        val savedStateHandle = SavedStateHandle()
        val controller = SmartSortingEditorStateController(savedStateHandle)
        val iconKey = CustomFolderPalette.iconOptions.first().key
        val accentKey = CustomFolderPalette.accentOptions.first().key
        val folder = CustomFolderSummary(folderId = "folder-1", displayName = "Bills", iconKey = iconKey, accentColorKey = accentKey)
        val moveRule = SavedMoveRuleSummary("move-1", "HDFCBK", RuleScope.SIMILAR_MESSAGES, SmsCategory.TRANSACTIONS, null)
        val keywordRule = SavedKeywordRuleSummary("kw-1", "invoice", KeywordRuleMatchStrategy.CONTAINS, SmsCategory.TRANSACTIONS)

        controller.setManagerExpanded(true)
        controller.openEditCustomFolder(folder)
        controller.updateCustomFolderDraft(
            CustomFolderEditorDraft("Monthly Bills", iconKey, accentKey, "Duplicate", showDiscardConfirm = true),
        )
        controller.openEditMoveRule(moveRule)
        controller.updateMoveRuleDraft(
            MoveRuleEditorDraft("move-1", SmsCategory.PERSONAL, RuleScope.ALL_NON_OTP, "Bills", showDiscardConfirm = true),
        )
        controller.openEditKeywordRule(keywordRule)
        controller.updateKeywordRuleDraft(
            KeywordRuleEditorDraft(
                ruleId = "kw-1",
                keywordInput = "tax invoice",
                selectedStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                selectedCategory = SmsCategory.PROMOTIONS,
                showValidationError = true,
                showDiscardConfirm = true,
            ),
        )
        controller.requestDeleteMoveRule("move-1")
        controller.requestDeleteKeywordRule("kw-1")
        controller.requestDeleteFolder("folder-1")

        val restored = SmartSortingEditorStateController(savedStateHandle)
        assertTrue(restored.state.isManagerExpanded)
        assertEquals("folder-1", restored.state.customFolderTargetId)
        assertEquals("Monthly Bills", restored.state.customFolderDraft?.input)
        assertEquals("Duplicate", restored.state.customFolderDraft?.validationError)
        assertEquals(RuleScope.ALL_NON_OTP, restored.state.moveRuleEditor?.selectedScope)
        assertEquals("tax invoice", restored.state.keywordRuleEditor?.keywordInput)
        assertEquals(KeywordRuleMatchStrategy.WHOLE_WORD, restored.state.keywordRuleEditor?.selectedStrategy)
        assertEquals("move-1", restored.state.pendingDeleteMoveRuleId)
        assertEquals("kw-1", restored.state.pendingDeleteKeywordRuleId)
        assertEquals("folder-1", restored.state.pendingDeleteFolderId)
    }

    @Test
    fun smartSortingEditorStateController_reconcilesExistingAndMissingTargetsOnRestore() {
        val savedStateHandle = SavedStateHandle()
        val controller = SmartSortingEditorStateController(savedStateHandle)
        val folder = CustomFolderSummary(folderId = "folder-1", displayName = "Bills")
        val moveRule = SavedMoveRuleSummary("move-1", "HDFCBK", RuleScope.SIMILAR_MESSAGES, SmsCategory.TRANSACTIONS, null)
        val keywordRule = SavedKeywordRuleSummary("kw-1", "invoice", KeywordRuleMatchStrategy.CONTAINS, SmsCategory.TRANSACTIONS)

        controller.openEditCustomFolder(folder)
        controller.openEditMoveRule(moveRule)
        controller.openEditKeywordRule(keywordRule)
        controller.requestDeleteMoveRule("move-1")
        controller.requestDeleteKeywordRule("kw-1")
        controller.requestDeleteFolder("folder-1")

        val restored = SmartSortingEditorStateController(savedStateHandle)
        restored.reconcileCustomFolders(listOf(folder))
        restored.reconcileMoveRules(listOf(moveRule))
        restored.reconcileKeywordRules(listOf(keywordRule))
        assertEquals(
            "Bills",
            restored.state.customFolderEditor
                ?.targetFolder
                ?.displayName,
        )
        assertEquals("move-1", restored.state.moveRuleEditor?.ruleId)
        assertEquals("kw-1", restored.state.keywordRuleEditor?.ruleId)

        restored.reconcileCustomFolders(emptyList())
        restored.reconcileMoveRules(emptyList())
        restored.reconcileKeywordRules(emptyList())
        assertNull(restored.state.customFolderEditor)
        assertNull(restored.state.customFolderDraft)
        assertNull(restored.state.moveRuleEditor)
        assertNull(restored.state.keywordRuleEditor)
        assertNull(restored.state.pendingDeleteMoveRuleId)
        assertNull(restored.state.pendingDeleteKeywordRuleId)
        assertNull(restored.state.pendingDeleteFolderId)
        assertFalse(restored.state.customFolderTargetId != null)
    }
}
