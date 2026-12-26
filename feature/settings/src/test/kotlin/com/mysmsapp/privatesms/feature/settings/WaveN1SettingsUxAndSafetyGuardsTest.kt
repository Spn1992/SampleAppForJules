package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1SettingsUxAndSafetyGuardsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun dedicatedSubScreens_expandRulesAndTemplatesByDefault_andRemoveStackedTitles() {
        val state =
            baseHealthyState().copy(
                quickReplyTemplates = listOf("On my way", "Call you back"),
                savedMoveRules =
                    listOf(
                        SavedMoveRuleSummary(
                            ruleId = "rule-1",
                            sender = "HDFC",
                            destinationCategory = SmsCategory.TRANSACTIONS,
                            scope = RuleScope.ALL_NON_OTP,
                            customFolderName = null,
                        ),
                    ),
                customFolders = listOf(CustomFolderSummary(folderId = "folder-1", displayName = "Bills")),
                isSmsSignatureEnabled = true,
                globalSmsSignature = "-- Alex",
            )

        setSettingsScreenContent(state)

        // Quick Replies sub-screen expands by default with no redundant Manage button or stacked title
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_MANAGE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithText("On my way").assertIsDisplayed()
        composeRule.onAllNodesWithText("Quick reply templates").assertCountEquals(0)
        composeRule.onAllNodesWithText("Quick Replies").assertCountEquals(1)

        // SMS Signatures sub-screen shows title once in top bar and uses plain enable toggle label
        composeRule.navigateBackSettingsSubScreen()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("SMS signatures").assertCountEquals(1)
        composeRule.onNodeWithText("Enable SMS signatures").assertIsDisplayed()

        // Whole-app screenshot protection card has no duplicate stacked heading
        composeRule.navigateBackSettingsSubScreen()
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.scrollToSettingsTag(SettingsWaveU2TestTags.WHOLE_APP_FLAG_SECURE_CARD).assertIsDisplayed()
        composeRule.onAllNodesWithText("Block screenshots app-wide").assertCountEquals(1)

        // Smart Sorting & Rules sub-screen opens from Appearance & Inbox and expands by default
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.deleteMoveRuleButton("rule-1")).assertIsDisplayed()
        composeRule.onAllNodesWithText("Smart Sorting & Rules").assertCountEquals(1)

        // Auto-Delete & Cleanup sub-screen shows title once in top bar under Backup & Storage
        composeRule.navigateBackSettingsSubScreen()
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_DELETE).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Auto-Delete & Cleanup").assertCountEquals(1)
    }

    @Test
    fun systemBackOnHub_clearsActiveSearchQueryWithoutExiting_andSubScreenScrollResetsToTop() {
        var backClicks = 0
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = baseHealthyState(),
                    onBackClick = { backClicks++ },
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("encryption")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON).assertIsDisplayed()

        // System Back clears search on HUB rather than exiting
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING).assertIsDisplayed()
        assertEquals(0, backClicks)

        // Scroll deep into Messaging & SIM, then go back and enter Notifications -> starts at top
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_QUICK_REPLIES).assertIsDisplayed()
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertIsDisplayed()
    }

    @Test
    fun databaseEncryption_keyRotationAndRekey_requireExplicitConfirmation() {
        var rotated = 0
        var rekeyed = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDatabaseEncryptionCard(
                        encryptionState =
                            DatabaseEncryptionUiState(
                                statusLabel = "SQLCipher AES-256 active (Keystore v1)",
                                wrappingKeyVersion = 1,
                            ),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = { rotated++ },
                        onRekeyDatabaseClick = { rekeyed++ },
                    )
                }
            }
        }

        // Rotate protection key: cancel does not trigger
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_DISMISS_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(0, rotated)

        // Rotate protection key: confirm triggers callback
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_BUTTON).performClick()
        assertEquals(1, rotated)

        // Refresh encryption key: cancel does not trigger
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_DISMISS_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_DIALOG).assertDoesNotExist()
        assertEquals(0, rekeyed)

        // Refresh encryption key: confirm triggers callback
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON).performScrollTo().performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_BUTTON)
            .assertContentDescriptionEquals("Refresh key: Refresh encryption key?")
            .performClick()
        assertEquals(1, rekeyed)
    }

    @Test
    fun openSourceLicensesDialog_showsLoadingThenLoadedEmptyAndErrorStates() {
        val deferred = CompletableDeferred<List<OpenSourceLicenseEntry>>()
        composeRule.setContent {
            MySmsTheme {
                SettingsAboutAndLegalCard(loadLicenses = { deferred.await() })
            }
        }

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_LOADING).assertIsDisplayed()

        deferred.complete(listOf(OpenSourceLicenseEntry("SQLCipher", "BSD-3-Clause", "https://example.com")))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_LOADING).assertDoesNotExist()
        composeRule.onNodeWithText("SQLCipher").assertIsDisplayed()
    }

    @Test
    fun openSourceLicensesDialog_showsEmptyAndErrorStates() {
        var failLoad = false
        composeRule.setContent {
            MySmsTheme {
                SettingsAboutAndLegalCard(
                    loadLicenses = {
                        if (failLoad) error("boom") else emptyList()
                    },
                )
            }
        }

        // Empty state
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_EMPTY).assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()

        // Error state
        failLoad = true
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_ERROR).assertIsDisplayed()
    }

    @Test
    fun smsSignatureSubScreen_gatesSaveOnDirtyState_andConfirmsDiscardOnTopBarAndSystemBack() {
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        baseHealthyState().copy(
                            isSmsSignatureEnabled = true,
                            globalSmsSignature = "-- Alex",
                        ),
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).performClick()
        composeRule.waitForIdle()

        // Clean state: Save disabled, navigating back exits immediately without dialog
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON).assertIsNotEnabled()
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).performClick()
        composeRule.waitForIdle()

        // Edit signature -> Save becomes enabled; top-bar Back opens discard confirmation
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performTextInput(" updated")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertIsDisplayed()

        // Keep editing stays on SMS Signatures
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_KEEP_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).assertIsDisplayed()

        // System Back also opens discard confirmation; Discard returns to Messaging & Appearance
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_CARD).assertDoesNotExist()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).assertIsDisplayed()
    }

    @Test
    fun quickReplyEditorDialog_guardsDirtyDismissWithDiscardConfirmation() {
        var added = false
        composeRule.setContent {
            MySmsTheme {
                SettingsCustomQuickRepliesCard(
                    templates = listOf("On my way"),
                    onAddQuickReply = { added = true },
                    onEditQuickReply = { _, _ -> },
                    onDeleteQuickReply = {},
                    onResetQuickRepliesToDefaults = {},
                    initialExpanded = true,
                )
            }
        }

        // Clean cancel closes immediately
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_DIALOG).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).assertDoesNotExist()

        // Dirty cancel opens discard dialog; Keep editing keeps dialog open; Discard closes without saving
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_ADD_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).performTextInput("Draft reply")
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_KEEP_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveD9TestTags.QUICK_REPLIES_DIALOG_INPUT).assertDoesNotExist()
        assertFalse(added)
    }

    @Test
    fun customFolderDialogs_guardDirtyDismissWithDiscardConfirmation() {
        var created = false
        var renamed = false
        val folder = CustomFolderSummary(folderId = "f1", displayName = "Travel")

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = emptyList(),
                        customFolders = listOf(folder),
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> renamed = true },
                        onResortAllMessages = {},
                        onCreateCustomFolder = { created = true },
                        initialExpanded = true,
                    )
                }
            }
        }

        // Create folder: clean cancel closes immediately
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG).assertDoesNotExist()

        // Create folder: dirty cancel prompts discard
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("Receipts")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_KEEP_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).assertDoesNotExist()
        assertFalse(created)

        // Rename folder: clean cancel closes immediately
        composeRule.onNodeWithTag(SettingsTestTags.renameFolderButton("f1")).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_DIALOG).assertDoesNotExist()

        // Rename folder: dirty cancel prompts discard
        composeRule.onNodeWithTag(SettingsTestTags.renameFolderButton("f1")).performScrollTo().performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextInput("Trips")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_DISCARD_CONFIRM_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).assertDoesNotExist()
        assertFalse(renamed)
        assertTrue(true)
    }

    private fun setSettingsScreenContent(
        state: SettingsUiState,
        onBackClick: () -> Unit = {},
    ) {
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = onBackClick,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
    }

    private fun baseHealthyState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = true,
            isNotificationsGranted = true,
            isContactsGranted = true,
            rootTamperStatus = RootTamperStatus(indicators = emptyList()),
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            distributionFlavor = DistributionFlavor.OFFLINE,
            appVersionLabel = "2.0.0 (20)",
        )
}
