package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupRetentionMode
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.ScheduleFrequency
import com.mysmsapp.privatesms.feature.backup.ui.BackupHubTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsTestFixtures
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.formatCloudSyncHubSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupHubNavigationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hubDisplaysPrimaryBackupRestoreAndFourCategoryCardsWithoutInlineSecondaryWorkflows() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = BackupSettingsTestFixtures.previewMockupState())
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        composeRule.onNodeWithTag("primary_saf_card").assertIsDisplayed()
        composeRule.onNodeWithTag("backup_now_btn").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag(BackupHubTestTags.RESTORE_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag("restore_backup_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_saf_folder_btn").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_drive_btn").assertDoesNotExist()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Secondary workflows and destructive cloud deletion must NOT appear inline on HUB
        composeRule.onNodeWithTag("optional_drive_card").assertDoesNotExist()
        composeRule.onNodeWithTag("schedule_row").assertDoesNotExist()
        composeRule.onNodeWithTag("retention_row").assertDoesNotExist()
        composeRule.onNodeWithTag("set_passphrase_row").assertDoesNotExist()
        composeRule.onNodeWithTag("recovery_key_row").assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).assertDoesNotExist()
    }

    @Test
    fun tappingEachHubCardOpensDedicatedSubScreen_andTopBarOrSystemBackReturnsToHub() {
        val dispatcherOwner = TestBackDispatcherOwner()
        var exitCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides dispatcherOwner) {
                MySmsTheme {
                    BackupSettingsScreen(
                        state = BackupSettingsTestFixtures.previewMockupState(),
                        onNavigateBack = { exitCount++ },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Cloud sync & schedule -> return via system back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Cloud sync & schedule")
        composeRule.onNodeWithTag("optional_drive_card").assertIsDisplayed()
        composeRule.onNodeWithTag("schedule_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("retention_row").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).performScrollTo().assertIsDisplayed()

        composeRule.runOnUiThread { dispatcherOwner.dispatchBack() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        assertEquals(0, exitCount)

        // 2. Security & recovery -> return via top bar back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Security & recovery")
        composeRule.onNodeWithTag("set_passphrase_row").assertIsDisplayed()
        composeRule.onNodeWithTag("recovery_key_row").assertIsDisplayed()
        composeRule.onNodeWithTag("verify_credentials_row").assertIsDisplayed()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")
        assertEquals(0, exitCount)

        // 3. Backup content -> return via system back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CONTENT_SELECTION).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup content")
        composeRule.onNodeWithTag(BackupWaveU2TestTags.CONTENT_SELECTION_CARD).assertIsDisplayed()

        composeRule.runOnUiThread { dispatcherOwner.dispatchBack() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")

        // 4. Import & unencrypted export -> return via top bar back
        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_IMPORT_EXPORT).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Import & unencrypted export")
        composeRule.onNodeWithTag(BackupWaveU2TestTags.IMPORT_EXPORT_CARD).assertIsDisplayed()

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_TITLE).assertTextEquals("Backup & restore")

        // 5. Back on HUB invokes onNavigateBack
        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(1, exitCount)
    }

    @Test
    fun deleteAllCloudBackups_hiddenWhenDriveDisabledOrOfflineFlavor() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = true,
                            driveStatus = DriveSyncStatus(enabled = false, scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE),
                        ),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.DELETE_ALL_CLOUD_BACKUPS_BTN).assertDoesNotExist()
    }

    @Test
    fun driveUnavailableStrings_usePlainLanguageWithoutBuildJargon() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val offlineMsg = resources.getString(R.string.backup_drive_offline_oauth_disabled)
        val missingClientMsg = resources.getString(R.string.backup_drive_client_id_missing)

        assertTrue("Offline message must be non-blank", offlineMsg.isNotBlank())
        assertTrue("Missing client message must be non-blank", missingClientMsg.isNotBlank())
        assertFalse(
            "Offline message must not mention 'offline flavor': $offlineMsg",
            offlineMsg.contains("offline flavor", ignoreCase = true),
        )
        assertFalse(
            "Missing client message must not mention 'DRIVE_OAUTH_CLIENT_ID': $missingClientMsg",
            missingClientMsg.contains("DRIVE_OAUTH_CLIENT_ID"),
        )
        assertFalse(
            "Missing client message must not mention 'OAuth client ID': $missingClientMsg",
            missingClientMsg.contains("OAuth client ID", ignoreCase = true),
        )
    }

    @Test
    fun hubRestoreButtons_invokeAllThreeRestoreCallbacksDirectlyFromHub() {
        var fileClicks = 0
        var folderClicks = 0
        var driveClicks = 0

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsTestFixtures.previewMockupState(),
                    onClickRestoreFile = { fileClicks++ },
                    onClickRestoreFolder = { folderClicks++ },
                    onClickRestoreDrive = { driveClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_source_chooser_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_psmsbak_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_saf_folder_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_backup_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("restore_drive_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, fileClicks)
        assertEquals(1, folderClicks)
        assertEquals(1, driveClicks)
        composeRule.onNodeWithText("Restore messages").assertIsDisplayed()
    }

    @Test
    fun hubCategoryCards_exposeButtonRoleWithOnClickLabelAndNoHeadingSemantics() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(state = BackupSettingsTestFixtures.previewMockupState())
            }
        }
        composeRule.waitForIdle()

        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val noHeading = SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading)

        fun assertNoHeadingInSubtree(node: SemanticsNode) {
            assertFalse(
                "Clickable BackupHubCategoryCard must not define Heading semantics on card or descendants",
                SemanticsProperties.Heading in node.config,
            )
            node.children.forEach { child -> assertNoHeadingInSubtree(child) }
        }

        listOf(
            BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE,
            BackupHubTestTags.HUB_CARD_SECURITY_RECOVERY,
            BackupHubTestTags.HUB_CARD_CONTENT_SELECTION,
            BackupHubTestTags.HUB_CARD_IMPORT_EXPORT,
        ).forEach { cardTag ->
            val card = composeRule.onNodeWithTag(cardTag)
            card
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(isButton)
                .assert(noHeading)
            val clickLabel = card.fetchSemanticsNode().config[SemanticsActions.OnClick].label
            assertFalse("Card $cardTag must expose non-blank onClickLabel", clickLabel.isNullOrBlank())
            assertNoHeadingInSubtree(composeRule.onNodeWithTag(cardTag, useUnmergedTree = true).fetchSemanticsNode())
        }
    }

    @Test
    fun formatCloudSyncHubSummary_reflectsDayAndCountRetentionModesOnNonDriveFlavors() {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val baseSchedule =
            BackupScheduleConfig(
                frequency = ScheduleFrequency.DAILY,
                hourOfDay = 2,
                minute = 0,
                wifiOnlyForDriveMirror = false,
                keepLastN = 10,
                retentionMode = BackupRetentionMode.DAYS,
                maxAgeDays = 30,
            )

        listOf(7, 30, 90).forEach { days ->
            val summary =
                formatCloudSyncHubSummary(
                    state =
                        BackupSettingsUiState(
                            isDriveSupportedInFlavor = false,
                            scheduleConfig = baseSchedule.copy(retentionMode = BackupRetentionMode.DAYS, maxAgeDays = days),
                        ),
                    is24Hour = true,
                    locale = Locale.US,
                    resources = resources,
                )
            assertEquals("Daily at 02:00 · Keep backups for $days days", summary)
        }

        val countSummary =
            formatCloudSyncHubSummary(
                state =
                    BackupSettingsUiState(
                        isDriveSupportedInFlavor = false,
                        scheduleConfig = baseSchedule.copy(retentionMode = BackupRetentionMode.COUNT, keepLastN = 10),
                    ),
                is24Hour = true,
                locale = Locale.US,
                resources = resources,
            )
        assertEquals("Daily at 02:00 · Keep last 10 encrypted backups", countSummary)
    }

    @Test
    fun retentionRowAndNonDriveHubCard_displayDayBasedAndCountBasedRetentionSummaries() {
        var uiState by mutableStateOf(
            BackupSettingsTestFixtures.previewMockupState().copy(
                isDriveSupportedInFlavor = false,
                scheduleConfig =
                    BackupScheduleConfig(
                        frequency = ScheduleFrequency.DAILY,
                        hourOfDay = 2,
                        minute = 0,
                        wifiOnlyForDriveMirror = false,
                        keepLastN = 10,
                        retentionMode = BackupRetentionMode.DAYS,
                        maxAgeDays = 30,
                    ),
            ),
        )

        fun updateRetention(
            mode: BackupRetentionMode,
            days: Int = uiState.scheduleConfig.maxAgeDays,
            count: Int = uiState.scheduleConfig.keepLastN,
        ) {
            composeRule.runOnUiThread {
                uiState =
                    uiState.copy(
                        scheduleConfig =
                            uiState.scheduleConfig.copy(retentionMode = mode, maxAgeDays = days, keepLastN = count),
                    )
            }
            composeRule.waitForIdle()
        }

        composeRule.setContent { MySmsTheme { BackupSettingsScreen(state = uiState) } }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Keep backups for 30 days", substring = true)

        composeRule.onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("retention_row")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextEquals("Keep backups for 30 days")

        listOf(7, 90).forEach { days ->
            updateRetention(BackupRetentionMode.DAYS, days = days)
            composeRule.onNodeWithTag("retention_row").performScrollTo().assertTextEquals("Keep backups for $days days")
        }

        updateRetention(BackupRetentionMode.COUNT, count = 10)
        composeRule.onNodeWithTag("retention_row").performScrollTo().assertTextEquals("Keep last 10 encrypted backups")

        composeRule.onNodeWithTag(BackupHubTestTags.TOP_BAR_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(BackupHubTestTags.HUB_CARD_CLOUD_SYNC_SCHEDULE)
            .performScrollTo()
            .assertTextContains("Keep last 10 encrypted backups", substring = true)
    }

    private class TestBackDispatcherOwner : NavigationEventDispatcherOwner {
        override val navigationEventDispatcher = NavigationEventDispatcher()
        private val navigationEventInput =
            DirectNavigationEventInput().also { navigationEventDispatcher.addInput(it) }

        fun dispatchBack() {
            navigationEventInput.backCompleted()
        }
    }
}
