package com.mysmsapp.privatesms.feature.backup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_VIEWER_ERROR_BANNER_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RESTORE_PREVIEW_VIEWER_ERROR_DISMISS_BTN_TAG
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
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
@Config(sdk = [34], qualifiers = "w320dp-h1180dp-xxhdpi")
class BackupRestorePreviewAndSummaryControlsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun restorePreviewSheet_usesAccessibleThemedControlsAndInvokesCallbacks() {
        var latestSelection = RestoreContentSelection()
        var overwriteConflicts = false
        var confirmed = false
        var dismissed = false

        val pending =
            buildPendingPreview(
                displayName = "backup-2026.psmsbak",
                preview = RestoreArchivePreview(smsCount = 42, mmsCount = 3, settingsCount = 5, conflictingMessageCount = 2),
                selection = latestSelection,
                overwriteExistingConflicts = overwriteConflicts,
            )

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = { latestSelection = it },
                    onConflictPolicyChange = { overwriteConflicts = it },
                    onConfirmRestore = { confirmed = true },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_preview_conflict_keep")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()

        composeRule
            .onNodeWithTag("restore_preview_conflict_overwrite")
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        assertTrue(overwriteConflicts)

        composeRule.onNodeWithTag("restore_preview_toggle_sms").performScrollTo().performClick()
        assertEquals(false, latestSelection.includeSms)

        composeRule.onNodeWithTag("restore_preview_confirm_btn").performScrollTo().performClick()
        assertTrue(confirmed)

