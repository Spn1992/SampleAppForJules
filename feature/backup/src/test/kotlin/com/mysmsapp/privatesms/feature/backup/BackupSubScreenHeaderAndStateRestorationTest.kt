package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupRestorePickerBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.BackupRestorePickerCopy
import com.mysmsapp.privatesms.feature.backup.ui.BackupRestorePickerTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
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
class BackupSubScreenHeaderAndStateRestorationTest {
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
    fun offlineFlavor_usesScheduleAndRetentionCopyAndSuppressesDuplicateSubScreenHeaders() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(isDriveSupportedInFlavor = false),
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val scheduleTitle = context.getString(R.string.backup_schedule_retention_header)
        composeRule.onNodeWithText(scheduleTitle).assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.backup_hub_cloud_sync_schedule_title)).assertCountEquals(0)

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(scheduleTitle).assertCountEquals(1)
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.backup_security_recovery_header)).assertCountEquals(0)
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.backup_content_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.backup_content_subtitle)).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(context.getString(R.string.backup_import_export_title)).assertCountEquals(1)
        composeRule.onNodeWithText(context.getString(R.string.backup_import_export_subtitle)).assertIsDisplayed()
    }

    @Test
    fun standardFlavor_keepsCloudSyncAndScheduleCopyAndSectionHeader() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(isDriveSupportedInFlavor = true),
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.backup_hub_cloud_sync_schedule_title)).assertIsDisplayed()
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.backup_hub_cloud_sync_schedule_title)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.backup_schedule_retention_header)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun backupScheduleDialog_preservesDraftFieldsAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var savedConfig: BackupScheduleConfig? = null

        restorationTester.setContent {
            MySmsTheme {
                BackupScheduleDialog(
                    scheduleConfig = BackupScheduleConfig(frequency = ScheduleFrequency.MANUAL, dayOfWeek = 7),
                    isDriveSupportedInFlavor = false,
                    onDismiss = {},
                    onSaveSchedule = { _, _, _, _, _ -> },
                    onSaveScheduleDraft = { savedConfig = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_freq_weekly").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("schedule_weekday_wednesday").performScrollTo().performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("schedule_freq_weekly").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("schedule_weekday_wednesday").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("schedule_save_btn").performClick()

        assertEquals(ScheduleFrequency.WEEKLY, savedConfig?.frequency)
        assertEquals(3, savedConfig?.dayOfWeek)
    }

    @Test
    fun backupRestorePickerBottomSheet_preservesSelectedKeyAndDeleteDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        val archives = listOf("arch-1" to "backup-1.psmsbak", "arch-2" to "backup-2.psmsbak")

        restorationTester.setContent {
            MySmsTheme {
                BackupRestorePickerBottomSheet(
                    tags = testPickerTags(),
                    copy = testPickerCopy(),
                    archives = archives,
                    archiveKey = { it.first },
                    archiveName = { it.second },
                    formatMetadata = { "1 MB" },
                    isLoading = false,
                    errorMessage = null,
                    onDismiss = {},
                    onContinueWithArchive = {},
                    onRetry = {},
                    onSecondaryAction = {},
                    onDeleteArchive = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("picker_row_arch-2").performScrollTo().performClick()
        composeRule.onNodeWithTag("picker_overflow_arch-2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_del_arch-2").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("picker_del_dialog").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("picker_del_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_row_arch-2").assertIsSelected()
    }

    private fun testPickerTags(): BackupRestorePickerTags =
        BackupRestorePickerTags(
            modalTag = "picker_modal",
            loadingTag = "picker_loading",
            errorBoxTag = "picker_error",
            retryBtnTag = "picker_retry",
            emptyBoxTag = "picker_empty",
            refreshEmptyBtnTag = "picker_refresh",
            archiveListTag = "picker_list",
            continueBtnTag = "picker_continue",
            secondaryActionBtnTag = "picker_secondary",
            archiveRowTagPrefix = "picker_row_",
            archiveOverflowBtnTagPrefix = "picker_overflow_",
            archiveDeleteBtnTagPrefix = "picker_del_",
            archiveViewMenuItemTagPrefix = "picker_view_",
            deleteConfirmDialogTag = "picker_del_dialog",
            deleteConfirmBtnTag = "picker_del_confirm",
        )

    private fun testPickerCopy(): BackupRestorePickerCopy =
        BackupRestorePickerCopy(
            title = "Restore from folder",
            subtitle = "Choose a backup archive",
            loadingContentDescription = "Loading archives",
            loadingLabel = "Loading archives",
            emptyMessage = "No archives found",
            emptyIcon = Icons.Outlined.FolderOpen,
            continueLabel = "Continue",
            refreshLabel = "Refresh",
            secondaryActionLabel = "Browse",
            deleteButtonContentDescriptionRes = R.string.backup_delete,
            deleteDialogTitle = "Delete backup",
            deleteDialogBodyRes = R.string.backup_delete,
        )

    @Test
    fun restorePreviewBottomSheet_preservesFilterPickerDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        val pending =
            PendingRestorePreview(
                archiveSource = RestoreArchiveSource.DocumentUri("content://test/backup.psmsbak"),
                displayName = "backup.psmsbak",
                verifiedPayloadSha256 = "abc123",
                preview =
                    RestoreArchivePreview(
                        smsCount = 5,
                        conversations =
                            listOf(
                                RestoreConversationSummary(
                                    conversationKey = "thread-1",
                                    displayLabel = "+15551234567",
                                    messageCount = 5,
                                    earliestTimestampEpochMs = 1_700_000_000_000L,
                                    latestTimestampEpochMs = 1_700_000_100_000L,
                                ),
                            ),
                    ),
            )

        restorationTester.setContent {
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

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_conversation_picker_sheet").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_conversation_picker_sheet").assertIsDisplayed()
    }
}
