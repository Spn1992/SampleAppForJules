package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationLabelSanitizer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1441VaultStateAndLabelFeedbackTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val now = 1_730_000_000_000L

    private val smsItem =
        MessageMetaRecord(
            messageMetaId = 101L,
            threadId = 1L,
            address = "+15550001111",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now,
            isRead = true,
            displayTitle = "Alice Bank",
            previewSummary = "Wire receipt confirmed",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = now,
            purgeEligibleAtMillis = now + 30L * 86_400_000L,
        )

    private val mmsItem =
        MessageMetaRecord(
            messageMetaId = 102L,
            threadId = 2L,
            address = "+15550002222",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now,
            isRead = true,
            displayTitle = "Bob Photos",
            previewSummary = "Vacation album",
            attachmentCount = 2,
            mmsPhotoCount = 2,
            trashedAtMillis = now,
            purgeEligibleAtMillis = now + 30L * 86_400_000L,
        )

    private val vaultOriginItem =
        MessageMetaRecord(
            messageMetaId = 103L,
            threadId = 3L,
            address = "+15550003333",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.VAULT_OWNED,
            timestampMillis = now,
            isRead = true,
            displayTitle = "Secret Tax Doc",
            previewSummary = "Vault confidential memo",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = now,
            purgeEligibleAtMillis = now + 30L * 86_400_000L,
        )

    @Test
    fun recycleBinInventoryCard_preservesRetentionSheetAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        var selectedWindow by mutableStateOf(RecycleBinRetentionWindow.DAYS_30)

        restorationTester.setContent {
            MySmsTheme {
                VaultAndRecycleBinScreen(
                    inventory =
                        VaultTrashInventory(
                            vaultConversationCount = 1,
                            vaultMessageCount = 2,
                            vaultMmsPhotoCount = 0,
                            isVaultBiometricLocked = true,
                            recycleBinMessageCount = 3,
                            recycleBinMmsCount = 1,
                            recycleBinLeadItemTitle = "Alice Bank",
                            hiddenThreads = emptyList(),
                        ),
                    onNavigateBack = {},
                    onManageVaultClick = {},
                    onReviewRecycleBinClick = {},
                    onEmptyRecycleBinClick = {},
                    onRestoreOrBackupBeforeSwitchingClick = {},
                    onCheckDefaultSmsStatusClick = {},
                    recycleBinRetentionWindow = selectedWindow,
                    onSelectRecycleBinRetention = { selectedWindow = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_retention_trigger").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_retention_sheet").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_retention_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_retention_selector").assertIsDisplayed()
    }

    @Test
    fun recycleBinReviewScreen_preservesSearchFilterSelectionAndDialogsAcrossStateRestorationWhenLocked() {
        val restorationTester = StateRestorationTester(composeRule)
        val deletedBatches = mutableListOf<List<Long>>()
        val restoredAll = mutableListOf<List<Long>>()

        restorationTester.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = false,
                    onDeleteMessagesForever = { deletedBatches.add(it) },
                    onRestoreAllVisible = { restoredAll.add(it) },
                )
            }
        }
        composeRule.waitForIdle()

        // Search + filter + Restore All confirmation dialog survive recreation
        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("Alice")
        composeRule.onNodeWithTag("recycle_bin_filter_sms").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_restore_all_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_restore_all_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_restore_all_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(101L)), restoredAll)
        composeRule.onNodeWithTag("recycle_bin_search_input").assertTextContains("Alice")
        composeRule.onNodeWithTag("recycle_bin_filter_sms").assertIsSelected()

        // Multi-select + selected IDs + Delete Forever confirmation dialog survive recreation
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("trash_item_101"))
        composeRule.onNodeWithTag("trash_item_101").performTouchInput { longClick(topCenter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("recycle_bin_selection_bar"))
        composeRule.onNodeWithTag("recycle_bin_bulk_delete_forever_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_delete_forever_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_delete_forever_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_delete_forever_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(101L)), deletedBatches)
    }

    @Test
    fun recycleBinReviewScreen_preservesVaultFilterAndCleartextDialogAcrossRestorationAndScrubsOnLock() {
        val restorationTester = StateRestorationTester(composeRule)
        var isVaultUnlocked by mutableStateOf(true)
        val restoredToInbox = mutableListOf<Pair<List<Long>, Boolean>>()

        restorationTester.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = isVaultUnlocked,
                    onRestoreMessagesToInbox = { ids, cleartext -> restoredToInbox.add(ids to cleartext) },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_filter_vault_origin").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("trash_item_103"))
        composeRule.onNodeWithTag("trash_item_103").performTouchInput { longClick(topCenter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("recycle_bin_selection_bar"))
        composeRule.onNodeWithTag("recycle_bin_bulk_restore_inbox_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_dialog").assertIsDisplayed()

        // While unlocked, filter, selection, and cleartext-restore dialog survive recreation
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(103L) to true), restoredToInbox)
        composeRule.onNodeWithTag("recycle_bin_filter_vault_origin").assertIsSelected()

        // Re-open cleartext dialog, then lock Vault -> dialog, search/filter, and selection scrub immediately
        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("Secret")
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("trash_item_103"))
        composeRule.onNodeWithTag("trash_item_103").performTouchInput { longClick(topCenter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("recycle_bin_selection_bar"))
        composeRule.onNodeWithTag("recycle_bin_bulk_restore_inbox_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_dialog").assertIsDisplayed()

        isVaultUnlocked = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_selection_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_filter_all").assertIsSelected()
        composeRule.onNodeWithTag("trash_item_103").assertDoesNotExist()
        composeRule.onNodeWithTag("trash_item_101").assertIsDisplayed()
    }

    @Test
    fun privateVaultManagementScreen_preservesSettingsSheetAndUnsavedDraftLabelAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        var savedLabel: String? = null

        restorationTester.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    vaultMessages = emptyList(),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    discreetVaultNotificationsEnabled = true,
                    discreetVaultNotificationLabel = "Sync complete",
                    onSaveDiscreetVaultNotificationLabel = { savedLabel = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_settings_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()

        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("System check")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_settings_sheet").assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_discreet_alerts_label_input")
            .performScrollTo()
            .assertTextContains("System check")
        composeRule
            .onNodeWithTag("vault_discreet_alerts_label_save_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()
        assertEquals("System check", savedLabel)
    }

    @Test
    fun discreetVaultNotificationsCard_showsLiveCounterMaxLengthAnnouncementAndGatesSaveOnSanitizedDiff() {
        val maxLen = DiscreetVaultNotificationLabelSanitizer.MAX_LABEL_LENGTH
        var savedLabel: String? = null

        composeRule.setContent {
            MySmsTheme {
                DiscreetVaultNotificationsCard(
                    enabled = true,
                    savedCustomLabel = "Sync complete",
                    onToggleEnabled = {},
                    onSaveCustomLabel = { savedLabel = it },
                )
            }
        }
        composeRule.waitForIdle()

        // Unchanged initial draft: Save is disabled and live counter reflects initial length (13/48)
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").assertIsNotEnabled()
        composeRule.onNodeWithText("13/$maxLen", substring = true).assertIsDisplayed()

        // Whitespace-equivalent draft keeps Save disabled
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("  Sync   complete  ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").assertIsNotEnabled()
        composeRule.onNodeWithText("19/$maxLen", substring = true).assertIsDisplayed()

        // Distinct draft enables Save and updates counter
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("System check")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").assertIsEnabled()
        composeRule.onNodeWithText("12/$maxLen", substring = true).assertIsDisplayed()

        // Exceeding 48 chars clips at 48, shows explicit max-length feedback, and sets polite live region
        val overLimitInput = "A".repeat(maxLen + 10)
        val expectedClipped = "A".repeat(maxLen)
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput(overLimitInput)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").assertTextContains(expectedClipped)
        composeRule.onNodeWithText("$maxLen/$maxLen", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Maximum $maxLen characters reached.", substring = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_discreet_alerts_label_supporting", useUnmergedTree = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(expectedClipped, savedLabel)
    }

    @Test
    fun discreetVaultNotificationsCard_standalonePreservesDraftLabelAcrossStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                DiscreetVaultNotificationsCard(
                    enabled = true,
                    savedCustomLabel = "Sync complete",
                    onToggleEnabled = {},
                    onSaveCustomLabel = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("Daily digest")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_discreet_alerts_label_input").assertTextContains("Daily digest")
        composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").assertIsEnabled()
    }
}
