package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveR1RecycleBinSearchAndBulkTest {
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
    fun filterRecycleBinMessages_respectsVaultLockIsolationAndFilters() {
        val all = listOf(smsItem, mmsItem, vaultOriginItem)

        // Locked: Vault-originated item never leaks even when searching its text or selecting VAULT_ORIGIN
        val lockedSearch =
            filterRecycleBinMessages(
                messages = all,
                query = "confidential",
                filter = RecycleBinFilter.ALL,
                isVaultUnlocked = false,
            )
        assertTrue(lockedSearch.isEmpty())

        val lockedVaultFilter =
            filterRecycleBinMessages(
                messages = all,
                query = "",
                filter = RecycleBinFilter.VAULT_ORIGIN,
                isVaultUnlocked = false,
            )
        assertEquals(listOf(smsItem, mmsItem), lockedVaultFilter)

        // Unlocked: SMS, MMS, Vault Origin filters and multi-token search all work
        assertEquals(
            listOf(mmsItem),
            filterRecycleBinMessages(all, query = "", filter = RecycleBinFilter.MMS, isVaultUnlocked = true),
        )
        assertEquals(
            listOf(vaultOriginItem),
            filterRecycleBinMessages(all, query = "", filter = RecycleBinFilter.VAULT_ORIGIN, isVaultUnlocked = true),
        )
        assertEquals(
            listOf(smsItem),
            filterRecycleBinMessages(all, query = "alice receipt", filter = RecycleBinFilter.ALL, isVaultUnlocked = true),
        )
    }

    @Test
    fun recycleBinReviewScreen_searchFilterAndPerItemDeleteForeverWork() {
        val deletedBatches = mutableListOf<List<Long>>()
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = true,
                    onDeleteMessagesForever = { deletedBatches.add(it) },
                )
            }
        }

        // Vault Origin chip is shown when unlocked
        composeRule.onNodeWithTag("recycle_bin_filter_vault_origin").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_item_103").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_item_101").assertDoesNotExist()

        // Search with no match shows empty-search card and Clear restores results
        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("zzzz_nomatch")
        composeRule.onNodeWithTag("recycle_bin_no_results_state").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_reset_filters_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_item_101").assertIsDisplayed()

        // Per-item Delete Forever opens confirmation dialog and invokes batch delete
        composeRule.onNodeWithTag("delete_forever_btn_101").performClick()
        composeRule.onNodeWithTag("recycle_bin_delete_forever_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(101L)), deletedBatches)
    }

    @Test
    fun recycleBinReviewScreen_multiSelectCleartextConfirmAndRestoreAll() {
        val restoredToInbox = mutableListOf<Pair<List<Long>, Boolean>>()
        val restoredAll = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = true,
                    onRestoreMessagesToInbox = { ids, cleartext -> restoredToInbox.add(ids to cleartext) },
                    onRestoreAllVisible = { restoredAll.add(it) },
                )
            }
        }

        // Top-bar Restore All opens confirmation and restores all visible items
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").performClick()
        composeRule.onNodeWithTag("recycle_bin_restore_all_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(101L, 103L)), restoredAll)

        // Long-press Vault-originated item enters multi-select and requires cleartext confirmation for Inbox restore
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("trash_item_103"))
        composeRule.onNodeWithTag("trash_item_103").performTouchInput { longClick(topCenter) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_list").performScrollToNode(hasTestTag("recycle_bin_selection_bar"))
        composeRule.onNodeWithTag("recycle_bin_bulk_restore_inbox_btn").performClick()
        composeRule.onNodeWithTag("recycle_bin_cleartext_restore_confirm_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(103L) to true), restoredToInbox)
    }

    @Test
    fun recycleBinReviewScreen_restoreAllWithSearchQueryRestoresOnlyMatchingIds() {
        val restoredAll = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = true,
                    onRestoreAllVisible = { restoredAll.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("Alice")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertTextEquals("Restore Matching").performClick()
        composeRule.onNodeWithTag("recycle_bin_restore_all_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Restore matching messages?").assertIsDisplayed()
        composeRule
            .onNodeWithText("Restore 1 matching trashed message back to its original folder?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("recycle_bin_restore_all_confirm_btn")
            .assertTextEquals("Restore Matching")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(101L)), restoredAll)
    }

    @Test
    fun recycleBinReviewScreen_restoreAllWithFilterChipShowsPluralMatchingCopy() {
        val restoredAll = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = true,
                    onRestoreAllVisible = { restoredAll.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_filter_sms").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertTextEquals("Restore Matching").performClick()
        composeRule.onNodeWithTag("recycle_bin_restore_all_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithText("Restore 2 matching trashed messages back to their original folders?")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_restore_all_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(101L, 103L)), restoredAll)
    }

    @Test
    fun recycleBinReviewScreen_zeroFilteredResultsHidesSelectAndRestoreAllButtons() {
        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = false,
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertTextEquals("Restore All")

        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("zzzz_nomatch")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_no_results_state").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_select_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("bin_review_empty_all_btn").assertIsDisplayed()

        composeRule.onNodeWithTag("recycle_bin_reset_filters_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recycle_bin_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertTextEquals("Restore All")
    }

    @Test
    fun recycleBinReviewScreen_unfilteredRestoreAllPreservesCopyAndVaultLockGuard() {
        val restoredAll = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                RecycleBinReviewScreen(
                    trashedMessages = listOf(smsItem, mmsItem, vaultOriginItem),
                    nowMillis = now,
                    onNavigateBack = {},
                    onRestoreToInbox = {},
                    onRestoreToVault = {},
                    onEmptyBinClick = {},
                    isVaultUnlocked = false,
                    onRestoreAllVisible = { restoredAll.add(it) },
                )
            }
        }

        composeRule.onNodeWithTag("recycle_bin_restore_all_btn").assertTextEquals("Restore All").performClick()
        composeRule.onNodeWithTag("recycle_bin_restore_all_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Restore all visible messages?").assertIsDisplayed()
        composeRule
            .onNodeWithText("Restore 2 visible trashed messages back to their original folders?")
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("recycle_bin_restore_all_confirm_btn")
            .assertTextEquals("Restore All")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf(101L, 102L)), restoredAll)
    }
}
