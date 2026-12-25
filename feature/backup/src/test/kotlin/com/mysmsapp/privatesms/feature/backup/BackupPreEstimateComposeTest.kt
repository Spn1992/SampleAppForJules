package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.ui.BackupContentSelectionCard
import com.mysmsapp.privatesms.feature.backup.ui.BackupConversationPickerSheet
import com.mysmsapp.privatesms.feature.backup.ui.BackupScopeTestTags
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimate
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
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class BackupPreEstimateComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backupContentSelectionCard_rendersLiveEstimate_lowStorageWarning_andScopeControls() {
        var selectedPreset: BackupDateRangePreset? = null
        var openedPicker = false
        val estimate =
            BackupPreEstimate(
                smsCount = 420,
                mmsCount = 15,
                mmsAttachmentCount = 18,
                estimatedAttachmentBytes = 12L * 1024L * 1024L,
                estimatedTotalArchiveBytes = 13L * 1024L * 1024L,
                availableStorageBytes = 8L * 1024L * 1024L,
                lowStorageThresholdBytes = 23L * 1024L * 1024L,
                isLowStorageWarning = true,
                isScopeFiltered = true,
            )

        composeRule.setContent {
            MySmsTheme {
                BackupContentSelectionCard(
                    selection = BackupContentSelection(includedThreadIds = setOf(10L, 20L)),
                    onUpdateSelection = {},
                    preBackupEstimate = estimate,
                    isCalculatingEstimate = false,
                    preBackupEstimateError = false,
                    onSelectDateRangePreset = { selectedPreset = it },
                    onOpenConversationPicker = { openedPicker = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.ESTIMATE_SECTION).assertIsDisplayed()
        composeRule.onNodeWithText("420 SMS · 15 MMS · 18 attachments (12.0 MB)", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Estimated archive size: 13.0 MB", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.ESTIMATE_SCOPE_NOTE, useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Date and conversation filters also apply to finance, reminders, and message metadata.",
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.ESTIMATE_LOW_STORAGE_WARNING).assertIsDisplayed()
        composeRule.onNodeWithText("Low storage space").assertIsDisplayed()
        composeRule.onNodeWithText("2 conversations selected").assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.SCOPE_FILTER_NOTE).assertIsDisplayed()
        composeRule
            .onNodeWithText(
                "Selected date and conversation filters also apply to finance, reminders, and message metadata.",
            ).assertIsDisplayed()

        composeRule.onNodeWithTag("${BackupScopeTestTags.DATE_RANGE_CHIP_PREFIX}last_30_days").performClick()
        assertEquals(BackupDateRangePreset.LAST_30_DAYS, selectedPreset)

        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATIONS_CHOOSE_BTN).performClick()
        assertTrue(openedPicker)
    }

    @Test
    fun backupConversationPickerSheet_searchesAndAppliesSelectedThreads() {
        var searchQuery by mutableStateOf("")
        var appliedSelection: Set<Long>? = null
        val conversations =
            listOf(
                BackupConversationSummary(10L, "Alice", "+14155550101", 12, 1_760_000_000_000L),
                BackupConversationSummary(20L, "HDFC Bank", "VM-HDFCBK", 40, 1_759_000_000_000L),
            )

        composeRule.setContent {
            MySmsTheme {
                BackupConversationPickerSheet(
                    conversations = conversations,
                    selectedThreadIds = emptySet(),
                    searchQuery = searchQuery,
                    isLoading = false,
                    onUpdateSearchQuery = { searchQuery = it },
                    onApplySelection = { appliedSelection = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_PICKER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_SEARCH_INPUT).performTextInput("HDFC")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backup_conversation_item_20").performClick()
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(20L), appliedSelection)
    }
}