        composeRule.onNodeWithTag("restore_preview_cancel_btn").performScrollTo().performClick()
        assertTrue(dismissed)
    }

    @Test
    fun restorePreviewSheet_displaysSimRemappingDetailsWhenRemapped() {
        val report =
            RestoreSimRemappingReport(
                state = RestoreSimRemappingState.REMAPPED,
                backupSimCount = 2,
                matchedSimCount = 2,
                remappedSimCount = 2,
                unmatchedSimCount = 0,
                mappings =
                    listOf(
                        SimSubscriptionMappingEntry(
                            sourceSim = SimSubscriptionBackupRecord(11, 0, "Jio", "Jio", "899100001"),
                            targetSim = SimSubscriptionBackupRecord(41, 1, "Jio 5G", "Jio 5G", "899100001"),
                        ),
                    ),
            )
        val pending =
            buildPendingPreview(
                displayName = "dual-sim.psmsbak",
                preview = RestoreArchivePreview(smsCount = 12, simRemappingReport = report),
            )

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_preview_sim_remapping_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("SIM 1 · Jio → SIM 2 · Jio 5G", substring = true).assertIsDisplayed()
    }

    @Test
    fun restorePreviewSheet_showsMissingPermissionNoticeAndInvokesGrantCallback() {
        var permissionRequested = false
        val report =
            RestoreSimRemappingReport(
                state = RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION,
                backupSimCount = 2,
                unmatchedSimCount = 2,
                hasPhoneStatePermission = false,
            )
        val pending =
            buildPendingPreview(
                displayName = "dual-sim.psmsbak",
                preview = RestoreArchivePreview(smsCount = 10, simRemappingReport = report),
            )

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    onRequestPhoneStatePermission = { permissionRequested = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_preview_sim_permission_notice").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_grant_phone_permission_btn").performScrollTo().performClick()
        assertTrue(permissionRequested)
    }

    @Test
    fun restorePreviewSheet_reflowsAt200PercentFontScaleWithoutHorizontalOverflow() {
        val report =
            RestoreSimRemappingReport(
                state = RestoreSimRemappingState.FALLBACK_NO_ACTIVE_SIMS,
                backupSimCount = 2,
                unmatchedSimCount = 2,
            )
        val pending =
            buildPendingPreview(
                displayName = "dual-sim-long-archive-name-2026.psmsbak",
                preview = RestoreArchivePreview(smsCount = 15, simRemappingReport = report),
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    RestorePreviewBottomSheet(
                        pending = pending,
                        isRestoring = false,
                        onSelectionChange = {},
                        onConflictPolicyChange = {},
                        onConfirmRestore = {},
                        onDismiss = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val simCardBounds =
            composeRule
                .onNodeWithTag("restore_preview_sim_remapping_card")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "SIM remapping card must fit inside 320dp viewport, right=${simCardBounds.right}",
            simCardBounds.right <= 321.dp,
        )

        val confirmBounds =
            composeRule
                .onNodeWithTag("restore_preview_confirm_btn")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Confirm button must fit inside 320dp viewport, right=${confirmBounds.right}",
            confirmBounds.right <= 321.dp,
        )
    }

    @Test
    fun restoreSummaryCard_dismissButtonHasAccessibleTargetAndInvokesCallback() {
        var dismissed = false
        val summary =
            RestoreSummary(
                totalInArchive = 20,
                messagesInserted = 18,
                duplicatesSkipped = 2,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 1,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "abc123",
                mmsMessagesInArchive = 1,
                mmsMessagesInserted = 1,
            )
        val remappedReport =
            RestoreSimRemappingReport(
                state = RestoreSimRemappingState.REMAPPED,
                backupSimCount = 2,
                matchedSimCount = 2,
                remappedSimCount = 2,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    RestoreSummaryCard(
                        summary = summary,
                        simRemappingReport = remappedReport,
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val dismissNode =
            composeRule
                .onNodeWithTag("restore_summary_dismiss_btn")
                .assertIsDisplayed()
                .assertContentDescriptionContains("Dismiss restore summary")
        val bounds = dismissNode.getUnclippedBoundsInRoot()
        assertTrue("Dismiss button width must be >= 48dp, got ${bounds.width}", bounds.width >= 48.dp)
        assertTrue("Dismiss button height must be >= 48dp, got ${bounds.height}", bounds.height >= 48.dp)

        composeRule.onNodeWithTag("restore_summary_sim_remapping_text").assertIsDisplayed()

        dismissNode.performClick()
        assertTrue(dismissed)
    }

    @Test
    fun restoreSummaryCard_displaysMissingPermissionWarningWhenSimRemappingSkipped() {
        val summary =
            RestoreSummary(
                totalInArchive = 5,
                messagesInserted = 5,
                duplicatesSkipped = 0,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "def456",
            )
        val skippedReport =
            RestoreSimRemappingReport(
                state = RestoreSimRemappingState.SKIPPED_MISSING_PERMISSION,
                backupSimCount = 2,
                unmatchedSimCount = 2,
                hasPhoneStatePermission = false,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    RestoreSummaryCard(
                        summary = summary,
                        simRemappingReport = skippedReport,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_summary_sim_remapping_warning").assertIsDisplayed()
    }

    @Test
    fun restoreSummaryCard_selectiveNonMessageRestore_showsAdaptiveHeadlineAndReflowsAt200PercentFontScale() {
        val summary =
            RestoreSummary(
                totalInArchive = 0,
                messagesInserted = 0,
                duplicatesSkipped = 0,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 1,
                verifiedPayloadSha256 = "selective-1",
            )
        val orgCounts =
            RestoredOrganizationCounts(
                passbookMonthlyBudgetsRestored = 2,
                passbookSmartRemindersRestored = 3,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        RestoreSummaryCard(
                            summary = summary,
                            organizationCounts = orgCounts,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val countsNode =
            composeRule
                .onNodeWithTag("restore_summary_counts_text")
                .assertIsDisplayed()
                .assertTextEquals("Restored 6 items")
        composeRule.onNodeWithText("Restored 0 SMS", substring = true).assertDoesNotExist()

        val orgNode =
            composeRule
                .onNodeWithTag("restore_summary_org_counts_text")
                .assertIsDisplayed()
                .assertTextContains("1 finance record", substring = true)
                .assertTextContains("2 monthly budgets", substring = true)
                .assertTextContains("3 smart reminders", substring = true)

        val countsBounds = countsNode.getUnclippedBoundsInRoot()
        val orgBounds = orgNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Counts headline must fit inside 320dp viewport at 200% font scale, right=${countsBounds.right}",
            countsBounds.right <= 321.dp,
        )
        assertTrue(
            "Organization details must fit inside 320dp viewport at 200% font scale, right=${orgBounds.right}",
            orgBounds.right <= 321.dp,
        )
    }

    @Test
    fun restoreSummaryCard_duplicateOnlyAndMixedDuplicateRestores_displayExpectedHeadlines() {
        val duplicateOnlySummary =
            RestoreSummary(
                totalInArchive = 4,
                messagesInserted = 0,
                duplicatesSkipped = 4,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "dup-only",
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    RestoreSummaryCard(summary = duplicateOnlySummary)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_summary_counts_text")
            .assertIsDisplayed()
            .assertTextEquals("Restored 0 SMS")
        composeRule.onNodeWithText("4 duplicate messages skipped").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_summary_org_counts_text").assertDoesNotExist()
    }

    @Test
    fun restoreSummaryCard_duplicatesSkippedWithNonMessageRestore_showsAdaptiveHeadlineAndDuplicates() {
        val mixedSummary =
            RestoreSummary(
                totalInArchive = 5,
                messagesInserted = 0,
                duplicatesSkipped = 5,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "dup-mixed",
            )
        val orgCounts = RestoredOrganizationCounts(passbookSmartRemindersRestored = 3)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    RestoreSummaryCard(
                        summary = mixedSummary,
                        organizationCounts = orgCounts,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_summary_counts_text")
            .assertIsDisplayed()
            .assertTextEquals("Restored 3 items")
        composeRule.onNodeWithText("5 duplicate messages skipped").assertIsDisplayed()
        composeRule
            .onNodeWithTag("restore_summary_org_counts_text")
            .assertIsDisplayed()
            .assertTextEquals("3 smart reminders")
    }

    @Test
    fun restoreSummaryCard_fullRestore_preservesSmsMmsHeadlineAndDisplaysMergedAndOrgDatasets() {
        val summary =
            RestoreSummary(
                totalInArchive = 20,
                messagesInserted = 18,
                duplicatesSkipped = 2,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 1,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "full-1",
                mmsMessagesInArchive = 1,
                mmsMessagesInserted = 1,
                attachmentsRestored = 2,
            )
        val orgCounts = RestoredOrganizationCounts(passbookSmartRemindersRestored = 3)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(320.dp)) {
                    RestoreSummaryCard(
                        summary = summary,
                        organizationCounts = orgCounts,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_summary_counts_text")
            .assertIsDisplayed()
            .assertTextEquals("Restored 18 SMS, 1 MMS, 2 media attachments")
        composeRule.onNodeWithText("2 duplicate messages skipped").assertIsDisplayed()
        composeRule
            .onNodeWithTag("restore_summary_org_counts_text")
            .assertIsDisplayed()
            .assertTextEquals("1 sorting rule, 3 smart reminders")
    }

    @Test
    fun restorePreviewSheet_displaysInlineViewerErrorBannerAndDismissesOnClick() {
        var dismissedError = false
        val pending =
            buildPendingPreview(
                displayName = "corrupt-backup.json",
                preview = RestoreArchivePreview(smsCount = 5),
                viewerErrorMessage = "Backup archive could not be opened for viewing.",
            )

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                    onViewBackup = {},
                    onDismissViewerError = { dismissedError = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(RESTORE_PREVIEW_VIEWER_ERROR_BANNER_TAG)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText("Backup archive could not be opened for viewing.", substring = true)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(RESTORE_PREVIEW_VIEWER_ERROR_DISMISS_BTN_TAG)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(dismissedError)
        composeRule.onNodeWithTag(RESTORE_PREVIEW_VIEWER_ERROR_BANNER_TAG).assertDoesNotExist()
    }

    private fun buildPendingPreview(
        displayName: String,
        preview: RestoreArchivePreview,
        selection: RestoreContentSelection = preview.defaultSelection(),
        overwriteExistingConflicts: Boolean = false,
        viewerErrorMessage: String? = null,
    ): PendingRestorePreview =
        PendingRestorePreview(
            archiveSource = RestoreArchiveSource.DocumentUri("content://test/$displayName"),
            displayName = displayName,
            verifiedPayloadSha256 = "sha256-test",
            preview = preview,
            selection = selection,
            overwriteExistingConflicts = overwriteExistingConflicts,
            credential = BackupUnlockCredential.Passphrase("passphrase".toCharArray()),
            viewerErrorMessage = viewerErrorMessage,
        )
}
