package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN1213PlaintextExportConversationPickerUiTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun dialog_conversationPickerMultiSelectSearchApplyAndResetUpdatesSummaryAndPreview() {
        val harness = setUpPickerDialogState()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_ROW).assertIsDisplayed()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_CHOOSE_BTN)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_PICKER_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag("plaintext_export_conversation_item_10").performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_SEARCH_INPUT).performTextInput("Bob")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("plaintext_export_conversation_item_20").performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_APPLY_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(10L, 20L), harness.lastPreviewThreads)
        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_ROW)) and
                    hasText("2 conversations selected", substring = true),
            ).assertIsDisplayed()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()
        assertEquals(setOf(10L, 20L), harness.confirmedThreads)

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_CHOOSE_BTN).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_ALL_BTN).performClick()
        composeRule.waitForIdle()

        composeRule
            .onNode(
                hasAnyAncestor(hasTestTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_ROW)) and
                    hasText("All conversations", substring = true),
            ).assertIsDisplayed()
    }

    private fun setUpPickerDialogState(): PickerUiHarness {
        val conversations =
            listOf(
                BackupConversationSummary(10L, "Alice", "+14155550101", 5, 1_760_000_000_000L),
                BackupConversationSummary(20L, "Bob", "+14155550202", 3, 1_759_000_000_000L),
                BackupConversationSummary(30L, "Charlie", "+14155550303", 2, 1_758_000_000_000L),
            )
        var uiState by mutableStateOf(
            BackupSettingsUiState(
                showPlaintextExportDialog = true,
                plaintextExportPreviewCount = 10,
                plaintextAvailableConversations = conversations,
            ),
        )
        val harness = PickerUiHarness()
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = uiState,
                    canExportRealVault = false,
                    onOpenPlaintextConversationPicker = {
                        uiState = uiState.copy(showPlaintextConversationPickerSheet = true, plaintextConversationSearchQuery = "")
                    },
                    onDismissPlaintextConversationPicker = {
                        uiState = uiState.copy(showPlaintextConversationPickerSheet = false)
                    },
                    onUpdatePlaintextConversationSearchQuery = { query ->
                        uiState = uiState.copy(plaintextConversationSearchQuery = query)
                    },
                    onApplyPlaintextSelectedConversations = { selected ->
                        val nextCount =
                            if (selected.isEmpty()) 10 else conversations.filter { it.threadId in selected }.sumOf { it.messageCount }
                        uiState =
                            uiState.copy(
                                showPlaintextConversationPickerSheet = false,
                                plaintextExportIncludedThreadIds = selected,
                                plaintextExportPreviewCount = nextCount,
                            )
                    },
                    onUpdatePlaintextExportPreviewWithConversations = { _, _, _, threads -> harness.lastPreviewThreads = threads },
                    onConfirmPlaintextExportWithConversations = { _, _, _, _, threads -> harness.confirmedThreads = threads },
                )
            }
        }
        composeRule.waitForIdle()
        return harness
    }

    private class PickerUiHarness {
        var lastPreviewThreads: Set<Long>? = null
        var confirmedThreads: Set<Long>? = null
    }

    @Test
    fun dialog_zeroMatchSelectedConversationShowsConversationNoticeAndDisablesConfirm() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            showPlaintextExportDialog = true,
                            plaintextExportIncludedThreadIds = setOf(10L),
                            plaintextExportPreviewCount = 0,
                        ),
                    canExportRealVault = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_ZERO_MATCH_NOTICE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("selected conversations", substring = true)
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
            .assertIsNotEnabled()
    }

    @Test
    fun dialog_lockedVaultPassesIncludeVaultFalseWhenOpeningConversationPicker() {
        var openedIncludeVault: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                    onOpenPlaintextConversationPicker = { includeVault -> openedIncludeVault = includeVault },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATIONS_CHOOSE_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(false, openedIncludeVault)
    }
}
