package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.restore.RestoreSelectionMessageEstimate
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1452RestorePreviewMemoizationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun withProtectedVaultGating_singlePassMatchesCountsBoundsAndDuplicateBreakdown() {
        val preview = buildSamplePreview()

        val gated = preview.withProtectedVaultGating(includeProtected = false)

        assertEquals(listOf("public_a", "public_b"), gated.conversations.map { it.conversationKey })
        assertEquals(15, gated.totalMessageCount)
        assertEquals(10, gated.newMessageCount)
        assertEquals(5, gated.duplicateMessageCount)
        assertEquals(1_000L, gated.earliestTimestampEpochMs)
        assertEquals(4_000L, gated.latestTimestampEpochMs)
        assertEquals(7, gated.protectedVaultCount)
        assertFalse(gated.includesProtectedVault)
        assertEquals(preview, preview.withProtectedVaultGating(includeProtected = true))
    }

    @Test
    fun estimateSelectedMessageCounts_matchesIndividualEstimatorsAcrossFiltersAndGating() {
        val preview = buildSamplePreview()
        val selections =
            listOf(
                RestoreContentSelection(includeSms = false),
                RestoreContentSelection(includeSms = true),
                RestoreContentSelection(includeSms = true, selectedConversationKeys = setOf("public_a", "vault_secret")),
                RestoreContentSelection(
                    includeSms = true,
                    dateRangeStartEpochMs = 2_500L,
                    dateRangeEndEpochMs = 6_000L,
                ),
            )
        for (selection in selections) {
            for (includeProtected in listOf(false, true)) {
                val combined = preview.estimateSelectedMessageCounts(selection, includeProtected = includeProtected)
                assertEquals(
                    RestoreSelectionMessageEstimate(
                        totalMessageCount = preview.estimatedSelectedMessageCount(selection, includeProtected = includeProtected),
                        newMessageCount = preview.estimatedSelectedNewMessageCount(selection, includeProtected = includeProtected),
                        duplicateMessageCount =
                            preview.estimatedSelectedDuplicateMessageCount(
                                selection,
                                includeProtected = includeProtected,
                            ),
                    ),
                    combined,
                )
            }
        }
    }

    @Test
    fun restorePreviewSheet_unrelatedToggleRecompositionPreservesFilteredCountsAndVaultGating() {
        val preview = buildSamplePreview()
        var currentSelection by mutableStateOf(
            RestoreContentSelection(
                includeSms = true,
                includeRules = true,
                includeFinance = true,
                selectedConversationKeys = setOf("public_a"),
            ),
        )
        var unlocked by mutableStateOf(false)

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending =
                        PendingRestorePreview(
                            archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                            displayName = "backup.psmsbak",
                            verifiedPayloadSha256 = "sha256",
                            preview = preview,
                            selection = currentSelection,
                        ),
                    isRestoring = false,
                    onSelectionChange = { currentSelection = it },
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    isVaultUnlocked = unlocked,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_preview_filtered_count").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_filtered_duplicate_breakdown").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag("restore_conversation_picker_sheet").assertCountEquals(0)

        composeRule.onNodeWithTag("restore_preview_toggle_rules").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(currentSelection.includeRules)

        composeRule.onNodeWithTag("restore_preview_filtered_count").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_filtered_duplicate_breakdown").performScrollTo().assertIsDisplayed()

        composeRule.runOnIdle { unlocked = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Vault Secret").assertIsDisplayed()
    }
}

private fun buildSamplePreview(): RestoreArchivePreview =
    RestoreArchivePreview(
        smsCount = 15,
        mmsCount = 0,
        rulesCount = 3,
        financeCount = 2,
        vaultAndTrashCount = 7,
        protectedVaultCount = 7,
        includesProtectedVault = true,
        earliestTimestampEpochMs = 1_000L,
        latestTimestampEpochMs = 9_000L,
        newMessageCount = 14,
        duplicateMessageCount = 8,
        conversations =
            listOf(
                RestoreConversationSummary(
                    conversationKey = "public_a",
                    displayLabel = "Public A",
                    messageCount = 10,
                    earliestTimestampEpochMs = 1_000L,
                    latestTimestampEpochMs = 2_000L,
                    isProtected = false,
                    newMessageCount = 7,
                    duplicateMessageCount = 3,
                ),
                RestoreConversationSummary(
                    conversationKey = "public_b",
                    displayLabel = "Public B",
                    messageCount = 5,
                    earliestTimestampEpochMs = 3_000L,
                    latestTimestampEpochMs = 4_000L,
                    isProtected = false,
                    newMessageCount = 3,
                    duplicateMessageCount = 2,
                ),
                RestoreConversationSummary(
                    conversationKey = "vault_secret",
                    displayLabel = "Vault Secret",
                    messageCount = 7,
                    earliestTimestampEpochMs = 5_000L,
                    latestTimestampEpochMs = 9_000L,
                    isProtected = true,
                    newMessageCount = 4,
                    duplicateMessageCount = 3,
                ),
            ),
    )
