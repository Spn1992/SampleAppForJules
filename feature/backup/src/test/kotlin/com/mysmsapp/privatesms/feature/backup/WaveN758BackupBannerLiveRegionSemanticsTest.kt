package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewSimPermissionNotice
import com.mysmsapp.privatesms.feature.backup.ui.RestoreSummaryCard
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN758BackupBannerLiveRegionSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun restorePreviewSimPermissionNotice_isolatesLiveRegionFromGrantButton() {
        var grantClicks = 0
        composeRule.setContent {
            MySmsTheme {
                RestorePreviewSimPermissionNotice(
                    enabled = true,
                    onRequestPhoneStatePermission = { grantClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_preview_sim_permission_notice")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("restore_preview_grant_phone_permission_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, grantClicks)
    }

    @Test
    fun restoreSummaryCard_isolatesLiveRegionFromDismissButton() {
        var dismissClicks = 0
        composeRule.setContent {
            MySmsTheme {
                RestoreSummaryCard(
                    summary =
                        RestoreSummary(
                            totalInArchive = 13,
                            messagesInserted = 12,
                            duplicatesSkipped = 1,
                            conflictsPreserved = 0,
                            conflictsOverwritten = 0,
                            rulesMerged = 0,
                            remindersMerged = 0,
                            financeRecordsMerged = 0,
                            verifiedPayloadSha256 = "0123456789abcdef",
                            mmsMessagesInArchive = 2,
                            mmsMessagesInserted = 2,
                            missingAttachments = 0,
                        ),
                    onDismiss = { dismissClicks += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_summary_card")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        val liveNode =
            composeRule
                .onNodeWithTag("restore_summary_status_text")
                .assertIsDisplayed()
                .assertHasNoClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
                .fetchSemanticsNode()
        assertTrue(liveNode.hasNoClickableDescendants())

        composeRule
            .onNodeWithTag("restore_summary_dismiss_btn")
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .performClick()
        assertEquals(1, dismissClicks)
    }

    private fun SemanticsNode.hasNoClickableDescendants(): Boolean =
        children.all { child ->
            SemanticsActions.OnClick !in child.config && child.hasNoClickableDescendants()
        }
}
